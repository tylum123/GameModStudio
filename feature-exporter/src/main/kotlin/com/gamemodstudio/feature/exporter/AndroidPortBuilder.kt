package com.gamemodstudio.feature.exporter

import com.gamemodstudio.core.model.GameEngine
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * On-device PC-to-Android standalone APK Port Builder.
 *
 * Uses template APK packaging + [BinaryAxmlPatcher] + [ApkRepackSigner] so users can port
 * compatible PC games directly into standalone installable Android APKs right on their phone:
 * - Built-in `:port-shell` WebView/WASM template: RPG Maker MV/MZ, HTML5/NW.js/Tyrano/Twine,
 *   WOLF RPG (with BYO `woditor.wasm`), RPG Maker 2000/2003 (with BYO `easyrpg-player.wasm`).
 * - BYO official native templates: Godot 3/4 (`.pck` or embedded inside `.exe`), Ren'Py 7/8 (`game/`).
 */
class AndroidPortBuilder(
    private val apkSigner: ApkRepackSigner = ApkRepackSigner()
) {

    enum class PortProfile(
        val label: String,
        val requiresByoTemplateApk: Boolean,
        val requiresByoWasmRuntime: Boolean
    ) {
        RPG_MAKER_MV_MZ("RPG Maker MV / MZ → APK độc lập (WebView Shell)", false, false),
        WOLF_RPG_WASM("WOLF RPG → APK độc lập (BYO woditor.wasm)", false, true),
        HTML5_NWJS("HTML5 / NW.js / Tyrano / Twine → APK độc lập", false, false),
        EASYRPG_WASM("RPG Maker 2000/2003 → APK độc lập (BYO EasyRPG WASM)", false, true),
        GODOT_PCK_NATIVE("Godot 3/4 PC (.pck/.exe) → APK Native (BYO Godot Template)", true, false),
        RENPY_NATIVE("Ren'Py 7/8 PC (game/) → APK Native (BYO Ren'Py Template)", true, false)
    }

    data class PortRequest(
        val profile: PortProfile,
        val sourceGameDir: File,
        val templateApkFile: File,
        val outputApkFile: File,
        val keystoreFile: File,
        val appLabel: String,
        val packageName: String = BinaryAxmlPatcher.buildSafePackageName(appLabel),
        val orientation: String = "landscape",
        val showGamepad: Boolean = true,
        val enableNwShim: Boolean = true,
        val byoRuntimeDir: File? = null
    )

    data class PortBuildResult(
        val outputApk: File,
        val packageName: String,
        val appLabel: String,
        val profile: PortProfile,
        val signatureVerified: Boolean
    )

    companion object {
        const val SHELL_DEFAULT_PACKAGE = "com.gamemodstudio.portshell"
        const val SHELL_DEFAULT_LABEL = "GMS Port Shell"
        private val GDPC_MAGIC = byteArrayOf('G'.code.toByte(), 'D'.code.toByte(), 'P'.code.toByte(), 'C'.code.toByte())
        private val packageCandidateRegex = Regex("""^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){1,5}$""")

        fun suggestProfile(engine: GameEngine, workspaceDir: File): PortProfile = when (engine) {
            GameEngine.RPG_MAKER_MV, GameEngine.RPG_MAKER_MZ -> PortProfile.RPG_MAKER_MV_MZ
            GameEngine.WOLF_RPG -> PortProfile.WOLF_RPG_WASM
            GameEngine.GODOT -> PortProfile.GODOT_PCK_NATIVE
            GameEngine.RENPY -> PortProfile.RENPY_NATIVE
            else -> {
                val hasRpg2k = File(workspaceDir, "RPG_RT.ldb").isFile || File(workspaceDir, "RPG_RT.exe").isFile
                if (hasRpg2k) PortProfile.EASYRPG_WASM else PortProfile.HTML5_NWJS
            }
        }

        /**
         * Extracts an embedded Godot `.pck` archive appended to a self-contained Windows/Linux Godot `.exe`.
         * Godot self-contained executables terminate with: `[pck bytes][pckSize: uint64 LE]["GDPC"]`.
         */
        fun extractEmbeddedGodotPckFromExe(exeFile: File, outputPck: File): Boolean {
            if (!exeFile.isFile || exeFile.length() < 32L) return false
            return runCatching {
                RandomAccessFile(exeFile, "r").use { raf ->
                    val totalLen = raf.length()
                    val footer = ByteArray(12)
                    raf.seek(totalLen - 12L)
                    raf.readFully(footer)
                    if (!footer.copyOfRange(8, 12).contentEquals(GDPC_MAGIC)) {
                        return@use false
                    }
                    val pckSize = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
                    val pckStart = totalLen - 12L - pckSize
                    if (pckSize <= 16L || pckStart < 0L) return@use false

                    val headerMagic = ByteArray(4)
                    raf.seek(pckStart)
                    raf.readFully(headerMagic)
                    if (!headerMagic.contentEquals(GDPC_MAGIC)) return@use false

                    outputPck.parentFile?.mkdirs()
                    raf.seek(pckStart)
                    outputPck.outputStream().buffered().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var remaining = pckSize
                        while (remaining > 0L) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = raf.read(buf, 0, toRead)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            remaining -= n.toLong()
                        }
                    }
                    outputPck.isFile && outputPck.length() == pckSize
                }
            }.getOrDefault(false)
        }
    }

    fun buildStandaloneApk(request: PortRequest): PortBuildResult {
        require(request.sourceGameDir.isDirectory) {
            "Không tìm thấy thư mục game nguồn: ${request.sourceGameDir.path}"
        }
        require(request.templateApkFile.isFile) {
            "Không tìm thấy gói APK Template: ${request.templateApkFile.name}"
        }

        val workRoot = File(request.outputApkFile.parentFile ?: File("."), ".gms_port_${System.currentTimeMillis()}")
        val unpackedDir = File(workRoot, "unpacked").apply { mkdirs() }
        val unsignedApk = File(workRoot, "unsigned.apk")

        try {
            // 1. Unpack Template APK and record STORED entries
            val storedEntries = unpackApkKeepingStoredManifest(request.templateApkFile, unpackedDir)

            // 2. Inject PC game payload according to profile
            val assetsDir = File(unpackedDir, "assets").apply { mkdirs() }
            when (request.profile) {
                PortProfile.RPG_MAKER_MV_MZ -> {
                    val webRoot = resolveRpgMakerWebRoot(request.sourceGameDir)
                    val targetGameDir = File(assetsDir, "game")
                    copyGameTreeExcludingPcBinaries(webRoot, targetGameDir)
                    writeShellConfig(assetsDir, "index.html", request)
                }

                PortProfile.HTML5_NWJS -> {
                    val targetGameDir = File(assetsDir, "game")
                    copyGameTreeExcludingPcBinaries(request.sourceGameDir, targetGameDir)
                    val entryHtml = detectEntryHtml(targetGameDir)
                    writeShellConfig(assetsDir, entryHtml, request)
                }

                PortProfile.WOLF_RPG_WASM, PortProfile.EASYRPG_WASM -> {
                    val runtimeDir = request.byoRuntimeDir
                    require(runtimeDir != null && runtimeDir.isDirectory) {
                        "Profile ${request.profile.label} yêu cầu nạp trước gói WASM Runtime (BYO)."
                    }
                    val targetGameDir = File(assetsDir, "game").apply { mkdirs() }
                    copyGameTreeExcludingPcBinaries(runtimeDir, targetGameDir)
                    copyGameTreeExcludingPcBinaries(request.sourceGameDir, targetGameDir)
                    val entryHtml = detectEntryHtml(targetGameDir)
                    writeShellConfig(assetsDir, entryHtml, request)
                }

                PortProfile.GODOT_PCK_NATIVE -> {
                    val targetPck = File(assetsDir, "main.pck")
                    val standalonePck = request.sourceGameDir.walkTopDown().maxDepth(2)
                        .firstOrNull { it.isFile && it.extension.equals("pck", ignoreCase = true) }
                    if (standalonePck != null) {
                        standalonePck.copyTo(targetPck, overwrite = true)
                    } else {
                        val candidateExe = request.sourceGameDir.listFiles { f ->
                            f.isFile && f.extension.equals("exe", ignoreCase = true)
                        }.orEmpty().sortedByDescending { it.length() }.firstOrNull()
                        val extracted = candidateExe != null && extractEmbeddedGodotPckFromExe(candidateExe, targetPck)
                        require(extracted) {
                            "Không tìm thấy file .pck hoặc khối GDPC nhúng trong file .exe của game Godot."
                        }
                    }
                    storedEntries += "assets/main.pck"
                }

                PortProfile.RENPY_NATIVE -> {
                    val renpyGameDir = File(request.sourceGameDir, "game").takeIf { it.isDirectory }
                        ?: request.sourceGameDir
                    val targetXGame = File(assetsDir, "x-game")
                    copyGameTreeExcludingPcBinaries(renpyGameDir, targetXGame)
                }
            }

            // Persist updated STORED entries list for ApkRepackSigner
            File(unpackedDir, ".gms_stored_entries.txt").writeText(
                storedEntries.distinct().joinToString("\n"),
                Charsets.UTF_8
            )

            // 3. Patch AndroidManifest.xml (unique package name + Vietnamese app label)
            val manifestFile = File(unpackedDir, "AndroidManifest.xml")
            require(manifestFile.isFile) { "Template APK thiếu AndroidManifest.xml." }
            val origAxml = manifestFile.readBytes()
            val (detectedPkg, detectedLabel) = detectTemplatePackageAndLabel(origAxml, request.profile)
            val patchedAxml = BinaryAxmlPatcher.patchManifest(
                axmlBytes = origAxml,
                oldPackage = detectedPkg,
                newPackage = request.packageName,
                oldLabel = detectedLabel,
                newLabel = request.appLabel.trim().ifBlank { "GameModStudio Port" },
                replaceAllPackagePrefix = false
            )
            manifestFile.writeBytes(patchedAxml)

            // 4. Repack aligned APK + Sign v1/v2/v3 + Verify signature
            request.outputApkFile.parentFile?.mkdirs()
            apkSigner.repackDirectoryToAlignedApk(unpackedDir, unsignedApk)
            apkSigner.ensureOrCreateLocalKeystore(request.keystoreFile)
            apkSigner.signApk(
                inputApk = unsignedApk,
                outputApk = request.outputApkFile,
                keystoreFile = request.keystoreFile,
                storePassword = ApkRepackSigner.DEFAULT_PASS,
                keyAlias = ApkRepackSigner.DEFAULT_ALIAS,
                keyPassword = ApkRepackSigner.DEFAULT_PASS
            )
            val verification = apkSigner.verifyApk(request.outputApkFile)
            check(verification.verified) {
                "Ký APK port thất bại: ${verification.errors.joinToString("; ")}"
            }

            return PortBuildResult(
                outputApk = request.outputApkFile,
                packageName = request.packageName,
                appLabel = request.appLabel,
                profile = request.profile,
                signatureVerified = verification.verified
            )
        } finally {
            workRoot.deleteRecursively()
        }
    }

    private fun unpackApkKeepingStoredManifest(templateApk: File, destDir: File): MutableList<String> {
        val stored = mutableListOf<String>()
        val canonicalDest = destDir.canonicalPath
        ZipFile(templateApk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("META-INF/", ignoreCase = true) &&
                    (name.endsWith(".SF", true) || name.endsWith(".RSA", true) ||
                        name.endsWith(".DSA", true) || name.endsWith(".EC", true) ||
                        name.equals("META-INF/MANIFEST.MF", true))
                ) {
                    continue
                }
                val outFile = File(destDir, name).canonicalFile
                if (!outFile.path.startsWith(canonicalDest)) continue
                outFile.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    outFile.outputStream().use { out -> input.copyTo(out) }
                }
                if (entry.method == ZipEntry.STORED) {
                    stored += name
                }
            }
        }
        return stored
    }

    private fun resolveRpgMakerWebRoot(sourceDir: File): File {
        val www = File(sourceDir, "www")
        return if (www.isDirectory && File(www, "index.html").isFile) www else sourceDir
    }

    private fun detectEntryHtml(gameDir: File): String {
        if (File(gameDir, "index.html").isFile) return "index.html"
        val firstHtml = gameDir.walkTopDown().maxDepth(2)
            .firstOrNull { it.isFile && it.extension.equals("html", ignoreCase = true) }
        return firstHtml?.relativeTo(gameDir)?.path?.replace('\\', '/') ?: "index.html"
    }

    private fun copyGameTreeExcludingPcBinaries(srcDir: File, dstDir: File) {
        val skippedExts = setOf("exe", "dll", "pdb", "dylib", "appimage", "msi", "bat", "cmd", "sh")
        val skippedDirs = setOf("locales", "swiftshader", "lib", "renpy", "__pycache__")
        dstDir.mkdirs()
        srcDir.walkTopDown().forEach { src ->
            val rel = src.relativeTo(srcDir).path.replace('\\', '/')
            if (rel.isEmpty()) return@forEach
            val firstSegment = rel.substringBefore('/').lowercase()
            if (src.isDirectory) {
                if (firstSegment !in skippedDirs) {
                    File(dstDir, rel).mkdirs()
                }
                return@forEach
            }
            if (firstSegment in skippedDirs) return@forEach
            if (src.extension.lowercase() in skippedExts) return@forEach
            val target = File(dstDir, rel)
            target.parentFile?.mkdirs()
            src.copyTo(target, overwrite = true)
        }
    }

    private fun writeShellConfig(assetsDir: File, entryHtml: String, request: PortRequest) {
        val safeEntry = entryHtml.replace("\\", "/").replace("\"", "")
        val safeOrient = request.orientation.lowercase().takeIf { it in setOf("landscape", "portrait", "sensor") } ?: "landscape"
        val jsonText = """{"entryHtml":"$safeEntry","orientation":"$safeOrient","showGamepad":${request.showGamepad},"enableNwShim":${request.enableNwShim}}"""
        File(assetsDir, "gms_port_config.json").writeText(jsonText, Charsets.UTF_8)
    }

    private fun detectTemplatePackageAndLabel(axmlBytes: ByteArray, profile: PortProfile): Pair<String?, String?> {
        val strings = runCatching { BinaryAxmlPatcher.readStrings(axmlBytes) }.getOrDefault(emptyList())
        if (!profile.requiresByoTemplateApk) {
            return SHELL_DEFAULT_PACKAGE to SHELL_DEFAULT_LABEL
        }
        val knownPkg = strings.firstOrNull { it == "com.godot.game" || it.startsWith("org.renpy.") }
            ?: strings.firstOrNull { s ->
                packageCandidateRegex.matches(s) &&
                    !s.startsWith("android.") &&
                    !s.startsWith("androidx.") &&
                    !s.startsWith("com.android.")
            }
        val knownLabel = strings.firstOrNull { it == "Godot Game" || it == "Godot" || it == "Ren'Py" || it == SHELL_DEFAULT_LABEL }
        return knownPkg to knownLabel
    }
}
