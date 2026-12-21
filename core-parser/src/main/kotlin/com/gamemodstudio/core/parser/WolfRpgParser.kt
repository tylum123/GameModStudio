package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.ValueDataType
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.text.Normalizer

/**
 * Pure-Kotlin WOLF RPG Editor (Woditor v2.x Shift-JIS & v3.x UTF-8) binary parser & patcher for:
 * - `DataBase.dat` + `DataBase.project`, `CDataBase.dat` + `CDataBase.project`, `SysDatabase.dat` + `SysDatabase.project`
 * - `CommonEvent.dat` (structured 0x8E..0x92 command streams with 101/102/122/150 text & 121 variable mods)
 * - `MapData/Map*.mps` (structured WOLFM maps, 0x6F events & 0x79 pages)
 * - `.wolf` DXArchives & nested Browser Woditor Capacitor/WebView layouts (`Data/`, `public/Data/`, `www/Data/`, `game/Data/`)
 *
 * Encodes exact binary offsets and encoding metadata in `jsonOrBinaryPath`
 * (e.g., `Data/BasicData/CommonEvent.dat::str@1234:len=14:enc=MS932` and `::i32@5678`) so
 * [patchWolfBinaryBytes] can safely rewrite strings with recalculated `u32` LE byte-length prefixes
 * (with automatic Shift-JIS diacritic folding so MS932 games never emit `???`) and update `i32` LE
 * numeric values in place.
 */
