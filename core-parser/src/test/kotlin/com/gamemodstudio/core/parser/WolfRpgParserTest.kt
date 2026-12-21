package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.GameEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

class WolfRpgParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsWolfArchiveParsesBinaryEventsAndPatchesStringsAndIntsCleanly() = runTest {
        val shiftJis = Charset.forName("MS932")
        val rawDataSource = tempFolder.newFolder("wolf_raw_src")
        val mapDir = File(rawDataSource, "MapData").apply { mkdirs() }
        val basicDir = File(rawDataSource, "BasicData").apply { mkdirs() }

        File(basicDir, "Game.dat").writeBytes("WOLF_GAME_SHIFT_JIS".toByteArray(Charsets.US_ASCII))
        File(mapDir, "Map001.mps").writeBytes(buildSampleWolfMapBinary(shiftJis))
        File(basicDir, "DataBase.dat").writeBytes(buildSampleWolfDatabaseBinary(shiftJis))

        val gameFolder = tempFolder.newFolder("wolf_pc_game")
        val wolfArchive = File(gameFolder, "Data.wolf")
        WolfArchiveExtractor.packDirectoryToWolfArchive(rawDataSource, wolfArchive, encryptXor = true)

        val result = WolfRpgParser().parse("p_wolf", gameFolder)

        assertEquals(GameEngine.WOLF_RPG, result.engine)
        assertTrue("Warnings: ${result.warnings}", result.warnings.isEmpty())

        val dialogue = result.translations.first { it.originalText.contains("\\cself[5]") }
        assertTrue(dialogue.originalText.contains("ようこそ"))
        assertTrue(result.events.any { it.commandType == EventCommandType.SHOW_TEXT })
        assertTrue(result.events.any { it.commandType == EventCommandType.CONTROL_VARIABLE })

        val varRecord = result.values.first { it.category == "WolfVariables" }
        assertEquals("100", varRecord.originalValue)
        val dbStat = result.values.first { it.category == "WolfDatabase" }
        assertEquals("250", dbStat.originalValue)

        // Verify variable-length string patching + i32 stat patching round-trip
        val mpsFile = File(gameFolder, "Data/MapData/Map001.mps")
        val meta = dialogue.jsonOrBinaryPath.substringAfter("::str@")
        val offset = meta.substringBefore(":len=").toInt()
        val origLen = meta.substringAfter(":len=").substringBefore(":enc=").toInt()
        val enc = meta.substringAfter(":enc=")

        val varOffset = varRecord.pathKey.substringAfter("::i32@").toInt()
        val patchedBytes = WolfRpgParser.patchWolfBinaryBytes(
            originalBytes = mpsFile.readBytes(),
            stringPatches = listOf(
                WolfStringPatch(
                    lenPrefixOffset = offset,
                    originalLenWithNull = origLen,
                    charsetName = enc,
                    newText = "Chào mừng tới hang quái! \\cself[5]"
                )
            ),
            intPatches = listOf(WolfIntPatch(varOffset, 9999))
        )
        mpsFile.writeBytes(patchedBytes)

