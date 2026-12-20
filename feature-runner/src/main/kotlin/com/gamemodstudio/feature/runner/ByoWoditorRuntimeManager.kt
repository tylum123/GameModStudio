package com.gamemodstudio.feature.runner

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Bring-Your-Own (BYO) Browser Woditor Runtime manager.
 * Keeps proprietary `woditor.wasm` assets completely out of the repository/APK
 * while validating and hosting user-supplied Browser Woditor bundles locally.
 */
class ByoWoditorRuntimeManager(private val runtimesRootDir: File) {

    val runtimeDir: File
        get() = File(runtimesRootDir, "browser-woditor")

    fun isRuntimeInstalled(): Boolean {
        if (!runtimeDir.isDirectory) return false
        val hasWasm = runtimeDir.walkTopDown().any { it.isFile && it.extension.equals("wasm", ignoreCase = true) }
        val hasHtml = runtimeDir.walkTopDown().any { it.isFile && it.name.equals("index.html", ignoreCase = true) }
        return hasWasm && hasHtml
    }

    fun resolveServeRoot(): File? {
        if (!isRuntimeInstalled()) return null
        val indexFile = runtimeDir.walkTopDown()
            .firstOrNull { it.isFile && it.name.equals("index.html", ignoreCase = true) }
        return indexFile?.parentFile ?: runtimeDir
    }

    fun importRuntimeZip(zipStream: InputStream): Result<File> = runCatching {
        if (runtimeDir.exists()) runtimeDir.deleteRecursively()
        runtimeDir.mkdirs()
        val canonicalRoot = runtimeDir.canonicalPath
        ZipInputStream(zipStream.buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val dest = File(runtimeDir, entry.name).canonicalFile
                if (!dest.path.startsWith(canonicalRoot)) {
                    throw SecurityException("Zip Slip blocked: ${entry.name}")
                }
                if (entry.isDirectory) {
                    dest.mkdirs()
                } else {
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { out -> zis.copyTo(out) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        val serveRoot = resolveServeRoot()
            ?: error("Gói ZIP không chứa đủ index.html và file .wasm của Browser Woditor.")
        serveRoot
    }
}
