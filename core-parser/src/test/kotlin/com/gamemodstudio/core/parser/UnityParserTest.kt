package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.ValueDataType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UnityParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun detectsUnityMonoPcFolderParsesDllTextAssetsAndRoundTripsBinaryPatch() = runTest {
        val gameDir = tempFolder.newFolder("unity_mono_pc_game")
        val dataDir = File(gameDir, "MyGame_Data").apply { mkdirs() }
        val managedDir = File(dataDir, "Managed").apply { mkdirs() }
        val streamingDir = File(dataDir, "StreamingAssets").apply { mkdirs() }

        File(managedDir, "Assembly-CSharp.dll").writeBytes(
            buildSyntheticMonoDll(
                symbols = listOf("PlayerWallet", "AddMoney", "ShopPrice", "UnlockGallery"),
                userStrings = listOf("Welcome to the Guild!", "Not enough gold")
            )
        )
        val assetsFile = File(dataDir, "resources.assets")
        assetsFile.writeBytes(
            buildSyntheticUnityAssets(
                formatVersion = 22,
                textAssets = listOf(
                    1001L to ("ItemShop" to """{"name":"Super Potion","price":500,"unlocked":false}""")
                )
            )
        )
        File(streamingDir, "balance.json").writeText("""{"startingGold": 1200}""")

        assertEquals(GameEngine.UNITY, EngineDetector().detect(gameDir))

        val parsed = CompositeGameParser().parseWorkspace("p_unity", gameDir)
        assertEquals(GameEngine.UNITY, parsed.engine)

        // Mono DLL #Strings symbols + #US strings extracted
        assertTrue(parsed.events.any { it.mapOrSectionName == "Unity Mono DLL" && it.rawSummary.contains("PlayerWallet") })
        assertTrue(parsed.translations.any { it.sourceFile == "Assembly-CSharp.dll" && it.originalText == "Welcome to the Guild!" })

        // Embedded TextAsset inside resources.assets extracted cleanly
        val priceVal = parsed.values.first { it.displayName == "ItemShop.price" }
        assertEquals("500", priceVal.originalValue)
        assertEquals(ValueDataType.INT, priceVal.dataType)
        assertTrue(parsed.translations.any { it.originalText == "Super Potion" })

        // StreamingAssets extracted too
        assertEquals("1200", parsed.values.first { it.displayName == "startingGold" }.originalValue)

        // Binary patch round-trip on format 22 .assets file
        val patchedBytes = UnitySerializedAssetsCodec.patchTextAssets(
            assetsFile.readBytes(),
            mapOf(1001L to """{"name":"Thuoc Sieu Cap","price":1,"unlocked":true}""")
        )
        val reExtracted = UnitySerializedAssetsCodec.extractTextAssets(patchedBytes)
        assertEquals(1, reExtracted.size)
        assertEquals("ItemShop", reExtracted[0].name)
        assertTrue(reExtracted[0].textContent.contains(""""price":1"""))
        assertTrue(reExtracted[0].textContent.contains("Thuoc Sieu Cap"))
    }

    @Test
    fun supportsUnityFormat21AssetsRoundTripPatching() {
        val raw = buildSyntheticUnityAssets(
            formatVersion = 21,
            textAssets = listOf(
                42L to ("Config" to "money=250\nunlocked=false\n")
            )
        )
        val extracted = UnitySerializedAssetsCodec.extractTextAssets(raw)
        assertEquals(1, extracted.size)
        assertEquals("Config", extracted[0].name)
        assertTrue(extracted[0].textContent.contains("money=250"))

        val patched = UnitySerializedAssetsCodec.patchTextAssets(raw, mapOf(42L to "money=999999\nunlocked=true\n"))
        val after = UnitySerializedAssetsCodec.extractTextAssets(patched)
        assertEquals("money=999999\nunlocked=true\n", after[0].textContent)
    }

    private fun buildSyntheticUnityAssets(
        formatVersion: Int,
        textAssets: List<Pair<Long, Pair<String, String>>>
    ): ByteArray {
        val meta = ByteArrayOutputStream()
        fun writeLeI32(os: ByteArrayOutputStream, v: Int) {
            os.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        fun writeLeI64(os: ByteArrayOutputStream, v: Long) {
            os.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        }
        fun align4(n: Int) = (n + 3) and 3.inv()

        // Metadata body
        meta.write("2022.3.10f1\u0000".toByteArray(Charsets.US_ASCII))
        writeLeI32(meta, 13) // Android targetPlatform
        meta.write(0) // enableTypeTree = false
        writeLeI32(meta, 1) // 1 SerializedType: TextAsset (49)
        writeLeI32(meta, 49) // classId
        meta.write(0) // isStrippedType
        meta.write(byteArrayOf(0xFF.toByte(), 0xFF.toByte())) // scriptTypeIndex = -1
        meta.write(ByteArray(16)) // oldTypeHash

        // Encode payloads first so we know byteStart/byteSize
        val data = ByteArrayOutputStream()
        val objOffsets = mutableListOf<Triple<Long, Long, Int>>()
        for ((pathId, pair) in textAssets) {
            val (name, content) = pair
            val pad8 = (8 - (data.size() % 8)) % 8
            repeat(pad8) { data.write(0) }
            val relStart = data.size().toLong()
            val payload = ByteArrayOutputStream()
            val nBytes = name.toByteArray(Charsets.UTF_8)
            val cBytes = content.toByteArray(Charsets.UTF_8)
            writeLeI32(payload, nBytes.size)
            payload.write(nBytes)
            repeat(align4(nBytes.size) - nBytes.size) { payload.write(0) }
            writeLeI32(payload, cBytes.size)
            payload.write(cBytes)
            repeat(align4(cBytes.size) - cBytes.size) { payload.write(0) }
            val pBytes = payload.toByteArray()
            data.write(pBytes)
            objOffsets += Triple(pathId, relStart, pBytes.size)
        }

        val headerLen = if (formatVersion >= 22) 48 else 20
        writeLeI32(meta, objOffsets.size)
        for ((pathId, relStart, size) in objOffsets) {
            val absMetaPos = headerLen + meta.size()
            val pad4 = align4(absMetaPos) - absMetaPos
            repeat(pad4) { meta.write(0) }
            writeLeI64(meta, pathId)
            if (formatVersion >= 22) writeLeI64(meta, relStart) else writeLeI32(meta, relStart.toInt())
            writeLeI32(meta, size)
            writeLeI32(meta, 0) // typeId = 0 (TextAsset)
        }

        val metaBytes = meta.toByteArray()
        val dataBytes = data.toByteArray()
        val dataOffset = (headerLen + metaBytes.size + 15) and 15.inv()
        val totalSize = dataOffset + dataBytes.size

        val out = ByteArray(totalSize)
        val be = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        if (formatVersion >= 22) {
            be.putInt(8, formatVersion)
            out[16] = 0 // little-endian
            be.putInt(20, metaBytes.size)
            be.putLong(24, totalSize.toLong())
            be.putLong(32, dataOffset.toLong())
        } else {
            be.putInt(0, metaBytes.size)
            be.putInt(4, totalSize)
            be.putInt(8, formatVersion)
            be.putInt(12, dataOffset)
            out[16] = 0
        }
        System.arraycopy(metaBytes, 0, out, headerLen, metaBytes.size)
        System.arraycopy(dataBytes, 0, out, dataOffset, dataBytes.size)
        return out
    }

    private fun buildSyntheticMonoDll(symbols: List<String>, userStrings: List<String>): ByteArray {
        val total = ByteArray(4096)
        val buf = ByteBuffer.wrap(total).order(ByteOrder.LITTLE_ENDIAN)
        total[0] = 'M'.code.toByte(); total[1] = 'Z'.code.toByte()
        val peOff = 0x80
        buf.putInt(0x3C, peOff)
        total[peOff] = 'P'.code.toByte(); total[peOff + 1] = 'E'.code.toByte()
        buf.putShort(peOff + 6, 1) // 1 section
        val optSize = 224
        buf.putShort(peOff + 20, optSize.toShort())
        val optStart = peOff + 24
        buf.putShort(optStart, 0x010B) // PE32
        val clrRva = 0x2000
        buf.putInt(optStart + 208, clrRva) // CLR DataDir #14
        buf.putInt(optStart + 212, 72)

        // Section 0 (.text): VA = 0x2000, RawPtr = 0x200, RawSize = 0xE00
        val secStart = optStart + optSize
        buf.putInt(secStart + 8, 0xE00)
        buf.putInt(secStart + 12, 0x2000)
        buf.putInt(secStart + 16, 0xE00)
        buf.putInt(secStart + 20, 0x200)

        // CLR header at raw 0x200 (RVA 0x2000) -> MetaData at RVA 0x2080 (raw 0x280)
        buf.putInt(0x200, 72)
        buf.putInt(0x208, 0x2080)
        buf.putInt(0x20C, 0x600)

        // BSJB MetaData header at raw 0x280
        val metaOff = 0x280
        buf.putInt(metaOff, 0x424A5342) // "BSJB"
        val verBytes = "v4.0.30319\u0000\u0000".toByteArray(Charsets.US_ASCII)
        buf.putInt(metaOff + 12, verBytes.size)
        System.arraycopy(verBytes, 0, total, metaOff + 16, verBytes.size)
        val afterVer = metaOff + 16 + verBytes.size
        buf.putShort(afterVer + 2, 2) // 2 streams: #Strings, #US

        val strStream = ByteArrayOutputStream().apply {
            write(0)
            for (s in symbols) {
                write(s.toByteArray(Charsets.UTF_8))
                write(0)
            }
        }.toByteArray()

        val usStream = ByteArrayOutputStream().apply {
            write(0)
            for (s in userStrings) {
                val u16 = s.toByteArray(Charsets.UTF_16LE)
                val blobLen = u16.size + 1
                write(blobLen)
                write(u16)
                write(0)
            }
        }.toByteArray()

        var stPos = afterVer + 4
        val strRel = 0x100
        buf.putInt(stPos, strRel); buf.putInt(stPos + 4, strStream.size); stPos += 8
        val sName = "#Strings\u0000\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(sName, 0, total, stPos, sName.size); stPos += sName.size

        val usRel = 0x240
        buf.putInt(stPos, usRel); buf.putInt(stPos + 4, usStream.size); stPos += 8
        val uName = "#US\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(uName, 0, total, stPos, uName.size)

        System.arraycopy(strStream, 0, total, metaOff + strRel, strStream.size)
        System.arraycopy(usStream, 0, total, metaOff + usRel, usStream.size)
        return total
    }
}
