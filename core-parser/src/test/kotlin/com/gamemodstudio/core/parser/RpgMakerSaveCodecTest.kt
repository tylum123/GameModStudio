package com.gamemodstudio.core.parser

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RpgMakerSaveCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripsMvLzStringSaveAndAppliesGoldVariableSwitchEdits() {
        val sampleJson = """{"party":{"_gold":500},"switches":{"_data":[null,false,true]},"variables":{"_data":[null,10,20]}}"""
        val mvFile = tempFolder.newFile("file1.rpgsave")
        mvFile.writeText(RpgMakerSaveCodec.compressLzBase64(sampleJson))

        val decoded = RpgMakerSaveCodec.decodeFile(mvFile)
        assertEquals(RpgMakerSaveCodec.SaveFormat.MV_LZSTRING_BASE64, decoded.format)
        assertEquals(500, decoded.gold)
        assertEquals(false, decoded.switches[1])
        assertEquals("20", decoded.variables[2])

        val updatedBytes = RpgMakerSaveCodec.applyEditsAndEncode(
            originalJsonText = decoded.jsonText,
            format = decoded.format,
            newGold = 999999,
            updatedSwitches = mapOf(1 to true, 4 to true),
            updatedVariables = mapOf(2 to "777")
        )
        mvFile.writeBytes(updatedBytes)

        val reDecoded = RpgMakerSaveCodec.decodeFile(mvFile)
        assertEquals(999999, reDecoded.gold)
        assertEquals(true, reDecoded.switches[1])
        assertEquals(true, reDecoded.switches[4])
        assertEquals("777", reDecoded.variables[2])
    }

    @Test
    fun roundTripsMzZlibSaveAndAppliesEdits() {
        val sampleJson = """{"party":{"_gold":120},"switches":{"_data":[null,false]},"variables":{"_data":[null,5]}}"""
        val encoded = RpgMakerSaveCodec.applyEditsAndEncode(
            originalJsonText = sampleJson,
            format = RpgMakerSaveCodec.SaveFormat.MZ_ZLIB,
            newGold = 8888,
            updatedSwitches = mapOf(1 to true),
            updatedVariables = mapOf(1 to "99")
        )
        val mzFile = tempFolder.newFile("file1.rmmzsave")
        mzFile.writeBytes(encoded)

        val decoded = RpgMakerSaveCodec.decodeFile(mzFile)
        assertEquals(RpgMakerSaveCodec.SaveFormat.MZ_ZLIB, decoded.format)
        assertEquals(8888, decoded.gold)
        assertEquals(true, decoded.switches[1])
        assertEquals("99", decoded.variables[1])
    }
}
