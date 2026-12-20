package com.gamemodstudio.feature.exporter

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin Android Binary XML (`AndroidManifest.xml` AXML) string-pool patcher.
 *
 * Safely updates `package`, provider authorities (e.g. `.fileprovider`, `.androidx-startup`),
 * and literal `android:label` (including full Unicode Vietnamese titles) while preserving
 * `stringCount`, string indices, resource IDs, and all trailing XML element chunks verbatim.
 */
object BinaryAxmlPatcher {

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val UTF8_FLAG = 0x00000100

    private val validPackageRegex = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$""")
    private val safeAuthoritySuffixes = listOf(
        ".fileprovider",
        ".provider",
        ".androidx-startup",
        ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        ".permission"
    )

    fun buildSafePackageName(gameTitle: String, prefix: String = "com.gms.port"): String {
        val raw = gameTitle.lowercase()
            .replace(Regex("""[^a-z0-9]+"""), "_")
            .trim('_')
            .take(28)
            .trimEnd('_')
        val segment = when {
            raw.isEmpty() -> "game"
            raw.first().isDigit() -> "g_$raw"
            else -> raw
        }
        return "$prefix.$segment"
    }

    fun readStrings(axmlBytes: ByteArray): List<String> {
        val parsed = parseStringPool(axmlBytes)
        return parsed.strings
    }

    /**
     * Patches the string pool of a compiled Android Binary XML manifest.
     *
     * @param replaceAllPackagePrefix if true, replaces any string starting with `"$oldPackage."`
     *   (useful only when activity classes are in a different package or caller explicitly requests it).
     *   Default false replaces ONLY exact `oldPackage` plus safe provider/permission authorities so
     *   Activity class names inside `classes.dex` are never broken.
     */
    fun patchManifest(
        axmlBytes: ByteArray,
        oldPackage: String?,
        newPackage: String?,
        oldLabel: String? = null,
        newLabel: String? = null,
        replaceAllPackagePrefix: Boolean = false
    ): ByteArray {
        if (!newPackage.isNullOrBlank()) {
            require(validPackageRegex.matches(newPackage)) {
                "Tên gói Android không hợp lệ: $newPackage"
            }
        }
        val pool = parseStringPool(axmlBytes)
        val updatedStrings = pool.strings.map { s ->
            var out = s
            if (!oldPackage.isNullOrBlank() && !newPackage.isNullOrBlank()) {
                when {
                    out == oldPackage -> out = newPackage
                    out.startsWith("$oldPackage.") -> {
                        val suffix = out.removePrefix(oldPackage)
                        val isAuthority = safeAuthoritySuffixes.any { suffix.startsWith(it, ignoreCase = true) }
                        if (replaceAllPackagePrefix || isAuthority) {
                            out = "$newPackage$suffix"
                        }
                    }
                }
            }
            if (!oldLabel.isNullOrBlank() && !newLabel.isNullOrBlank() && out == oldLabel) {
                out = newLabel
            }
            out
        }
        return rebuildAxmlWithNewStrings(axmlBytes, pool, updatedStrings)
    }

    private data class ParsedStringPool(
        val poolStart: Int,
        val poolHeaderSize: Int,
        val poolChunkSize: Int,
        val stringCount: Int,
        val styleCount: Int,
        val flags: Int,
        val stringsStart: Int,
        val stylesStart: Int,
        val strings: List<String>,
        val styleOffsetsAndData: ByteArray
    )

    private fun parseStringPool(axmlBytes: ByteArray): ParsedStringPool {
        require(axmlBytes.size >= 36) { "AndroidManifest.xml quá nhỏ hoặc không hợp lệ." }
        val buf = ByteBuffer.wrap(axmlBytes).order(ByteOrder.LITTLE_ENDIAN)
        val xmlType = buf.getShort(0).toInt() and 0xFFFF
        val xmlHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        require(xmlType == RES_XML_TYPE && xmlHeaderSize >= 8) {
            "Không phải Android Binary XML (AXML) hợp lệ (type=0x${xmlType.toString(16)})."
        }

        val poolStart = xmlHeaderSize
        val poolType = buf.getShort(poolStart).toInt() and 0xFFFF
        val poolHeaderSize = buf.getShort(poolStart + 2).toInt() and 0xFFFF
        val poolChunkSize = buf.getInt(poolStart + 4)
        require(poolType == RES_STRING_POOL_TYPE && poolStart + poolChunkSize <= axmlBytes.size) {
            "Thiếu khối RES_STRING_POOL_TYPE trong AndroidManifest.xml."
        }

        val stringCount = buf.getInt(poolStart + 8)
        val styleCount = buf.getInt(poolStart + 12)
        val flags = buf.getInt(poolStart + 16)
        val stringsStart = buf.getInt(poolStart + 20)
        val stylesStart = buf.getInt(poolStart + 24)
        val isUtf8 = (flags and UTF8_FLAG) != 0

        val offsetsBase = poolStart + poolHeaderSize
        val absStringsBase = poolStart + stringsStart
        val absPoolEnd = poolStart + poolChunkSize
        val strings = ArrayList<String>(stringCount)

        for (i in 0 until stringCount) {
            val relOff = buf.getInt(offsetsBase + i * 4)
            var p = absStringsBase + relOff
            require(p in absStringsBase until absPoolEnd) { "Offset chuỗi AXML vượt biên tại index=$i" }
            if (isUtf8) {
                // Skip UTF-16 char length varint (1 or 2 bytes)
                val c0 = axmlBytes[p++].toInt() and 0xFF
                if ((c0 and 0x80) != 0) p++
                // Read UTF-8 byte length varint (1 or 2 bytes)
                val b0 = axmlBytes[p++].toInt() and 0xFF
                val byteLen = if ((b0 and 0x80) != 0) {
                    val b1 = axmlBytes[p++].toInt() and 0xFF
                    ((b0 and 0x7F) shl 8) or b1
                } else {
                    b0
                }
                require(p + byteLen <= absPoolEnd) { "Chuỗi UTF-8 AXML vượt biên tại index=$i" }
                strings += String(axmlBytes, p, byteLen, Charsets.UTF_8)
            } else {
                val u0 = buf.getShort(p).toInt() and 0xFFFF
                p += 2
                val charLen = if ((u0 and 0x8000) != 0) {
                    val u1 = buf.getShort(p).toInt() and 0xFFFF
                    p += 2
                    ((u0 and 0x7FFF) shl 16) or u1
                } else {
                    u0
                }
                val byteLen = charLen * 2
                require(p + byteLen <= absPoolEnd) { "Chuỗi UTF-16LE AXML vượt biên tại index=$i" }
                strings += String(axmlBytes, p, byteLen, Charsets.UTF_16LE)
            }
        }

        val stylesData = if (styleCount > 0 && stylesStart > 0 && poolStart + stylesStart < absPoolEnd) {
            axmlBytes.copyOfRange(poolStart + stylesStart, absPoolEnd)
        } else {
            ByteArray(0)
        }

        return ParsedStringPool(
            poolStart = poolStart,
            poolHeaderSize = poolHeaderSize,
            poolChunkSize = poolChunkSize,
            stringCount = stringCount,
            styleCount = styleCount,
            flags = flags,
            stringsStart = stringsStart,
            stylesStart = stylesStart,
            strings = strings,
            styleOffsetsAndData = stylesData
        )
    }

    private fun rebuildAxmlWithNewStrings(
        originalAxml: ByteArray,
        pool: ParsedStringPool,
        newStrings: List<String>
    ): ByteArray {
        val isUtf8 = (pool.flags and UTF8_FLAG) != 0
        val newOffsets = IntArray(newStrings.size)
        val stringDataOut = ByteArrayOutputStream()

        for ((idx, str) in newStrings.withIndex()) {
            newOffsets[idx] = stringDataOut.size()
            if (isUtf8) {
                val utf8Bytes = str.toByteArray(Charsets.UTF_8)
                writeUtf8Len(stringDataOut, str.length)
                writeUtf8Len(stringDataOut, utf8Bytes.size)
                stringDataOut.write(utf8Bytes)
                stringDataOut.write(0)
            } else {
                writeUtf16Len(stringDataOut, str.length)
                stringDataOut.write(str.toByteArray(Charsets.UTF_16LE))
                stringDataOut.write(0)
                stringDataOut.write(0)
            }
        }
        while (stringDataOut.size() % 4 != 0) stringDataOut.write(0)
        val newStringData = stringDataOut.toByteArray()

        // Preserve original style offset array (if any) right after string offset array
        val origStyleOffsetsLen = pool.styleCount * 4
        val origStyleOffsetsStart = pool.poolStart + pool.poolHeaderSize + pool.stringCount * 4
        val styleOffsetsBytes = if (origStyleOffsetsLen > 0 && origStyleOffsetsStart + origStyleOffsetsLen <= originalAxml.size) {
            originalAxml.copyOfRange(origStyleOffsetsStart, origStyleOffsetsStart + origStyleOffsetsLen)
        } else {
            ByteArray(0)
        }

        val newStringsStart = pool.poolHeaderSize + newStrings.size * 4 + styleOffsetsBytes.size
        val newStylesStart = if (pool.styleCount > 0 && pool.styleOffsetsAndData.isNotEmpty()) {
            newStringsStart + newStringData.size
        } else {
            0
        }
        val newPoolChunkSize = newStringsStart + newStringData.size + pool.styleOffsetsAndData.size
        val trailingStart = pool.poolStart + pool.poolChunkSize
        val trailingBytes = originalAxml.copyOfRange(trailingStart, originalAxml.size)
        val newTotalSize = pool.poolStart + newPoolChunkSize + trailingBytes.size

        val out = ByteArrayOutputStream(newTotalSize)
        fun writeU16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun writeI32(v: Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }

        // RES_XML header
        writeU16(RES_XML_TYPE)
        writeU16(pool.poolStart)
        writeI32(newTotalSize)
        if (pool.poolStart > 8) {
            out.write(originalAxml.copyOfRange(8, pool.poolStart))
        }

        // RES_STRING_POOL header
        writeU16(RES_STRING_POOL_TYPE)
        writeU16(pool.poolHeaderSize)
        writeI32(newPoolChunkSize)
        writeI32(newStrings.size)
        writeI32(pool.styleCount)
        // Clear SORTED_FLAG (0x01) because replacing strings may alter lexicographical order
        writeI32(pool.flags and 1.inv())
        writeI32(newStringsStart)
        writeI32(newStylesStart)
        if (pool.poolHeaderSize > 28) {
            out.write(originalAxml.copyOfRange(pool.poolStart + 28, pool.poolStart + pool.poolHeaderSize))
        }

        for (off in newOffsets) writeI32(off)
        out.write(styleOffsetsBytes)
        out.write(newStringData)
        out.write(pool.styleOffsetsAndData)
        out.write(trailingBytes)
        return out.toByteArray()
    }

    private fun writeUtf8Len(out: ByteArrayOutputStream, len: Int) {
        if (len >= 0x80) {
            out.write(((len ushr 8) and 0x7F) or 0x80)
            out.write(len and 0xFF)
        } else {
            out.write(len)
        }
    }

    private fun writeUtf16Len(out: ByteArrayOutputStream, len: Int) {
        if (len >= 0x8000) {
            val high = ((len ushr 16) and 0x7FFF) or 0x8000
            val low = len and 0xFFFF
            out.write(high and 0xFF); out.write((high ushr 8) and 0xFF)
            out.write(low and 0xFF); out.write((low ushr 8) and 0xFF)
        } else {
            out.write(len and 0xFF); out.write((len ushr 8) and 0xFF)
        }
    }
}
