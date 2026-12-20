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

/**
 * Pure-Kotlin WOLF RPG Editor (Woditor) binary parser & patcher for `.mps`,
 * `CommonEvent.dat`, `DataBase.dat`, `SysDatabase.dat`, and `.wolf` archives.
 *
 * Encodes exact binary offsets and encoding metadata in `jsonOrBinaryPath`
 * (e.g., `Data/MapData/Map001.mps::str@0x0040:len=14:enc=MS932`) so `WolfBinaryPatcher`
 * can safely rewrite strings with recalculated `u32` LE byte-length prefixes and
 * update `i32` LE numeric values in place.
 */
class WolfRpgParser(
    private val archiveExtractor: WolfArchiveExtractor = WolfArchiveExtractor()
) : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.WOLF_RPG)

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val warnings = mutableListOf<String>()
        val dataDir = File(rootDir, "Data").takeIf { it.isDirectory }
            ?: File(rootDir, "data").takeIf { it.isDirectory }
            ?: File(rootDir, "Data").also { target ->
                val summary = archiveExtractor.extractAllArchives(rootDir, target)
                warnings += summary.warnings
            }

        if (!dataDir.isDirectory) {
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
                events = events,
                translations = translations,
                values = values
            )
        }

        val basicDataFiles = listOf(
            "BasicData/CommonEvent.dat" to "CommonEvents",
            "BasicData/DataBase.dat" to "Database",
            "BasicData/SysDatabase.dat" to "SysDatabase",
            "BasicData/CDataBase.dat" to "ChangeableDB"
        )
        for ((subPath, section) in basicDataFiles) {
            val datFile = File(dataDir, subPath)
            if (!datFile.isFile) continue
            val relPath = datFile.relativeTo(rootDir).path.replace('\\', '/')
            parseWolfBinaryFile(
                projectId = projectId,
                file = datFile,
                relativePath = relPath,
                sectionName = section,
                defaultCharset = encoding,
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

    private fun detectPreferredCharset(gameDat: File): Charset {
        val shiftJis = runCatching { Charset.forName("MS932") }.getOrDefault(Charsets.UTF_8)
        if (!gameDat.isFile) return shiftJis
        val bytes = runCatching { gameDat.readBytes() }.getOrNull() ?: return shiftJis
        val asciiView = String(bytes, Charsets.ISO_8859_1)
        return if (asciiView.contains("UTF-8", ignoreCase = true)) Charsets.UTF_8 else shiftJis
    }

    private fun parseWolfBinaryFile(
        projectId: String,
        file: File,
        relativePath: String,
        sectionName: String,
        defaultCharset: Charset,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        if (bytes.size < 8) return
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        // Check for structured Woditor command stream ("WCMD" records) or scan length-prefixed strings
        if (parseStructuredCommandStream(
                projectId, bytes, buf, relativePath, sectionName, defaultCharset, events, translations, values
            )
        ) {
            return
        }

        // General binary length-prefixed string + tagged record fallback for real WOLF .mps/.dat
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
     * Scans genuine WOLF RPG binary files (`.mps`, `.dat`) for `[u32 LE length][bytes][0x00]`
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
                val encoded = sp.newText.toByteArray(charset)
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
