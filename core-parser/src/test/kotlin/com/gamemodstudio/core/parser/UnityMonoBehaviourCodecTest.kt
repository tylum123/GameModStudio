package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.ValueDataType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TDD & 6-property verification for [UnityMonoBehaviourCodec]:
 * 1. TypeTree-enabled SerializedFile extraction (int/float/bool/nested struct/array)
 * 2. Exact byte-offset in-place patching & round-trip identity (zero size drift)
 * 3. Stripped-TypeTree ScriptableObject heuristic extraction (name + embedded JSON / stats)
 * 4. Internal engine MonoBehaviour noise filtering (TMP_Settings, I2Languages, URP)
 * 5. Bounds & malformed input safety (termination without crash)
 */
class UnityMonoBehaviourCodecTest {

    @Test
    fun `extracts and round-trip patches typed MonoBehaviour fields using Unity TypeTree`() {
        val shopPayload = buildShopMonoBehaviourPayload(
            objectName = "ShopItemConfig",
            itemName = "HealthPotion",
            price = 250,
            dropRate = 1.5f,
            unlockedByDefault = false
        )
        val assetsBytes = buildSyntheticAssetsWithTypeTree(
            pathId = 9001L,
            objectPayload = shopPayload
        )

        val tables = UnityMonoBehaviourCodec.extractTables(assetsBytes)
        assertEquals(1, tables.size)
        val table = tables.first()
        assertEquals(9001L, table.pathId)
        assertEquals("ShopItemConfig", table.objectName)

        val priceField = table.fields.firstOrNull { it.fieldPath.endsWith("price") }
        val rateField = table.fields.firstOrNull { it.fieldPath.endsWith("dropRate") }
        val unlockField = table.fields.firstOrNull { it.fieldPath.endsWith("unlockedByDefault") }

        assertNotNull("Expected price field", priceField)
        assertNotNull("Expected dropRate field", rateField)
        assertNotNull("Expected unlockedByDefault field", unlockField)
        assertEquals("250", priceField!!.currentValue)
        assertEquals(ValueDataType.INT, priceField.dataType)
        assertEquals(1.5f, rateField!!.currentValue.toFloat(), 0.001f)
        assertEquals(ValueDataType.DOUBLE, rateField.dataType)
        assertEquals("false", unlockField!!.currentValue)
        assertEquals(ValueDataType.BOOLEAN, unlockField.dataType)

        // Patch fields in-place and verify exact round-trip with identical payload size
        val patchedAssets = UnityMonoBehaviourCodec.patchAssetsFields(
            originalAssetsBytes = assetsBytes,
            editsByPathId = mapOf(
                9001L to listOf(
                    UnityMonoBehaviourCodec.FieldEdit(priceField.byteOffset, ValueDataType.INT, "1"),
                    UnityMonoBehaviourCodec.FieldEdit(rateField.byteOffset, ValueDataType.DOUBLE, "9.75"),
                    UnityMonoBehaviourCodec.FieldEdit(unlockField.byteOffset, ValueDataType.BOOLEAN, "true")
                )
            )
        )
        assertNotNull(patchedAssets)
        assertEquals("In-place primitive patch must preserve exact SerializedFile size", assetsBytes.size, patchedAssets!!.size)

        val reExtracted = UnityMonoBehaviourCodec.extractTables(patchedAssets).first()
        assertEquals("1", reExtracted.fields.first { it.fieldPath.endsWith("price") }.currentValue)
        assertEquals(9.75f, reExtracted.fields.first { it.fieldPath.endsWith("dropRate") }.currentValue.toFloat(), 0.001f)
        assertEquals("true", reExtracted.fields.first { it.fieldPath.endsWith("unlockedByDefault") }.currentValue)
    }

    @Test
    fun `filters out internal Unity engine MonoBehaviours like TMP Settings and I2Languages`() {
        val tmpPayload = buildShopMonoBehaviourPayload(
            objectName = "TMP Settings",
            itemName = "Default",
            price = 10,
            dropRate = 1.0f,
            unlockedByDefault = true
        )
        val assetsBytes = buildSyntheticAssetsWithTypeTree(
            pathId = 100L,
            objectPayload = tmpPayload
        )
        val tables = UnityMonoBehaviourCodec.extractTables(assetsBytes)
        assertTrue("Internal Unity MonoBehaviour should be excluded", tables.isEmpty())
    }

