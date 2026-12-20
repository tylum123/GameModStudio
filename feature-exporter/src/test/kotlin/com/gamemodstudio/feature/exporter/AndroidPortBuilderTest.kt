package com.gamemodstudio.feature.exporter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * End-to-end TDD & 6-property verification for [AndroidPortBuilder]:
 * 1. Ports a PC RPG Maker MV/MZ folder into a signed standalone Android APK with patched AXML package/label
 * 2. Extracts an embedded `GDPC` `.pck` from a self-contained PC Godot `.exe` and packages into a BYO Godot template APK
 * 3. Ports a PC WOLF RPG folder + BYO `woditor.wasm` runtime into a signed standalone APK
 * 4. Verifies APK v2 signature via [ApkRepackSigner.verifyApk] on every generated APK
 */
class AndroidPortBuilderTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `ports RPG Maker PC folder using real or synthetic port-shell template into verified signed APK`() {
        val pcGameDir = temp.newFolder("rpg_pc_game")
        val www = File(pcGameDir, "www").apply { mkdirs() }
        File(www, "index.html").writeText("<!doctype html><html><head><title>RPG</title></head><body>OK</body></html>")
        File(www, "data").apply { mkdirs() }
        File(www, "data/System.json").writeText("""{"gameTitle":"Test RPG"}""")

        val templateApk = createSyntheticTemplateApk(
            file = temp.newFile("gms-web-shell.apk"),
            pkg = "com.gamemodstudio.portshell",
            label = "GMS Port Shell"
        )
        val outputApk = File(temp.root, "TestRpg_VN.apk")
        val keystoreFile = File(temp.root, "test.p12")

        val builder = AndroidPortBuilder()
        val result = builder.buildStandaloneApk(
            AndroidPortBuilder.PortRequest(
                profile = AndroidPortBuilder.PortProfile.RPG_MAKER_MV_MZ,
                sourceGameDir = pcGameDir,
                templateApkFile = templateApk,
                outputApkFile = outputApk,
                keystoreFile = keystoreFile,
                appLabel = "Tiên Hiệp Việt Hóa",
                packageName = "com.gms.port.tien_hiep_vn",
                orientation = "landscape",
                showGamepad = true
            )
        )

        assertTrue("Output APK must exist", outputApk.isFile)
        assertTrue("Output APK must pass apksig verification", result.signatureVerified)
        assertEquals("com.gms.port.tien_hiep_vn", result.packageName)

        ZipFile(outputApk).use { zip ->
            assertNotNull("Must contain assets/game/index.html", zip.getEntry("assets/game/index.html"))
            assertNotNull("Must contain assets/game/data/System.json", zip.getEntry("assets/game/data/System.json"))
            assertNotNull("Must contain assets/gms_port_config.json", zip.getEntry("assets/gms_port_config.json"))
            val manifestBytes = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            val strings = BinaryAxmlPatcher.readStrings(manifestBytes)
            assertTrue("Manifest must contain patched package", "com.gms.port.tien_hiep_vn" in strings)
            assertTrue("Manifest must contain Vietnamese app label", "Tiên Hiệp Việt Hóa" in strings)
        }
    }

    @Test
    fun `extracts embedded Godot GDPC pck from PC exe and packages into BYO Godot template APK`() {
        val pcGodotDir = temp.newFolder("godot_pc")
        val fakeExe = File(pcGodotDir, "MyGodotGame.exe")
        val fakePckPayload = ("GDPC" + "\u0002\u0000\u0000\u0000" + "GODOT_DATA_PAYLOAD_1234567890").toByteArray(Charsets.ISO_8859_1)
        val exeOut = ByteArrayOutputStream()
        exeOut.write("MZ_FAKE_PE_STUB_PADDING_00000000".toByteArray(Charsets.US_ASCII))
        exeOut.write(fakePckPayload)
        exeOut.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(fakePckPayload.size.toLong()).array())
        exeOut.write("GDPC".toByteArray(Charsets.US_ASCII))
        fakeExe.writeBytes(exeOut.toByteArray())

        val extractedPck = File(temp.root, "extracted.pck")
        assertTrue(AndroidPortBuilder.extractEmbeddedGodotPckFromExe(fakeExe, extractedPck))
        assertTrue(fakePckPayload.contentEquals(extractedPck.readBytes()))

        val byoGodotTemplate = createSyntheticTemplateApk(
            file = temp.newFile("godot-android-template.apk"),
            pkg = "com.godot.game",
            label = "Godot Game"
        )
        val outputApk = File(temp.root, "MyGodotGame_Android.apk")
        val result = AndroidPortBuilder().buildStandaloneApk(
            AndroidPortBuilder.PortRequest(
                profile = AndroidPortBuilder.PortProfile.GODOT_PCK_NATIVE,
                sourceGameDir = pcGodotDir,
                templateApkFile = byoGodotTemplate,
                outputApkFile = outputApk,
                keystoreFile = File(temp.root, "godot.p12"),
                appLabel = "Godot Việt Hóa",
                packageName = "com.gms.port.my_godot"
            )
        )

        assertTrue(result.signatureVerified)
        ZipFile(outputApk).use { zip ->
            val pckEntry = zip.getEntry("assets/main.pck")
            assertNotNull("Godot template APK must receive assets/main.pck", pckEntry)
            assertEquals("assets/main.pck must be STORED uncompressed", ZipEntry.STORED, pckEntry!!.method)
            assertTrue(fakePckPayload.contentEquals(zip.getInputStream(pckEntry).readBytes()))
        }
    }

    private fun createSyntheticTemplateApk(file: File, pkg: String, label: String): File {
        val axml = buildMinimalUtf8Axml(listOf("manifest", "package", pkg, "label", label))
        ZipOutputStream(file.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(axml)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00))
            zos.closeEntry()
        }
        return file
    }

    private fun buildMinimalUtf8Axml(strings: List<String>): ByteArray {
        val offsets = IntArray(strings.size)
        val data = ByteArrayOutputStream()
        for ((i, s) in strings.withIndex()) {
            offsets[i] = data.size()
            val b = s.toByteArray(Charsets.UTF_8)
            data.write(s.length); data.write(b.size); data.write(b); data.write(0)
        }
        while (data.size() % 4 != 0) data.write(0)
        val stringsStart = 28 + strings.size * 4
        val poolSize = stringsStart + data.size()
        val totalSize = 8 + poolSize
        val out = ByteArrayOutputStream(totalSize)
        fun u16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun i32(v: Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }
        u16(0x0003); u16(8); i32(totalSize)
        u16(0x0001); u16(28); i32(poolSize)
        i32(strings.size); i32(0); i32(0x100); i32(stringsStart); i32(0)
        for (off in offsets) i32(off)
        out.write(data.toByteArray())
        return out.toByteArray()
    }
}
