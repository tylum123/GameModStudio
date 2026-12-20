package com.gamemodstudio.core.parser

import com.github.luben.zstd.Zstd

/**
 * Defensive Zstandard codec wrapper used by Godot 4 `.gdc` bytecode decoding.
 * Backed by `com.github.luben:zstd-jni` (JVM JAR in tests, `@aar` with Android `.so` ABIs in `:app`).
 */
object ZstdCodec {
    fun decompress(compressed: ByteArray, expectedSize: Int): ByteArray? {
        if (compressed.isEmpty() || expectedSize <= 0 || expectedSize > 32 * 1024 * 1024) return null
        return runCatching {
            val out = ByteArray(expectedSize)
            val written = Zstd.decompressByteArray(out, 0, expectedSize, compressed, 0, compressed.size)
            if (Zstd.isError(written)) null
            else if (written.toInt() == expectedSize) out
            else out.copyOf(written.toInt().coerceIn(0, expectedSize))
        }.getOrNull()
    }

    fun compress(raw: ByteArray, level: Int = 3): ByteArray? {
        if (raw.isEmpty()) return null
        return runCatching {
            Zstd.compress(raw, level)
        }.getOrNull()
    }
}
