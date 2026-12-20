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
}
