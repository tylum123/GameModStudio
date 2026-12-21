package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.ValueDataType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class UniversalSaveCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun editsUnityPlayerPrefsXmlIncludingNestedJson() {
        val xmlFile = tempFolder.newFile("com.game.v2.playerprefs.xml")
        xmlFile.writeText(
            """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <int name="Player%20Money" value="500" />
                <float name="Affection" value="12.5" />
                <boolean name="UnlockGallery" value="false" />
                <string name="SaveJson">{&quot;gold&quot;:300,&quot;vip&quot;:false}</string>
            </map>
            """.trimIndent()
        )

        val decoded = UniversalSaveCodec.decodeFile(xmlFile)
        assertEquals(UniversalSaveCodec.UniversalFormat.UNITY_PLAYERPREFS_XML, decoded.format)

        val moneyField = decoded.fields.first { it.displayLabel == "Player Money" }
        assertEquals("500", moneyField.currentValue)
        assertTrue(moneyField.isHighPriority)

        val nestedGold = decoded.fields.first { it.displayLabel == "SaveJson.gold" }
        assertEquals("300", nestedGold.currentValue)

        val unlockField = decoded.fields.first { it.displayLabel == "UnlockGallery" }
        assertEquals(ValueDataType.BOOLEAN, unlockField.dataType)

        val encoded = UniversalSaveCodec.applyEditsAndEncode(
            decoded = decoded,
            updatedFields = mapOf(
                moneyField.key to "99999",
                nestedGold.key to "88888",
                unlockField.key to "true"
            )
        )
        xmlFile.writeBytes(encoded)

        val reloaded = UniversalSaveCodec.decodeFile(xmlFile)
        assertEquals("99999", reloaded.fields.first { it.displayLabel == "Player Money" }.currentValue)
        assertEquals("88888", reloaded.fields.first { it.displayLabel == "SaveJson.gold" }.currentValue)
        assertEquals("true", reloaded.fields.first { it.displayLabel == "UnlockGallery" }.currentValue)
    }

    @Test
    fun editsUnityEasySave3Base64JsonAndGodotCfgSaves() {
        // 1. Unity Easy Save 3 (.es3)
        val es3File = tempFolder.newFile("SaveFile.es3")
        es3File.writeText("""{"money":{"__type":"int","value":100},"unlocked":{"__type":"bool","value":false}}""")
        val es3Decoded = UniversalSaveCodec.decodeFile(es3File)
        assertEquals(UniversalSaveCodec.UniversalFormat.UNITY_OR_GENERIC_JSON, es3Decoded.format)
        val es3Money = es3Decoded.fields.first { it.displayLabel == "money" }
        assertEquals("100", es3Money.currentValue)
        es3File.writeBytes(UniversalSaveCodec.applyEditsAndEncode(es3Decoded, mapOf(es3Money.key to "50000")))
        assertEquals("50000", UniversalSaveCodec.decodeFile(es3File).fields.first { it.displayLabel == "money" }.currentValue)

        // 2. Base64-encoded JSON save
        val b64File = tempFolder.newFile("slot1.sav")
        val rawJson = """{"yen":450,"day":2}"""
        b64File.writeText(Base64.getEncoder().encodeToString(rawJson.toByteArray(Charsets.UTF_8)))
        val b64Decoded = UniversalSaveCodec.decodeFile(b64File)
        assertEquals(UniversalSaveCodec.UniversalFormat.BASE64_JSON, b64Decoded.format)
        val yenField = b64Decoded.fields.first { it.displayLabel == "yen" }
        b64File.writeBytes(UniversalSaveCodec.applyEditsAndEncode(b64Decoded, mapOf(yenField.key to "77777")))
        assertEquals("77777", UniversalSaveCodec.decodeFile(b64File).fields.first { it.displayLabel == "yen" }.currentValue)

        // 3. Godot ConfigFile .cfg save
        val cfgFile = tempFolder.newFile("user_save.cfg")
        cfgFile.writeText("[player]\nmoney=200\nunlocked=false\n")
        val cfgDecoded = UniversalSaveCodec.decodeFile(cfgFile)
        assertEquals(UniversalSaveCodec.UniversalFormat.GODOT_CFG_INI, cfgDecoded.format)
        val cfgMoney = cfgDecoded.fields.first { it.displayLabel == "player.money" }
        cfgFile.writeBytes(UniversalSaveCodec.applyEditsAndEncode(cfgDecoded, mapOf(cfgMoney.key to "12345")))
        assertEquals("12345", UniversalSaveCodec.decodeFile(cfgFile).fields.first { it.displayLabel == "player.money" }.currentValue)
    }

    @Test
    fun editsGzipZlibAndBase64GzipJsonSavesRoundTrip() {
        val rawJson = """{"gold":350,"affection":10.5,"galleryUnlocked":false}"""

        // 1. GZip JSON (.sav)
        val gzipFile = tempFolder.newFile("unity_gzip.sav")
        val gzBytes = java.io.ByteArrayOutputStream().also { baos ->
            java.util.zip.GZIPOutputStream(baos).use { it.write(rawJson.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        gzipFile.writeBytes(gzBytes)

        val gzDecoded = UniversalSaveCodec.decodeFile(gzipFile)
        assertEquals(UniversalSaveCodec.UniversalFormat.GZIP_JSON, gzDecoded.format)
        val gzGold = gzDecoded.fields.first { it.displayLabel == "gold" }
        val gzUnlock = gzDecoded.fields.first { it.displayLabel == "galleryUnlocked" }
        assertEquals("350", gzGold.currentValue)

        val reEncodedGz = UniversalSaveCodec.applyEditsAndEncode(
            gzDecoded,
            mapOf(gzGold.key to "99999", gzUnlock.key to "true")
        )
        // Must still carry GZip magic bytes (0x1F 0x8B)
        assertEquals(0x1F.toByte(), reEncodedGz[0])
        assertEquals(0x8B.toByte(), reEncodedGz[1])
        gzipFile.writeBytes(reEncodedGz)
        val gzReloaded = UniversalSaveCodec.decodeFile(gzipFile)
        assertEquals("99999", gzReloaded.fields.first { it.displayLabel == "gold" }.currentValue)
        assertEquals("true", gzReloaded.fields.first { it.displayLabel == "galleryUnlocked" }.currentValue)

        // 2. Zlib JSON (.dat)
        val zlibFile = tempFolder.newFile("indie_zlib.dat")
        val zlBytes = java.io.ByteArrayOutputStream().also { baos ->
            java.util.zip.DeflaterOutputStream(baos).use { it.write(rawJson.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        zlibFile.writeBytes(zlBytes)

        val zlDecoded = UniversalSaveCodec.decodeFile(zlibFile)
        assertEquals(UniversalSaveCodec.UniversalFormat.ZLIB_JSON, zlDecoded.format)
        val zlGold = zlDecoded.fields.first { it.displayLabel == "gold" }
        zlibFile.writeBytes(UniversalSaveCodec.applyEditsAndEncode(zlDecoded, mapOf(zlGold.key to "42000")))
        assertEquals("42000", UniversalSaveCodec.decodeFile(zlibFile).fields.first { it.displayLabel == "gold" }.currentValue)

        // 3. Base64-wrapped GZip JSON ("H4sI...")
        val b64GzFile = tempFolder.newFile("unity_b64gz.save")
        b64GzFile.writeText(Base64.getEncoder().encodeToString(gzBytes))

        val b64GzDecoded = UniversalSaveCodec.decodeFile(b64GzFile)
        assertEquals(UniversalSaveCodec.UniversalFormat.BASE64_GZIP_JSON, b64GzDecoded.format)
        val b64Gold = b64GzDecoded.fields.first { it.displayLabel == "gold" }
        b64GzFile.writeBytes(UniversalSaveCodec.applyEditsAndEncode(b64GzDecoded, mapOf(b64Gold.key to "77777")))
        assertTrue("Re-encoded Base64 GZip should start with H4sI", b64GzFile.readText().startsWith("H4sI"))
        assertEquals("77777", UniversalSaveCodec.decodeFile(b64GzFile).fields.first { it.displayLabel == "gold" }.currentValue)
    }

    @Test
    fun detectsChecksumAndHashIntegrityFieldsInJsonAndXmlSaves() {
        val jsonSave = tempFolder.newFile("signed_save.json")
        jsonSave.writeText("""{"gold":500,"hp":100,"checksum":"a9f4c21e88","saveHash":"deadbeef"}""")
        val decodedJson = UniversalSaveCodec.decodeFile(jsonSave)
        assertTrue(decodedJson.hasIntegrityChecksum)
        assertTrue(decodedJson.integrityFields.any { it.contains("checksum", ignoreCase = true) })
        assertTrue(!decodedJson.safetyWarning.isNullOrBlank())

        val xmlSave = tempFolder.newFile("signed_prefs.xml")
        xmlSave.writeText(
            """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <int name="Gold" value="500" />
                <string name="data_hmac">9f86d081884c7d659a2feaa0c55ad015</string>
            </map>
            """.trimIndent()
        )
        val decodedXml = UniversalSaveCodec.decodeFile(xmlSave)
        assertTrue(decodedXml.hasIntegrityChecksum)
        assertTrue(decodedXml.integrityFields.any { it.contains("hmac", ignoreCase = true) })
    }

    @Test
    fun rejectsEncryptedOrBinarySavesWithClearVietnameseDiagnostic() {
        // Real WOLF RPG binary/obfuscated .sav header bytes
        val wolfSav = tempFolder.newFile("SaveData01.sav")
        wolfSav.writeBytes(
            byteArrayOf(
                0xB0.toByte(), 0x2C, 0x39, 0x90.toByte(), 0x4B, 0x09, 0x00, 0x6D,
                0x00, 0x78, 0x16, 0x2A, 0x70, 0x5B, 0x5D, 0x61,
                0x7E, 0x05, 0x03, 0x14, 0x19, 0x36, 0x07, 0x8E.toByte()
            )
        )
        val wolfErr = runCatching { UniversalSaveCodec.decodeFile(wolfSav) }.exceptionOrNull()
        assertTrue("Expected clear error for WOLF binary .sav", wolfErr != null)
        assertTrue(
            "Error message should mention binary/encrypted save in Vietnamese: ${wolfErr?.message}",
            wolfErr?.message?.contains("mã hóa", ignoreCase = true) == true ||
                wolfErr?.message?.contains("nhị phân", ignoreCase = true) == true
        )

        // Ren'Py Python pickle protocol 4 header (0x80 0x04 0x95)
        val renpySav = tempFolder.newFile("1-1-LT1.save")
        renpySav.writeBytes(byteArrayOf(0x80.toByte(), 0x04, 0x95.toByte(), 0x10, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x7D, 0x94.toByte()))
        val renpyErr = runCatching { UniversalSaveCodec.decodeFile(renpySav) }.exceptionOrNull()
        assertTrue("Expected clear error for Ren'Py pickle save", renpyErr != null)
        assertTrue(
            "Error should mention Ren'Py or nhị phân: ${renpyErr?.message}",
            renpyErr?.message?.contains("Ren'Py", ignoreCase = true) == true ||
                renpyErr?.message?.contains("nhị phân", ignoreCase = true) == true
        )
    }
}
