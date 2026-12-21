package com.gamemodstudio.app.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import rikka.shizuku.Shizuku
import java.io.File

/**
 * Non-root Android/data Save Bridge powered by Shizuku (with graceful direct/SAF fallback)
 * and automatic one-time `.gms.orig` original save backups before any write.
 */
class ShizukuSaveBridge(private val context: Context) {

    enum class ShizukuStatus(val label: String) {
        NOT_INSTALLED("Chưa cài Shizuku (vẫn mở Save thủ công bằng nút chọn file)"),
        NOT_RUNNING("Shizuku chưa chạy (hãy mở app Shizuku và bấm Start)"),
        PERMISSION_REQUIRED("Shizuku đang chạy — bấm để cấp quyền đọc Android/data"),
        READY("Shizuku sẵn sàng — truy cập trực tiếp Android/data không cần Root")
    }

    data class DiscoveredSaveFile(
        val packageName: String,
        val displayName: String,
        val absolutePath: String,
        val sizeBytes: Long,
        val hasBackup: Boolean
    )

    data class VaultBackupSummary(
        val packageName: String,
        val fileCount: Int,
        val lastBackupEpochMs: Long
    )

    companion object {
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 11042
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private val saveExtensions = setOf(
            "json", "sav", "save", "dat", "es3", "xml", "cfg", "ini",
            "rpgsave", "rmmzsave", "db", "sqlite", "sqlite3"
        )
        private val safePackageRegex = Regex("""^[A-Za-z][A-Za-z0-9_.]*$""")
    }

    private val backupsRoot: File
        get() = File(context.filesDir, "save_backups").apply { mkdirs() }

    private val vaultRoot: File
        get() = File(context.filesDir, "save_vault").apply { mkdirs() }

    private val publicMirrorRoot: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GameModStudio_Saves")

