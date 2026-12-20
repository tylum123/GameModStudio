package com.gamemodstudio.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.gamemodstudio.core.db.GameModDatabase
import com.gamemodstudio.core.db.ProjectEntity
import com.gamemodstudio.core.db.toDomain
import com.gamemodstudio.core.db.toEntity
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameProject
import com.gamemodstudio.core.model.ProjectSourceType
import com.gamemodstudio.core.parser.ApkArchiveParser
import com.gamemodstudio.core.parser.CompositeGameParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ImportProgress(
    val phase: String,
    val processed: Int = 0,
    val total: Int = 0
)

/**
 * Copies SAF trees (PC game folders) or single `.apk`/`.zip` documents once into
 * fast internal `filesDir/workspaces/<projectId>` storage on [Dispatchers.IO],
 * parses all game assets/events/values, and inserts into Room in 500-row batches.
 */
class WorkspaceImporter(
    private val context: Context,
    private val database: GameModDatabase,
    private val compositeParser: CompositeGameParser = CompositeGameParser()
) {
    private val workspacesRoot: File
        get() = File(context.filesDir, "workspaces").apply { mkdirs() }

    suspend fun importFolderTree(
        treeUri: Uri,
        onProgress: (ImportProgress) -> Unit
    ): Result<GameProject> = withContext(Dispatchers.IO) {
        runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("Không thể mở thư mục đã chọn.")
            val projectId = "proj_${UUID.randomUUID().toString().take(8)}"
            val projectName = rootDoc.name ?: "PC Game"
            val workspaceDir = File(workspacesRoot, projectId).apply { mkdirs() }

            onProgress(ImportProgress("Đang quét danh sách file...", 0, 0))
            val filesToCopy = collectDocumentFiles(rootDoc, "")
            val totalFiles = filesToCopy.size.coerceAtLeast(1)

            filesToCopy.forEachIndexed { idx, (doc, relPath) ->
                val dest = File(workspaceDir, relPath)
                dest.parentFile?.mkdirs()
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    dest.outputStream().buffered().use { output -> input.copyTo(output) }
                }
                if (idx % 10 == 0 || idx == filesToCopy.lastIndex) {
                    onProgress(ImportProgress("Đang sao chép dữ liệu (${idx + 1}/$totalFiles)...", idx + 1, totalFiles))
                }
            }

            parseAndPersistWorkspace(
                projectId = projectId,
                projectName = projectName,
                sourceType = ProjectSourceType.PC_FOLDER,
                sourcePath = treeUri.toString(),
                workspaceDir = workspaceDir,
                onProgress = onProgress
            )
        }
    }

    suspend fun importArchiveOrApk(
        fileUri: Uri,
        onProgress: (ImportProgress) -> Unit
    ): Result<GameProject> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = resolveDisplayName(fileUri) ?: "game_package.apk"
            val isApk = displayName.endsWith(".apk", ignoreCase = true)
            val projectId = "proj_${UUID.randomUUID().toString().take(8)}"
            val workspaceDir = File(workspacesRoot, projectId).apply { mkdirs() }
            val tempArchive = File(context.cacheDir, "${projectId}_${displayName}")

            onProgress(ImportProgress("Đang sao chép gói $displayName...", 0, 1))
            context.contentResolver.openInputStream(fileUri)?.use { input ->
                tempArchive.outputStream().buffered().use { output -> input.copyTo(output) }
            } ?: error("Không đọc được file đã chọn.")

            onProgress(ImportProgress("Đang giải nén vào workspace nội bộ...", 1, 2))
            ApkArchiveParser.unpackZip(tempArchive, workspaceDir)
            tempArchive.delete()

            val inferredType = if (isApk || File(workspaceDir, "AndroidManifest.xml").isFile) {
                ProjectSourceType.ANDROID_APK
            } else {
                ProjectSourceType.ARCHIVE_ZIP
            }

            parseAndPersistWorkspace(
                projectId = projectId,
                projectName = displayName.substringBeforeLast('.'),
                sourceType = inferredType,
                sourcePath = displayName,
                workspaceDir = workspaceDir,
                onProgress = onProgress
            )
        }
    }

    suspend fun parseAndPersistWorkspace(
        projectId: String,
        projectName: String,
        sourceType: ProjectSourceType,
        sourcePath: String,
        workspaceDir: File,
        onProgress: (ImportProgress) -> Unit = {}
    ): GameProject {
        onProgress(ImportProgress("Đang nhận diện engine & bóc tách Event/Value...", 0, 1))
        val parsed = compositeParser.parseWorkspace(projectId, workspaceDir)
        val effectiveEngine = if (sourceType == ProjectSourceType.ANDROID_APK && parsed.engine == GameEngine.UNKNOWN) {
            GameEngine.ANDROID_APK
        } else {
            parsed.engine
        }

        val now = System.currentTimeMillis()
        val projectEntity = ProjectEntity(
            id = projectId,
            name = projectName,
            engine = effectiveEngine.name,
            sourceType = sourceType.name,
            sourcePath = sourcePath,
            internalWorkspacePath = workspaceDir.absolutePath,
            totalEntries = parsed.translations.size,
            translatedEntries = parsed.translations.count { !it.translatedText.isNullOrBlank() },
            moddedValues = parsed.values.count { it.moddedValue != null && it.moddedValue != it.originalValue },
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )

        onProgress(ImportProgress("Đang nạp vào SQLite FTS4...", 0, parsed.translations.size))
        database.withTransaction {
            database.projectDao().upsertProject(projectEntity)
            val eventEntities = parsed.events.map { it.toEntity() }
            val transEntities = parsed.translations.map { it.toEntity() }
            val valueEntities = parsed.values.map { it.toEntity() }

            eventEntities.chunked(500).forEach { database.modValueDao().upsertEvents(it) }
            transEntities.chunked(500).forEach { database.translationDao().upsertAll(it) }
            valueEntities.chunked(500).forEach { database.modValueDao().upsertValues(it) }
        }

        onProgress(ImportProgress("Hoàn tất!", parsed.translations.size, parsed.translations.size))
        return projectEntity.toDomain()
    }

    private fun collectDocumentFiles(dir: DocumentFile, prefix: String): List<Pair<DocumentFile, String>> {
        val result = mutableListOf<Pair<DocumentFile, String>>()
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                result += collectDocumentFiles(child, rel)
            } else if (child.isFile) {
                result += child to rel
            }
        }
        return result
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
