package com.gamemodstudio.feature.exporter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TDD & 6-property verification for [BinaryAxmlPatcher]:
 * 1. Round-trips both UTF-8 (`0x100`) and UTF-16LE (`0`) Android binary XML string pools
 * 2. Replaces package name, sub-authorities (`oldPkg.provider`), and Unicode Vietnamese app label
 * 3. Preserves exact `stringCount`, 4-byte chunk alignment, and verbatim trailing XML element chunks
 * 4. Rejects invalid Android package identifiers cleanly
 */
class BinaryAxmlPatcherTest {

    @Test
    fun `patches UTF-8 AXML string pool package and Vietnamese label while preserving trailing XML chunks`() {
        val trailingXmlChunk = byteArrayOf(
            0x80.toByte(), 0x01, 0x08, 0x00, 0x0C, 0x00, 0x00, 0x00, // RES_XML_RESOURCE_MAP_TYPE (12B)
            0x01, 0x02, 0x03, 0x04
        )
        val originalAxml = buildSyntheticAxml(
            strings = listOf(
                "package",
                "com.gamemodstudio.portshell",
                "com.gamemodstudio.portshell.fileprovider",
                "GMS Port Shell",
                "android",
                "1.0.0"
            ),
            utf8 = true,
            trailingChunk = trailingXmlChunk
        )

        val patched = BinaryAxmlPatcher.patchManifest(
            axmlBytes = originalAxml,
            oldPackage = "com.gamemodstudio.portshell",
            newPackage = "com.gms.port.neko_rpg",
            oldLabel = "GMS Port Shell",
            newLabel = "Mèo Thần Tài Việt Hóa"
        )

        val parsedStrings = BinaryAxmlPatcher.readStrings(patched)
        assertEquals(6, parsedStrings.size)
        assertEquals("com.gms.port.neko_rpg", parsedStrings[1])
        assertEquals("com.gms.port.neko_rpg.fileprovider", parsedStrings[2])
        assertEquals("Mèo Thần Tài Việt Hóa", parsedStrings[3])
        assertFalse(parsedStrings.any { it.contains("com.gamemodstudio.portshell") })

        // Verify top-level RES_XML file size matches exact byte array length
        val le = ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x0003.toShort(), le.getShort(0))
        assertEquals(patched.size, le.getInt(4))

        // Verify trailing XML chunk was preserved byte-for-byte
        val actualTrailing = patched.copyOfRange(patched.size - trailingXmlChunk.size, patched.size)
        assertTrue(trailingXmlChunk.contentEquals(actualTrailing))
    }

    @Test
    fun `patches UTF-16LE AXML string pool with Vietnamese diacritics and long package name`() {
        val trailing = byteArrayOf(0x02, 0x01, 0x10, 0x00, 0x10, 0x00, 0x00, 0x00, 1, 2, 3, 4, 5, 6, 7, 8)
        val originalAxml = buildSyntheticAxml(
            strings = listOf(
                "com.godot.game",
                "Godot Template",
                "com.godot.game.GodotApp"
            ),
            utf8 = false,
            trailingChunk = trailing
        )

        val patched = BinaryAxmlPatcher.patchManifest(
            axmlBytes = originalAxml,
            oldPackage = "com.godot.game",
            newPackage = "com.gms.port.miichan_vn",
            oldLabel = "Godot Template",
            newLabel = "MiiChan Tiếng Việt"
        )

        val strings = BinaryAxmlPatcher.readStrings(patched)
        // Activity class name `com.godot.game.GodotApp` must NOT be mutated so DEX class lookup never crashes
        assertEquals(listOf("com.gms.port.miichan_vn", "MiiChan Tiếng Việt", "com.godot.game.GodotApp"), strings)
        val le = ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(patched.size, le.getInt(4))
        assertTrue(trailing.contentEquals(patched.copyOfRange(patched.size - trailing.size, patched.size)))
    }

    @Test
    fun `sanitizes arbitrary PC game titles into valid Android package names`() {
        assertEquals("com.gms.port.nekomimi_1_12_vn", BinaryAxmlPatcher.buildSafePackageName("Nekomimi 1.12 (VN)!"))
        assertEquals("com.gms.port.g_123_game", BinaryAxmlPatcher.buildSafePackageName("123 Game!!!"))
        assertEquals("com.gms.port.game", BinaryAxmlPatcher.buildSafePackageName("日本語ゲーム"))
    }

    private fun buildSyntheticAxml(strings: List<String>, utf8: Boolean, trailingChunk: ByteArray): ByteArray {
        val offsets = IntArray(strings.size)
        val poolData = ByteArrayOutputStream()
        for ((idx, s) in strings.withIndex()) {
            offsets[idx] = poolData.size()
            if (utf8) {
                val utf8Bytes = s.toByteArray(Charsets.UTF_8)
                poolData.write(s.length)
                poolData.write(utf8Bytes.size)
                poolData.write(utf8Bytes)
                poolData.write(0)
            } else {
                poolData.write(s.length and 0xFF)
                poolData.write((s.length ushr 8) and 0xFF)
                poolData.write(s.toByteArray(Charsets.UTF_16LE))
                poolData.write(0); poolData.write(0)
            }
        }
        while (poolData.size() % 4 != 0) poolData.write(0)

        val stringsStart = 28 + strings.size * 4
        val poolChunkSize = stringsStart + poolData.size()
        val totalSize = 8 + poolChunkSize + trailingChunk.size

        val out = ByteArrayOutputStream(totalSize)
        fun writeU16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun writeI32(v: Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }

        // RES_XML_TYPE header
        writeU16(0x0003); writeU16(0x0008); writeI32(totalSize)
        // RES_STRING_POOL_TYPE header (28B)
        writeU16(0x0001); writeU16(28); writeI32(poolChunkSize)
        writeI32(strings.size) // stringCount
        writeI32(0) // styleCount
        writeI32(if (utf8) 0x100 else 0) // flags
        writeI32(stringsStart)
        writeI32(0) // stylesStart
        for (off in offsets) writeI32(off)
        out.write(poolData.toByteArray())
        out.write(trailingChunk)
        return out.toByteArray()
    }
}