    fun getStatus(): ShizukuStatus {
        val installed = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
        if (!installed) return ShizukuStatus.NOT_INSTALLED
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) return ShizukuStatus.NOT_RUNNING
        val granted = runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) ShizukuStatus.READY else ShizukuStatus.PERMISSION_REQUIRED
    }

    fun requestPermission(): Boolean = runCatching {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            true
        } else {
            false
        }
    }.getOrDefault(false)

    /**
     * Discovers candidate game save files inside `/sdcard/Android/data/<package>/files/`
     * (either for a targeted package or scanning top user packages when Shizuku is READY).
     */
    fun discoverAndroidDataSaves(targetPackageFilter: String? = null): List<DiscoveredSaveFile> {
        val androidDataRoot = File(Environment.getExternalStorageDirectory(), "Android/data").absolutePath
        val cleanFilter = targetPackageFilter?.trim()?.takeIf { it.isNotEmpty() }
        if (getStatus() == ShizukuStatus.READY) {
            return discoverViaShizuku(androidDataRoot, cleanFilter)
        }
        return discoverDirectFallback(File(androidDataRoot), cleanFilter)
    }

    fun readSaveBytesToTemp(savePath: String): Result<File> = runCatching {
        validateAndroidDataPath(savePath)
        val fileName = savePath.substringAfterLast('/')
        val ext = fileName.substringAfterLast('.', "dat").take(12).filter { it.isLetterOrDigit() }.ifBlank { "dat" }
        val temp = File(context.cacheDir, "shizuku_save_${System.currentTimeMillis()}.$ext")

        val direct = File(savePath)
        if (direct.isFile && direct.canRead()) {
            direct.copyTo(temp, overwrite = true)
            return@runCatching temp
        }

        check(getStatus() == ShizukuStatus.READY) {
            "Không thể đọc trực tiếp $savePath. Hãy bật Shizuku hoặc chọn file bằng SAF."
        }
        val process = invokeShizukuProcess(arrayOf("cat", savePath))
            ?: error("Shizuku không hỗ trợ chạy tiến trình đọc file trên thiết bị này.")
        temp.outputStream().use { out -> process.inputStream.copyTo(out) }
        val exitCode = process.waitFor()
        check(exitCode == 0 && temp.length() > 0L) {
            "Đọc file save qua Shizuku thất bại (exit=$exitCode)."
        }
        temp
    }

    /**
     * Safely writes modified save bytes back to `savePath`, creating an immutable first-time
     * backup in `filesDir/save_backups/` AND mirroring into Save Vault (`save_vault/<pkg>/` +
     * `Download/GameModStudio_Saves/<pkg>/`) so the user never loses their original save even
     * if they forget to tap Backup manually.
     */
    fun writeSaveBytesWithBackup(savePath: String, originalBytes: ByteArray, newBytes: ByteArray): Result<File> = runCatching {
        validateAndroidDataPath(savePath)
        val backupFile = backupFileFor(savePath)
        backupFile.parentFile?.mkdirs()
        if (!backupFile.exists() && originalBytes.isNotEmpty()) {
            backupFile.writeBytes(originalBytes)
        }
        // Auto-mirror original bytes into Save Vault on first edit
        if (originalBytes.isNotEmpty()) {
            autoMirrorAndroidSaveToVault(savePath, originalBytes)
        }

        val direct = File(savePath)
        if (direct.exists() && direct.canWrite()) {
            direct.writeBytes(newBytes)
            return@runCatching backupFile
        }

        check(getStatus() == ShizukuStatus.READY) {
            "Không có quyền ghi $savePath. Hãy cấp quyền Shizuku trước."
        }
        val process = invokeShizukuProcess(arrayOf("tee", savePath))
            ?: error("Shizuku không hỗ trợ ghi file trên thiết bị này.")
        process.outputStream.use { out ->
            out.write(newBytes)
            out.flush()
        }
        process.inputStream.close()
        val exitCode = process.waitFor()
        check(exitCode == 0) { "Ghi file save qua Shizuku thất bại (exit=$exitCode)." }
        backupFile
    }

    /**
     * Saves an automatic immutable backup copy for manual SAF-picked save files before overwriting.
     */
    fun backupSafOriginalBytes(label: String, originalBytes: ByteArray): File? {
        if (originalBytes.isEmpty()) return null
        val safeName = label.replace(Regex("""[^A-Za-z0-9._-]"""), "_").takeLast(80).ifBlank { "save.dat" }
        val internal = File(backupsRoot, "saf_${safeName}_${originalBytes.size}.orig.bak")
        internal.parentFile?.mkdirs()
        if (!internal.exists()) {
            internal.writeBytes(originalBytes)
        }
        runCatching {
            val pubDir = File(publicMirrorRoot, "_SAF_Backups").apply { mkdirs() }
            val pubFile = File(pubDir, internal.name)
            if (pubDir.canWrite() && !pubFile.exists()) {
                pubFile.writeBytes(originalBytes)
            }
        }
        return internal
    }

    /**
     * Discovers local Save files inside an imported PC/WOLF/RPG Maker workspace (`Save/`, `save/`, `www/save/`).
     */
    fun discoverWorkspaceSaves(workspaceDir: File, projectLabel: String): List<DiscoveredSaveFile> {
        if (!workspaceDir.isDirectory) return emptyList()
        val candidateDirs = listOf(
            File(workspaceDir, "Save"),
            File(workspaceDir, "save"),
            File(workspaceDir, "www/save"),
            File(workspaceDir, "game/saves")
        ).filter { it.isDirectory }
        val results = mutableListOf<DiscoveredSaveFile>()
        for (dir in candidateDirs) {
            dir.walkTopDown().maxDepth(2).filter { it.isFile }.forEach { f ->
                val ext = f.extension.lowercase()
                if (ext in saveExtensions && f.length() in 2L..(16L * 1024L * 1024L)) {
                    results += DiscoveredSaveFile(
                        packageName = "Dự án: $projectLabel",
                        displayName = "${dir.name}/${f.name}",
                        absolutePath = f.absolutePath,
                        sizeBytes = f.length(),
                        hasBackup = hasBackupFor(f.absolutePath)
                    )
                }
            }
        }
        return results.sortedBy { it.displayName }
    }

    private fun autoMirrorAndroidSaveToVault(savePath: String, originalBytes: ByteArray) {
        runCatching {
            val norm = savePath.replace('\\', '/')
            if (!norm.contains("/Android/data/") || !norm.contains("/files/")) return
            val pkg = norm.substringAfter("/Android/data/").substringBefore("/")
            val relUnderFiles = norm.substringAfter("/files/").trimStart('/')
            if (!safePackageRegex.matches(pkg) || relUnderFiles.isBlank() || relUnderFiles.contains("..")) return
            val vaultDest = File(File(vaultRoot, pkg), relUnderFiles)
            if (!vaultDest.exists()) {
                vaultDest.parentFile?.mkdirs()
                vaultDest.writeBytes(originalBytes)
            }
            val pubDir = File(publicMirrorRoot, pkg).apply { mkdirs() }
            val pubDest = File(pubDir, relUnderFiles)
            if (pubDir.canWrite() && !pubDest.exists()) {
                pubDest.parentFile?.mkdirs()
                pubDest.writeBytes(originalBytes)
            }
        }
    }

    fun restoreOriginalBackup(savePath: String): Result<Unit> = runCatching {
        validateAndroidDataPath(savePath)
        val backupFile = backupFileFor(savePath)
        check(backupFile.isFile) { "Chưa có bản sao lưu gốc (.bak) cho file này." }
        val origBytes = backupFile.readBytes()
        writeSaveBytesWithBackup(savePath, origBytes, origBytes).getOrThrow()
    }

    fun hasBackupFor(savePath: String): Boolean = backupFileFor(savePath).isFile

    /**
     * Backs up every save file inside `/sdcard/Android/data/<packageName>/files/` into a persistent
     * Save Vault (`filesDir/save_vault/<pkg>/` + best-effort mirror to `Download/GameModStudio_Saves/<pkg>/`)
     * so uninstalling an original APK to install a modded APK never loses game progress.
     */
    fun backupPackageSavesToVault(packageName: String): Result<Int> = runCatching {
        val cleanPkg = packageName.trim()
        require(safePackageRegex.matches(cleanPkg)) { "Tên gói game không hợp lệ: $cleanPkg" }
        val saves = discoverAndroidDataSaves(cleanPkg).filter { it.packageName == cleanPkg }
        check(saves.isNotEmpty()) {
            "Không tìm thấy file Save nào trong Android/data/$cleanPkg/files (hãy bật Shizuku hoặc mở game 1 lần trước)."
        }
        val pkgVault = File(vaultRoot, cleanPkg).apply { mkdirs() }
        val publicMirror = runCatching { File(publicMirrorRoot, cleanPkg).apply { mkdirs() } }.getOrNull()
        var copied = 0
        for (item in saves) {
            val relUnderFiles = item.absolutePath.substringAfter("/files/", "").trimStart('/')
            if (relUnderFiles.isBlank() || relUnderFiles.contains("..")) continue
            val temp = readSaveBytesToTemp(item.absolutePath).getOrNull() ?: continue
            try {
                val bytes = temp.readBytes()
                if (bytes.isNotEmpty()) {
                    val dest = File(pkgVault, relUnderFiles)
                    dest.parentFile?.mkdirs()
                    dest.writeBytes(bytes)
                    runCatching {
                        if (publicMirror != null && publicMirror.canWrite()) {
                            val pubDest = File(publicMirror, relUnderFiles)
                            pubDest.parentFile?.mkdirs()
                            pubDest.writeBytes(bytes)
                        }
                    }
                    copied++
                }
            } finally {
                temp.delete()
            }
        }
        check(copied > 0) { "Không sao lưu được file Save nào cho $cleanPkg." }
        copied
    }

    /**
     * Restores backed-up save files from the Save Vault back into `/sdcard/Android/data/<packageName>/files/`
     * using in-place overwrite (`tee` / direct stream) to preserve Android/FUSE UID ownership and avoid
     * `UnauthorizedAccessException` in Unity / Godot games.
     */
    fun restorePackageSavesFromVault(packageName: String): Result<Int> = runCatching {
        val cleanPkg = packageName.trim()
        require(safePackageRegex.matches(cleanPkg)) { "Tên gói game không hợp lệ: $cleanPkg" }
        val sourceDir = File(vaultRoot, cleanPkg).takeIf { it.isDirectory && it.walkTopDown().any { f -> f.isFile } }
            ?: File(publicMirrorRoot, cleanPkg).takeIf { it.isDirectory && it.walkTopDown().any { f -> f.isFile } }
            ?: error("Chưa có bản sao lưu Save trong Kho cho gói $cleanPkg.")

        val androidDataRoot = File(Environment.getExternalStorageDirectory(), "Android/data").absolutePath
        val filesRoot = "$androidDataRoot/$cleanPkg/files"
        var restored = 0
        val vaultFiles = sourceDir.walkTopDown().filter { it.isFile }.toList()
        for (vf in vaultFiles) {
            val rel = vf.relativeTo(sourceDir).path.replace('\\', '/')
            val targetPath = "$filesRoot/$rel"
            val bytes = vf.readBytes()
            val direct = File(targetPath)
            if (direct.parentFile?.isDirectory == true && (direct.canWrite() || direct.parentFile?.canWrite() == true)) {
                direct.writeBytes(bytes)
                restored++
                continue
            }
            check(getStatus() == ShizukuStatus.READY) {
                "Cần bật Shizuku để khôi phục Save vào Android/data/$cleanPkg/files (và nhớ mở game mới 1 lần trước khi khôi phục)."
            }
            val proc = invokeShizukuProcess(arrayOf("tee", targetPath))
                ?: error("Shizuku không hỗ trợ ghi file trên thiết bị này.")
            proc.outputStream.use { out ->
                out.write(bytes)
                out.flush()
            }
            proc.inputStream.close()
            val code = proc.waitFor()
            check(code == 0) {
                "Không ghi được $rel — hãy mở game mới cài ít nhất 1 lần để Android tạo thư mục Save rồi bấm Khôi phục lại."
            }
            restored++
        }
        check(restored > 0) { "Không có file Save nào được khôi phục cho $cleanPkg." }
        restored
    }

    fun listVaultBackups(): List<VaultBackupSummary> {
        val summaries = LinkedHashMap<String, VaultBackupSummary>()
        for (root in listOf(vaultRoot, publicMirrorRoot)) {
            if (!root.isDirectory || !root.canRead()) continue
            root.listFiles { f -> f.isDirectory && safePackageRegex.matches(f.name) }.orEmpty().forEach { pkgDir ->
                val files = pkgDir.walkTopDown().filter { it.isFile }.toList()
                if (files.isNotEmpty()) {
                    val existing = summaries[pkgDir.name]
                    val maxMod = files.maxOf { it.lastModified() }
                    if (existing == null || maxMod > existing.lastBackupEpochMs) {
                        summaries[pkgDir.name] = VaultBackupSummary(
                            packageName = pkgDir.name,
                            fileCount = files.size,
                            lastBackupEpochMs = maxMod
                        )
                    }
                }
            }
        }
        return summaries.values.sortedByDescending { it.lastBackupEpochMs }
    }

    private fun backupFileFor(savePath: String): File {
        val safeKey = savePath.replace('/', '_').replace('\\', '_').replace(':', '_').takeLast(120)
        return File(backupsRoot, "$safeKey.orig.bak")
    }

    private fun discoverViaShizuku(androidDataRoot: String, packageFilter: String?): List<DiscoveredSaveFile> {
        val results = mutableListOf<DiscoveredSaveFile>()
        val targetRoot = if (packageFilter != null && safePackageRegex.matches(packageFilter)) {
            "$androidDataRoot/$packageFilter/files"
        } else {
            androidDataRoot
        }
        val proc = invokeShizukuProcess(
            arrayOf("find", targetRoot, "-maxdepth", "4", "-type", "f")
        ) ?: return emptyList()

        val lines = runCatching {
            proc.inputStream.bufferedReader().readLines()
        }.getOrDefault(emptyList())
        proc.waitFor()

        for (rawLine in lines) {
            val path = rawLine.trim()
            if (!path.contains("/files/")) continue
            val name = path.substringAfterLast('/')
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext !in saveExtensions) continue
            if (name.startsWith("il2cpp", ignoreCase = true) || name.startsWith("unity.", ignoreCase = true)) continue
            val pkg = path.substringAfter("Android/data/").substringBefore("/")
            if (packageFilter != null && !pkg.contains(packageFilter, ignoreCase = true) && !name.contains(packageFilter, ignoreCase = true)) {
                continue
            }
            results += DiscoveredSaveFile(
                packageName = pkg,
                displayName = name,
                absolutePath = path,
                sizeBytes = 0L,
                hasBackup = hasBackupFor(path)
            )
            if (results.size >= 80) break
        }
        return results.sortedBy { it.packageName }
    }

    private fun discoverDirectFallback(androidDataDir: File, packageFilter: String?): List<DiscoveredSaveFile> {
        if (!androidDataDir.isDirectory || !androidDataDir.canRead()) return emptyList()
        val results = mutableListOf<DiscoveredSaveFile>()
        val pkgDirs = androidDataDir.listFiles { f -> f.isDirectory }.orEmpty()
        for (pkgDir in pkgDirs) {
            if (packageFilter != null && !pkgDir.name.contains(packageFilter, ignoreCase = true)) continue
            val filesDir = File(pkgDir, "files")
            if (!filesDir.isDirectory || !filesDir.canRead()) continue
            filesDir.walkTopDown().maxDepth(3).filter { it.isFile }.forEach { f ->
                val ext = f.extension.lowercase()
                if (ext in saveExtensions && f.length() in 2L..(16L * 1024L * 1024L)) {
                    results += DiscoveredSaveFile(
                        packageName = pkgDir.name,
                        displayName = f.name,
                        absolutePath = f.absolutePath,
                        sizeBytes = f.length(),
                        hasBackup = hasBackupFor(f.absolutePath)
                    )
                }
            }
            if (results.size >= 80) break
        }
        return results.sortedBy { it.packageName }
    }

    private fun validateAndroidDataPath(path: String) {
        val norm = path.replace('\\', '/')
        val workspacesRoot = File(context.filesDir, "workspaces").canonicalPath.replace('\\', '/')
        val isAndroidData = norm.contains("/Android/data/")
        val isWorkspace = runCatching {
            File(path).canonicalPath.replace('\\', '/').startsWith("$workspacesRoot/")
        }.getOrDefault(false)
        require((isAndroidData || isWorkspace) && !norm.contains("..")) {
            "Chỉ cho phép thao tác file save hợp lệ trong thư mục Android/data hoặc dự án đang mở."
        }
    }

    private fun invokeShizukuProcess(cmd: Array<String>): Process? = runCatching {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        method.isAccessible = true
        method.invoke(null, cmd, null, null) as? Process
    }.getOrNull()
}
