package com.gamemodstudio.feature.runner

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.Locale

data class WolfVarMeta(
    val id: Int,
    val name: String,
    val rawName: String,
    val isSwitchHint: Boolean
)

data class WolfSysVarMetadata(
    val vectorSizes: List<Int> = emptyList(),
    val moneyVarIndex: Int = -1,
    val vars: List<WolfVarMeta> = emptyList()
)

/**
 * Pure-Kotlin reader for WOLF RPG `Data/BasicData/SysDatabase.project` (Types 14..23:
 * `通常変数名` + `予備変数1..9`).
 *
 * Supplies exact `std::vector<int32_t>` sizes so `MToolWasmBridgeScript` can auto-locate
 * the live WOLF normal variables array in Browser Woditor's `Module.HEAP8` with zero user scan.
 */
object WolfSysVarMetadataReader {

    private val moneyKeywords = listOf("所持金", "money", "gold", "yen", "coin", "お金", "資金")

    private val switchKeywords = listOf(
        "フラグ", "表示", "操作", "動作", "解禁", "完了", "済", "可能", "スイッチ",
        "停止", "警告", "有効", "無効", "禁止", "許可", "判定", "モード", "初期変数",
        "学生", "フリーター", "社会人", "ダメ人間", "行く", "メニュー", "お風呂", "一服",
        "flag", "switch", "unlock", "enable", "disable", "toggle", "mode", "show", "hide", "open", "clear", "done"
    )

    private val jpToViTerms: List<Pair<String, String>> = listOf(
        "所持金" to "Tiền",
        "経過日数" to "Số ngày đã qua",
        "就寝時間" to "Giờ đi ngủ",
        "散歩回数" to "Số lần đi dạo",
        "最大睡眠深さ" to "Ngủ sâu tối đa",
        "睡眠深さ" to "Độ sâu giấc ngủ",
        "ネットショップ表示" to "Mở Cửa hàng Online",
        "ネットショップ" to "Cửa hàng Online",
        "ステータス表示" to "Hiện thanh chỉ số",
        "立ち絵の瞬き動作" to "Nháy mắt nhân vật",
        "マウス操作" to "Điều khiển chuột",
        "買い物に行く" to "Đi mua sắm",
        "日中メニュー" to "Menu ban ngày",
        "妹信頼度" to "Độ tin cậy em gái",
        "妹性興味" to "Hứng thú em gái",
        "妹感度" to "Độ nhạy cảm em gái",
        "妹機嫌" to "Tâm trạng em gái",
        "妹快感" to "Khoái cảm em gái",
        "妹不愉快" to "Khó chịu em gái",
        "妹位置" to "Vị trí em gái",
        "媚薬効果" to "Hiệu ứng thuốc kích thích",
        "時間警告" to "Cảnh báo thời gian",
        "時間停止" to "Dừng thời gian",
        "初期変数" to "Biến khởi tạo",
        "フリーター" to "Làm thêm",
        "ダメ人間" to "Ăn bám",
        "社会人" to "Người đi làm",
        "学生" to "Sinh viên",
        "カップ麺" to "Mì ly",
        "お弁当" to "Cơm hộp",
        "コーヒー" to "Cà phê",
        "紅茶" to "Hồng trà",
        "玉露" to "Trà thượng hạng",
        "お茶" to "Trà",
        "お風呂" to "Đi tắm",
        "買い物" to "Mua sắm",
        "一服" to "Nghỉ giải lao",
        "ギャルゲー" to "Game Galge",
        "スケベゲーム" to "Game 18+",
        "信頼度" to "Độ tin cậy",
        "好感度" to "Thiện cảm",
        "性興味" to "Hứng thú",
        "感度" to "Độ nhạy cảm",
        "機嫌" to "Tâm trạng",
        "快感" to "Khoái cảm",
        "不愉快" to "Khó chịu",
        "体力" to "Thể lực",
        "精力" to "Tinh lực",
        "行動力" to "Năng lượng",
        "曜日" to "Thứ trong tuần",
        "解禁" to "Mở khóa",
        "フラグ" to "Cờ",
        "表示" to "Hiển thị",
        "完了" to "Hoàn thành",
        "回数" to "Số lần",
        "時間" to "Thời gian",
        "時" to "Giờ",
        "分" to "Phút",
        "妹" to "Em gái"
    )

    fun extractJson(workspaceDir: File): String = toJson(extractFromWorkspace(workspaceDir))

    fun extractFromWorkspace(workspaceDir: File): WolfSysVarMetadata {
        val dataDir = findWolfDataDir(workspaceDir) ?: return WolfSysVarMetadata()
        val sysProject = findCaseInsensitiveFile(dataDir, "BasicData/SysDatabase.project")
            ?: return WolfSysVarMetadata()
        val gameDat = findCaseInsensitiveFile(dataDir, "BasicData/Game.dat")
        val charset = detectPreferredCharset(gameDat)

        val typeRowNames = parseProjectTypeRows(sysProject, charset)
        if (typeRowNames.size <= 14) return WolfSysVarMetadata()

        val t14Rows = typeRowNames[14]
        if (t14Rows.isEmpty()) return WolfSysVarMetadata()

        // Capture consecutive variable table sizes: T14 (NormalVars) + T15..T23 (SpareVars 1..9)
        val vectorSizes = mutableListOf<Int>()
        val maxType = minOf(typeRowNames.size - 1, 23)
        for (t in 14..maxType) {
            vectorSizes += typeRowNames[t].size
        }

        var moneyIndex = -1
        val vars = t14Rows.mapIndexed { idx, raw ->
            val clean = raw.trim()
            val lower = clean.lowercase(Locale.ROOT)
            val isMoney = clean.isNotEmpty() && moneyKeywords.any { lower.contains(it) }
            if (isMoney && moneyIndex < 0) moneyIndex = idx
            val isSwitchHint = !isMoney && clean.isNotEmpty() && switchKeywords.any { lower.contains(it) }
            val display = humanizeVarName(idx, clean)
            WolfVarMeta(
                id = idx,
                name = display,
                rawName = clean,
                isSwitchHint = isSwitchHint
            )
        }

        return WolfSysVarMetadata(
            vectorSizes = vectorSizes,
            moneyVarIndex = moneyIndex,
            vars = vars
        )
    }