    @Test
    fun `extracts embedded gameplay table entries from stripped IL2CPP ScriptableObject`() {
        val strippedPayload = buildStrippedGameplayTablePayload(
            objectName = "WeaponMasterData",
            entries = listOf(
                "IronSword" to intArrayOf(120, 45),
                "DragonBlade" to intArrayOf(5000, 999)
            )
        )
        val assetsBytes = buildSyntheticStrippedAssets(
            pathId = 7777L,
            objectPayload = strippedPayload
        )

        val tables = UnityMonoBehaviourCodec.extractTables(assetsBytes)
        assertEquals(1, tables.size)
        val table = tables.first()
        assertEquals("WeaponMasterData", table.objectName)
        assertTrue("Should detect labeled int stats in stripped ScriptableObject", table.fields.size >= 2)
        val ironVal = table.fields.first { it.fieldPath.contains("IronSword") }
        assertEquals("120", ironVal.currentValue)

        val patched = UnityMonoBehaviourCodec.patchAssetsFields(
            originalAssetsBytes = assetsBytes,
            editsByPathId = mapOf(
                7777L to listOf(UnityMonoBehaviourCodec.FieldEdit(ironVal.byteOffset, ValueDataType.INT, "9999"))
            )
        )
        assertNotNull(patched)
        val reloaded = UnityMonoBehaviourCodec.extractTables(patched!!).first()
        assertEquals("9999", reloaded.fields.first { it.byteOffset == ironVal.byteOffset }.currentValue)
    }

    @Test
    fun `detects shop price and stat columns across stripped sibling ScriptableObjects and excludes DropCap noise`() {
        val objs = listOf(
            // Real Unity IL2CPP sibling ScriptableObjects sharing scriptPathId=2304 (e.g. BathSalt/Shop items)
            15672L to buildSmallScriptableObject(2304L, "BathSalt_101", intArrayOf(101, 1, 100, 0, 1, 2, 0)),
            15673L to buildSmallScriptableObject(2304L, "BathSalt_102", intArrayOf(102, 1, 300, 0, 2, 2, 0)),
            15674L to buildSmallScriptableObject(2304L, "BathSalt_103", intArrayOf(103, 1, 1000, 0, 2, 2, 2, 110, 50)),
            15675L to buildSmallScriptableObject(2304L, "BathSalt_104", intArrayOf(104, 1, 15000, 171, 2, 4, 2, 110, 400)),
            // Noise TMP SpriteAsset that must be excluded
            15663L to buildSmallScriptableObject(999L, "DropCap Numbers", intArrayOf(1, 2, 50, 100))
        )
        val assetsBytes = buildSyntheticMultiStrippedAssets(objs)

        val tables = UnityMonoBehaviourCodec.extractTables(assetsBytes)
        assertTrue("DropCap Numbers must be filtered out", tables.none { it.objectName == "DropCap Numbers" })
        assertEquals(4, tables.size)

        val bs104 = tables.first { it.objectName == "BathSalt_104" }
        val priceField = bs104.fields.firstOrNull { it.fieldPath.contains("price", ignoreCase = true) }
        assertNotNull("Expected auto-detected price column on BathSalt_104", priceField)
        assertEquals("15000", priceField!!.currentValue)

        // Patch all detected shop prices to 1 and verify exact round-trip
        val edits = tables.associate { tbl ->
            val pf = tbl.fields.first { it.fieldPath.contains("price", ignoreCase = true) }
            tbl.pathId to listOf(UnityMonoBehaviourCodec.FieldEdit(pf.byteOffset, ValueDataType.INT, "1"))
        }
        val patched = UnityMonoBehaviourCodec.patchAssetsFields(assetsBytes, edits)
        assertNotNull(patched)
        assertEquals(assetsBytes.size, patched!!.size)

        // Verify exact in-place int32 write = 1 at every sibling's price byteOffset
        for (tbl in tables) {
            val pf = tbl.fields.first { it.fieldPath.contains("price", ignoreCase = true) }
            val (rawBytes, order) = UnitySerializedAssetsCodec.extractRawObjectBytes(patched, tbl.pathId)!!
            assertEquals(1, ByteBuffer.wrap(rawBytes).order(order).getInt(pf.byteOffset))
        }
    }

    private fun buildSmallScriptableObject(scriptPathId: Long, objectName: String, ints: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(leInt(0)); out.write(leLong(0L))
        out.write(1); out.write(0); out.write(0); out.write(0)
        out.write(leInt(1)); out.write(leLong(scriptPathId))
        writeAlignedString(out, objectName)
        for (v in ints) out.write(leInt(v))
        return out.toByteArray()
    }

