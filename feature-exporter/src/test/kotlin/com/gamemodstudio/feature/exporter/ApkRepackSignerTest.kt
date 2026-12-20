package com.gamemodstudio.feature.exporter

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ApkRepackSignerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun repacksAlignedApkGeneratesLocalKeystoreAndPassesV2V3Verification() {
        val unpackedDir = tempFolder.newFolder("apk_dir")
        File(unpackedDir, "AndroidManifest.xml").writeBytes(buildMinimalBinaryManifestAxml(minSdk = 26))
        File(unpackedDir, "resources.arsc").writeBytes(ByteArray(32) { 0x02 })
        File(unpackedDir, "classes.dex").writeBytes("dex\n035\u0000".toByteArray() + ByteArray(64))
        File(unpackedDir, "assets/www/data").apply { mkdirs() }
        File(unpackedDir, "assets/www/data/System.json").writeText("""{"gameTitle":"Việt Hóa"}""")
        File(unpackedDir, "assets/project.binary").writeBytes(byteArrayOf(0x45, 0x43, 0x46, 0x47, 0, 0, 0, 0))
        File(unpackedDir, "assets/singleton").apply { mkdirs() }
        File(unpackedDir, "assets/singleton/state.gdc").writeBytes(ByteArray(64) { 0x47 })
        File(unpackedDir, "lib/arm64-v8a").apply { mkdirs() }
        File(unpackedDir, "lib/arm64-v8a/libdummy.so").writeBytes(ByteArray(128) { 0x7F })

        val unsignedApk = tempFolder.newFile("unsigned.apk")
        val signedApk = tempFolder.newFile("signed.apk")
        val keystoreFile = File(tempFolder.root, "gms_local.p12")

        val signer = ApkRepackSigner()
        signer.repackDirectoryToAlignedApk(unpackedDir, unsignedApk)
        signer.ensureOrCreateLocalKeystore(keystoreFile)

        signer.signApk(
            inputApk = unsignedApk,
            outputApk = signedApk,
            keystoreFile = keystoreFile,
            storePassword = ApkRepackSigner.DEFAULT_PASS,
            keyAlias = ApkRepackSigner.DEFAULT_ALIAS,
            keyPassword = ApkRepackSigner.DEFAULT_PASS
        )

        val verify = signer.verifyApk(signedApk)
        assertTrue("Errors: ${verify.errors}", verify.verified)
        assertTrue("Expected V2 signature", verify.v2)
        assertTrue("Expected V3 signature", verify.v3)

        // Binary proof: inspect local file headers in FINAL signed APK for exact alignment
        val offsets = readZipStoredDataOffsets(signedApk)
        val soOffset = offsets["lib/arm64-v8a/libdummy.so"]
            ?: error("lib/arm64-v8a/libdummy.so must be STORED in signed APK")
        val arscOffset = offsets["resources.arsc"]
            ?: error("resources.arsc must be STORED in signed APK")
        val gdcOffset = offsets["assets/singleton/state.gdc"]
            ?: error("assets/singleton/state.gdc must be STORED in signed APK")
        assertTrue("Expected 16KB-aligned .so (offset=$soOffset)", soOffset % 16384L == 0L)
        assertTrue("Expected 4-byte-aligned resources.arsc (offset=$arscOffset)", arscOffset % 4L == 0L)
        assertTrue("Expected 4-byte-aligned .gdc (offset=$gdcOffset)", gdcOffset % 4L == 0L)
    }

    @Test
    fun repacksUnityApkKeepingBinDataAndOriginalStoredEntriesUncompressedToPreventBlackScreen() {
        val unityDir = tempFolder.newFolder("unity_apk_dir")
        File(unityDir, "AndroidManifest.xml").writeBytes(buildMinimalBinaryManifestAxml(minSdk = 26))
        File(unityDir, "resources.arsc").writeBytes(ByteArray(32) { 0x02 })
        File(unityDir, "classes.dex").writeBytes("dex\n035\u0000".toByteArray() + ByteArray(64))
        File(unityDir, "assets/bin/Data").apply { mkdirs() }
        File(unityDir, "assets/bin/Data/globalgamemanagers").writeBytes(ByteArray(128) { 0x11 })
        File(unityDir, "assets/bin/Data/level0").writeBytes(ByteArray(96) { 0x22 })
        File(unityDir, "assets/bin/Data/sharedassets0.assets.resS").writeBytes(ByteArray(64) { 0x33 })
        File(unityDir, "assets/bin/Data/data.unity3d").writeBytes(ByteArray(80) { 0x44 })
        File(unityDir, "assets/aa/Android").apply { mkdirs() }
        File(unityDir, "assets/aa/Android/items.bundle").writeBytes(ByteArray(64) { 0x55 })
        File(unityDir, "assets/custom_raw.cfg").writeText("raw=1")
        File(unityDir, ".gms_stored_entries.txt").writeText("assets/custom_raw.cfg\n")
        File(unityDir, "lib/arm64-v8a").apply { mkdirs() }
        File(unityDir, "lib/arm64-v8a/libunity.so").writeBytes(ByteArray(256) { 0x7F })

        val unsignedApk = tempFolder.newFile("unity_unsigned.apk")
        val signedApk = tempFolder.newFile("unity_signed.apk")
        val keystoreFile = File(tempFolder.root, "gms_unity.p12")

        val signer = ApkRepackSigner()
        signer.repackDirectoryToAlignedApk(unityDir, unsignedApk)
        signer.ensureOrCreateLocalKeystore(keystoreFile)
        signer.signApk(
            inputApk = unsignedApk,
            outputApk = signedApk,
            keystoreFile = keystoreFile,
            storePassword = ApkRepackSigner.DEFAULT_PASS,
            keyAlias = ApkRepackSigner.DEFAULT_ALIAS,
            keyPassword = ApkRepackSigner.DEFAULT_PASS
        )

        val verify = signer.verifyApk(signedApk)
        assertTrue("Unity APK verify errors: ${verify.errors}", verify.verified)

        val offsets = readZipStoredDataOffsets(signedApk)
        assertTrue("globalgamemanagers must be STORED", offsets.containsKey("assets/bin/Data/globalgamemanagers"))
        assertTrue("level0 must be STORED", offsets.containsKey("assets/bin/Data/level0"))
        assertTrue("resS must be STORED", offsets.containsKey("assets/bin/Data/sharedassets0.assets.resS"))
        assertTrue("data.unity3d must be STORED", offsets.containsKey("assets/bin/Data/data.unity3d"))
        assertTrue("Addressables bundle must be STORED", offsets.containsKey("assets/aa/Android/items.bundle"))
        assertTrue("Original STORED manifest entry must be preserved", offsets.containsKey("assets/custom_raw.cfg"))
        assertTrue("Internal manifest must NOT be packed into APK", !offsets.containsKey(".gms_stored_entries.txt"))
        val unitySo = offsets["lib/arm64-v8a/libunity.so"] ?: error("libunity.so must be STORED")
        assertTrue("libunity.so must be 16KB-aligned (offset=$unitySo)", unitySo % 16384L == 0L)
    }

    private fun readZipStoredDataOffsets(apkFile: File): Map<String, Long> {
        val bytes = apkFile.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // Find End of Central Directory (0x06054B50)
        var eocdPos = -1
        for (i in bytes.size - 22 downTo maxOf(0, bytes.size - 65557)) {
            if (buf.getInt(i) == 0x06054B50) {
                eocdPos = i
                break
            }
        }
        assertTrue("EOCD not found", eocdPos >= 0)
        val cdEntries = buf.getShort(eocdPos + 10).toInt() and 0xFFFF
        var cdPos = buf.getInt(eocdPos + 16)
        val result = LinkedHashMap<String, Long>()
        for (i in 0 until cdEntries) {
            if (buf.getInt(cdPos) != 0x02014B50) break
            val method = buf.getShort(cdPos + 10).toInt() and 0xFFFF
            val nameLen = buf.getShort(cdPos + 28).toInt() and 0xFFFF
            val extraLen = buf.getShort(cdPos + 30).toInt() and 0xFFFF
            val commentLen = buf.getShort(cdPos + 32).toInt() and 0xFFFF
            val lfhOffset = buf.getInt(cdPos + 42).toLong() and 0xFFFFFFFFL
            val name = String(bytes, cdPos + 46, nameLen, Charsets.UTF_8)
            if (method == 0) { // STORED
                val lfhNameLen = buf.getShort(lfhOffset.toInt() + 26).toInt() and 0xFFFF
                val lfhExtraLen = buf.getShort(lfhOffset.toInt() + 28).toInt() and 0xFFFF
                result[name] = lfhOffset + 30L + lfhNameLen + lfhExtraLen
            }
            cdPos += 46 + nameLen + extraLen + commentLen
        }
        return result
    }

    /**
     * Builds a valid Android Binary XML (AXML) `AndroidManifest.xml` containing
     * `<manifest><uses-sdk android:minSdkVersion="..."/></manifest>` so `ApkVerifier`
     * parses it identically to a production Android APK.
     */
    private fun buildMinimalBinaryManifestAxml(minSdk: Int): ByteArray {
        val strings = listOf(
            "minSdkVersion", // 0 (must align with resourceMap[0] = 0x0101020C)
            "manifest",      // 1
            "uses-sdk",      // 2
            "http://schemas.android.com/apk/res/android" // 3
        )

        val poolData = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        strings.forEachIndexed { idx, s ->
            offsets[idx] = poolData.size()
            val utf8 = s.toByteArray(Charsets.UTF_8)
            poolData.write(s.length)
            poolData.write(utf8.size)
            poolData.write(utf8)
            poolData.write(0)
        }
        while (poolData.size() % 4 != 0) poolData.write(0)

        val strPoolHeaderSize = 28
        val stringsStart = strPoolHeaderSize + strings.size * 4
        val strPoolSize = stringsStart + poolData.size()

        val resMapSize = 8 + 4 // 1 resource id: 0x0101020C (android:minSdkVersion)

        val startManifestSize = 36
        val startUsesSdkSize = 36 + 20 // 1 attribute (minSdkVersion)
        val endUsesSdkSize = 24
        val endManifestSize = 24

        val totalSize = 8 + strPoolSize + resMapSize + startManifestSize + startUsesSdkSize + endUsesSdkSize + endManifestSize
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        // ResXMLTree_header
        buf.putShort(0x0003).putShort(8).putInt(totalSize)

        // ResStringPool_header (UTF-8 = 0x100)
        buf.putShort(0x0001).putShort(28).putInt(strPoolSize)
        buf.putInt(strings.size).putInt(0).putInt(0x100).putInt(stringsStart).putInt(0)
        offsets.forEach { buf.putInt(it) }
        buf.put(poolData.toByteArray())

        // ResXMLTree_resourceMap (0x0180)
        buf.putShort(0x0180).putShort(8).putInt(resMapSize)
        buf.putInt(0x0101020C)

        // <manifest> start element (0x0102)
        buf.putShort(0x0102).putShort(16).putInt(startManifestSize)
        buf.putInt(1).putInt(-1) // lineNumber=1, comment=-1
        buf.putInt(-1).putInt(1) // ns=-1, name="manifest"(1)
        buf.putShort(20).putShort(20).putShort(0).putShort(0).putShort(0).putShort(0)

        // <uses-sdk android:minSdkVersion="minSdk"/> start element (0x0102)
        buf.putShort(0x0102).putShort(16).putInt(startUsesSdkSize)
        buf.putInt(2).putInt(-1)
        buf.putInt(-1).putInt(2) // ns=-1, name="uses-sdk"(2)
        buf.putShort(20).putShort(20).putShort(1).putShort(0).putShort(0).putShort(0)
        // Attribute: ns=3, name=0 ("minSdkVersion"), rawValue=-1, typedValue(size=8, res0=0, type=0x10 INT_DEC, data=minSdk)
        buf.putInt(3).putInt(0).putInt(-1)
        buf.putShort(8).put(0).put(0x10.toByte()).putInt(minSdk)

        // </uses-sdk> end element (0x0103)
        buf.putShort(0x0103).putShort(16).putInt(endUsesSdkSize)
        buf.putInt(2).putInt(-1).putInt(-1).putInt(2)

        // </manifest> end element (0x0103)
        buf.putShort(0x0103).putShort(16).putInt(endManifestSize)
        buf.putInt(3).putInt(-1).putInt(-1).putInt(1)

        return buf.array()
    }
}
