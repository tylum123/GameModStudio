package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.GameEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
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

class UnityFsBundleCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesLz4UnityFsV8BundleAndStreamsPatchWithoutCorruptingSiblingResS() = runTest {
        val rootDir = tempFolder.newFolder("unity6_apk_assets")
        val binData = File(rootDir, "bin/Data").apply { mkdirs() }

        val resourcesAssets = buildSyntheticAssetsV22(
            pathId = 777L,
            name = "DialogueTable",
            content = """{"greeting":"Good morning, Master!","gold":300}"""
        )
        val rawResS = ByteArray(2048) { ((it * 31) and 0xFF).toByte() }
        val bundleFile = File(binData, "data.unity3d")
        bundleFile.writeBytes(
            buildSyntheticUnityFsV8Lz4(
                nodes = listOf(
                    Triple("resources.assets", 4, resourcesAssets),
                    Triple("resources.assets.resS", 0, rawResS)
                )
            )
        )

        // 1. Direct inspection & extraction
        val header = UnityFsBundleCodec.inspectBundle(bundleFile)
        assertNotNull(header)
        assertEquals(8, header!!.version)
        assertEquals("6000.0.60f1", header.unityRevision)
        assertEquals(2, header.nodes.size)

        // 2. UnityParser reads values & translations inside data.unity3d
        assertEquals(GameEngine.UNITY, EngineDetector().detect(rootDir))
        val parsed = UnityParser().parse("p_u6", rootDir)
        assertTrue(parsed.events.any { it.mapOrSectionName == "UnityFS Bundle" && it.eventName.contains("6000.0.60f1") })
        assertTrue(parsed.translations.any { it.originalText == "Good morning, Master!" && it.jsonOrBinaryPath.contains("::unityfs@node=resources.assets|") })
        assertTrue(parsed.values.any { it.displayName == "DialogueTable.gold" && it.originalValue == "300" })

        // 3. Streaming patch grows TextAsset inside resources.assets while keeping .resS intact
        val patchedAssets = UnitySerializedAssetsCodec.patchTextAssets(
            resourcesAssets,
            mapOf(777L to """{"greeting":"Chao buoi sang, Chu nhan!","gold":99999}""")
        )
        assertTrue(UnityFsBundleCodec.patchBundleNodes(bundleFile, mapOf("resources.assets" to patchedAssets)))

        val headerAfter = UnityFsBundleCodec.inspectBundle(bundleFile)
        assertNotNull(headerAfter)
        val afterAssetsBytes = UnityFsBundleCodec.readNodeBytes(
            bundleFile,
            headerAfter!!,
            headerAfter.nodes.first { it.name == "resources.assets" }
        )!!
        val afterTexts = UnitySerializedAssetsCodec.extractTextAssets(afterAssetsBytes)
        assertEquals(1, afterTexts.size)
        assertTrue(afterTexts[0].textContent.contains("Chao buoi sang, Chu nhan!"))
        assertTrue(afterTexts[0].textContent.contains(""""gold":99999"""))