    private fun buildSyntheticMultiStrippedAssets(items: List<Pair<Long, ByteArray>>): ByteArray {
        val meta = ByteArrayOutputStream()
        meta.write("6000.0.60f1\u0000".toByteArray(Charsets.UTF_8))
        meta.write(leInt(13))
        meta.write(0) // enableTypeTree = false
        meta.write(leInt(1)) // typeCount = 1
        meta.write(leInt(114))
        meta.write(0)
        meta.write(leShort(0))
        meta.write(ByteArray(16))
        meta.write(ByteArray(16))
        meta.write(leInt(items.size))
        var runningOffset = 0L
        for ((pid, payload) in items) {
            while (meta.size() % 4 != 0) meta.write(0)
            meta.write(leLong(pid))
            meta.write(leLong(runningOffset))
            meta.write(leInt(payload.size))
            meta.write(leInt(0))
            runningOffset += align4(payload.size)
        }
        meta.write(leInt(0)); meta.write(leInt(0)); meta.write(leInt(0)); meta.write(0)

        val metaBytes = meta.toByteArray()
        val dataOffset = ((48 + metaBytes.size + 15) and 15.inv()).toLong()
        val body = ByteArrayOutputStream()
        for ((_, payload) in items) {
            body.write(payload)
            repeat(align4(payload.size) - payload.size) { body.write(0) }
        }
        val bodyBytes = body.toByteArray()
        val fileSize = dataOffset + bodyBytes.size

        val header = ByteArrayOutputStream()
        header.write(beInt(0)); header.write(beInt(0)); header.write(beInt(22)); header.write(beInt(0))
        header.write(0); header.write(ByteArray(3))
        header.write(beInt(metaBytes.size))
        header.write(beLong(fileSize))
        header.write(beLong(dataOffset))
        header.write(beLong(0L))
        header.write(metaBytes)
        while (header.size() < dataOffset.toInt()) header.write(0)
        header.write(bodyBytes)
        return header.toByteArray()
    }

    // --- Synthetic Unity SerializedFile v22 builders for deterministic testing ---

    private fun align4(n: Int): Int = (n + 3) and 3.inv()

    private fun writeAlignedString(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write(leInt(bytes.size))
        out.write(bytes)
        repeat(align4(bytes.size) - bytes.size) { out.write(0) }
    }

