package com.gamemodstudio.app.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import com.gamemodstudio.core.db.FtsQuerySanitizer
import com.gamemodstudio.core.db.GameModDatabase
import com.gamemodstudio.core.db.GlossaryTermEntity
import com.gamemodstudio.core.db.toDomain
import com.gamemodstudio.core.db.toEntity
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameProject
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.ProjectSourceType
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.parser.UniversalSaveCodec
import com.gamemodstudio.feature.exporter.AndroidPortBuilder
import com.gamemodstudio.feature.exporter.ApkRepackSigner
import com.gamemodstudio.feature.exporter.BinaryAxmlPatcher
import com.gamemodstudio.feature.exporter.FolderPatchExporter
import com.gamemodstudio.feature.exporter.MToolManualTransExporter
import com.gamemodstudio.core.model.ValueDataType
import com.gamemodstudio.feature.modder.DefaultValueModdingEngine
import com.gamemodstudio.feature.modder.ModSafetyLevel
import com.gamemodstudio.feature.modder.QuickModBucket
import com.gamemodstudio.feature.modder.QuickModClassifier
import com.gamemodstudio.feature.modder.QuickModItem
import com.gamemodstudio.feature.modder.WorkspaceFileEntry
import com.gamemodstudio.feature.runner.ByoWoditorRuntimeManager
import com.gamemodstudio.feature.translator.AiProviderType
import com.gamemodstudio.feature.translator.AiTranslationConfig
import com.gamemodstudio.feature.translator.AutoGameTranslationOrchestrator
import com.gamemodstudio.feature.translator.AutoTranslatePreflightReport
import com.gamemodstudio.feature.translator.AutoTranslateProgress
import com.gamemodstudio.feature.translator.AutoTranslateSummary
import com.gamemodstudio.feature.translator.BatchTranslationService
import com.gamemodstudio.feature.translator.DeepSeekBalanceInfo
import com.gamemodstudio.feature.translator.DeepSeekBatchTranslationService
import com.gamemodstudio.feature.translator.GeminiBatchTranslationService
import com.gamemodstudio.feature.translator.TranslatableTextFilter
import com.gamemodstudio.feature.translator.TranslationFilterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class GameModRepository(
    private val context: Context,
    private val database: GameModDatabase,
    val preferences: StudioPreferences
) {
    private val importer by lazy { WorkspaceImporter(context, database) }
    private val moddingEngine by lazy { DefaultValueModdingEngine() }
    private val folderExporter by lazy { FolderPatchExporter() }
    private val apkSigner by lazy { ApkRepackSigner() }
    private val portBuilder by lazy { AndroidPortBuilder(apkSigner) }
    private val byoManager by lazy { ByoWoditorRuntimeManager(File(context.filesDir, "runtimes")) }
    val shizukuBridge by lazy { ShizukuSaveBridge(context) }
    private val geminiTranslator by lazy {
        GeminiBatchTranslationService(
            apiKeyProvider = { preferences.geminiApiKey }
        )
    }
    private val deepSeekTranslator by lazy {
        DeepSeekBatchTranslationService(
            configProvider = { preferences.toAiTranslationConfig() }
        )
    }

    private fun activeTranslator(): BatchTranslationService =
        if (preferences.aiProvider == AiProviderType.GEMINI) geminiTranslator else deepSeekTranslator

    fun observeProjects(): Flow<List<GameProject>> = combine(
        database.projectDao().observeProjects(),
        database.modValueDao().observeTotalValueCounts()
    ) { list, valueCounts ->
        val totalByProj = valueCounts.associate { it.projectId to it.totalValues }
        list.map { entity ->
            entity.toDomain().copy(totalModValues = totalByProj[entity.id] ?: 0)
        }
    }

    fun observeCategories(projectId: String): Flow<List<String>> =
        database.modValueDao().observeCategories(projectId)

    fun observeEvents(projectId: String): Flow<List<EventNode>> =
        database.modValueDao().observeEventsForProject(projectId).map { list -> list.map { it.toDomain() } }

    fun observeGlossary(projectId: String): Flow<List<GlossaryTerm>> =
        database.glossaryDao().observeGlossary(projectId).map { list -> list.map { it.toDomain() } }

    fun pagingTranslations(
        projectId: String,
        query: String,
        status: TranslationStatus?
    ): Flow<PagingData<TranslationEntry>> {
        val statusName = status?.name
        val safeFts = FtsQuerySanitizer.toSafeMatchQuery(query)
        return Pager(
            config = PagingConfig(pageSize = 60, prefetchDistance = 20, enablePlaceholders = false)
        ) {
            if (safeFts.isEmpty()) {
                database.translationDao().pagingEntries(projectId, statusName)
            } else {
                database.translationDao().searchEntries(projectId, safeFts, statusName)
            }
        }.flow.map { pagingData -> pagingData.map { it.toDomain() } }
    }

    fun pagingValues(
        projectId: String,
        category: String?,
        query: String
    ): Flow<PagingData<GameValueRecord>> {
        return Pager(
            config = PagingConfig(pageSize = 60, prefetchDistance = 20, enablePlaceholders = false)
        ) {
            database.modValueDao().pagingValues(projectId, category, query.trim().ifEmpty { null })
        }.flow.map { pagingData -> pagingData.map { it.toDomain() } }
    }

    suspend fun importPcFolder(uri: Uri, onProgress: (ImportProgress) -> Unit): Result<GameProject> =
        importer.importFolderTree(uri, onProgress)

    suspend fun importApkOrZip(uri: Uri, onProgress: (ImportProgress) -> Unit): Result<GameProject> =
        importer.importArchiveOrApk(uri, onProgress)

    suspend fun rescanProjectModValues(projectId: String): Result<Int> =
        importer.rescanValuesAndEventsPreservingTranslations(projectId)

    suspend fun updateTranslation(projectId: String, entryId: String, newText: String, markReviewed: Boolean) =
        withContext(Dispatchers.IO) {
            val status = when {
                newText.isBlank() -> TranslationStatus.UNTRANSLATED
                markReviewed -> TranslationStatus.REVIEWED
                else -> TranslationStatus.MACHINE_TRANSLATED
            }
            database.translationDao().updateTranslation(entryId, newText.ifBlank { null }, status.name)
            refreshProjectCounts(projectId)
            syncLiveManualTransJson(projectId)
        }

    suspend fun checkDeepSeekBalance(tempConfig: AiTranslationConfig): Result<DeepSeekBalanceInfo> =
        DeepSeekBatchTranslationService(configProvider = { tempConfig }).checkBalance()

    suspend fun analyzeAutoTranslatePreflight(
        projectId: String,
        filterOptions: TranslationFilterOptions
    ): Result<AutoTranslatePreflightReport> = withContext(Dispatchers.IO) {
        runCatching {
            val allUntranslated = database.translationDao().getAllUntranslatedEntries(projectId).map { it.toDomain() }
            TranslatableTextFilter.analyze(allUntranslated, filterOptions)
        }
    }

    suspend fun runGeminiBatchTranslate(projectId: String, batchLimit: Int = preferences.aiBatchSize): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val filterOptions = TranslationFilterOptions(
                    skipTechnicalStrings = preferences.aiSkipTechnicalStrings,
                    cjkOnly = preferences.aiCjkOnly
                )
                val candidates = database.translationDao()
                    .getUntranslatedBatch(projectId, (batchLimit * 4).coerceAtLeast(100))
                    .map { it.toDomain() }
                val eligible = candidates
                    .filter { TranslatableTextFilter.evaluate(it.originalText, filterOptions).shouldTranslate }
                    .take(batchLimit)
                if (eligible.isEmpty()) return@runCatching 0

                val glossary = database.glossaryDao().getAllTerms(projectId).map { it.toDomain() }
                val translatedMap = activeTranslator().translateBatch(
                    entries = eligible,
                    targetLanguage = preferences.targetLanguage,
                    glossary = glossary
                )
                database.withTransaction {
                    for ((id, text) in translatedMap) {
                        database.translationDao().updateTranslation(
                            id = id,
                            translatedText = text,
                            status = TranslationStatus.MACHINE_TRANSLATED.name
                        )
                    }
                }
                refreshProjectCounts(projectId)
                syncLiveManualTransJson(projectId)
                translatedMap.size
            }
        }

    suspend fun runAutoTranslateFullGame(
        projectId: String,
        filterOptions: TranslationFilterOptions,
        onProgress: (AutoTranslateProgress) -> Unit
    ): Result<AutoTranslateSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val allUntranslated = database.translationDao().getAllUntranslatedEntries(projectId).map { it.toDomain() }
            if (allUntranslated.isEmpty()) {
                return@runCatching AutoTranslateSummary(
                    totalInputUntranslated = 0,
                    translatedEntries = 0,
                    skippedTechnical = 0,
                    skippedNonCjk = 0,
                    duplicatesReused = 0,
                    failedBatches = 0
                )
            }
            val glossary = database.glossaryDao().getAllTerms(projectId).map { it.toDomain() }
            val orchestrator = AutoGameTranslationOrchestrator(translator = activeTranslator())

            try {
                orchestrator.translateAll(
                    entries = allUntranslated,
                    targetLanguage = preferences.targetLanguage,
                    glossary = glossary,
                    filterOptions = filterOptions,
                    batchSize = preferences.aiBatchSize,
                    concurrency = preferences.aiConcurrency,
                    onBatchTranslated = { batchMap ->
                        database.withTransaction {
                            for ((id, text) in batchMap) {
                                database.translationDao().updateTranslation(
                                    id = id,
                                    translatedText = text,
                                    status = TranslationStatus.MACHINE_TRANSLATED.name
                                )
                            }
                        }
                        refreshProjectCounts(projectId)
                    },
                    onProgress = onProgress
                )
            } finally {
                // Always sync progress counts & ManualTransFile.json even if user cancels midway
                refreshProjectCounts(projectId)
                syncLiveManualTransJson(projectId)
            }
        }
    }

    suspend fun importMToolJson(projectId: String, uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val temp = File(context.cacheDir, "mtool_import_${System.currentTimeMillis()}.json")
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { out -> input.copyTo(out) }
            } ?: error("Không đọc được file ManualTransFile.json")
            val dict = MToolManualTransExporter.importManualTransJson(temp)
            temp.delete()

            val allEntries = database.translationDao().getAllEntries(projectId)
            var applied = 0
            database.withTransaction {
                for (entry in allEntries) {
                    val trans = dict[entry.originalText] ?: continue
                    database.translationDao().updateTranslation(
                        id = entry.id,
                        translatedText = trans,
                        status = TranslationStatus.REVIEWED.name
                    )
                    applied++
                }
            }
            refreshProjectCounts(projectId)
            syncLiveManualTransJson(projectId)
            applied
        }
    }

    suspend fun overrideValue(projectId: String, recordId: String, newValue: String) = withContext(Dispatchers.IO) {
        val all = database.modValueDao().getAllValues(projectId)
        val target = all.firstOrNull { it.id == recordId }?.toDomain() ?: return@withContext
        val updated = moddingEngine.overrideValue(target, newValue)
        database.modValueDao().updateModdedValue(recordId, updated.moddedValue)
        refreshProjectCounts(projectId)
    }

    suspend fun resetValue(projectId: String, recordId: String) = withContext(Dispatchers.IO) {
        database.modValueDao().updateModdedValue(recordId, null)
        refreshProjectCounts(projectId)
    }

    suspend fun resetAllValues(projectId: String): Int = withContext(Dispatchers.IO) {
        val prevCount = database.modValueDao().countModded(projectId)
        database.modValueDao().resetAllModdedValues(projectId)
        refreshProjectCounts(projectId)
        prevCount
    }

    suspend fun rescanProject(
        projectId: String,
        onProgress: (ImportProgress) -> Unit = {}
    ): Result<GameProject> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = database.projectDao().getProjectById(projectId)?.toDomain()
                ?: error("Không tìm thấy dự án để quét lại.")
            val workspaceDir = File(existing.internalWorkspacePath)
            if (!workspaceDir.isDirectory) error("Thư mục workspace không còn tồn tại.")

            // If live WebView runner patched binaries in-place, restore untouched originals before rescanning!
            folderExporter.restoreOriginalWorkspaceFromBackup(workspaceDir)

            onProgress(ImportProgress("Đang bảo lưu bản dịch & các biến đã mod...", 0, 1))
            val existingTranslations = database.translationDao().getAllEntries(projectId)
            val transById = existingTranslations
                .filter { !it.translatedText.isNullOrBlank() }
                .associateBy { it.id }
            val transByOriginal = existingTranslations
                .filter { !it.translatedText.isNullOrBlank() }
                .associateBy { it.originalText }
            val existingModById = database.modValueDao().getAllValues(projectId)
                .mapNotNull { v -> v.moddedValue?.let { v.id to it } }
                .toMap()

            database.withTransaction {
                database.translationDao().deleteForProject(projectId)
                database.modValueDao().deleteValuesForProject(projectId)
                database.modValueDao().deleteEventsForProject(projectId)
            }
            importer.parseAndPersistWorkspace(
                projectId = existing.id,
                projectName = existing.name,
                sourceType = existing.sourceType,
                sourcePath = existing.sourcePath,
                workspaceDir = workspaceDir,
                preservedTranslationsById = transById.mapValues { it.value.translatedText!! to it.value.status },
                preservedTranslationsByOriginal = transByOriginal.mapValues { it.value.translatedText!! to it.value.status },
                preservedModValuesById = existingModById,
                onProgress = onProgress
            )
        }
    }

    suspend fun deleteProject(project: GameProject) = withContext(Dispatchers.IO) {
        database.withTransaction {
            database.translationDao().deleteForProject(project.id)
            database.modValueDao().deleteValuesForProject(project.id)
            database.modValueDao().deleteEventsForProject(project.id)
            database.glossaryDao().deleteForProject(project.id)
            database.projectDao().deleteProjectById(project.id)
        }
        val workspacesRoot = File(context.filesDir, "workspaces").canonicalFile
        val targetDir = File(project.internalWorkspacePath).canonicalFile
        if (targetDir.path.startsWith(workspacesRoot.path + File.separator) && targetDir.exists()) {
            targetDir.deleteRecursively()
        }
    }

    suspend fun getProjectSummaryCounts(projectId: String): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val valuesCount = database.modValueDao().countTotalValues(projectId)
        val eventsCount = database.modValueDao().countTotalEvents(projectId)
        valuesCount to eventsCount
    }

    fun hasWebRunnableEntry(project: GameProject): Boolean {
        if (project.engine == GameEngine.WOLF_RPG) return true
        val dir = File(project.internalWorkspacePath)
        if (!dir.isDirectory) return false
        return File(dir, "index.html").isFile ||
            File(dir, "www/index.html").isFile ||
            File(dir, "assets/www/index.html").isFile ||
            File(dir, "assets/index.html").isFile
    }

    suspend fun listWorkspaceFiles(
        projectId: String,
        contentQuery: String = "",
        limit: Int = 400
    ): List<WorkspaceFileEntry> =
        withContext(Dispatchers.IO) {
            val project = database.projectDao().getProjectById(projectId) ?: return@withContext emptyList()
            val root = File(project.internalWorkspacePath)
            if (!root.isDirectory) return@withContext emptyList()

            val allValues = database.modValueDao().getAllValues(projectId)
            val allTrans = database.translationDao().getAllEntries(projectId)

            val valueCountsByRel = HashMap<String, Int>()
            val valueCountsByName = HashMap<String, Int>()
            for (v in allValues) {
                val rel = v.pathKey.substringBefore("::")
                valueCountsByRel[rel] = (valueCountsByRel[rel] ?: 0) + 1
                valueCountsByName[v.sourceFile] = (valueCountsByName[v.sourceFile] ?: 0) + 1
            }

            val transCountsByRel = HashMap<String, Int>()
            val transCountsByName = HashMap<String, Int>()
            for (t in allTrans) {
                val rel = t.jsonOrBinaryPath.substringBefore("::")
                transCountsByRel[rel] = (transCountsByRel[rel] ?: 0) + 1
                transCountsByName[t.sourceFile] = (transCountsByName[t.sourceFile] ?: 0) + 1
            }

            val textExts = setOf(
                "json", "xml", "lua", "js", "ini", "cfg", "txt",
                "csv", "yaml", "yml", "properties", "rpy", "plist", "html",
                "bytes", "asset", "gd", "tscn", "tres", "godot", "po"
            )
            val recommendedHints = listOf(
                "config", "data", "balance", "stat", "item", "map",
                "event", "script", "table", "hero", "enemy", "shop", "quest", "switch", "flag",
                "singleton", "catalog", "unlock", "const", "session", "gauge", "achievement", "autoload"
            )

            val trimmedQuery = contentQuery.trim()
            val shouldScanContent = trimmedQuery.length >= 2
            var scannedFiles = 0

            root.walkTopDown()
                .filter {
                    it.isFile &&
                        !it.path.contains("${File.separator}META-INF${File.separator}") &&
                        it.name != ".gms_stored_entries.txt"
                }
                .map { file ->
                    val rel = file.relativeTo(root).path.replace('\\', '/')
                    val ext = file.extension.lowercase()
                    val isEditable = ext in textExts && !looksBinary(file)
                    val vCount = valueCountsByRel[rel] ?: valueCountsByName[file.name] ?: 0
                    val tCount = transCountsByRel[rel] ?: transCountsByName[file.name] ?: 0
                    val lowerRel = rel.lowercase()

                    val group = when {
                        isEditable && (vCount > 0 || tCount > 0 || recommendedHints.any { lowerRel.contains(it) }) -> "RECOMMENDED"
                        isEditable -> "SCRIPT"
                        ext in setOf("assets", "dat", "wolf", "pck", "dll", "asset", "bytes", "gdc", "binary", "remap", "scn", "res") -> "ENGINE"
                        ext in setOf("dex", "so", "arsc") -> "NATIVE"
                        else -> "OTHER"
                    }

                    val category = when {
                        isEditable -> "Script/Config (${ext.uppercase()})"
                        ext == "gdc" -> "Godot Bytecode (.gdc)"
                        ext == "binary" -> "Godot Project Binary"
                        ext == "remap" -> "Godot Remap"
                        ext == "scn" || ext == "res" -> "Godot Binary Resource"
                        ext == "so" -> "Native Library (.so)"
                        ext == "dex" -> "Dalvik Bytecode (.dex)"
                        ext == "arsc" -> "APK Resources"
                        ext == "assets" -> "Unity Assets"
                        ext == "wolf" || ext == "dat" || ext == "mps" -> "WOLF RPG Data"
                        ext == "pck" || ext == "dll" -> "Engine Binary"
                        else -> "Tệp (${ext.ifBlank { "raw" }})"
                    }

                    val pathMatches = trimmedQuery.isEmpty() ||
                        rel.contains(trimmedQuery, ignoreCase = true) ||
                        category.contains(trimmedQuery, ignoreCase = true)

                    val snippet = if (shouldScanContent && isEditable && file.length() <= 512 * 1024 && scannedFiles < 300) {
                        scannedFiles++
                        findFirstMatchingLineSnippet(file, trimmedQuery)
                    } else {
                        null
                    }

                    if (!pathMatches && snippet == null) {
                        null
                    } else {
                        WorkspaceFileEntry(
                            relativePath = rel,
                            sizeBytes = file.length(),
                            isEditableText = isEditable,
                            category = category,
                            group = group,
                            extractedValuesCount = vCount,
                            extractedTransCount = tCount,
                            matchedSnippet = snippet
                        )
                    }
                }
                .filterNotNull()
                .sortedWith(
                    compareByDescending<WorkspaceFileEntry> { it.matchedSnippet != null }
                        .thenByDescending { it.group == "RECOMMENDED" }
                        .thenByDescending { it.extractedValuesCount }
                        .thenByDescending { it.isEditableText }
                        .thenBy { it.relativePath }
                )
                .take(limit)
                .toList()
        }

    private fun findFirstMatchingLineSnippet(file: File, query: String): String? {
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                var lineNum = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    lineNum++
                    if (line.contains(query, ignoreCase = true)) {
                        return@runCatching "L$lineNum: ${line.trim().take(120)}"
                    }
                    if (lineNum >= 4000) break
                }
                null
            }
        }.getOrNull()
    }

    suspend fun readWorkspaceFile(projectId: String, relativePath: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = resolveSafeWorkspaceFile(projectId, relativePath)
                if (!target.isFile) error("File không tồn tại: $relativePath")
                if (target.length() > 1024 * 1024) error("File quá lớn (> 1 MB) để sửa trực tiếp trên điện thoại.")
                if (looksBinary(target)) error("Đây là file nhị phân, không thể sửa dạng text.")
                target.readText(Charsets.UTF_8)
            }
        }

    suspend fun saveWorkspaceFileAndRescan(
        projectId: String,
        relativePath: String,
        newContent: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val target = resolveSafeWorkspaceFile(projectId, relativePath)
            target.writeText(newContent, Charsets.UTF_8)
        }
    }

    private suspend fun resolveSafeWorkspaceFile(projectId: String, relativePath: String): File {
        val project = database.projectDao().getProjectById(projectId) ?: error("Không tìm thấy dự án.")
        val root = File(project.internalWorkspacePath).canonicalFile
        val candidate = File(root, relativePath).canonicalFile
        if (!candidate.path.startsWith(root.path + File.separator)) {
            throw SecurityException("Đường dẫn file không hợp lệ.")
        }
        return candidate
    }

    private fun looksBinary(file: File): Boolean {
        val buf = ByteArray(256)
        val n = runCatching { file.inputStream().use { it.read(buf) } }.getOrDefault(-1)
        if (n <= 0) return false
        if (n >= 4 && buf[0] == 0x03.toByte() && buf[1] == 0x00.toByte() && buf[2] == 0x08.toByte() && buf[3] == 0x00.toByte()) {
            return true
        }
        for (i in 0 until n) {
            if (buf[i] == 0.toByte()) return true
        }
        return false
    }

    fun observeQuickModItems(projectId: String): Flow<List<QuickModItem>> =
        database.modValueDao().observeTopValues(projectId).map { list ->
            QuickModClassifier.extractQuickMods(list.map { it.toDomain() })
        }

    suspend fun applyQuickModPreset(projectId: String, presetId: String): Int =
        withContext(Dispatchers.IO) {
            val all = database.modValueDao().getAllValues(projectId).map { it.toDomain() }
            val updates = mutableListOf<GameValueRecord>()
            for (record in all) {
                val current = record.moddedValue ?: record.originalValue
                val quick = QuickModClassifier.classifySingle(record) ?: continue
                // Guardrail: 1-tap presets ONLY modify verified SAFE gameplay variables
                if (quick.safetyLevel != ModSafetyLevel.SAFE) continue
                val isDeductionCost = record.displayName.contains("(-=") || record.displayName.contains("(- ")
                val newValue: String? = when (presetId) {
                    QuickModClassifier.PRESET_ADD_10K_MONEY -> {
                        if (record.dataType == ValueDataType.BOOLEAN || !QuickModClassifier.isMoneyLike(record) ||
                            QuickModClassifier.isPriceLike(record) || isDeductionCost
                        ) null else {
                            current.toLongOrNull()?.let { (it + 10_000).toString() }
                                ?: current.toDoubleOrNull()?.let { (it + 10_000.0).toString() }
                        }
                    }
                    QuickModClassifier.PRESET_PRICE_TO_1 -> {
                        val isShopCost = QuickModClassifier.isPriceLike(record) ||
                            (QuickModClassifier.isMoneyLike(record) && isDeductionCost)
                        if (record.dataType == ValueDataType.BOOLEAN || !isShopCost) null
                        else {
                            val num = current.toDoubleOrNull()
                            if (num != null && num > 1.0) "1" else null
                        }
                    }
                    QuickModClassifier.PRESET_STATS_X5 -> {
                        val isLegacyStructural = record.displayName.contains("tierOrUses", ignoreCase = true) ||
                            record.pathKey.contains("field=tierOrUses", ignoreCase = true)
                        if (record.dataType == ValueDataType.BOOLEAN ||
                            quick.bucket != QuickModBucket.STATS ||
                            QuickModClassifier.isGaugeThresholdLike(record) ||
                            QuickModClassifier.isNumericUnlockReq(record) ||
                            isDeductionCost ||
                            isLegacyStructural
                        ) null
                        else {
                            current.toLongOrNull()?.let { (it * 5L).coerceIn(1L, 999_999L).toString() }
                                ?: current.toDoubleOrNull()?.let { (it * 5.0).coerceIn(0.01, 999_999.0).toString() }
                        }
                    }
                    QuickModClassifier.PRESET_UNLOCK_ALL_ON -> {
                        when {
                            record.dataType == ValueDataType.BOOLEAN && QuickModClassifier.isExplicitUnlockLike(record) &&
                                !current.equals("true", ignoreCase = true) -> "true"
                            QuickModClassifier.isNumericUnlockReq(record) && (current.toIntOrNull() ?: 0) > 0 -> "0"
                            else -> null
                        }
                    }
                    else -> null
                }
                if (newValue != null && newValue != current) {
                    updates += record.copy(moddedValue = newValue)
                }
            }
            if (updates.isNotEmpty()) {
                database.withTransaction {
                    updates.chunked(500).forEach { chunk ->
                        database.modValueDao().upsertValues(chunk.map { it.toEntity() })
                    }
                }
                refreshProjectCounts(projectId)
            }
            updates.size
        }

    suspend fun batchMultiplyValues(projectId: String, category: String?, factor: Double): Int =
        withContext(Dispatchers.IO) {
            val candidates = database.modValueDao().getAllValues(projectId)
                .map { it.toDomain() }
                .filter { category == null || it.category == category }
            val updated = moddingEngine.applyMultiplier(candidates, factor)
            database.withTransaction {
                database.modValueDao().upsertValues(updated.map { it.toEntity() })
            }
            refreshProjectCounts(projectId)
            moddingEngine.computeDiffCount(updated)
        }

    suspend fun upsertGlossaryTerm(projectId: String, source: String, target: String) =
        withContext(Dispatchers.IO) {
            if (source.isBlank() || target.isBlank()) return@withContext
            val entity = GlossaryTermEntity(
                id = "${projectId}_${source.trim().lowercase().hashCode()}",
                projectId = projectId,
                sourceTerm = source.trim(),
                targetTerm = target.trim(),
                category = "General",
                note = null
            )
            database.glossaryDao().upsertTerm(entity)
        }

    suspend fun deleteGlossaryTerm(termId: String) = withContext(Dispatchers.IO) {
        database.glossaryDao().deleteTermById(termId)
    }

    suspend fun exportManualTransJson(projectId: String, destinationUri: Uri): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val entries = database.translationDao().getAllEntries(projectId).map { it.toDomain() }
                val temp = File(context.cacheDir, "ManualTransFile_out.json")
                val count = MToolManualTransExporter.exportManualTransJson(entries, temp)
                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    temp.inputStream().use { it.copyTo(out) }
                } ?: error("Không ghi được file đầu ra.")
                temp.delete()
                count
            }
        }

    suspend fun exportPatchedFolderToSaf(projectId: String, destinationTreeUri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val project = database.projectDao().getProjectById(projectId)?.toDomain()
                    ?: error("Không tìm thấy dự án.")
                val workspaceDir = File(project.internalWorkspacePath)
                val entries = database.translationDao().getAllEntries(projectId).map { it.toDomain() }
                val values = database.modValueDao().getAllValues(projectId).map { it.toDomain() }

                val stagedOut = File(context.cacheDir, "patched_${project.id}").apply {
                    if (exists()) deleteRecursively()
                }
                folderExporter.applyFolderPatchWithOptions(
                    workspaceDir = workspaceDir,
                    entries = entries,
                    moddedValues = values,
                    outputDir = stagedOut,
                    injectVietnameseFont = preferences.injectVietnameseFont,
                    injectInGameModMenu = preferences.injectInGameModMenu
                )

                val rootDoc = DocumentFile.fromTreeUri(context, destinationTreeUri)
                    ?: error("Không mở được thư mục đích.")
                val outFolderDoc = rootDoc.findFile("${project.name}_Patched")
                    ?: rootDoc.createDirectory("${project.name}_Patched")
                    ?: rootDoc

                copyLocalDirToSaf(stagedOut, outFolderDoc)
                stagedOut.deleteRecursively()
                outFolderDoc.name ?: "PatchedFolder"
            }
        }

    suspend fun repackAndSignApk(projectId: String, destinationApkUri: Uri): Result<Boolean> =
        withContext(Dispatchers.IO) {
            runCatching {
                val project = database.projectDao().getProjectById(projectId)?.toDomain()
                    ?: error("Không tìm thấy dự án.")
                val workspaceDir = File(project.internalWorkspacePath)
                require(File(workspaceDir, "AndroidManifest.xml").isFile) {
                    "Dự án '${project.name}' là thư mục game PC (không phải file APK gốc). Hãy dùng nút 'Port PC → APK độc lập' ngay bên dưới để đóng gói thành file APK!"
                }
                val entries = database.translationDao().getAllEntries(projectId).map { it.toDomain() }
                val values = database.modValueDao().getAllValues(projectId).map { it.toDomain() }

                val stagedDir = File(context.cacheDir, "apk_stage_${project.id}").apply {
                    if (exists()) deleteRecursively()
                }
                folderExporter.applyFolderPatchWithOptions(
                    workspaceDir = workspaceDir,
                    entries = entries,
                    moddedValues = values,
                    outputDir = stagedDir,
                    injectVietnameseFont = preferences.injectVietnameseFont,
                    injectInGameModMenu = preferences.injectInGameModMenu
                )
                // If this was an APK with assets/, ensure ManualTransFile.json is also patched into assets if RPG Maker
                val unsignedApk = File(context.cacheDir, "${project.id}_unsigned.apk")
                val signedApk = File(context.cacheDir, "${project.id}_signed.apk")
                val keystore = File(context.filesDir, "keys/gms_local.p12")

                apkSigner.repackDirectoryToAlignedApk(stagedDir, unsignedApk)
                apkSigner.ensureOrCreateLocalKeystore(keystore)
                apkSigner.signApk(
                    inputApk = unsignedApk,
                    outputApk = signedApk,
                    keystoreFile = keystore,
                    storePassword = ApkRepackSigner.DEFAULT_PASS,
                    keyAlias = ApkRepackSigner.DEFAULT_ALIAS,
                    keyPassword = ApkRepackSigner.DEFAULT_PASS
                )
                val verification = apkSigner.verifyApk(signedApk)
                context.contentResolver.openOutputStream(destinationApkUri)?.use { out ->
                    signedApk.inputStream().use { it.copyTo(out) }
                } ?: error("Không ghi được file APK đầu ra.")

                stagedDir.deleteRecursively()
                unsignedApk.delete()
                signedApk.delete()
                verification.verified
            }
        }

    suspend fun portPcProjectToStandaloneApk(
        projectId: String,
        destinationApkUri: Uri,
        profile: AndroidPortBuilder.PortProfile,
        appLabel: String,
        packageName: String,
        orientation: String,
        showGamepad: Boolean,
        byoTemplateApkUri: Uri? = null
    ): Result<AndroidPortBuilder.PortBuildResult> = withContext(Dispatchers.IO) {
        runCatching {
            val project = database.projectDao().getProjectById(projectId)?.toDomain()
                ?: error("Không tìm thấy dự án.")
            val workspaceDir = File(project.internalWorkspacePath)
            val entries = database.translationDao().getAllEntries(projectId).map { it.toDomain() }
            val values = database.modValueDao().getAllValues(projectId).map { it.toDomain() }

            val stagedGameDir = File(context.cacheDir, "port_game_stage_${project.id}").apply {
                if (exists()) deleteRecursively()
            }
            val templateFile = File(context.cacheDir, "port_template_${System.currentTimeMillis()}.apk")
            val signedOutApk = File(context.cacheDir, "port_out_${project.id}.apk")
            val keystore = File(context.filesDir, "keys/gms_local.p12")

            try {
                // 1. Apply translations, modded values, Vietnamese font & [MOD] menu into a clean staged copy
                folderExporter.applyFolderPatchWithOptions(
                    workspaceDir = workspaceDir,
                    entries = entries,
                    moddedValues = values,
                    outputDir = stagedGameDir,
                    injectVietnameseFont = preferences.injectVietnameseFont,
                    injectInGameModMenu = preferences.injectInGameModMenu
                )

                // 2. Prepare Template APK (built-in gms-web-shell.apk or user's BYO Godot/Ren'Py template)
                if (profile.requiresByoTemplateApk) {
                    val uri = byoTemplateApkUri
                        ?: error("Profile ${profile.label} cần chọn file Template APK (Godot/Ren'Py) trước khi build.")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        templateFile.outputStream().use { out -> input.copyTo(out) }
                    } ?: error("Không đọc được file Template APK đã chọn.")
                } else {
                    context.assets.open("port-templates/gms-web-shell.apk").use { input ->
                        templateFile.outputStream().use { out -> input.copyTo(out) }
                    }
                }

                // 3. Resolve BYO WASM runtime if profile needs woditor.wasm / easyrpg-player.wasm
                val runtimeDir = if (profile.requiresByoWasmRuntime) {
                    byoManager.resolveServeRoot()
                        ?: error("Chưa nạp gói WASM Runtime (ví dụ Browser Woditor ZIP). Hãy nạp ở thẻ Runtime bên trên trước.")
                } else null

                val buildResult = portBuilder.buildStandaloneApk(
                    AndroidPortBuilder.PortRequest(
                        profile = profile,
                        sourceGameDir = stagedGameDir,
                        templateApkFile = templateFile,
                        outputApkFile = signedOutApk,
                        keystoreFile = keystore,
                        appLabel = appLabel.trim().ifBlank { project.name },
                        packageName = packageName.trim().ifBlank { BinaryAxmlPatcher.buildSafePackageName(project.name) },
                        orientation = orientation,
                        showGamepad = showGamepad,
                        enableNwShim = true,
                        byoRuntimeDir = runtimeDir
                    )
                )

                context.contentResolver.openOutputStream(destinationApkUri)?.use { out ->
                    signedOutApk.inputStream().use { it.copyTo(out) }
                } ?: error("Không ghi được file APK đầu ra.")

                buildResult
            } finally {
                stagedGameDir.deleteRecursively()
                templateFile.delete()
                signedOutApk.delete()
            }
        }
    }

    data class LoadedSavePayload(
        val decoded: UniversalSaveCodec.DecodedUniversalSave,
        val originalBytes: ByteArray,
        val tempFile: File? = null
    )

    suspend fun loadSaveFromUri(uri: Uri): Result<LoadedSavePayload> =
        withContext(Dispatchers.IO) {
            runCatching {
                val origName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "save.dat"
                val ext = origName.substringAfterLast('.', "dat").take(12).filter { it.isLetterOrDigit() }.ifBlank { "dat" }
                val temp = File(context.cacheDir, "edit_save_${System.currentTimeMillis()}.$ext")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { out -> input.copyTo(out) }
                } ?: error("Không đọc được file save.")
                val origBytes = temp.readBytes()
                if (SqliteSaveCodec.isSqliteFile(temp)) {
                    LoadedSavePayload(
                        decoded = SqliteSaveCodec.decodeSqliteFile(temp),
                        originalBytes = origBytes,
                        tempFile = temp
                    )
                } else {
                    val decoded = UniversalSaveCodec.decodeFile(temp)
                    temp.delete()
                    LoadedSavePayload(decoded = decoded, originalBytes = origBytes, tempFile = null)
                }
            }
        }

    suspend fun loadSaveFromAndroidDataPath(savePath: String): Result<LoadedSavePayload> =
        withContext(Dispatchers.IO) {
            runCatching {
                val temp = shizukuBridge.readSaveBytesToTemp(savePath).getOrThrow()
                val origBytes = temp.readBytes()
                if (SqliteSaveCodec.isSqliteFile(temp)) {
                    LoadedSavePayload(
                        decoded = SqliteSaveCodec.decodeSqliteFile(temp),
                        originalBytes = origBytes,
                        tempFile = temp
                    )
                } else {
                    val decoded = UniversalSaveCodec.decodeFile(temp)
                    temp.delete()
                    LoadedSavePayload(decoded = decoded, originalBytes = origBytes, tempFile = null)
                }
            }
        }

    suspend fun discoverAndroidDataSaves(
        packageFilter: String? = null,
        activeProjectId: String? = null
    ): List<ShizukuSaveBridge.DiscoveredSaveFile> =
        withContext(Dispatchers.IO) {
            val androidSaves = shizukuBridge.discoverAndroidDataSaves(packageFilter)
            val workspaceSaves = if (activeProjectId != null && packageFilter.isNullOrBlank()) {
                val proj = database.projectDao().getProjectById(activeProjectId)
                if (proj != null) {
                    shizukuBridge.discoverWorkspaceSaves(File(proj.internalWorkspacePath), proj.name)
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
            workspaceSaves + androidSaves
        }

    suspend fun restoreAndroidDataSaveBackup(savePath: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            shizukuBridge.restoreOriginalBackup(savePath)
        }

    suspend fun writeEditedSaveToUri(
        uri: Uri,
        originalBytes: ByteArray,
        decoded: UniversalSaveCodec.DecodedUniversalSave,
        tempSqliteFile: File?,
        updatedFields: Map<String, String>,
        newGold: Int?,
        switches: Map<Int, Boolean>,
        variables: Map<Int, String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            shizukuBridge.backupSafOriginalBytes(uri.lastPathSegment ?: "saf_save", originalBytes)
            val encoded = encodeSavePayload(decoded, tempSqliteFile, updatedFields, newGold, switches, variables)
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(encoded)
            } ?: error("Không ghi đè được file save.")
            tempSqliteFile?.delete()
            Unit
        }
    }

    suspend fun writeEditedSaveToAndroidDataPath(
        savePath: String,
        originalBytes: ByteArray,
        decoded: UniversalSaveCodec.DecodedUniversalSave,
        tempSqliteFile: File?,
        updatedFields: Map<String, String>,
        newGold: Int?,
        switches: Map<Int, Boolean>,
        variables: Map<Int, String>
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = encodeSavePayload(decoded, tempSqliteFile, updatedFields, newGold, switches, variables)
            val backupFile = shizukuBridge.writeSaveBytesWithBackup(savePath, originalBytes, encoded).getOrThrow()
            tempSqliteFile?.delete()
            backupFile
        }
    }

    private fun encodeSavePayload(
        decoded: UniversalSaveCodec.DecodedUniversalSave,
        tempSqliteFile: File?,
        updatedFields: Map<String, String>,
        newGold: Int?,
        switches: Map<Int, Boolean>,
        variables: Map<Int, String>
    ): ByteArray {
        if (decoded.format == UniversalSaveCodec.UniversalFormat.SQLITE_TABLE) {
            val dbFile = tempSqliteFile ?: File(decoded.rawText)
            return SqliteSaveCodec.applyEditsToSqliteCopy(dbFile, updatedFields)
        }
        return UniversalSaveCodec.applyEditsAndEncode(
            decoded = decoded,
            updatedFields = updatedFields,
            newRpgGold = newGold,
            updatedRpgSwitches = switches,
            updatedRpgVariables = variables
        )
    }

    suspend fun importByoWoditorRuntime(uri: Uri): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                byoManager.importRuntimeZip(input).getOrThrow()
            } ?: error("Không đọc được gói runtime Browser Woditor.")
            byoManager.isRuntimeInstalled()
        }
    }

    fun isByoWoditorInstalled(): Boolean = byoManager.isRuntimeInstalled()

    suspend fun translateModVariableNamesWithAi(projectId: String, maxUniqueNames: Int = 90): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val allValues = database.modValueDao().getAllValues(projectId).map { it.toDomain() }
                val cjkOrUntranslatedRegex = Regex("""[\u3040-\u30ff\u4e00-\u9fff\uac00-\ud7af]""")
                val opSuffixRegex = Regex("""(\s*\((?:[+\-]?=)\s*-?\d+(?:\.\d+)?\)\s*)$""")

                // Group records by clean base displayName (excluding operator suffix like " (-= 10000)")
                val baseToRecords = linkedMapOf<String, MutableList<Pair<GameValueRecord, String>>>()
                for (rec in allValues) {
                    val m = opSuffixRegex.find(rec.displayName)
                    val opSuffix = m?.groupValues?.get(1).orEmpty()
                    val base = if (m != null) rec.displayName.removeRange(m.range).trim() else rec.displayName.trim()
                    if (base.isBlank() || !cjkOrUntranslatedRegex.containsMatchIn(base)) continue
                    baseToRecords.getOrPut(base) { mutableListOf() }.add(rec to opSuffix)
                }

                val targetBases = baseToRecords.keys.take(maxUniqueNames)
                if (targetBases.isEmpty()) return@runCatching 0

                val glossary = database.glossaryDao().getAllTerms(projectId).map { it.toDomain() }
                val translator = activeTranslator()
                var updatedRecords = 0

                for (chunk in targetBases.chunked(30)) {
                    val fakeEntries = chunk.mapIndexed { idx, baseName ->
                        TranslationEntry(
                            id = "var_name_$idx",
                            projectId = projectId,
                            eventNodeId = null,
                            sourceFile = "ModVariables",
                            jsonOrBinaryPath = "var::$idx",
                            speaker = "Game Variable / Event Name",
                            originalText = baseName
                        )
                    }
                    val translated = translator.translateBatch(
                        entries = fakeEntries,
                        targetLanguage = preferences.targetLanguage,
                        glossary = glossary
                    )
                    database.withTransaction {
                        chunk.forEachIndexed { idx, baseName ->
                            val viName = translated["var_name_$idx"]?.trim()
                            if (!viName.isNullOrBlank() && viName != baseName) {
                                for ((rec, opSuffix) in baseToRecords[baseName].orEmpty()) {
                                    database.modValueDao().updateDisplayName(rec.id, "$viName$opSuffix")
                                    updatedRecords++
                                }
                            }
                        }
                    }
                }
                updatedRecords
            }
        }

    suspend fun syncLiveManualTransJson(projectId: String, applyBinaryPatchForRunner: Boolean = false) =
        withContext(Dispatchers.IO) {
            val project = database.projectDao().getProjectById(projectId) ?: return@withContext
            val workspaceDir = File(project.internalWorkspacePath)
            if (!workspaceDir.isDirectory) return@withContext
            val entries = database.translationDao().getAllEntries(projectId).map { it.toDomain() }
            MToolManualTransExporter.exportManualTransJson(
                entries = entries,
                outputFile = File(workspaceDir, "ManualTransFile.json")
            )

            // For WOLF RPG (Browser Woditor) and non-RPG-Maker HTML5 games, apply translations & modded
            // values directly to the live runner workspace (with clean _gms_orig_backup/ preservation)
            // so translated Vietnamese dialogue & modded shop/stats appear immediately in-game!
            val engine = runCatching { GameEngine.valueOf(project.engine) }.getOrDefault(GameEngine.UNKNOWN)
            val needsWorkspacePatch = applyBinaryPatchForRunner && (
                engine == GameEngine.WOLF_RPG ||
                    engine == GameEngine.UNKNOWN ||
                    File(workspaceDir, "asset_manifest.json").isFile ||
                    File(workspaceDir, "assets/public/asset_manifest.json").isFile
                )
            if (needsWorkspacePatch) {
                val values = database.modValueDao().getAllValues(projectId).map { it.toDomain() }
                val activeTrans = entries.filter { !it.translatedText.isNullOrBlank() }
                val activeMods = values.filter { it.moddedValue != null && it.moddedValue != it.originalValue }
                val stamp = buildString {
                    append(activeTrans.size).append(':')
                    append(activeMods.size).append(':')
                    append(activeTrans.fold(17L) { acc, e -> acc * 31L + (e.translatedText?.hashCode() ?: 0) }).append(':')
                    append(activeMods.fold(17L) { acc, m -> acc * 31L + (m.moddedValue?.hashCode() ?: 0) })
                }
                val stampFile = File(workspaceDir, "${FolderPatchExporter.LIVE_BACKUP_DIR_NAME}/.patch_stamp")
                val prevStamp = if (stampFile.isFile) runCatching { stampFile.readText(Charsets.UTF_8) }.getOrNull() else null
                if (stamp != prevStamp) {
                    if (activeTrans.isEmpty() && activeMods.isEmpty()) {
                        folderExporter.restoreOriginalWorkspaceFromBackup(workspaceDir)
                    } else {
                        folderExporter.applyLiveWorkspacePatchWithBackup(workspaceDir, activeTrans, activeMods)
                        stampFile.parentFile?.mkdirs()
                        stampFile.writeText(stamp, Charsets.UTF_8)
                    }
                }
            }
        }

    suspend fun seedDemoProject(): Result<GameProject> = withContext(Dispatchers.IO) {
        runCatching {
            val projectId = "demo_aethelgard_mz"
            val workspaceDir = File(context.filesDir, "workspaces/$projectId").apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }
            val dataDir = File(workspaceDir, "data").apply { mkdirs() }
            val jsDir = File(workspaceDir, "js").apply { mkdirs() }
            File(jsDir, "rmmz_core.js").writeText("// RMMZ Demo Runtime Stub")

            File(dataDir, "System.json").writeText(
                """
                {
                  "gameTitle": "Chronicles of Aethelgard",
                  "currencyUnit": "G",
                  "switches": ["", "GuildGateOpen", "UnlockGallery"],
                  "variables": ["", "MonsterCount", "QuestReward"]
                }
                """.trimIndent()
            )
            File(dataDir, "MapInfos.json").writeText("""[null, {"id":1,"name":"Thị trấn Khởi Đầu","parentId":0}]""")
            File(dataDir, "Map001.json").writeText(
                """
                {
                  "displayName": "Town Square",
                  "events": [
                    null,
                    {
                      "id": 4,
                      "name": "Aria_NPC",
                      "pages": [{
                        "list": [
                          {"code": 101, "indent": 0, "parameters": ["", 0, 0, 2, "Aria"]},
                          {"code": 401, "indent": 0, "parameters": ["\\C[1]\\N[1]\\C[0]、この遺跡の奥には\\V[1]体の魔物がいるわ！"]},
                          {"code": 102, "indent": 0, "parameters": [["Enter Ruins", "Return to Town"], 1, 0, 2, 0]},
                          {"code": 122, "indent": 0, "parameters": [1, 1, 0, 0, 15]},
                          {"code": 125, "indent": 0, "parameters": [0, 0, 500]}
                        ]
                      }]
                    }
                  ]
                }
                """.trimIndent()
            )
            File(dataDir, "Items.json").writeText(
                """[null, {"id": 1, "name": "Elixir of Dawn", "description": "Restores full HP and MP.", "price": 1200}]"""
            )
            File(dataDir, "Enemies.json").writeText(
                """[null, {"id": 1, "name": "Shadow Slime", "exp": 45, "gold": 80, "params": [320, 0, 24, 12, 10, 10, 15, 10], "dropItems": [{"kind":1,"dataId":1,"denominator":5}]}]"""
            )

            // Interactive HTML5 RPG Maker-compatible test canvas for instant WebView Runner + Live Hook testing
            File(workspaceDir, "index.html").writeText(
                """
                <!DOCTYPE html>
                <html>
                <head>
                  <meta charset="utf-8"/>
                  <meta name="viewport" content="width=device-width,initial-scale=1"/>
                  <title>Aethelgard Demo Runner</title>
                  <style>
                    body { margin:0; background:#0b0e14; color:#f1f5f9; font-family:sans-serif; padding:24px; }
                    .box { background:#181f2e; border:1px solid #273147; border-radius:16px; padding:16px; margin-bottom:14px; }
                    button { background:#6366f1; color:white; border:none; padding:10px 14px; border-radius:10px; font-weight:600; }
                  </style>
                </head>
                <body>
                  <div class="box">
                    <h2>Chronicles of Aethelgard (WebView Demo)</h2>
                    <p id="status">Đang khởi tạo RPG Maker Hook...</p>
                    <p id="dialogue"></p>
                    <button onclick="showNextDialogue()">Đọc hội thoại từ Game_Message</button>
                  </div>
                  <script>
                    window.Game_Message = function(){};
                    Game_Message.prototype.add = function(t){ document.getElementById('dialogue').innerText = t; };
                    Game_Message.prototype.setChoices = function(c){};
                    window.Window_Base = function(){};
                    Window_Base.prototype.convertEscapeCharacters = function(t){ return t; };
                    window.Bitmap = function(){};
                    Bitmap.prototype.drawText = function(t){};
                    window.${'$'}gameParty = { _gold: 500, gold: function(){ return this._gold; }, members: function(){ return [{recoverAll:function(){}}]; } };
                    window.${'$'}gameVariables = { _d: [null, 15, 500], setValue: function(id, v){ this._d[id]=v; updateHud(); } };
                    window.${'$'}gameSwitches = { _d: [null, false, false], setValue: function(id, v){ this._d[id]=v; updateHud(); } };
                    window.${'$'}gamePlayer = { _through: false, setThrough: function(b){ this._through = b; updateHud(); } };
                    const msg = new Game_Message();
                    function updateHud() {
                      document.getElementById('status').innerText =
                        'Gold: ' + ${'$'}gameParty.gold() + ' | Var[1]: ' + ${'$'}gameVariables._d[1] +
                        ' | Switch[1]: ' + ${'$'}gameSwitches._d[1] + ' | NoClip: ' + ${'$'}gamePlayer._through;
                    }
                    function showNextDialogue() {
                      msg.add("\\C[1]\\N[1]\\C[0]、この遺跡の奥には\\V[1]体の魔物がいるわ！");
                    }
                    window.addEventListener('load', function(){ setTimeout(function(){ updateHud(); showNextDialogue(); }, 250); });
                  </script>
                </body>
                </html>
                """.trimIndent()
            )

            val project = importer.parseAndPersistWorkspace(
                projectId = projectId,
                projectName = "Chronicles of Aethelgard (Demo)",
                sourceType = ProjectSourceType.PC_FOLDER,
                sourcePath = "internal://demo_aethelgard_mz",
                workspaceDir = workspaceDir
            )
            upsertGlossaryTerm(projectId, "魔物", "ma vật")
            syncLiveManualTransJson(projectId)
            project
        }
    }

    private suspend fun refreshProjectCounts(projectId: String) {
        val total = database.translationDao().countTotal(projectId)
        val translated = database.translationDao().countTranslated(projectId)
        val modded = database.modValueDao().countModded(projectId)
        database.projectDao().updateCounts(
            projectId = projectId,
            totalEntries = total,
            translatedEntries = translated,
            moddedValues = modded,
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    private fun copyLocalDirToSaf(localDir: File, targetDoc: DocumentFile) {
        for (child in localDir.listFiles().orEmpty()) {
            if (child.isDirectory) {
                val sub = targetDoc.findFile(child.name) ?: targetDoc.createDirectory(child.name) ?: continue
                copyLocalDirToSaf(child, sub)
            } else if (child.isFile) {
                targetDoc.findFile(child.name)?.delete()
                val fileDoc = targetDoc.createFile("application/octet-stream", child.name) ?: continue
                context.contentResolver.openOutputStream(fileDoc.uri)?.use { out ->
                    child.inputStream().buffered().use { it.copyTo(out) }
                }
            }
        }
    }
}