class WolfRpgParser(
    private val archiveExtractor: WolfArchiveExtractor = WolfArchiveExtractor()
) : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.WOLF_RPG)

    private data class WolfDbTypeMeta(
        val typeName: String,
        val fieldNames: List<String>,
        val rowNames: List<String>
    )

    private data class WolfStrSlice(
        val lenPrefixOffset: Int,
        val lenWithNull: Int,
        val text: String
    )

    private val excludedAssetExtensions = setOf(
        ".png", ".jpg", ".jpeg", ".bmp", ".gif", ".webp",
        ".wav", ".ogg", ".mp3", ".mid", ".midi", ".m4a",
        ".ttf", ".otf", ".ttc", ".dat", ".mps", ".wolf", ".sav", ".project", ".txt", ".ini", ".json", ".js", ".wasm"
    )

    private val excludedPathPrefixes = listOf(
        "charachip/", "picture/", "systemfile/", "systemgraphic/", "balloonbase",
        "enemygraphic/", "ficon/", "battleeffect/", "mapchip/", "mapdata/",
        "basicdata/", "fog_background/", "se/", "bgm/", "bgs/", "cg/", "save/"
    )

    private val technicalDbTypeKeywords = listOf(
        "画像", "音声", "アニメ", "吹き出しアイコン", "立ち絵設定", "ウィンドウ種類",
        "マップ設定", "bgmリスト", "bgsリスト", "seリスト", "キャラクター画像",
        "影グラフィック", "ウィンドウ画像", "トランジション", "文字色", "遠景画像",
        "顔グラフィック", "位置設定", "新設キー", "キーコンフィグ", "コマンド処理",
        "ドロップアイテムデータ"
    )

    private val gameplayFieldKeywords = listOf(
        "所持金", "販売価格", "価格", "金額", "取得金額", "取得経験値", "経験値",
        "最大hp", "最大sp", "hp回復", "sp回復", "回復", "精力", "最大精力", "行動力", "最大行動力",
        "攻撃力", "防御力", "精神攻撃", "精神防御", "敏捷性", "命中率", "回避率", "クリティカル",
        "信頼度", "好感度", "感度", "機嫌", "快感", "不愉快", "スタミナ", "体力", "睡眠深さ",
        "媚薬", "入手率", "ドロップ", "限界値", "最大所持数", "レベル", "限界レベル",
        "price", "cost", "gold", "money", "coin", "exp", "hp", "mp", "sp", "atk", "def",
        "affection", "love", "trust", "mood", "stamina", "energy", "pleasure", "reward", "level"
    )

    private val riskyDbFieldKeywords = listOf(
        "画像", "ファイル", "アイコン", "アニメ", "コモン", "イベント番号", "タイプ", "箇所",
        "表示方法", "メニュー欄", "状態", "属性", "効果のタイプ", "効果対象", "使用可能な場面",
        "一度付けたら", "消耗後", "メンバー", "id", "index", "flag", "mode", "type", "color"
    )

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val warnings = mutableListOf<String>()
        val dataDir = findOrExtractWolfDataDir(rootDir, warnings)

        if (dataDir == null || !dataDir.isDirectory) {
            return ParseResult(
                engine = GameEngine.WOLF_RPG,
                events = emptyList(),
                translations = emptyList(),
                values = emptyList(),
                warnings = warnings + "Không tìm thấy thư mục Data sau khi kiểm tra .wolf"
            )
        }

        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()

        val encoding = detectPreferredCharset(File(dataDir, "BasicData/Game.dat"))

        // Load SysDatabase.project first so T14 (通常変数名) resolves variable IDs 2_000_000+N in CommonEvent & Map!
        val sysProjectMeta = parseWolfProjectMetadata(File(dataDir, "BasicData/SysDatabase.project"), encoding)
        val normalVarNames: Map<Int, String> = sysProjectMeta.getOrNull(14)?.rowNames
            ?.mapIndexedNotNull { idx, name -> name.trim().takeIf { it.isNotEmpty() }?.let { idx to it } }
            ?.toMap()
            ?: emptyMap()

        val basicDataSpecs = listOf(
            Triple("BasicData/DataBase.dat", "BasicData/DataBase.project", "Database"),
            Triple("BasicData/CDataBase.dat", "BasicData/CDataBase.project", "ChangeableDB"),
            Triple("BasicData/SysDatabase.dat", "BasicData/SysDatabase.project", "SysDatabase")
        )
        for ((datSub, projSub, section) in basicDataSpecs) {
            val datFile = File(dataDir, datSub)
            if (!datFile.isFile) continue
            val relPath = datFile.relativeTo(rootDir).path.replace('\\', '/')
            val projMeta = if (section == "SysDatabase") {
                sysProjectMeta
            } else {
                parseWolfProjectMetadata(File(dataDir, projSub), encoding)
            }
            parseWolfBinaryFile(
                projectId = projectId,
                file = datFile,
                relativePath = relPath,
                sectionName = section,
                defaultCharset = encoding,
                dbProjectMeta = projMeta,
                normalVarNames = normalVarNames,
                events = events,
                translations = translations,
                values = values
            )
        }

        val commonEventFile = File(dataDir, "BasicData/CommonEvent.dat")
        if (commonEventFile.isFile) {
            val relPath = commonEventFile.relativeTo(rootDir).path.replace('\\', '/')
            parseWolfBinaryFile(
                projectId = projectId,
                file = commonEventFile,
                relativePath = relPath,
                sectionName = "CommonEvents",
                defaultCharset = encoding,
                dbProjectMeta = emptyList(),
                normalVarNames = normalVarNames,
                events = events,
                translations = translations,
                values = values
            )
        }

        val mpsFiles = File(dataDir, "MapData").takeIf { it.isDirectory }
            ?.listFiles { f -> f.isFile && f.extension.equals("mps", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?: emptyList()

        for (mps in mpsFiles) {
            val relPath = mps.relativeTo(rootDir).path.replace('\\', '/')
            parseWolfBinaryFile(
                projectId = projectId,
                file = mps,
                relativePath = relPath,
                sectionName = mps.nameWithoutExtension,
                defaultCharset = encoding,
                dbProjectMeta = emptyList(),
                normalVarNames = normalVarNames,
                events = events,
                translations = translations,
                values = values
            )
        }

        return ParseResult(
            engine = GameEngine.WOLF_RPG,
            events = events,
            translations = translations,
            values = values,
            warnings = warnings
        )
    }

    private fun findOrExtractWolfDataDir(rootDir: File, warnings: MutableList<String>): File? {
        val candidateBases = listOf(
            rootDir,
            File(rootDir, "public"),
            File(rootDir, "www"),
            File(rootDir, "game")
        ).filter { it.isDirectory }

        for (base in candidateBases) {
            val dataDir = File(base, "Data").takeIf { it.isDirectory }
                ?: File(base, "data").takeIf { it.isDirectory }
            if (dataDir != null && (
                    File(dataDir, "BasicData/DataBase.dat").isFile ||
                        File(dataDir, "BasicData/CommonEvent.dat").isFile ||
                        File(dataDir, "MapData").isDirectory
                    )
            ) {
                return dataDir
            }
        }

        // Try extracting .wolf archives from the first candidate base that contains one
        for (base in candidateBases) {
            val hasWolf = base.listFiles()?.any { it.isFile && it.extension.equals("wolf", ignoreCase = true) } == true
            if (hasWolf) {
                val target = File(base, "Data")
                val summary = archiveExtractor.extractAllArchives(base, target)
                warnings += summary.warnings
                if (target.isDirectory) return target
            }
        }

        return File(rootDir, "Data").takeIf { it.isDirectory }
            ?: File(rootDir, "data").takeIf { it.isDirectory }
    }

    private fun detectPreferredCharset(gameDat: File): Charset {
        val shiftJis = runCatching { Charset.forName("MS932") }.getOrDefault(Charsets.UTF_8)
        if (!gameDat.isFile) return shiftJis
        val bytes = runCatching { gameDat.readBytes() }.getOrNull() ?: return shiftJis
        val asciiView = String(bytes, Charsets.ISO_8859_1)
        // WOLF RPG v3 UTF-8 projects carry explicit UTF-8 marker or Ver3.x UTF-8 encoding
        return if (asciiView.contains("UTF-8", ignoreCase = true)) Charsets.UTF_8 else shiftJis
    }

    private fun parseWolfBinaryFile(
        projectId: String,
        file: File,
        relativePath: String,
        sectionName: String,
        defaultCharset: Charset,
        dbProjectMeta: List<WolfDbTypeMeta>,
        normalVarNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        if (bytes.size < 8) return
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        // 1. Synthetic GMS/WCMD structured command streams ("WMPS" / "WCOM" / "WDB!")
        if (parseStructuredCommandStream(
                projectId, bytes, buf, relativePath, sectionName, defaultCharset, events, translations, values
            )
        ) {
            return
        }

        // 2. Genuine WOLF RPG DataBase.dat / CDataBase.dat / SysDatabase.dat (\0W\0\0OL\0FM\0\xC1)
        if (isRealWolfDatabaseMagic(bytes) && parseRealWolfDatabaseDat(
                projectId, bytes, buf, relativePath, sectionName, defaultCharset, dbProjectMeta, translations, values
            )
        ) {
            return
        }

        // 3. Genuine WOLF RPG CommonEvent.dat (\0W\0\0OL\0FC\0\x8F)
        if (isRealWolfCommonEventMagic(bytes) && parseRealWolfCommonEventDat(
                projectId, bytes, buf, relativePath, defaultCharset, normalVarNames, events, translations, values
            )
        ) {
            return
        }

        // 4. Genuine WOLF RPG MapData (.mps) (\0{10}WOLFM\0{5}...)
        if (isRealWolfMapMagic(bytes) && parseRealWolfMapMps(
                projectId, bytes, buf, relativePath, sectionName, defaultCharset, normalVarNames, events, translations, values
            )
        ) {
            return
        }

        // 5. Fallback for unknown WOLF binary variants
        scanWolfLengthPrefixedStrings(
            projectId = projectId,
            bytes = bytes,
            buf = buf,
            relativePath = relativePath,
            sectionName = sectionName,
            charset = defaultCharset,
            events = events,
            translations = translations
        )
    }

    private fun isRealWolfDatabaseMagic(bytes: ByteArray): Boolean =
        bytes.size >= 15 &&
            bytes[0] == 0x00.toByte() && bytes[1] == 'W'.code.toByte() &&
            bytes[4] == 'O'.code.toByte() && bytes[5] == 'L'.code.toByte() &&
            bytes[7] == 'F'.code.toByte() && bytes[8] == 'M'.code.toByte() &&
            bytes[10] == 0xC1.toByte()

    private fun isRealWolfCommonEventMagic(bytes: ByteArray): Boolean =
        bytes.size >= 15 &&
            bytes[0] == 0x00.toByte() && bytes[1] == 'W'.code.toByte() &&
            bytes[4] == 'O'.code.toByte() && bytes[5] == 'L'.code.toByte() &&
            bytes[7] == 'F'.code.toByte() && bytes[8] == 'C'.code.toByte() &&
            bytes[10] == 0x8F.toByte()

    private fun isRealWolfMapMagic(bytes: ByteArray): Boolean =
        bytes.size >= 40 &&
            bytes[10] == 'W'.code.toByte() && bytes[11] == 'O'.code.toByte() &&
            bytes[12] == 'L'.code.toByte() && bytes[13] == 'F'.code.toByte() &&
            bytes[14] == 'M'.code.toByte()

    private fun parseWolfProjectMetadata(projectFile: File, charset: Charset): List<WolfDbTypeMeta> {
        if (!projectFile.isFile) return emptyList()
        val bytes = runCatching { projectFile.readBytes() }.getOrNull() ?: return emptyList()
        if (bytes.size < 8) return emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val result = mutableListOf<WolfDbTypeMeta>()
        var o = 0
        try {
            val typeCount = buf.getInt(o); o += 4
            if (typeCount !in 1..1000) return emptyList()
            for (t in 0 until typeCount) {
                val (typeName, o1) = readWolfString(bytes, buf, o, charset) ?: return result
                o = o1
                val fieldCount = buf.getInt(o); o += 4
                if (fieldCount !in 0..2000) return result
                val fieldNames = ArrayList<String>(fieldCount)
                for (f in 0 until fieldCount) {
                    val (fn, next) = readWolfString(bytes, buf, o, charset) ?: return result
                    fieldNames += fn.text
                    o = next
                }
                val rowCount = buf.getInt(o); o += 4
                if (rowCount !in 0..20000) return result
                val rowNames = ArrayList<String>(rowCount)
                for (r in 0 until rowCount) {
                    val (rn, next) = readWolfString(bytes, buf, o, charset) ?: return result
                    rowNames += rn.text
                    o = next
                }
                val (_, afterMemo) = readWolfString(bytes, buf, o, charset) ?: return result
                o = afterMemo
                val specCount = buf.getInt(o); o += 4 + specCount
                val detailStrCount = buf.getInt(o); o += 4
                for (i in 0 until detailStrCount) {
                    val (_, next) = readWolfString(bytes, buf, o, charset) ?: return result
                    o = next
                }
                val selStrCount = buf.getInt(o); o += 4
                for (i in 0 until selStrCount) {
                    val sub = buf.getInt(o); o += 4
                    for (j in 0 until sub) {
                        val (_, next) = readWolfString(bytes, buf, o, charset) ?: return result
                        o = next
                    }
                }
                val selValCount = buf.getInt(o); o += 4
                for (i in 0 until selValCount) {
                    val sub = buf.getInt(o); o += 4 + sub * 4
                }
                val initCount = buf.getInt(o); o += 4 + initCount * 4
                result += WolfDbTypeMeta(typeName.text.trim(), fieldNames, rowNames)
            }
        } catch (_: Throwable) {
            // Return whatever types parsed cleanly so far
        }
        return result
    }

    private fun parseRealWolfDatabaseDat(
        projectId: String,
        bytes: ByteArray,
        buf: ByteBuffer,
        relativePath: String,
        sectionName: String,
        charset: Charset,
        projectMeta: List<WolfDbTypeMeta>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ): Boolean {
        val charsetName = charset.name()
        val fileName = fileNameOf(relativePath)
        var o = 11
        val typeCount = buf.getInt(o); o += 4
        if (typeCount !in 1..1000) return false
        val isSysDb = sectionName.equals("SysDatabase", ignoreCase = true)

        try {
            for (t in 0 until typeCount) {
                if (o + 12 > bytes.size) return false
                o += 4 // marker 0xFFFFFFFE
                o += 4 // unk/version
                val fieldCount = buf.getInt(o); o += 4
                if (fieldCount !in 0..2000 || o + fieldCount * 4 + 4 > bytes.size) return false

                val intFieldIndices = mutableListOf<Int>()
                val strFieldIndices = mutableListOf<Int>()
                for (f in 0 until fieldCount) {
                    val fid = buf.getInt(o); o += 4
                    if (fid >= 2000) strFieldIndices += f else intFieldIndices += f
                }

                val dataCount = buf.getInt(o); o += 4
                if (dataCount !in 0..20000) return false

                val meta = projectMeta.getOrNull(t)
                val typeName = meta?.typeName?.ifBlank { "Type#$t" } ?: "Type#$t"
                val typeLower = typeName.lowercase()
                val isScratchType = typeName.startsWith("×") || typeName.startsWith("-----")
                val isTechnicalType = isScratchType || technicalDbTypeKeywords.any { typeLower.contains(it) }
                val isPureArrayType = typeName.contains("耐性") || typeName.contains("行動AI") ||
                    typeName.contains("状態リスト") || typeName.contains("技能習得")

                for (row in 0 until dataCount) {
                    val rowIntOffsets = ArrayList<Pair<Int, Int>>(intFieldIndices.size)
                    for (i in intFieldIndices.indices) {
                        if (o + 4 > bytes.size) return false
                        rowIntOffsets += (o to buf.getInt(o))
                        o += 4
                    }
                    val rowStrSlices = ArrayList<WolfStrSlice>(strFieldIndices.size)
                    for (s in strFieldIndices.indices) {
                        val (slice, next) = readWolfString(bytes, buf, o, charset) ?: return false
                        rowStrSlices += slice
                        o = next
                    }

                    val rowName = meta?.rowNames?.getOrNull(row)?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("---") }
                        ?: rowStrSlices.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() && !looksLikeAssetPath(it) }
                        ?: "#$row"

                    // 1. Extract player-facing translation strings
                    if (!isTechnicalType && !isSysDb) {
                        for ((sPos, slice) in rowStrSlices.withIndex()) {
                            val fieldIdx = strFieldIndices[sPos]
                            val fieldName = meta?.fieldNames?.getOrNull(fieldIdx)?.trim().orEmpty()
                            if (isTranslatableWolfText(slice.text) && !isAssetFieldName(fieldName)) {
                                val path = "$relativePath::str@${slice.lenPrefixOffset}:len=${slice.lenWithNull}:enc=$charsetName"
                                translations += TranslationEntry(
                                    id = "$projectId:$path",
                                    projectId = projectId,
                                    sourceFile = fileName,
                                    jsonOrBinaryPath = path,
                                    speaker = if (fieldName.isNotEmpty()) "$typeName • $rowName ($fieldName)" else "$typeName • $rowName",
                                    originalText = slice.text
                                )
                            }
                        }
                    }

                    // 2. Extract safe gameplay i32 mod values (never from SysDatabase, scratch × tables, or resistance/AI arrays)
                    if (!isSysDb && !isTechnicalType && !isPureArrayType && row < 64) {
                        for ((iPos, pair) in rowIntOffsets.withIndex()) {
                            val (intOffset, intVal) = pair
                            val fieldIdx = intFieldIndices[iPos]
                            val fieldName = meta?.fieldNames?.getOrNull(fieldIdx)?.trim().orEmpty()
                            if (fieldName.isEmpty()) continue
                            if (!isGameplayModdableWolfField(fieldName, intVal)) continue
                            val valPath = "$relativePath::i32@$intOffset"
                            values += GameValueRecord(
                                id = "$projectId:$valPath",
                                projectId = projectId,
                                category = "WolfDatabase",
                                sourceFile = fileName,
                                pathKey = valPath,
                                displayName = "[$typeName] $rowName • $fieldName",
                                dataType = ValueDataType.INT,
                                originalValue = intVal.toString()
                            )
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            return false
        }
        return true
    }

    private fun parseRealWolfCommonEventDat(
        projectId: String,
        bytes: ByteArray,
        buf: ByteBuffer,
        relativePath: String,
        charset: Charset,
        normalVarNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ): Boolean {
        val fileName = fileNameOf(relativePath)
        var o = 11
        val ceCount = buf.getInt(o); o += 4
        if (ceCount !in 1..5000) return false
        var modCount = 0

        try {
            for (e in 0 until ceCount) {
                if (o >= bytes.size || bytes[o] != 0x8E.toByte()) return e > 0
                o++
                if (o + 15 > bytes.size) return e > 0
                val ceId = buf.getInt(o); o += 15
                val (ceNameSlice, afterName) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                o = afterName
                val ceName = ceNameSlice.text.trim().ifEmpty { "CE#$ceId" }
                val cmdCount = buf.getInt(o); o += 4
                if (cmdCount !in 0..200_000) return e > 0

                val nextOffset = parseWolfCommandList(
                    projectId = projectId,
                    bytes = bytes,
                    buf = buf,
                    startOffset = o,
                    cmdCount = cmdCount,
                    relativePath = relativePath,
                    fileName = fileName,
                    sectionName = "CommonEvents",
                    eventId = ceId,
                    eventLabel = "CE#$ceId $ceName",
                    charset = charset,
                    normalVarNames = normalVarNames,
                    events = events,
                    translations = translations,
                    values = values,
                    currentVarModBudget = { modCount < 250 },
                    onAddedVarMod = { modCount++ }
                ) ?: return e > 0
                o = nextOffset

                // CommonEvent footer (u32 + u8 + memo + optional 0x8F / 0x90 / 0x91 / 0x92 + 0x92 end marker)
                if (o + 5 > bytes.size) return e > 0
                o += 5
                val (_, afterMemo) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                o = afterMemo

                if (o < bytes.size && bytes[o] == 0x8F.toByte()) {
                    o++
                    val argNameCount = buf.getInt(o); o += 4
                    for (i in 0 until argNameCount) {
                        val (_, next) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                        o = next
                    }
                    val specCount = buf.getInt(o); o += 4 + specCount
                    val selStrCount = buf.getInt(o); o += 4
                    for (i in 0 until selStrCount) {
                        val sub = buf.getInt(o); o += 4
                        for (j in 0 until sub) {
                            val (_, next) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                            o = next
                        }
                    }
                    val selValCount = buf.getInt(o); o += 4
                    for (i in 0 until selValCount) {
                        val sub = buf.getInt(o); o += 4 + sub * 4
                    }
                    val initCount = buf.getInt(o); o += 4 + initCount * 4
                }
                if (o < bytes.size && bytes[o] == 0x90.toByte()) {
                    o += 5
                    for (i in 0 until 100) {
                        val (_, next) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                        o = next
                    }
                }
                if (o < bytes.size && bytes[o] == 0x91.toByte()) {
                    o++
                    val (_, next) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                    o = next
                }
                if (o < bytes.size && bytes[o] == 0x92.toByte()) {
                    // Check if 0x92 is return-value block (followed by valid string length) vs single-byte end marker
                    if (o + 5 <= bytes.size && bytes[o + 1] != 0x8E.toByte() && bytes[o + 1] != 0x8F.toByte()) {
                        val maybeLen = buf.getInt(o + 1)
                        if (maybeLen in 1..256 && o + 5 + maybeLen + 4 <= bytes.size) {
                            o++
                            val (_, afterRet) = readWolfString(bytes, buf, o, charset) ?: return e > 0
                            o = afterRet + 4
                        }
                    }
                }
                if (o < bytes.size && bytes[o] == 0x92.toByte()) {
                    o++
                }
            }
        } catch (_: Throwable) {
            return translations.isNotEmpty() || values.isNotEmpty()
        }
        return true
    }

    private fun parseRealWolfMapMps(
        projectId: String,
        bytes: ByteArray,
        buf: ByteBuffer,
        relativePath: String,
        sectionName: String,
        charset: Charset,
        normalVarNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ): Boolean {
        val fileName = fileNameOf(relativePath)
        var modCount = 0
        try {
            var o = 25 // 10 zeros + "WOLFM" + 5 zeros + version(u32) + byte(0x65)
            val (_, afterBgm) = readWolfString(bytes, buf, o, charset) ?: return false
            o = afterBgm
            if (o + 16 > bytes.size) return false
            o += 4 // tilesetId
            val width = buf.getInt(o); o += 4
            val height = buf.getInt(o); o += 4
            val evCount = buf.getInt(o); o += 4
            if (width !in 1..2000 || height !in 1..2000 || evCount !in 0..5000) return false
            val tileBytes = width.toLong() * height.toLong() * 3L * 4L
            if (o + tileBytes > bytes.size) return false
            o += tileBytes.toInt()

            for (e in 0 until evCount) {
                if (o >= bytes.size || bytes[o] != 0x6F.toByte()) break
                o++
                if (o + 8 > bytes.size) break
                o += 4 // 12345 marker
                val evId = buf.getInt(o); o += 4
                val (evNameSlice, afterName) = readWolfString(bytes, buf, o, charset) ?: break
                o = afterName
                val evName = evNameSlice.text.trim().ifEmpty { "EV#$evId" }
                if (o + 16 > bytes.size) break
                o += 8 // x, y
                val pageCount = buf.getInt(o); o += 4
                o += 4 // 0
                if (pageCount !in 0..200) break

                for (p in 0 until pageCount) {
                    if (o >= bytes.size || bytes[o] != 0x79.toByte()) return true
                    o++
                    o += 4 // graphicTileId
                    val (_, afterGraphic) = readWolfString(bytes, buf, o, charset) ?: return true
                    o = afterGraphic
                    o += 4 // dir, pattern, opacity, renderType
                    o += 1 + 4 + 16 + 16 // trigger + 4 op bytes + 4 condVars + 4 condVals
                    o += 6 // animSpeed, moveSpeed, moveFreq, moveType, options, moveFlags
                    val mCount = buf.getInt(o); o += 4
                    if (mCount !in 0..10_000) return true
                    for (m in 0 until mCount) {
                        o++ // move cmd
                        val mArgs = bytes[o++].toInt() and 0xFF
                        o += mArgs * 4 + 2
                    }
                    val cmdCount = buf.getInt(o); o += 4
                    if (cmdCount !in 0..100_000) return true

                    o = parseWolfCommandList(
                        projectId = projectId,
                        bytes = bytes,
                        buf = buf,
                        startOffset = o,
                        cmdCount = cmdCount,
                        relativePath = relativePath,
                        fileName = fileName,
                        sectionName = sectionName,
                        eventId = evId,
                        eventLabel = "$sectionName:$evName#P${p + 1}",
                        charset = charset,
                        normalVarNames = normalVarNames,
                        events = events,
                        translations = translations,
                        values = values,
                        currentVarModBudget = { modCount < 80 },
                        onAddedVarMod = { modCount++ }
                    ) ?: return true

                    o += 6 // shadowGraphic(4) + rangeX(1) + rangeY(1)
                    if (o < bytes.size && bytes[o] == 0x7A.toByte()) o++
                }
                if (o < bytes.size && bytes[o] == 0x70.toByte()) o++
            }
        } catch (_: Throwable) {
            return translations.isNotEmpty() || values.isNotEmpty()
        }
        return true
    }

    private fun parseWolfCommandList(
        projectId: String,
        bytes: ByteArray,
        buf: ByteBuffer,
        startOffset: Int,
        cmdCount: Int,
        relativePath: String,
        fileName: String,
        sectionName: String,
        eventId: Int,
        eventLabel: String,
        charset: Charset,
        normalVarNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        currentVarModBudget: () -> Boolean,
        onAddedVarMod: () -> Unit
    ): Int? {
        val charsetName = charset.name()
        var o = startOffset

        for (c in 0 until cmdCount) {
            if (o >= bytes.size) return null
            val cmdStart = o
            val nInt = bytes[o++].toInt() and 0xFF
            if (o + nInt * 4 + 2 > bytes.size) return null
            val ints = IntArray(nInt)
            for (i in 0 until nInt) {
                ints[i] = buf.getInt(o)
                o += 4
            }
            val code = if (nInt > 0) ints[0] else 0
            o++ // indent
            val nStr = bytes[o++].toInt() and 0xFF
            val strs = ArrayList<WolfStrSlice>(nStr)
            for (s in 0 until nStr) {
                val (slice, next) = readWolfString(bytes, buf, o, charset) ?: return null
                strs += slice
                o = next
            }
            if (o >= bytes.size) return null
            val hasMove = bytes[o++].toInt() and 0xFF
            if (hasMove == 1) {
                if (o + 10 > bytes.size) return null
                o += 6 // animSpeed, moveSpeed, moveFreq, moveType, flags1, flags2
                val mCount = buf.getInt(o); o += 4
                if (mCount !in 0..10_000) return null
                for (m in 0 until mCount) {
                    if (o + 2 > bytes.size) return null
                    o++ // move cmd byte
                    val mArgs = bytes[o++].toInt() and 0xFF
                    if (o + mArgs * 4 + 2 > bytes.size) return null
                    o += mArgs * 4 + 2
                }
            }

            // Extract ONLY genuine display strings (skip 103 comments & 300 call-CE names!)
            when (code) {
                101 -> { // Show Message
                    val msg = strs.firstOrNull()
                    if (msg != null && isTranslatableWolfText(msg.text)) {
                        val nodeId = "$projectId:$relativePath:e${eventId}_c${c}_m${msg.lenPrefixOffset}"
                        events += EventNode(
                            id = nodeId,
                            projectId = projectId,
                            sourceFile = fileName,
                            mapOrSectionName = sectionName,
                            eventId = eventId,
                            eventName = eventLabel,
                            pageIndex = 0,
                            commandIndex = c,
                            commandCode = 101,
                            commandType = EventCommandType.SHOW_TEXT,
                            rawSummary = msg.text.replace("\r", "").replace("\n", " ").take(140)
                        )
                        val path = "$relativePath::str@${msg.lenPrefixOffset}:len=${msg.lenWithNull}:enc=$charsetName"
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = fileName,
                            jsonOrBinaryPath = path,
                            speaker = eventLabel,
                            originalText = msg.text
                        )
                    }
                }

                102 -> { // Show Choices
                    val choiceSlices = strs.filter { isTranslatableWolfText(it.text) }
                    if (choiceSlices.isNotEmpty()) {
                        val nodeId = "$projectId:$relativePath:e${eventId}_c${c}_ch"
                        events += EventNode(
                            id = nodeId,
                            projectId = projectId,
                            sourceFile = fileName,
                            mapOrSectionName = sectionName,
                            eventId = eventId,
                            eventName = eventLabel,
                            pageIndex = 0,
                            commandIndex = c,
                            commandCode = 102,
                            commandType = EventCommandType.SHOW_CHOICES,
                            rawSummary = choiceSlices.joinToString(" | ") { it.text }.take(140)
                        )
                        for (choice in choiceSlices) {
                            val path = "$relativePath::str@${choice.lenPrefixOffset}:len=${choice.lenWithNull}:enc=$charsetName"
                            translations += TranslationEntry(
                                id = "$projectId:$path",
                                projectId = projectId,
                                eventNodeId = nodeId,
                                sourceFile = fileName,
                                jsonOrBinaryPath = path,
                                speaker = "$eventLabel (Choice)",
                                originalText = choice.text
                            )
                        }
                    }
                }

                122, 150 -> { // SetString (122) or Text-as-Picture (150)
                    val s = strs.firstOrNull()
                    if (s != null && isTranslatableWolfText(s.text) && !looksLikePureControlOrCode(s.text)) {
                        val path = "$relativePath::str@${s.lenPrefixOffset}:len=${s.lenWithNull}:enc=$charsetName"
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            sourceFile = fileName,
                            jsonOrBinaryPath = path,
                            speaker = if (code == 150) "$eventLabel (UI Text)" else "$eventLabel (String)",
                            originalText = s.text
                        )
                    }
                }

                121 -> { // SetVariable: ints = [121, targetVarId, operand1, operand2, opFlags]
                    if (nInt >= 5 && currentVarModBudget()) {
                        val targetVarId = ints[1]
                        val operand1 = ints[2]
                        val opFlags = ints[4]
                        val isNormalVar = targetVarId in 2_000_000..2_099_999
                        val operand1IsLiteral = (opFlags and 0x1000) == 0 && ints[3] == 0
                        val assignOp = (opFlags ushr 8) and 0x0F // WOLF 121: 0x000==, 0x100=+=, 0x200=-=
                        val lowOp = opFlags and 0xFF
                        val isSimpleAssignOrDelta = (lowOp == 0 && assignOp in 0..2)
                        if (isNormalVar && operand1IsLiteral && isSimpleAssignOrDelta && operand1 in 1..500_000) {
                            val varIdx = targetVarId - 2_000_000
                            val varName = normalVarNames[varIdx]
                            if (varName != null && isGameplayModdableWolfField(varName, operand1)) {
                                val opSymbol = when (assignOp) {
                                    1 -> "+="
                                    2 -> "-="
                                    else -> "="
                                }
                                val operandOffset = cmdStart + 1 + 2 * 4 // 1 byte nInt + ints[0] + ints[1] -> ints[2]
                                val valPath = "$relativePath::i32@$operandOffset"
                                values += GameValueRecord(
                                    id = "$projectId:$valPath",
                                    projectId = projectId,
                                    category = "WolfVariables",
                                    sourceFile = fileName,
                                    pathKey = valPath,
                                    displayName = "[$eventLabel] $varName ($opSymbol $operand1)",
                                    dataType = ValueDataType.INT,
                                    originalValue = operand1.toString()
                                )
                                onAddedVarMod()
                            }
                        }
                    }
                }
            }
        }
        return o
    }

    private fun readWolfString(
        bytes: ByteArray,
        buf: ByteBuffer,
        offset: Int,
        charset: Charset
    ): Pair<WolfStrSlice, Int>? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        val len = buf.getInt(offset)
        if (len < 0 || len > 131_072 || offset + 4 + len > bytes.size) return null
        val text = decodeNullTerminated(bytes, offset + 4, len, charset)
        return WolfStrSlice(offset, len, text) to (offset + 4 + len)
    }

    private fun isTranslatableWolfText(raw: String): Boolean {
        val text = raw.trim()
        if (text.length < 2) return false
        if (looksLikeAssetPath(text)) return false
        if (text.all { it == '-' || it == '=' || it == '_' || it == '*' || it == '─' || it == '━' || it == '■' || it == '◆' }) {
            return false
        }
        // Must have at least 1 real letter (Latin or CJK/Kana)
        return text.any { ch ->
            ch in 'A'..'Z' || ch in 'a'..'z' ||
                ch in '\u3040'..'\u30FF' || ch in '\u4E00'..'\u9FFF' ||
                ch in '\u00C0'..'\u1EF9'
        }
    }

    private fun looksLikeAssetPath(text: String): Boolean {
        val lower = text.trim().lowercase().replace('\\', '/')
        if (excludedAssetExtensions.any { lower.endsWith(it) }) return true
        if (excludedPathPrefixes.any { lower.startsWith(it) }) return true
        if (lower.contains('/') && !lower.contains(' ') && lower.contains('.')) return true
        return false
    }

    private fun isAssetFieldName(fieldName: String): Boolean {
        val lower = fieldName.lowercase()
        return lower.contains("画像") || lower.contains("ファイル") || lower.contains("音声") ||
            lower.contains("bgm") || lower.contains("se") || lower.contains("グラフィック") ||
            lower.contains("file") || lower.contains("path")
    }

    private fun looksLikePureControlOrCode(text: String): Boolean {
        val stripped = text
            .replace(Regex("""\\(?:cself|self|sys|cdb|udb|sdb|font|s|v|f|c|i)\[[^\]]*]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""@\d+"""), "")
            .replace(Regex("""[\s\r\n.,:;!?/\\\-_+()\[\]{}0-9]"""), "")
        return stripped.isEmpty()
    }

    private fun isGameplayModdableWolfField(fieldName: String, value: Int): Boolean {
        if (value < 0) return false
        val lower = fieldName.lowercase()
        if (riskyDbFieldKeywords.any { lower.contains(it) }) return false
        if (!gameplayFieldKeywords.any { lower.contains(it) }) return false
        // Skip empty 0 values except for explicit money/price/unlock fields
        if (value == 0 && !lower.contains("所持金") && !lower.contains("money") && !lower.contains("gold")) {
            return false
        }
        return true
    }

    /**
     * Parses structured Wolf binary streams beginning with `WMPS` / `WCOM` / `WDB!` headers:
     * - Command record: [tag='C','M','D',type] [eventId:i32] [cmdCode:i32] [intVal:i32] [strLen:u32] [strBytes + 0x00]
     * - DB record:      [tag='D','B','R','C'] [recId:i32] [statVal:i32] [nameLen:u32] [nameBytes + 0x00]
     */
    private fun parseStructuredCommandStream(
        projectId: String,
        bytes: ByteArray,
        buf: ByteBuffer,
        relativePath: String,
        sectionName: String,
        charset: Charset,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ): Boolean {
        if (bytes.size < 12) return false
        val header = String(bytes, 0, 4, Charsets.US_ASCII)
        if (header !in setOf("WMPS", "WCOM", "WDB!")) return false

        var cursor = 8 // skip 4-byte magic + 4-byte record count
        var cmdIdx = 0
        val charsetName = charset.name()

        while (cursor + 4 <= bytes.size) {
            val tag = String(bytes, cursor, 4, Charsets.US_ASCII)
            when (tag) {
                "CMDR" -> {
                    if (cursor + 20 > bytes.size) break
                    val eventId = buf.getInt(cursor + 4)
                    val cmdCode = buf.getInt(cursor + 8)
                    val intOffset = cursor + 12
                    val intParam = buf.getInt(intOffset)
                    val strLenOffset = cursor + 16
                    val strLen = buf.getInt(strLenOffset)
                    val strStart = strLenOffset + 4
                    if (strLen < 0 || strStart + strLen > bytes.size) break
                    val text = decodeNullTerminated(bytes, strStart, strLen, charset)
                    val nodeId = "$projectId:$relativePath:ev${eventId}_c$cmdIdx"

                    val cmdType = when (cmdCode) {
                        101 -> EventCommandType.SHOW_TEXT
                        102 -> EventCommandType.SHOW_CHOICES
                        121 -> EventCommandType.CONTROL_VARIABLE
                        122 -> EventCommandType.SCRIPT_CALL
                        else -> EventCommandType.OTHER
                    }

                    events += EventNode(
                        id = nodeId,
                        projectId = projectId,
                        sourceFile = fileNameOf(relativePath),
                        mapOrSectionName = sectionName,
                        eventId = eventId,
                        eventName = "WolfEV#$eventId",
                        pageIndex = 0,
                        commandIndex = cmdIdx,
                        commandCode = cmdCode,
                        commandType = cmdType,
                        rawSummary = if (cmdCode == 121) {
                            "SetVariable: param=$intParam (${text.ifBlank { "Var" }})"
                        } else {
                            "Cmd#$cmdCode: $text"
                        }
                    )

                    if (cmdCode in setOf(101, 102, 122) && text.isNotBlank()) {
                        val path = "$relativePath::str@$strLenOffset:len=$strLen:enc=$charsetName"
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = fileNameOf(relativePath),
                            jsonOrBinaryPath = path,
                            speaker = if (cmdCode == 102) "Wolf Choice" else sectionName,
                            originalText = text
                        )
                    }

                    if (cmdCode == 121) {
                        val valPath = "$relativePath::i32@$intOffset"
                        values += GameValueRecord(
                            id = "$projectId:$valPath",
                            projectId = projectId,
                            category = "WolfVariables",
                            sourceFile = fileNameOf(relativePath),
                            pathKey = valPath,
                            displayName = "${text.ifBlank { "WolfVar#$eventId" }} (EV$eventId)",
                            dataType = ValueDataType.INT,
                            originalValue = intParam.toString()
                        )
                    }

                    cursor = strStart + strLen
                    cmdIdx++
                }

                "DBRC" -> {
                    if (cursor + 16 > bytes.size) break
                    val recId = buf.getInt(cursor + 4)
                    val statOffset = cursor + 8
                    val statVal = buf.getInt(statOffset)
                    val nameLenOffset = cursor + 12
                    val nameLen = buf.getInt(nameLenOffset)
                    val nameStart = nameLenOffset + 4
                    if (nameLen < 0 || nameStart + nameLen > bytes.size) break
                    val recName = decodeNullTerminated(bytes, nameStart, nameLen, charset)

                    if (recName.isNotBlank()) {
                        val strPath = "$relativePath::str@$nameLenOffset:len=$nameLen:enc=$charsetName"
                        translations += TranslationEntry(
                            id = "$projectId:$strPath",
                            projectId = projectId,
                            sourceFile = fileNameOf(relativePath),
                            jsonOrBinaryPath = strPath,
                            speaker = "$sectionName #$recId",
                            originalText = recName
                        )
                    }

                    val valPath = "$relativePath::i32@$statOffset"
                    values += GameValueRecord(
                        id = "$projectId:$valPath",
                        projectId = projectId,
                        category = "WolfDatabase",
                        sourceFile = fileNameOf(relativePath),
                        pathKey = valPath,
                        displayName = "${recName.ifBlank { "Record#$recId" }} — Stat",
                        dataType = ValueDataType.INT,
                        originalValue = statVal.toString()
                    )

                    cursor = nameStart + nameLen
                    cmdIdx++
                }

                else -> cursor++
            }
        }
        return true
    }

    /**
     * Fallback scanner for unknown WOLF binary variants for `[u32 LE length][bytes][0x00]`
     * string entries, preserving exact byte offsets for safe variable-length patching.
     */
    private fun scanWolfLengthPrefixedStrings(
        projectId: String,
        bytes: ByteArray,
        buf: ByteBuffer,
        relativePath: String,
        sectionName: String,
        charset: Charset,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>
    ) {
        val charsetName = charset.name()
        var pos = 0
        var idx = 0
        while (pos + 5 <= bytes.size) {
            val len = buf.getInt(pos)
            if (len in 2..2048 && pos + 4 + len <= bytes.size) {
                val endByte = bytes[pos + 4 + len - 1]
                if (endByte == 0.toByte()) {
                    val strBytes = bytes.copyOfRange(pos + 4, pos + 4 + len - 1)
                    if (looksLikeGameText(strBytes, charset)) {
                        val decoded = String(strBytes, charset)
                        if (isTranslatableWolfText(decoded)) {
                            val nodeId = "$projectId:$relativePath:scan_$idx"
                            events += EventNode(
                                id = nodeId,
                                projectId = projectId,
                                sourceFile = fileNameOf(relativePath),
                                mapOrSectionName = sectionName,
                                eventId = idx,
                                eventName = "BinaryStr#$idx",
                                pageIndex = 0,
                                commandIndex = idx,
                                commandCode = 101,
                                commandType = EventCommandType.SHOW_TEXT,
                                rawSummary = decoded.replace("\n", " ")
                            )
                            val path = "$relativePath::str@$pos:len=$len:enc=$charsetName"
                            translations += TranslationEntry(
                                id = "$projectId:$path",
                                projectId = projectId,
                                eventNodeId = nodeId,
                                sourceFile = fileNameOf(relativePath),
                                jsonOrBinaryPath = path,
                                speaker = sectionName,
                                originalText = decoded
                            )
                            idx++
                            pos += 4 + len
                            continue
                        }
                    }
                }
            }
            pos++
        }
    }

    private fun decodeNullTerminated(bytes: ByteArray, start: Int, lenWithNull: Int, charset: Charset): String {
        if (lenWithNull <= 0) return ""
        val actualLen = if (bytes[start + lenWithNull - 1] == 0.toByte()) lenWithNull - 1 else lenWithNull
        return if (actualLen <= 0) "" else String(bytes, start, actualLen, charset)
    }

    private fun looksLikeGameText(raw: ByteArray, charset: Charset): Boolean {
        if (raw.isEmpty()) return false
        for (b in raw) {
            val u = b.toInt() and 0xFF
            if (u < 0x20 && u != 0x0A && u != 0x0D && u != 0x09) return false
        }
        val text = String(raw, charset)
        if (text.contains('\uFFFD')) return false
        return text.any { it.isLetterOrDigit() }
    }

    private fun fileNameOf(relPath: String): String = relPath.substringAfterLast('/')

    companion object {
        private val combiningMarksRegex = Regex("""\p{InCombiningDiacriticalMarks}+""")

        /**
         * Encodes [text] into [charset] safely for WOLF RPG binary files:
         * - For UTF-8 (WOLF v3.x): preserves full Unicode / Vietnamese diacritics natively.
         * - For Shift-JIS / MS932 (WOLF v2.x): folds any unmappable Vietnamese/Latin diacritics
         *   to readable ASCII (e.g. `"Chúc ngủ ngon"` -> `"Chuc ngu ngon"`) instead of letting
         *   the JVM silently emit `???` corruption bytes.
         */
        fun encodeWolfTextSafely(text: String, charset: Charset): ByteArray {
            if (charset.name().equals("UTF-8", ignoreCase = true)) {
                return text.toByteArray(Charsets.UTF_8)
            }
            val encoder = charset.newEncoder()
            if (encoder.canEncode(text)) {
                return text.toByteArray(charset)
            }
            val folded = buildString(text.length) {
                for (ch in text) {
                    when {
                        encoder.canEncode(ch) -> append(ch)
                        ch == 'đ' -> append('d')
                        ch == 'Đ' -> append('D')
                        ch == '–' || ch == '—' -> append('-')
                        ch == '‘' || ch == '’' -> append('\'')
                        ch == '“' || ch == '”' -> append('"')
                        ch == '…' -> append("...")
                        else -> {
                            val decomp = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
                            val stripped = combiningMarksRegex.replace(decomp, "")
                            if (stripped.isNotEmpty() && encoder.canEncode(stripped)) {
                                append(stripped)
                            } else {
                                append(' ')
                            }
                        }
                    }
                }
            }
            return folded.toByteArray(charset)
        }

        /**
         * Applies string patches (recalculating `u32` LE byte-length prefixes) and
         * fixed-width `i32` LE value patches to a WOLF RPG binary `.mps`/`.dat` file.
         */
        fun patchWolfBinaryBytes(
            originalBytes: ByteArray,
            stringPatches: List<WolfStringPatch>,
            intPatches: List<WolfIntPatch>
        ): ByteArray {
            val working = originalBytes.copyOf()
            val intBuf = ByteBuffer.wrap(working).order(ByteOrder.LITTLE_ENDIAN)
            for (patch in intPatches) {
                if (patch.offset >= 0 && patch.offset + 4 <= working.size) {
                    intBuf.putInt(patch.offset, patch.newValue)
                }
            }

            if (stringPatches.isEmpty()) return working

            val sorted = stringPatches.sortedBy { it.lenPrefixOffset }
            val out = ByteArrayOutputStream(working.size + 256)
            var cursor = 0

            for (sp in sorted) {
                if (sp.lenPrefixOffset < cursor || sp.lenPrefixOffset + 4 + sp.originalLenWithNull > working.size) {
                    continue
                }
                out.write(working, cursor, sp.lenPrefixOffset - cursor)
                val charset = runCatching { Charset.forName(sp.charsetName) }.getOrDefault(Charsets.UTF_8)
                val encoded = encodeWolfTextSafely(sp.newText, charset)
                val newLenWithNull = encoded.size + 1

                out.write(newLenWithNull and 0xFF)
                out.write((newLenWithNull ushr 8) and 0xFF)
                out.write((newLenWithNull ushr 16) and 0xFF)
                out.write((newLenWithNull ushr 24) and 0xFF)
                out.write(encoded)
                out.write(0)

                cursor = sp.lenPrefixOffset + 4 + sp.originalLenWithNull
            }

            if (cursor < working.size) {
                out.write(working, cursor, working.size - cursor)
            }
            return out.toByteArray()
        }
    }
}

data class WolfStringPatch(
    val lenPrefixOffset: Int,
    val originalLenWithNull: Int,
    val charsetName: String,
    val newText: String
)

data class WolfIntPatch(
    val offset: Int,
    val newValue: Int
)
