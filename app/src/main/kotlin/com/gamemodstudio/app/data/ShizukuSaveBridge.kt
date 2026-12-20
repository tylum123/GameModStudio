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
     * backup in `filesDir/save_backups/` so the user can always restore the original save.
     */
    fun writeSaveBytesWithBackup(savePath: String, originalBytes: ByteArray, newBytes: ByteArray): Result<File> = runCatching {
        validateAndroidDataPath(savePath)
        val backupFile = backupFileFor(savePath)
        backupFile.parentFile?.mkdirs()
        if (!backupFile.exists() && originalBytes.isNotEmpty()) {
            backupFile.writeBytes(originalBytes)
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

    fun restoreOriginalBackup(savePath: String): Result<Unit> = runCatching {
        validateAndroidDataPath(savePath)
        val backupFile = backupFileFor(savePath)
        check(backupFile.isFile) { "Chưa có bản sao lưu gốc (.bak) cho file này." }
        val origBytes = backupFile.readBytes()
        writeSaveBytesWithBackup(savePath, origBytes, origBytes).getOrThrow()
    }

    fun hasBackupFor(savePath: String): Boolean = backupFileFor(savePath).isFile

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
        require(norm.contains("/Android/data/") && !norm.contains("..")) {
            "Chỉ cho phép thao tác file save hợp lệ trong thư mục Android/data."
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