    fun toJson(meta: WolfSysVarMetadata): String {
        val sb = StringBuilder(meta.vars.size * 56 + 128)
        sb.append("{\"vectorSizes\":[")
        meta.vectorSizes.forEachIndexed { i, sz ->
            if (i > 0) sb.append(',')
            sb.append(sz)
        }
        sb.append("],\"moneyVarIndex\":").append(meta.moneyVarIndex)
        sb.append(",\"vars\":[")
        meta.vars.forEachIndexed { i, v ->
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(v.id)
            sb.append(",\"name\":\"").append(MToolLiveCodec.escapeJsString(v.name)).append('"')
            sb.append(",\"rawName\":\"").append(MToolLiveCodec.escapeJsString(v.rawName)).append('"')
            sb.append(",\"isSwitchHint\":").append(v.isSwitchHint)
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    internal fun humanizeVarName(id: Int, rawName: String): String {
        if (rawName.isBlank()) return "Biến #$id"
        // Exact match first
        for ((jp, vi) in jpToViTerms) {
            if (rawName == jp) return "$vi ($rawName)"
        }
        // Partial substitution for compound Japanese names
        var translated = rawName
        var matchedAny = false
        for ((jp, vi) in jpToViTerms) {
            if (jp.length >= 2 && translated.contains(jp)) {
                translated = translated.replace(jp, " $vi ")
                matchedAny = true
            }
        }
        return if (matchedAny) {
            val cleanVi = translated.replace(Regex("""\s+"""), " ").trim()
            if (cleanVi != rawName) "$cleanVi ($rawName)" else rawName
        } else {
            rawName
        }
    }

    private fun parseProjectTypeRows(projectFile: File, charset: Charset): List<List<String>> {
        val bytes = runCatching { projectFile.readBytes() }.getOrNull() ?: return emptyList()
        if (bytes.size < 8) return emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val result = mutableListOf<List<String>>()
        var o = 0
        try {
            val typeCount = buf.getInt(o); o += 4
            if (typeCount !in 1..500) return emptyList()
            for (t in 0 until typeCount) {
                val (_, nextTypeName) = readWolfString(bytes, buf, o, charset) ?: break
                o = nextTypeName

                val fieldCount = buf.getInt(o); o += 4
                if (fieldCount !in 0..2000) break
                for (f in 0 until fieldCount) {
                    val (_, next) = readWolfString(bytes, buf, o, charset) ?: return result
                    o = next
                }

                val rowCount = buf.getInt(o); o += 4
                if (rowCount !in 0..20000) break
                val rowNames = ArrayList<String>(rowCount)
                for (r in 0 until rowCount) {
                    val (rowName, next) = readWolfString(bytes, buf, o, charset) ?: return result
                    rowNames += rowName
                    o = next
                }

                // Skip type description, field types, field descriptions, selection strings/values, init values
                val (_, nextDesc) = readWolfString(bytes, buf, o, charset) ?: return result
                o = nextDesc

                val fieldTypesCount = buf.getInt(o); o += 4 + fieldTypesCount
                val fdescCount = buf.getInt(o); o += 4
                for (i in 0 until fdescCount) {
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
                result += rowNames
            }
        } catch (_: Throwable) {
            // Return cleanly parsed types so far
        }
        return result
    }

    private fun readWolfString(bytes: ByteArray, buf: ByteBuffer, offset: Int, charset: Charset): Pair<String, Int>? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        val len = buf.getInt(offset)
        if (len < 0 || offset + 4 + len > bytes.size) return null
        val textLen = if (len > 0 && bytes[offset + 4 + len - 1] == 0.toByte()) len - 1 else len
        val text = if (textLen > 0) String(bytes, offset + 4, textLen, charset) else ""
        return text to (offset + 4 + len)
    }

    private fun detectPreferredCharset(gameDat: File?): Charset {
        val shiftJis = runCatching { Charset.forName("MS932") }.getOrDefault(Charsets.UTF_8)
        if (gameDat == null || !gameDat.isFile) return shiftJis
        val bytes = runCatching { gameDat.readBytes() }.getOrNull() ?: return shiftJis
        val ascii = String(bytes, Charsets.ISO_8859_1)
        return if (ascii.contains("UTF-8", ignoreCase = true)) Charsets.UTF_8 else shiftJis
    }

    private fun findWolfDataDir(rootDir: File): File? {
        val bases = listOf(rootDir, File(rootDir, "public"), File(rootDir, "www"), File(rootDir, "game"))
            .filter { it.isDirectory }
        for (base in bases) {
            val d = File(base, "Data").takeIf { it.isDirectory }
                ?: File(base, "data").takeIf { it.isDirectory }
            if (d != null) return d
        }
        return null
    }

    private fun findCaseInsensitiveFile(baseDir: File, relPath: String): File? {
        var cur = baseDir
        for (seg in relPath.split('/')) {
            if (seg.isEmpty()) continue
            val exact = File(cur, seg)
            cur = if (exact.exists()) exact else cur.listFiles()?.firstOrNull { it.name.equals(seg, ignoreCase = true) }
                ?: return null
        }
        return cur.takeIf { it.isFile }
    }
}