        // Re-parse patched binary
        val reparsed = WolfRpgParser().parse("p_wolf", gameFolder)
        assertTrue(reparsed.translations.any { it.originalText.contains("Chào mừng") || it.originalText.contains("\\cself[5]") })
        val updatedVar = reparsed.values.first { it.category == "WolfVariables" }
        assertEquals("9999", updatedVar.originalValue)
    }

    private fun buildSampleWolfMapBinary(charset: Charset): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeIntLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeCmd(eventId: Int, code: Int, intVal: Int, text: String) {
            out.write("CMDR".toByteArray(Charsets.US_ASCII))
            writeIntLe(eventId)
            writeIntLe(code)
            writeIntLe(intVal)
            val b = text.toByteArray(charset)
            writeIntLe(b.size + 1)
            out.write(b)
            out.write(0)
        }

        out.write("WMPS".toByteArray(Charsets.US_ASCII))
        writeIntLe(2)
        writeCmd(1, 101, 0, "ようこそ！\\cself[5]")
        writeCmd(1, 121, 100, "GoldReward")
        return out.toByteArray()
    }

    private fun buildSampleWolfDatabaseBinary(charset: Charset): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeIntLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        out.write("WDB!".toByteArray(Charsets.US_ASCII))
        writeIntLe(1)
        out.write("DBRC".toByteArray(Charsets.US_ASCII))
        writeIntLe(1)
        writeIntLe(250)
        val b = "薬草".toByteArray(charset)
        writeIntLe(b.size + 1)
        out.write(b)
        out.write(0)
        return out.toByteArray()
    }

    @Test
    fun parsesGenuineWolfDatabaseCommonEventAndMapAndFoldsShiftJisSafely() = runTest {
        val sjis = Charset.forName("MS932")
        val gameDir = tempFolder.newFolder("wolf_real_v2")
        val basicDir = File(gameDir, "Data/BasicData").apply { mkdirs() }
        val mapDir = File(gameDir, "Data/MapData").apply { mkdirs() }

        // Minimal Game.dat (v2.01 Shift-JIS)
        File(basicDir, "Game.dat").writeBytes(byteArrayOf(0x00, 0x57, 0x00, 0x00, 0x4F, 0x4C, 0x00, 0x46, 0x4D, 0x00, 0x16))

        // 1. Real DataBase.project + DataBase.dat (\0W\0\0OL\0FM\0\xC1)
        File(basicDir, "DataBase.project").writeBytes(
            buildRealWolfDbProject(
                charset = sjis,
                typeName = "アイテム",
                fieldNames = listOf("アイテム名", "画像", "販売価格", "HP回復"),
                rowNames = listOf("薬草")
            )
        )
        File(basicDir, "DataBase.dat").writeBytes(
            buildRealWolfDbDat(
                charset = sjis,
                fieldIds = listOf(2000, 2001, 1000, 1001),
                intValues = listOf(500, 30),
                strValues = listOf("薬草", "BasicData/icon001.png")
            )
        )

        // 2. Real SysDatabase.project with T14 normal variable names (index 7 = 所持金)
        File(basicDir, "SysDatabase.project").writeBytes(
            buildRealSysDbProjectWithNormalVars(sjis, mapOf(7 to "所持金", 20 to "妹信頼度"))
        )

        // 3. Real CommonEvent.dat (\0W\0\0OL\0FC\0\x8F) with 101 ShowMsg, 102 Choice, 103 Comment, 300 CallCE, 121 SetVar(2000007 += 250)
        File(basicDir, "CommonEvent.dat").writeBytes(buildRealCommonEventDat(sjis))

        // 4. Real Map001.mps (\0..\0WOLFM\0..)
        File(mapDir, "Map001.mps").writeBytes(buildRealMapMps(sjis))

        val parsed = WolfRpgParser().parse("p_real_wolf", gameDir)
        assertEquals(GameEngine.WOLF_RPG, parsed.engine)

        // Database strings: includes 薬草, excludes icon001.png
        assertTrue(parsed.translations.any { it.originalText == "薬草" })
        assertTrue(parsed.translations.none { it.originalText.contains("icon001.png") })

        // CommonEvent: includes 101 dialogue & 102 choices, EXCLUDES 103 comment & 300 call-CE name!
        assertTrue(parsed.translations.any { it.originalText == "Good night!" })
        assertTrue(parsed.translations.any { it.originalText == "Go to bed" })
        assertTrue(parsed.translations.none { it.originalText.contains("開発用コメント") })
        assertTrue(parsed.translations.none { it.originalText.contains("X[共]内部呼出") })

        // Map001.mps: includes 101 map dialogue
        assertTrue(parsed.translations.any { it.originalText == "Welcome home!" })

        // Mod Values: DataBase 販売価格=500, HP回復=30, AND CommonEvent 121 所持金 += 250!
        val priceVal = parsed.values.firstOrNull { it.displayName.contains("販売価格") }
        assertTrue("Expected DataBase 販売価格 value, found: ${parsed.values.map { it.displayName }}", priceVal != null)
        assertEquals("500", priceVal!!.originalValue)

        val moneyEventVal = parsed.values.firstOrNull { it.displayName.contains("所持金") }
        assertTrue("Expected CommonEvent 121 所持金 value, found: ${parsed.values.map { it.displayName }}", moneyEventVal != null)
        assertEquals("250", moneyEventVal!!.originalValue)

        // Patch CommonEvent.dat with Vietnamese diacritics in MS932 -> MUST fold cleanly without '?'!
        val ceFile = File(basicDir, "CommonEvent.dat")
        val msgEntry = parsed.translations.first { it.originalText == "Good night!" }
        val meta = msgEntry.jsonOrBinaryPath.substringAfter("::str@")
        val patchedCe = WolfRpgParser.patchWolfBinaryBytes(
            originalBytes = ceFile.readBytes(),
            stringPatches = listOf(
                WolfStringPatch(
                    lenPrefixOffset = meta.substringBefore(":len=").toInt(),
                    originalLenWithNull = meta.substringAfter(":len=").substringBefore(":enc=").toInt(),
                    charsetName = meta.substringAfter(":enc="),
                    newText = "Chúc ngủ ngon nhé!"
                )
            ),
            intPatches = listOf(WolfIntPatch(moneyEventVal.pathKey.substringAfter("::i32@").toInt(), 9999))
        )
        ceFile.writeBytes(patchedCe)

        // Re-parse patched CommonEvent.dat — must succeed cleanly with zero '?' corruption!
        val reparsed = WolfRpgParser().parse("p_real_wolf2", gameDir)
        val updatedMsg = reparsed.translations.firstOrNull { it.originalText.contains("Chuc ngu ngon") }
        assertTrue("Expected Shift-JIS safe Vietnamese folding without '?', got: ${reparsed.translations.map { it.originalText }}", updatedMsg != null)
        assertTrue("Must not contain '?' replacement chars", !updatedMsg!!.originalText.contains('?'))
        assertEquals("9999", reparsed.values.first { it.displayName.contains("所持金") }.originalValue)
    }

    @Test
    fun detectsNestedBrowserWoditorWolfInsideCapacitorApkAssets() = runTest {
        val apkUnpacked = tempFolder.newFolder("cap_wolf_apk")
        File(apkUnpacked, "AndroidManifest.xml").writeText("<manifest package=\"com.wolf.port\"/>")
        val basicDir = File(apkUnpacked, "assets/public/Data/BasicData").apply { mkdirs() }
        val sjis = Charset.forName("MS932")
        File(basicDir, "DataBase.project").writeBytes(
            buildRealWolfDbProject(sjis, "アイテム", listOf("アイテム名", "販売価格"), listOf("薬草"))
        )
        File(basicDir, "DataBase.dat").writeBytes(
            buildRealWolfDbDat(sjis, listOf(2000, 1000), listOf(300), listOf("薬草"))
        )

        assertEquals(GameEngine.WOLF_RPG, EngineDetector().detect(File(apkUnpacked, "assets")))
        val parsed = ApkArchiveParser().parse("p_cap_wolf", apkUnpacked)
        assertTrue(parsed.translations.any { it.originalText == "薬草" && it.jsonOrBinaryPath.startsWith("assets/public/Data/") })
        assertTrue(parsed.values.any { it.displayName.contains("販売価格") && it.pathKey.startsWith("assets/public/Data/") })
    }

    private fun ByteArrayOutputStream.writeI32(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
        write((v ushr 16) and 0xFF)
        write((v ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeWolfStr(text: String, charset: Charset) {
        val b = text.toByteArray(charset)
        writeI32(b.size + 1)
        write(b)
        write(0)
    }

    private fun buildRealWolfDbProject(
        charset: Charset,
        typeName: String,
        fieldNames: List<String>,
        rowNames: List<String>
    ): ByteArray = ByteArrayOutputStream().apply {
        writeI32(1) // 1 type
        writeWolfStr(typeName, charset)
        writeI32(fieldNames.size)
        fieldNames.forEach { writeWolfStr(it, charset) }
        writeI32(rowNames.size)
        rowNames.forEach { writeWolfStr(it, charset) }
        writeWolfStr("", charset) // memo
        writeI32(0) // specCount
        writeI32(0) // detailStrCount
        writeI32(0) // selStrCount
        writeI32(0) // selValCount
        writeI32(0) // initValCount
    }.toByteArray()

    private fun buildRealWolfDbDat(
        charset: Charset,
        fieldIds: List<Int>,
        intValues: List<Int>,
        strValues: List<String>
    ): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0x00, 0x57, 0x00, 0x00, 0x4F, 0x4C, 0x00, 0x46, 0x4D, 0x00, 0xC1.toByte()))
        writeI32(1) // 1 type
        writeI32(-2) // 0xFFFFFFFE
        writeI32(1) // unk
        writeI32(fieldIds.size)
        fieldIds.forEach { writeI32(it) }
        writeI32(1) // 1 row
        intValues.forEach { writeI32(it) }
        strValues.forEach { writeWolfStr(it, charset) }
        write(0xC1)
    }.toByteArray()

    private fun buildRealSysDbProjectWithNormalVars(charset: Charset, varsByIdx: Map<Int, String>): ByteArray =
        ByteArrayOutputStream().apply {
            writeI32(15) // 15 types (0..14), T14 = 通常変数名
            for (t in 0 until 15) {
                writeWolfStr(if (t == 14) "通常変数名" else "T$t", charset)
                writeI32(0)
                if (t == 14) {
                    val count = (varsByIdx.keys.maxOrNull() ?: 0) + 1
                    writeI32(count)
                    for (i in 0 until count) writeWolfStr(varsByIdx[i].orEmpty(), charset)
                } else {
                    writeI32(0)
                }
                writeWolfStr("", charset)
                writeI32(0); writeI32(0); writeI32(0); writeI32(0); writeI32(0)
            }
        }.toByteArray()

    private fun buildRealCommonEventDat(charset: Charset): ByteArray = ByteArrayOutputStream().apply {
        fun writeCmd(ints: List<Int>, strs: List<String>) {
            write(ints.size)
            ints.forEach { writeI32(it) }
            write(0) // indent
            write(strs.size)
            strs.forEach { writeWolfStr(it, charset) }
            write(0) // hasMove = 0
        }
        write(byteArrayOf(0x00, 0x57, 0x00, 0x00, 0x4F, 0x4C, 0x00, 0x46, 0x43, 0x00, 0x8F.toByte()))
        writeI32(1) // 1 common event
        write(0x8E)
        writeI32(10) // ceId
        write(0); writeI32(0); writeI32(0); write(0); write(0)
        writeWolfStr("夜コマンド", charset)
        writeI32(5) // 5 commands
        writeCmd(listOf(103), listOf("開発用コメント"))
        writeCmd(listOf(300, 0), listOf("X[共]内部呼出"))
        writeCmd(listOf(101), listOf("Good night!"))
        writeCmd(listOf(102, 2), listOf("Go to bed", "Stay awake"))
        writeCmd(listOf(121, 2_000_007, 250, 0, 256), emptyList()) // 所持金 += 250
        writeI32(1); write(0)
        writeWolfStr("", charset) // memo
        write(0x92) // end of CE
        write(0x8F) // EOF
    }.toByteArray()

    private fun buildRealMapMps(charset: Charset): ByteArray = ByteArrayOutputStream().apply {
        write(ByteArray(10))
        write("WOLFM".toByteArray(Charsets.US_ASCII))
        write(ByteArray(5))
        writeI32(100) // version
        write(0x65)
        writeWolfStr("なし", charset) // bgm
        writeI32(1) // tilesetId
        writeI32(2) // width
        writeI32(2) // height
        writeI32(1) // 1 event
        repeat(2 * 2 * 3) { writeI32(0) } // tile layers
        write(0x6F) // event magic
        writeI32(12345)
        writeI32(1) // eventId
        writeWolfStr("帰宅イベント", charset)
        writeI32(1); writeI32(1) // x, y
        writeI32(1) // 1 page
        writeI32(0)
        write(0x79) // page magic
        writeI32(-1)
        writeWolfStr("", charset)
        write(ByteArray(4)) // dir, pat, opacity, render
        write(ByteArray(1 + 4 + 16 + 16)) // trigger + conds
        write(ByteArray(6)) // move header
        writeI32(0) // moveCount
        writeI32(1) // 1 command
        write(1); writeI32(101); write(0); write(1); writeWolfStr("Welcome home!", charset); write(0)
        write(ByteArray(6)) // page footer
        write(0x7A); write(0x70); write(0x66)
    }.toByteArray()
}