        val afterResS = UnityFsBundleCodec.readNodeBytes(
            bundleFile,
            headerAfter,
            headerAfter.nodes.first { it.name == "resources.assets.resS" }
        )!!
        assertArrayEquals(rawResS, afterResS)
    }

    @Test
    fun extractsAndPatchesI2LanguagesMonoBehaviourPreservingNonTextTermsAndTail() {
        val rawMb = buildSyntheticI2MonoBehaviour(
            terms = listOf(
                Triple("100_Title/BtnNewGame", 0, listOf("New Game", "はじめから")),
                Triple("FontSetting", 9, listOf("NotoSans-Regular SDF", "LightNovelPOPv2 SDF")),
                Triple("Story/Line01", 0, listOf("Welcome home!", "おかえりなさい！"))
            )
        )
        val extracted = UnityI2LocalizationCodec.extractI2Source(15651L, rawMb)
        assertNotNull(extracted)
        assertEquals("I2Languages", extracted!!.assetName)
        // FontSetting (termType == 9) MUST be skipped so fonts are never corrupted
        assertEquals(2, extracted.terms.size)
        assertEquals("100_Title/BtnNewGame", extracted.terms[0].termKey)
        assertEquals("New Game", extracted.terms[0].primaryText)
        assertEquals(0, extracted.terms[0].termIndex)
        assertEquals("Story/Line01", extracted.terms[1].termKey)
        assertEquals(2, extracted.terms[1].termIndex)

        val patched = UnityI2LocalizationCodec.patchI2MonoBehaviour(
            rawMb,
            mapOf(
                (0 to 0) to "Trò chơi mới",
                (2 to 0) to "Mừng cậu về nhà!"
            )
        )
        val after = UnityI2LocalizationCodec.extractI2Source(15651L, patched)!!
        assertEquals("Trò chơi mới", after.terms[0].primaryText)
        assertEquals("Mừng cậu về nhà!", after.terms[1].primaryText)
        // Japanese slot 1 & FontSetting & tail preserved intact
        assertEquals("はじめから", after.terms[0].languages[1])
        assertTrue(String(patched, Charsets.UTF_8).contains("NotoSans-Regular SDF"))
        assertTrue(String(patched, Charsets.UTF_8).contains("TAIL_META_OK"))
    }

    private fun buildSyntheticI2MonoBehaviour(terms: List<Triple<String, Int, List<String>>>): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun align4(n: Int) = (n + 3) and 3.inv()
        fun str(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            le32(b.size); out.write(b); repeat(align4(b.size) - b.size) { out.write(0) }
        }
        // m_GameObject (12B) + m_Enabled (4B) + m_Script (12B)
        out.write(ByteArray(12)); le32(1); out.write(ByteArray(12))
        str("I2Languages")
        // 12B LanguageSourceData prefix flags
        le32(0); le32(0); le32(1)
        le32(terms.size)
        for ((key, type, langs) in terms) {
            str(key)
            le32(type)
            le32(langs.size)
            for (l in langs) str(l)
            le32(langs.size)
            out.write(ByteArray(langs.size))
            repeat(align4(langs.size) - langs.size) { out.write(0) }
            le32(0) // Languages_Touch
        }
        // Tail metadata
        str("TAIL_META_OK")
        return out.toByteArray()
    }

    @Test
    fun appendsDynamicVietnameseFallbackFontIntoTmpSettingsCleanly() {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun leF32(v: Float) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())
        fun le64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        // 0x00..0x6F prefix (112 bytes matching Unity 6 TMP Settings)
        out.write(ByteArray(0x70))
        // 0x70: "Fonts & Materials/" (18B + 2 pad -> ends at 0x88)
        val fontPath = "Fonts & Materials/".toByteArray(Charsets.UTF_8)
        le32(fontPath.size); out.write(fontPath); out.write(ByteArray(2))
        // 0x88..0xA3: 7 layout floats (36f, 0.5f, 2f, 20f, 5f, 200f, 50f)
        leF32(36f); leF32(0.5f); leF32(2f); leF32(20f); leF32(5f); leF32(200f); leF32(50f)
        // 0xA4..0xA7: m_autoSizeTextContainer (aligned 4B), 0xA8..0xAB: m_IsTextObjectScaleStatic (aligned 4B)
        le32(0); le32(0)
        // 0xAC: m_fallbackFontAssets count = 0
        le32(0)
        // 0xB0: m_matchMaterialPreset(1), 0xB4: m_HideSubTextObjects(0), 0xB8: m_defaultSpriteAsset PPtr(0, 15667)
        le32(1); le32(0); le32(0); le64(15667L)
        // 0xC4: "Sprite Assets/"
        val spritePath = "Sprite Assets/".toByteArray(Charsets.UTF_8)
        le32(spritePath.size); out.write(spritePath); out.write(ByteArray(2))
        le32(999)

        val rawSettings = out.toByteArray()
        val patched = UnityTmpVietnameseFontPatcher.appendFallbackFontAssetsToTmpSettings(
            rawSettings = rawSettings,
            order = ByteOrder.LITTLE_ENDIAN,
            fallbackPathIds = listOf(15648L, 15660L)
        )
        assertNotNull(patched)
        assertEquals(rawSettings.size + 24, patched!!.size)
        val buf = ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, buf.getInt(0xAC))
        assertEquals(15648L, buf.getLong(0xB4))
        assertEquals(15660L, buf.getLong(0xC0))
        // Verify m_matchMaterialPreset (1) at 0xC8 and m_defaultSpriteAsset (15667) at 0xD4 (0xBC + 24)
        assertEquals(1, buf.getInt(0xC8))
        assertEquals(15667L, buf.getLong(0xD4))
        assertTrue(String(patched, Charsets.UTF_8).contains("Sprite Assets/"))
    }

    private fun lz4EncodeLiteralsOnly(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(raw.size + 16)
        val len = raw.size
        if (len < 15) {
            out.write(len shl 4)
        } else {
            out.write(0xF0)
            var rem = len - 15
            while (rem >= 255) {
                out.write(255)
                rem -= 255
            }
            out.write(rem)
        }
        out.write(raw)
        return out.toByteArray()
    }

    private fun buildSyntheticUnityFsV8Lz4(nodes: List<Triple<String, Int, ByteArray>>): ByteArray {
        fun writeBe16(os: ByteArrayOutputStream, v: Int) { os.write((v ushr 8) and 0xFF); os.write(v and 0xFF) }
        fun writeBe32(os: ByteArrayOutputStream, v: Int) {
            os.write((v ushr 24) and 0xFF); os.write((v ushr 16) and 0xFF); os.write((v ushr 8) and 0xFF); os.write(v and 0xFF)
        }
        fun writeBe64(os: ByteArrayOutputStream, v: Long) {
            for (s in 56 downTo 0 step 8) os.write(((v ushr s) and 0xFFL).toInt())
        }
        fun align16(v: Int) = (v + 15) and 15.inv()

        val concatData = ByteArrayOutputStream()
        val nodeMetas = mutableListOf<Triple<Long, Long, Pair<Int, String>>>()
        for ((name, nFlags, bytes) in nodes) {
            val off = concatData.size().toLong()
            concatData.write(bytes)
            nodeMetas += Triple(off, bytes.size.toLong(), nFlags to name)
        }
        val allUncomp = concatData.toByteArray()

        // Split into 1024-byte LZ4 blocks (flags = 2) to test multi-block spans
        val blockSize = 1024
        val blocks = mutableListOf<Triple<Int, ByteArray, Int>>()
        var pos = 0
        while (pos < allUncomp.size) {
            val end = minOf(pos + blockSize, allUncomp.size)
            val slice = allUncomp.copyOfRange(pos, end)
            val comp = lz4EncodeLiteralsOnly(slice)
            blocks += Triple(slice.size, comp, 2)
            pos = end
        }

        val infoUncompStream = ByteArrayOutputStream()
        infoUncompStream.write(ByteArray(16)) // hash
        writeBe32(infoUncompStream, blocks.size)
        for ((uSz, comp, bFlags) in blocks) {
            writeBe32(infoUncompStream, uSz)
            writeBe32(infoUncompStream, comp.size)
            writeBe16(infoUncompStream, bFlags)
        }
        writeBe32(infoUncompStream, nodeMetas.size)
        for ((off, sz, pair) in nodeMetas) {
            writeBe64(infoUncompStream, off)
            writeBe64(infoUncompStream, sz)
            writeBe32(infoUncompStream, pair.first)
            infoUncompStream.write(pair.second.toByteArray(Charsets.UTF_8))
            infoUncompStream.write(0)
        }
        val infoUncomp = infoUncompStream.toByteArray()
        val infoComp = lz4EncodeLiteralsOnly(infoUncomp)

        val flags = 0x243 // LZ4HC info + CombinedDirectoryAndData + BlockInfoNeedPaddingAtStart
        val head = ByteArrayOutputStream()
        head.write("UnityFS\u0000".toByteArray(Charsets.UTF_8))
        writeBe32(head, 8)
        head.write("5.x.x\u0000".toByteArray(Charsets.UTF_8))
        head.write("6000.0.60f1\u0000".toByteArray(Charsets.UTF_8))
        val fileSizePos = head.size()
        writeBe64(head, 0L)
        writeBe32(head, infoComp.size)
        writeBe32(head, infoUncomp.size)
        writeBe32(head, flags)
        repeat(align16(head.size()) - head.size()) { head.write(0) }

        val headBytes = head.toByteArray()
        val afterInfo = headBytes.size + infoComp.size
        val dataPad = align16(afterInfo) - afterInfo
        val blocksTotal = blocks.sumOf { it.second.size.toLong() }
        val totalSize = afterInfo.toLong() + dataPad.toLong() + blocksTotal
        ByteBuffer.wrap(headBytes).order(ByteOrder.BIG_ENDIAN).putLong(fileSizePos, totalSize)

        val out = ByteArrayOutputStream(totalSize.toInt())
        out.write(headBytes)
        out.write(infoComp)
        repeat(dataPad) { out.write(0) }
        for ((_, comp, _) in blocks) out.write(comp)
        return out.toByteArray()
    }

    private fun buildSyntheticAssetsV22(pathId: Long, name: String, content: String): ByteArray {
        val meta = ByteArrayOutputStream()
        fun le32(os: ByteArrayOutputStream, v: Int) = os.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le64(os: ByteArrayOutputStream, v: Long) = os.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun align4(n: Int) = (n + 3) and 3.inv()

        meta.write("6000.0.60f1\u0000".toByteArray(Charsets.US_ASCII))
        le32(meta, 13)
        meta.write(0)
        le32(meta, 1)
        le32(meta, 49)
        meta.write(0)
        meta.write(byteArrayOf(0xFF.toByte(), 0xFF.toByte()))
        meta.write(ByteArray(16))

        val payload = ByteArrayOutputStream()
        val nb = name.toByteArray(Charsets.UTF_8)
        val tb = content.toByteArray(Charsets.UTF_8)
        le32(payload, nb.size); payload.write(nb); repeat(align4(nb.size) - nb.size) { payload.write(0) }
        le32(payload, tb.size); payload.write(tb); repeat(align4(tb.size) - tb.size) { payload.write(0) }
        val pBytes = payload.toByteArray()

        le32(meta, 1)
        repeat(align4(48 + meta.size()) - (48 + meta.size())) { meta.write(0) }
        le64(meta, pathId); le64(meta, 0L); le32(meta, pBytes.size); le32(meta, 0)

        val mBytes = meta.toByteArray()
        val dataOffset = (48 + mBytes.size + 15) and 15.inv()
        val total = dataOffset + pBytes.size
        val out = ByteArray(total)
        val be = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        be.putInt(8, 22)
        out[16] = 0
        be.putInt(20, mBytes.size)
        be.putLong(24, total.toLong())
        be.putLong(32, dataOffset.toLong())
        System.arraycopy(mBytes, 0, out, 48, mBytes.size)
        System.arraycopy(pBytes, 0, out, dataOffset, pBytes.size)
        return out
    }
}