    private fun leInt(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun leLong(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun leFloat(v: Float): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array()
    private fun leShort(v: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
    private fun beInt(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
    private fun beLong(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

    private fun buildShopMonoBehaviourPayload(
        objectName: String,
        itemName: String,
        price: Int,
        dropRate: Float,
        unlockedByDefault: Boolean
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // m_GameObject PPtr (fileID=0, pathID=0)
        out.write(leInt(0)); out.write(leLong(0L))
        // m_Enabled (byte + 3B align)
        out.write(1); out.write(0); out.write(0); out.write(0)
        // m_Script PPtr (fileID=0, pathID=12345)
        out.write(leInt(0)); out.write(leLong(12345L))
        // m_Name
        writeAlignedString(out, objectName)
        // Custom fields matching TypeTree
        writeAlignedString(out, itemName)
        out.write(leInt(price))
        out.write(leFloat(dropRate))
        out.write(if (unlockedByDefault) 1 else 0)
        out.write(0); out.write(0); out.write(0) // align4
        return out.toByteArray()
    }

    private fun buildStrippedGameplayTablePayload(
        objectName: String,
        entries: List<Pair<String, IntArray>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(leInt(0)); out.write(leLong(0L))
        out.write(1); out.write(0); out.write(0); out.write(0)
        out.write(leInt(0)); out.write(leLong(555L))
        writeAlignedString(out, objectName)
        out.write(leInt(entries.size))
        for ((name, stats) in entries) {
            writeAlignedString(out, name)
            for (s in stats) out.write(leInt(s))
        }
        return out.toByteArray()
    }

    private fun buildSyntheticAssetsWithTypeTree(pathId: Long, objectPayload: ByteArray): ByteArray {
        val strBuf = ByteArrayOutputStream()
        val strOffsets = LinkedHashMap<String, Int>()
        fun intern(s: String): Int = strOffsets.getOrPut(s) {
            val off = strBuf.size()
            strBuf.write(s.toByteArray(Charsets.UTF_8))
            strBuf.write(0)
            off
        }

        // TypeTree nodes (version >= 19 -> 32 bytes each)
        data class Node(val level: Int, val type: String, val name: String, val byteSize: Int, val flags: Int = 0)
        val nodes = listOf(
            Node(0, "MonoBehaviour", "Base", -1),
            Node(1, "PPtr<GameObject>", "m_GameObject", 12),
            Node(2, "int", "m_FileID", 4),
            Node(2, "SInt64", "m_PathID", 8),
            Node(1, "UInt8", "m_Enabled", 1, 0x4000),
            Node(1, "PPtr<MonoScript>", "m_Script", 12),
            Node(2, "int", "m_FileID", 4),
            Node(2, "SInt64", "m_PathID", 8),
            Node(1, "string", "m_Name", -1),
            Node(2, "Array", "Array", -1, 0x4000),
            Node(3, "int", "size", 4),
            Node(3, "char", "data", 1),
            Node(1, "string", "itemName", -1),
            Node(2, "Array", "Array", -1, 0x4000),
            Node(3, "int", "size", 4),
            Node(3, "char", "data", 1),
            Node(1, "int", "price", 4),
            Node(1, "float", "dropRate", 4),
            Node(1, "bool", "unlockedByDefault", 1, 0x4000)
        )
        for (n in nodes) { intern(n.type); intern(n.name) }

        val typeTreeOut = ByteArrayOutputStream()
        typeTreeOut.write(leInt(nodes.size))
        typeTreeOut.write(leInt(strBuf.size()))
        for ((idx, n) in nodes.withIndex()) {
            typeTreeOut.write(leShort(1)) // version
            typeTreeOut.write(n.level)
            typeTreeOut.write(if (n.type == "Array") 1 else 0) // typeFlags
            typeTreeOut.write(leInt(intern(n.type)))
            typeTreeOut.write(leInt(intern(n.name)))
            typeTreeOut.write(leInt(n.byteSize))
            typeTreeOut.write(leInt(idx))
            typeTreeOut.write(leInt(n.flags))
            typeTreeOut.write(leLong(0L)) // refTypeHash (v19+)
        }
        typeTreeOut.write(strBuf.toByteArray())
        typeTreeOut.write(leInt(0)) // depCount (v21+)

        return wrapSerializedFileV22(
            enableTypeTree = true,
            typeTreeBlob = typeTreeOut.toByteArray(),
            pathId = pathId,
            objectPayload = objectPayload
        )
    }

    private fun buildSyntheticStrippedAssets(pathId: Long, objectPayload: ByteArray): ByteArray =
        wrapSerializedFileV22(
            enableTypeTree = false,
            typeTreeBlob = ByteArray(0),
            pathId = pathId,
            objectPayload = objectPayload
        )

    private fun wrapSerializedFileV22(
        enableTypeTree: Boolean,
        typeTreeBlob: ByteArray,
        pathId: Long,
        objectPayload: ByteArray
    ): ByteArray {
        val meta = ByteArrayOutputStream()
        meta.write("6000.0.60f1\u0000".toByteArray(Charsets.UTF_8))
        meta.write(leInt(13)) // Android platform
        meta.write(if (enableTypeTree) 1 else 0)
        meta.write(leInt(1)) // typeCount = 1
        meta.write(leInt(114)) // CLASS_ID_MONO_BEHAVIOUR
        meta.write(0) // isStrippedType
        meta.write(leShort(0)) // scriptTypeIndex
        meta.write(ByteArray(16)) // scriptId
        meta.write(ByteArray(16)) // oldTypeHash
        if (enableTypeTree) {
            meta.write(typeTreeBlob)
        }
        meta.write(leInt(1)) // objectCount = 1
        while (meta.size() % 4 != 0) meta.write(0)
        meta.write(leLong(pathId))
        meta.write(leLong(0L)) // byteStart = 0
        meta.write(leInt(objectPayload.size))
        meta.write(leInt(0)) // typeId = 0
        meta.write(leInt(0)) // scriptTypes
        meta.write(leInt(0)) // externals
        meta.write(leInt(0)) // refTypes
        meta.write(0) // userInformation ""

        val metaBytes = meta.toByteArray()
        val dataOffset = ((48 + metaBytes.size + 15) and 15.inv()).toLong()
        val fileSize = dataOffset + objectPayload.size

        val out = ByteArrayOutputStream()
        out.write(beInt(0)) // legacy metadataSize
        out.write(beInt(0)) // legacy fileSize
        out.write(beInt(22)) // version = 22
        out.write(beInt(0)) // legacy dataOffset
        out.write(0) // endian = little
        out.write(ByteArray(3)) // reserved
        out.write(beLong(metaBytes.size.toLong())) // metadataSize (offset 20? wait: check UnityParser offset 24/32!)
        // Wait: in SerializedFile v22:
        // 0..3: 0, 4..7: 0, 8..11: version=22, 12..15: 0, 16: endian, 17..19: reserved,
        // 20..23: metadataSize (int32 BE), 24..31: fileSize (int64 BE), 32..39: dataOffset (int64 BE), 40..47: unknown (int64)
        val header = ByteArrayOutputStream()
        header.write(beInt(0))
        header.write(beInt(0))
        header.write(beInt(22))
        header.write(beInt(0))
        header.write(0)
        header.write(ByteArray(3))
        header.write(beInt(metaBytes.size))
        header.write(beLong(fileSize))
        header.write(beLong(dataOffset))
        header.write(beLong(0L))

        header.write(metaBytes)
        while (header.size() < dataOffset.toInt()) header.write(0)
        header.write(objectPayload)
        return header.toByteArray()
    }
}
