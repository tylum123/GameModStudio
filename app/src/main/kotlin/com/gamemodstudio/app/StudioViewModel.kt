package com.gamemodstudio.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.gamemodstudio.app.data.GameModRepository
import com.gamemodstudio.app.data.ImportProgress
import com.gamemodstudio.app.data.ShizukuSaveBridge
import com.gamemodstudio.app.data.StudioPreferences
import com.gamemodstudio.feature.exporter.AndroidPortBuilder
import com.gamemodstudio.feature.exporter.BinaryAxmlPatcher
import java.io.File
import com.gamemodstudio.core.db.GameModDatabase
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameProject
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.parser.UniversalSaveCodec
import com.gamemodstudio.feature.modder.QuickModClassifier
import com.gamemodstudio.feature.modder.QuickModItem
import com.gamemodstudio.feature.modder.WorkspaceFileEntry
import com.gamemodstudio.feature.translator.AiProviderType
import com.gamemodstudio.feature.translator.AiTranslationConfig
import com.gamemodstudio.feature.translator.AutoTranslatePreflightReport
import com.gamemodstudio.feature.translator.AutoTranslateProgress
import com.gamemodstudio.feature.translator.TranslationFilterOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SaveEditorUiState(
    val sourceUri: Uri? = null,
    val androidDataPath: String? = null,
    val originalBytes: ByteArray = ByteArray(0),
    val tempSqliteFile: File? = null,
    val hasBackup: Boolean = false,
    val decoded: UniversalSaveCodec.DecodedUniversalSave
)

data class PendingPortConfig(
    val profile: AndroidPortBuilder.PortProfile,
    val appLabel: String,
    val packageName: String,
    val orientation: String = "landscape",
    val showGamepad: Boolean = true,
    val byoTemplateApkUri: Uri? = null
)

data class RawFileEditorUiState(
    val projectId: String,
    val relativePath: String,
    val content: String
)

data class StudioUiState(
    val activeProjectId: String? = null,
    val translationQuery: String = "",
    val translationStatusFilter: TranslationStatus? = null,
    val modderQuery: String = "",
    val modderCategoryFilter: String? = null,
    val importProgress: ImportProgress? = null,
    val isTranslatingAi: Boolean = false,
    val autoTranslateProgress: AutoTranslateProgress? = null,
    val preflightReport: AutoTranslatePreflightReport? = null,
    val preflightFilterOptions: TranslationFilterOptions = TranslationFilterOptions(),
    val isCheckingBalance: Boolean = false,
    val balanceCheckStatus: String? = null,
    val aiProvider: AiProviderType = AiProviderType.DEEPSEEK,
    val deepseekApiKey: String = "",
    val deepseekBaseUrl: String = AiProviderType.DEEPSEEK.defaultBaseUrl,
    val deepseekModel: String = AiProviderType.DEEPSEEK.defaultModel,
    val geminiApiKey: String = "",
    val customOpenAiApiKey: String = "",
    val customOpenAiBaseUrl: String = AiProviderType.OPENAI_COMPATIBLE.defaultBaseUrl,
    val customOpenAiModel: String = AiProviderType.OPENAI_COMPATIBLE.defaultModel,
    val aiBatchSize: Int = 30,
    val aiConcurrency: Int = 3,
    val aiSkipTechnicalStrings: Boolean = true,
    val aiCjkOnly: Boolean = true,
    val aiDisableThinking: Boolean = true,
    val targetLanguage: String = "Vietnamese",
    val injectVietnameseFont: Boolean = true,
    val injectInGameModMenu: Boolean = true,
    val byoWoditorInstalled: Boolean = false,
    val saveEditorState: SaveEditorUiState? = null,
    val showSaveHubSheet: Boolean = false,
    val shizukuStatus: ShizukuSaveBridge.ShizukuStatus = ShizukuSaveBridge.ShizukuStatus.NOT_INSTALLED,
    val discoveredSaves: List<ShizukuSaveBridge.DiscoveredSaveFile> = emptyList(),
    val vaultBackups: List<ShizukuSaveBridge.VaultBackupSummary> = emptyList(),
    val isScanningSaves: Boolean = false,
    val isRescanningModValues: Boolean = false,
    val isTranslatingVarNames: Boolean = false,
    val isPortingApk: Boolean = false,
    val pendingPortConfig: PendingPortConfig? = null,
    val rawFileEditorState: RawFileEditorUiState? = null
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val database = GameModDatabase.getInstance(application)
    private val preferences = StudioPreferences(application)
    private val repository = GameModRepository(application, database, preferences)

    private val _uiState = MutableStateFlow(
        StudioUiState(
            aiProvider = preferences.aiProvider,
            deepseekApiKey = preferences.deepseekApiKey,
            deepseekBaseUrl = preferences.deepseekBaseUrl,
            deepseekModel = preferences.deepseekModel,
            geminiApiKey = preferences.geminiApiKey,
            customOpenAiApiKey = preferences.customOpenAiApiKey,
            customOpenAiBaseUrl = preferences.customOpenAiBaseUrl,
            customOpenAiModel = preferences.customOpenAiModel,
            aiBatchSize = preferences.aiBatchSize,
            aiConcurrency = preferences.aiConcurrency,
            aiSkipTechnicalStrings = preferences.aiSkipTechnicalStrings,
            aiCjkOnly = preferences.aiCjkOnly,
            aiDisableThinking = preferences.aiDisableThinking,
            preflightFilterOptions = TranslationFilterOptions(
                skipTechnicalStrings = preferences.aiSkipTechnicalStrings,
                cjkOnly = preferences.aiCjkOnly
            ),
            targetLanguage = preferences.targetLanguage,
            injectVietnameseFont = preferences.injectVietnameseFont,
            injectInGameModMenu = preferences.injectInGameModMenu,
            byoWoditorInstalled = repository.isByoWoditorInstalled()
        )
    )
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()

    private var autoTranslateJob: Job? = null

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    private val filesRefreshTrigger = MutableStateFlow(0)

    val projects: StateFlow<List<GameProject>> = repository.observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeProject: StateFlow<GameProject?> = combine(projects, _uiState) { list, state ->
        val activeId = state.activeProjectId ?: return@combine null
        list.firstOrNull { it.id == activeId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pagedTranslations: Flow<PagingData<TranslationEntry>> = combine(
        activeProject,
        _uiState.debounce(200)
    ) { proj, state ->
        Triple(proj?.id, state.translationQuery, state.translationStatusFilter)
    }.distinctUntilChanged().flatMapLatest { (projectId, query, status) ->
        if (projectId == null) flowOf(PagingData.empty())
        else repository.pagingTranslations(projectId, query, status)
    }.cachedIn(viewModelScope)

    val pagedValues: Flow<PagingData<GameValueRecord>> = combine(
        activeProject,
        _uiState.debounce(200)
    ) { proj, state ->
        Triple(proj?.id, state.modderCategoryFilter, state.modderQuery)
    }.distinctUntilChanged().flatMapLatest { (projectId, category, query) ->
        if (projectId == null) flowOf(PagingData.empty())
        else repository.pagingValues(projectId, category, query)
    }.cachedIn(viewModelScope)

    val events: StateFlow<List<EventNode>> = activeProject
        .flatMapLatest { proj ->
            if (proj == null) flowOf(emptyList()) else repository.observeEvents(proj.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val categories: StateFlow<List<String>> = activeProject
        .flatMapLatest { proj ->
            if (proj == null) flowOf(emptyList()) else repository.observeCategories(proj.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val glossary: StateFlow<List<GlossaryTerm>> = activeProject
        .flatMapLatest { proj ->
            if (proj == null) flowOf(emptyList()) else repository.observeGlossary(proj.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val quickModItems: StateFlow<List<QuickModItem>> = activeProject
        .flatMapLatest { proj ->
            if (proj == null) flowOf(emptyList()) else repository.observeQuickModItems(proj.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val workspaceFiles: StateFlow<List<WorkspaceFileEntry>> = combine(
        activeProject,
        _uiState.map { it.modderQuery }.debounce(250).distinctUntilChanged(),
        filesRefreshTrigger
    ) { proj, query, _ -> proj?.id to query }
        .flatMapLatest { (projectId, query) ->
            if (projectId == null) {
                flowOf(emptyList())
            } else {
                flow { emit(repository.listWorkspaceFiles(projectId, contentQuery = query)) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectProject(project: GameProject) {
        _uiState.update {
            it.copy(
                activeProjectId = project.id,
                translationQuery = "",
                translationStatusFilter = null,
                modderQuery = "",
                modderCategoryFilter = null
            )
        }
    }

    fun closeActiveProject() {
        val hadActive = _uiState.value.activeProjectId != null
        _uiState.update {
            it.copy(
                activeProjectId = null,
                translationQuery = "",
                translationStatusFilter = null,
                modderQuery = "",
                modderCategoryFilter = null,
                rawFileEditorState = null
            )
        }
        if (hadActive) {
            _messages.tryEmit("Đã tắt dự án đang mở")
        }
    }

    fun rescanProject(project: GameProject) {
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = ImportProgress("Đang quét lại ${project.name}...", 0, 1)) }
            val result = repository.rescanProject(project.id) { prog ->
                _uiState.update { it.copy(importProgress = prog) }
            }
            _uiState.update { it.copy(importProgress = null) }
            result.onSuccess { updated ->
                val (valuesCount, eventsCount) = repository.getProjectSummaryCounts(updated.id)
                _uiState.update { it.copy(activeProjectId = updated.id) }
                filesRefreshTrigger.update { it + 1 }
                _messages.tryEmit("Đã quét lại ${updated.name}: ${updated.totalEntries} dòng dịch, $valuesCount biến Mod, $eventsCount Event")
            }.onFailure { err ->
                _messages.tryEmit("Lỗi quét lại: ${err.message}")
            }
        }
    }

    fun deleteProject(project: GameProject) {
        viewModelScope.launch {
            repository.deleteProject(project)
            _uiState.update { state ->
                if (state.activeProjectId == project.id) {
                    state.copy(
                        activeProjectId = null,
                        translationQuery = "",
                        translationStatusFilter = null,
                        modderQuery = "",
                        modderCategoryFilter = null,
                        rawFileEditorState = null
                    )
                } else {
                    state
                }
            }
            _messages.tryEmit("Đã xóa dự án ${project.name}")
        }
    }

    fun isWebRunnable(project: GameProject?): Boolean =
        project != null && repository.hasWebRunnableEntry(project)

    fun setTranslationQuery(query: String) {
        _uiState.update { it.copy(translationQuery = query) }
    }

    fun setTranslationStatusFilter(status: TranslationStatus?) {
        _uiState.update { it.copy(translationStatusFilter = status) }
    }

    fun setModderQuery(query: String) {
        _uiState.update { it.copy(modderQuery = query) }
    }

    fun setModderCategoryFilter(category: String?) {
        _uiState.update { it.copy(modderCategoryFilter = category) }
    }

    fun seedDemoProject() {
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = ImportProgress("Đang tạo dự án Demo MZ...", 0, 1)) }
            repository.seedDemoProject().onSuccess { proj ->
                _uiState.update { it.copy(activeProjectId = proj.id, importProgress = null) }
                _messages.tryEmit("Đã tạo dự án mẫu: ${proj.name}")
            }.onFailure { err ->
                _uiState.update { it.copy(importProgress = null) }
                _messages.tryEmit("Lỗi tạo demo: ${err.message}")
            }
        }
    }

    fun importPcFolder(uri: Uri) {
        viewModelScope.launch {
            val result = repository.importPcFolder(uri) { prog ->
                _uiState.update { it.copy(importProgress = prog) }
            }
            _uiState.update { it.copy(importProgress = null) }
            result.onSuccess { proj ->
                val (valuesCount, _) = repository.getProjectSummaryCounts(proj.id)
                _uiState.update { it.copy(activeProjectId = proj.id) }
                _messages.tryEmit("Đã nhập ${proj.name}: ${proj.totalEntries} dòng dịch, $valuesCount biến Mod (${proj.engine})")
            }.onFailure { err ->
                _messages.tryEmit("Lỗi nhập folder: ${err.message}")
            }
        }
    }

    fun importApkOrZip(uri: Uri) {
        viewModelScope.launch {
            val result = repository.importApkOrZip(uri) { prog ->
                _uiState.update { it.copy(importProgress = prog) }
            }
            _uiState.update { it.copy(importProgress = null) }
            result.onSuccess { proj ->
                val (valuesCount, _) = repository.getProjectSummaryCounts(proj.id)
                _uiState.update { it.copy(activeProjectId = proj.id) }
                val msg = if (valuesCount > 0) {
                    "Đã nhập ${proj.name}: ${proj.totalEntries} dòng dịch, $valuesCount biến Mod — mở tab Event & Mod để chỉnh"
                } else {
                    "Đã nhập ${proj.name}: ${proj.totalEntries} dòng dịch, 0 biến JSON/Lua rời — mở tab Event & Mod → File để soi cấu trúc APK"
                }
                _messages.tryEmit(msg)
            }.onFailure { err ->
                _messages.tryEmit("Lỗi nhập gói: ${err.message}")
            }
        }
    }

    fun updateTranslation(entryId: String, newText: String, markReviewed: Boolean) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            repository.updateTranslation(projId, entryId, newText, markReviewed)
            _messages.tryEmit("Đã lưu bản dịch")
        }
    }

    private fun hasActiveAiCredentials(): Boolean {
        val cfg = preferences.toAiTranslationConfig()
        val isLocal = cfg.baseUrl.contains("127.0.0.1") ||
            cfg.baseUrl.contains("localhost") ||
            cfg.baseUrl.contains("192.168.") ||
            cfg.baseUrl.contains("10.0.")
        return cfg.apiKey.isNotBlank() || isLocal
    }

    fun runAiBatchTranslate() {
        val projId = activeProject.value?.id ?: return
        if (!hasActiveAiCredentials()) {
            _messages.tryEmit("Chưa có API Key cho ${preferences.aiProvider.displayName} — hãy mở Cài đặt AI.")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isTranslatingAi = true) }
            val result = repository.runGeminiBatchTranslate(projId, batchLimit = preferences.aiBatchSize)
            _uiState.update { it.copy(isTranslatingAi = false) }
            result.onSuccess { count ->
                _messages.tryEmit(
                    if (count > 0) "${preferences.aiProvider.displayName} đã dịch $count dòng (đã lọc biến hệ thống & giữ mã game)."
                    else "Không còn dòng hợp lệ chưa dịch (kiểm tra lại bộ lọc CJK nếu đây là game tiếng Anh)."
                )
            }.onFailure { err ->
                _messages.tryEmit("Lỗi dịch AI: ${err.message}")
            }
        }
    }

    fun openAutoTranslatePreflight() {
        val projId = activeProject.value?.id ?: return
        val initialOptions = TranslationFilterOptions(
            skipTechnicalStrings = preferences.aiSkipTechnicalStrings,
            cjkOnly = preferences.aiCjkOnly
        )
        viewModelScope.launch {
            repository.analyzeAutoTranslatePreflight(projId, initialOptions)
                .onSuccess { report ->
                    // Auto-disable CJK-only filter when project has 0 CJK lines left and real English/Latin lines waiting
                    if (initialOptions.cjkOnly && report.uniqueStringsToSend == 0 && report.skippedNonCjkCount > 0) {
                        val englishOptions = initialOptions.copy(cjkOnly = false)
                        preferences.aiCjkOnly = false
                        repository.analyzeAutoTranslatePreflight(projId, englishOptions)
                            .onSuccess { engReport ->
                                _uiState.update {
                                    it.copy(
                                        aiCjkOnly = false,
                                        preflightFilterOptions = englishOptions,
                                        preflightReport = engReport
                                    )
                                }
                            }
                            .onFailure {
                                _uiState.update {
                                    it.copy(
                                        preflightFilterOptions = initialOptions,
                                        preflightReport = report
                                    )
                                }
                            }
                    } else {
                        _uiState.update {
                            it.copy(
                                preflightFilterOptions = initialOptions,
                                preflightReport = report
                            )
                        }
                    }
                }
                .onFailure { err ->
                    _messages.tryEmit("Lỗi phân tích trước khi dịch: ${err.message}")
                }
        }
    }

    fun updatePreflightFilter(skipTechnical: Boolean, cjkOnly: Boolean) {
        val projId = activeProject.value?.id ?: return
        preferences.aiSkipTechnicalStrings = skipTechnical
        preferences.aiCjkOnly = cjkOnly
        val options = TranslationFilterOptions(skipTechnicalStrings = skipTechnical, cjkOnly = cjkOnly)
        _uiState.update {
            it.copy(
                aiSkipTechnicalStrings = skipTechnical,
                aiCjkOnly = cjkOnly,
                preflightFilterOptions = options
            )
        }
        viewModelScope.launch {
            repository.analyzeAutoTranslatePreflight(projId, options)
                .onSuccess { report ->
                    _uiState.update { it.copy(preflightReport = report) }
                }
        }
    }

    fun dismissAutoTranslatePreflight() {
        _uiState.update { it.copy(preflightReport = null) }
    }

    fun startAutoTranslateFullGame() {
        val projId = activeProject.value?.id ?: return
        if (!hasActiveAiCredentials()) {
            _messages.tryEmit("Chưa có API Key cho ${preferences.aiProvider.displayName} — hãy cấu hình trong Cài đặt AI trước.")
            return
        }
        val filterOptions = _uiState.value.preflightFilterOptions
        _uiState.update { it.copy(preflightReport = null) }

        autoTranslateJob?.cancel()
        autoTranslateJob = viewModelScope.launch {
            val result = repository.runAutoTranslateFullGame(
                projectId = projId,
                filterOptions = filterOptions,
                onProgress = { progress ->
                    _uiState.update { it.copy(autoTranslateProgress = progress) }
                }
            )
            _uiState.update { it.copy(autoTranslateProgress = null) }
            result.onSuccess { summary ->
                val extra = buildString {
                    if (summary.skippedTechnical > 0) append(", bỏ qua ${summary.skippedTechnical} biến hệ thống")
                    if (summary.duplicatesReused > 0) append(", gộp ${summary.duplicatesReused} câu trùng")
                    if (summary.failedBatches > 0) append(", ${summary.failedBatches} lô lỗi (${summary.lastError ?: "thử lại sau"})")
                }
                _messages.tryEmit("Tự động dịch xong ${summary.translatedEntries} dòng$extra.")
            }.onFailure { err ->
                if (err is CancellationException) {
                    _messages.tryEmit("Đã tạm dừng dịch tự động — toàn bộ các lô đã dịch xong đã được lưu an toàn.")
                } else {
                    _messages.tryEmit("Lỗi tự động dịch: ${err.message}")
                }
            }
        }
    }

    fun cancelAutoTranslate() {
        autoTranslateJob?.cancel()
        autoTranslateJob = null
        _uiState.update { it.copy(autoTranslateProgress = null) }
    }

    fun checkDeepSeekBalance(apiKey: String, baseUrl: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingBalance = true, balanceCheckStatus = "Đang kiểm tra kết nối & số dư DeepSeek...") }
            val tempConfig = AiTranslationConfig(
                provider = AiProviderType.DEEPSEEK,
                apiKey = apiKey.trim(),
                baseUrl = baseUrl.trim().ifBlank { AiProviderType.DEEPSEEK.defaultBaseUrl },
                model = preferences.deepseekModel
            )
            repository.checkDeepSeekBalance(tempConfig)
                .onSuccess { info ->
                    val status = if (info.isAvailable) {
                        "Kết nối OK • Số dư khả dụng: ${info.totalBalance} ${info.currency} (Nạp: ${info.toppedUpBalance} / Tặng: ${info.grantedBalance})"
                    } else {
                        "Kết nối OK nhưng tài khoản chưa khả dụng (Số dư: ${info.totalBalance} ${info.currency})"
                    }
                    _uiState.update { it.copy(isCheckingBalance = false, balanceCheckStatus = status) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isCheckingBalance = false,
                            balanceCheckStatus = "Lỗi kiểm tra: ${err.message}"
                        )
                    }
                }
        }
    }

    fun clearBalanceStatus() {
        _uiState.update { it.copy(balanceCheckStatus = null, isCheckingBalance = false) }
    }

    fun importMToolJson(uri: Uri) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            repository.importMToolJson(projId, uri)
                .onSuccess { applied -> _messages.tryEmit("Đã áp dụng $applied câu từ ManualTransFile.json") }
                .onFailure { err -> _messages.tryEmit("Lỗi nhập MTool JSON: ${err.message}") }
        }
    }

    fun overrideValue(recordId: String, newValue: String) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            repository.overrideValue(projId, recordId, newValue)
        }
    }

    fun batchMultiply(category: String?, factor: Double) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            val totalModded = repository.batchMultiplyValues(projId, category, factor)
            _messages.tryEmit("Đã nhân x${factor.toInt()} nhóm ${category ?: "Tất cả"} ($totalModded biến đã mod)")
        }
    }

    fun applyQuickModPreset(presetId: String) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            val updated = repository.applyQuickModPreset(projId, presetId)
            val label = when (presetId) {
                QuickModClassifier.PRESET_ADD_10K_MONEY -> "+10.000 Tiền"
                QuickModClassifier.PRESET_PRICE_TO_1 -> "Giá Shop = 1"
                QuickModClassifier.PRESET_STATS_X5 -> "x5 Chỉ số"
                QuickModClassifier.PRESET_UNLOCK_ALL_ON -> "Bật hết Unlock = ON"
                else -> "Mod nhanh"
            }
            _messages.tryEmit(
                if (updated > 0) "Đã áp dụng $label cho $updated biến An toàn!"
                else "Không có biến An toàn nào phù hợp cho $label — hãy bật Menu [MOD] nổi khi xuất APK để chỉnh trực tiếp lúc chơi."
            )
        }
    }

    fun setInjectInGameModMenu(enabled: Boolean) {
        preferences.injectInGameModMenu = enabled
        _uiState.update { it.copy(injectInGameModMenu = enabled) }
        _messages.tryEmit(
            if (enabled) "Đã bật nhúng nút [MOD] nổi vào game khi xuất APK/Folder"
            else "Đã tắt nhúng nút [MOD] nổi khi xuất"
        )
    }

    fun resetValue(recordId: String) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            repository.resetValue(projId, recordId)
            _messages.tryEmit("Đã hoàn tác giá trị gốc")
        }
    }

    fun resetAllValues() {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            val cleared = repository.resetAllValues(projId)
            _messages.tryEmit(
                if (cleared > 0) "Đã hoàn tác toàn bộ $cleared biến đã mod về mặc định an toàn."
                else "Hiện chưa có biến nào bị sửa."
            )
        }
    }

    fun openWorkspaceFileForEdit(entry: WorkspaceFileEntry) {
        val projId = activeProject.value?.id ?: return
        if (!entry.isEditableText) {
            _messages.tryEmit("File ${entry.relativePath} là nhị phân (${entry.category}) — hãy sửa các file Script/Config text.")
            return
        }
        viewModelScope.launch {
            repository.readWorkspaceFile(projId, entry.relativePath)
                .onSuccess { content ->
                    _uiState.update {
                        it.copy(rawFileEditorState = RawFileEditorUiState(projId, entry.relativePath, content))
                    }
                }
                .onFailure { err ->
                    _messages.tryEmit(err.message ?: "Không mở được tệp.")
                }
        }
    }

    fun saveEditedWorkspaceFile(newContent: String) {
        val editor = _uiState.value.rawFileEditorState ?: return
        viewModelScope.launch {
            repository.saveWorkspaceFileAndRescan(editor.projectId, editor.relativePath, newContent)
                .onSuccess {
                    filesRefreshTrigger.update { it + 1 }
                    _uiState.update { it.copy(rawFileEditorState = null) }
                    _messages.tryEmit("Đã lưu ${editor.relativePath} — qua tab Chạy & Xuất để đóng gói APK!")
                }
                .onFailure { err ->
                    _messages.tryEmit("Lỗi lưu tệp: ${err.message}")
                }
        }
    }

    fun dismissRawFileEditor() {
        _uiState.update { it.copy(rawFileEditorState = null) }
    }

    fun addGlossaryTerm(source: String, target: String) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            repository.upsertGlossaryTerm(projId, source, target)
        }
    }

    fun deleteGlossaryTerm(termId: String) {
        viewModelScope.launch {
            repository.deleteGlossaryTerm(termId)
        }
    }

    fun saveAiSettings(
        provider: AiProviderType,
        deepseekKey: String,
        deepseekBaseUrl: String,
        deepseekModel: String,
        geminiKey: String,
        customKey: String,
        customBaseUrl: String,
        customModel: String,
        targetLang: String,
        batchSize: Int,
        concurrency: Int,
        skipTechnical: Boolean,
        cjkOnly: Boolean,
        disableThinking: Boolean,
        injectVnFont: Boolean
    ) {
        preferences.aiProvider = provider
        preferences.deepseekApiKey = deepseekKey
        preferences.deepseekBaseUrl = deepseekBaseUrl
        preferences.deepseekModel = deepseekModel
        preferences.geminiApiKey = geminiKey
        preferences.customOpenAiApiKey = customKey
        preferences.customOpenAiBaseUrl = customBaseUrl
        preferences.customOpenAiModel = customModel
        preferences.targetLanguage = targetLang
        preferences.aiBatchSize = batchSize
        preferences.aiConcurrency = concurrency
        preferences.aiSkipTechnicalStrings = skipTechnical
        preferences.aiCjkOnly = cjkOnly
        preferences.aiDisableThinking = disableThinking
        preferences.injectVietnameseFont = injectVnFont

        _uiState.update {
            it.copy(
                aiProvider = preferences.aiProvider,
                deepseekApiKey = preferences.deepseekApiKey,
                deepseekBaseUrl = preferences.deepseekBaseUrl,
                deepseekModel = preferences.deepseekModel,
                geminiApiKey = preferences.geminiApiKey,
                customOpenAiApiKey = preferences.customOpenAiApiKey,
                customOpenAiBaseUrl = preferences.customOpenAiBaseUrl,
                customOpenAiModel = preferences.customOpenAiModel,
                targetLanguage = preferences.targetLanguage,
                aiBatchSize = preferences.aiBatchSize,
                aiConcurrency = preferences.aiConcurrency,
                aiSkipTechnicalStrings = preferences.aiSkipTechnicalStrings,
                aiCjkOnly = preferences.aiCjkOnly,
                aiDisableThinking = preferences.aiDisableThinking,
                preflightFilterOptions = TranslationFilterOptions(
                    skipTechnicalStrings = preferences.aiSkipTechnicalStrings,
                    cjkOnly = preferences.aiCjkOnly
                ),
                injectVietnameseFont = preferences.injectVietnameseFont,
                balanceCheckStatus = null
            )
        }
        _messages.tryEmit("Đã lưu cấu hình ${provider.displayName} & bộ lọc chống dịch biến hệ thống")
    }

    fun exportManualTransJson(destUri: Uri) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            repository.exportManualTransJson(projId, destUri)
                .onSuccess { count -> _messages.tryEmit("Đã xuất $count dòng ra ManualTransFile.json") }
                .onFailure { err -> _messages.tryEmit("Lỗi xuất JSON: ${err.message}") }
        }
    }

    fun exportPatchedFolder(destTreeUri: Uri) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = ImportProgress("Đang patch & xuất Folder PC...", 0, 1)) }
            val res = repository.exportPatchedFolderToSaf(projId, destTreeUri)
            _uiState.update { it.copy(importProgress = null) }
            res.onSuccess { name -> _messages.tryEmit("Đã xuất folder đã patch: $name") }
                .onFailure { err -> _messages.tryEmit("Lỗi xuất folder: ${err.message}") }
        }
    }

    fun repackAndSignApk(destApkUri: Uri) {
        val projId = activeProject.value?.id ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = ImportProgress("Đang đóng gói & ký số APK v2/v3...", 0, 1)) }
            val res = repository.repackAndSignApk(projId, destApkUri)
            _uiState.update { it.copy(importProgress = null) }
            res.onSuccess { verified ->
                _messages.tryEmit(
                    if (verified) "Đã đóng gói & ký APK thành công (V2/V3 Verified)!"
                    else "Đã xuất APK nhưng xác minh chữ ký trả về false."
                )
            }.onFailure { err ->
                _messages.tryEmit("Lỗi đóng gói APK: ${err.message}")
            }
        }
    }

    fun importByoWoditorRuntime(uri: Uri) {
        viewModelScope.launch {
            repository.importByoWoditorRuntime(uri)
                .onSuccess { installed ->
                    _uiState.update { it.copy(byoWoditorInstalled = installed) }
                    _messages.tryEmit("Đã nạp Browser Woditor Runtime thành công!")
                }
                .onFailure { err ->
                    _messages.tryEmit("Lỗi nạp runtime: ${err.message}")
                }
        }
    }

    fun openSaveHub(packageFilter: String? = null) {
        val status = repository.shizukuBridge.getStatus()
        val activeProjId = _uiState.value.activeProjectId
        _uiState.update { it.copy(showSaveHubSheet = true, shizukuStatus = status, isScanningSaves = true) }
        viewModelScope.launch {
            val found = repository.discoverAndroidDataSaves(packageFilter, activeProjId)
            val vaults = repository.shizukuBridge.listVaultBackups()
            _uiState.update {
                it.copy(
                    shizukuStatus = repository.shizukuBridge.getStatus(),
                    discoveredSaves = found,
                    vaultBackups = vaults,
                    isScanningSaves = false
                )
            }
        }
    }

    fun backupPackageSavesToVault(packageName: String) {
        viewModelScope.launch {
            repository.shizukuBridge.backupPackageSavesToVault(packageName)
                .onSuccess { count ->
                    _uiState.update { it.copy(vaultBackups = repository.shizukuBridge.listVaultBackups()) }
                    _messages.tryEmit("Đã sao lưu an toàn $count file Save của $packageName vào Kho (kèm bản dự phòng ở Download/GameModStudio_Saves)!")
                }
                .onFailure { err ->
                    _messages.tryEmit("Lỗi sao lưu Save: ${err.message}")
                }
        }
    }

    fun restorePackageSavesFromVault(packageName: String) {
        viewModelScope.launch {
            repository.shizukuBridge.restorePackageSavesFromVault(packageName)
                .onSuccess { count ->
                    _messages.tryEmit("Đã khôi phục $count file Save cho $packageName (giữ nguyên quyền ghi, vào game chơi tiếp ngay)!")
                }
                .onFailure { err ->
                    _messages.tryEmit("Lỗi khôi phục Save: ${err.message}")
                }
        }
    }

    fun dismissSaveHub() {
        _uiState.update { it.copy(showSaveHubSheet = false) }
    }

    fun requestShizukuPermission() {
        val requested = repository.shizukuBridge.requestPermission()
        if (!requested) {
            _messages.tryEmit("Hãy mở app Shizuku và bật dịch vụ Shizuku trước.")
        } else {
            _messages.tryEmit("Đã gửi yêu cầu cấp quyền Shizuku — sau khi đồng ý hãy bấm Quét lại.")
        }
        _uiState.update { it.copy(shizukuStatus = repository.shizukuBridge.getStatus()) }
    }

    fun openAndroidDataSaveForEdit(savePath: String) {
        viewModelScope.launch {
            repository.loadSaveFromAndroidDataPath(savePath)
                .onSuccess { payload ->
                    _uiState.update {
                        it.copy(
                            showSaveHubSheet = false,
                            saveEditorState = SaveEditorUiState(
                                sourceUri = null,
                                androidDataPath = savePath,
                                originalBytes = payload.originalBytes,
                                tempSqliteFile = payload.tempFile,
                                hasBackup = repository.shizukuBridge.hasBackupFor(savePath),
                                decoded = payload.decoded
                            )
                        )
                    }
                }
                .onFailure { err ->
                    _messages.tryEmit("Không đọc được Save ($savePath): ${err.message}")
                }
        }
    }

    fun restoreAndroidDataSaveBackup(savePath: String) {
        viewModelScope.launch {
            repository.restoreAndroidDataSaveBackup(savePath)
                .onSuccess {
                    _messages.tryEmit("Đã khôi phục file Save về bản gốc (.bak) an toàn!")
                    openSaveHub()
                }
                .onFailure { err ->
                    _messages.tryEmit("Lỗi khôi phục backup: ${err.message}")
                }
        }
    }

    fun openSaveFileForEdit(uri: Uri) {
        viewModelScope.launch {
            repository.loadSaveFromUri(uri)
                .onSuccess { payload ->
                    _uiState.update {
                        it.copy(
                            showSaveHubSheet = false,
                            saveEditorState = SaveEditorUiState(
                                sourceUri = uri,
                                androidDataPath = null,
                                originalBytes = payload.originalBytes,
                                tempSqliteFile = payload.tempFile,
                                hasBackup = false,
                                decoded = payload.decoded
                            )
                        )
                    }
                }
                .onFailure { err ->
                    _messages.tryEmit("Không giải mã được file Save: ${err.message}")
                }
        }
    }

    fun saveEditedSaveFile(
        updatedFields: Map<String, String>,
        newGold: Int?,
        updatedSwitches: Map<Int, Boolean>,
        updatedVariables: Map<Int, String>
    ) {
        val editorState = _uiState.value.saveEditorState ?: return
        viewModelScope.launch {
            val androidPath = editorState.androidDataPath
            if (androidPath != null) {
                repository.writeEditedSaveToAndroidDataPath(
                    savePath = androidPath,
                    originalBytes = editorState.originalBytes,
                    decoded = editorState.decoded,
                    tempSqliteFile = editorState.tempSqliteFile,
                    updatedFields = updatedFields,
                    newGold = newGold,
                    switches = updatedSwitches,
                    variables = updatedVariables
                ).onSuccess {
                    _uiState.update {
                        it.copy(
                            saveEditorState = null,
                            vaultBackups = repository.shizukuBridge.listVaultBackups()
                        )
                    }
                    _messages.tryEmit("Đã ghi file Save và tự động sao lưu bản gốc vào Save Vault (.bak)!")
                }.onFailure { err ->
                    _messages.tryEmit("Lỗi ghi file Save: ${err.message}")
                }
            } else {
                val uri = editorState.sourceUri ?: return@launch
                repository.writeEditedSaveToUri(
                    uri = uri,
                    originalBytes = editorState.originalBytes,
                    decoded = editorState.decoded,
                    tempSqliteFile = editorState.tempSqliteFile,
                    updatedFields = updatedFields,
                    newGold = newGold,
                    switches = updatedSwitches,
                    variables = updatedVariables
                ).onSuccess {
                    _uiState.update { it.copy(saveEditorState = null) }
                    _messages.tryEmit("Đã lưu file Save (${editorState.decoded.format.label}) & tự sao lưu bản gốc an toàn!")
                }.onFailure { err ->
                    _messages.tryEmit("Lỗi ghi file Save: ${err.message}")
                }
            }
        }
    }

    fun dismissSaveEditor() {
        _uiState.value.saveEditorState?.tempSqliteFile?.delete()
        _uiState.update { it.copy(saveEditorState = null) }
    }

    fun rescanActiveProjectModValues() {
        val projectId = _uiState.value.activeProjectId ?: return
        if (_uiState.value.isRescanningModValues) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRescanningModValues = true) }
            repository.rescanProjectModValues(projectId)
                .onSuccess { count ->
                    _uiState.update { it.copy(isRescanningModValues = false) }
                    _messages.tryEmit("Đã quét xong $count biến Mod mới (giữ nguyên toàn bộ bản dịch)!")
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isRescanningModValues = false) }
                    _messages.tryEmit("Lỗi quét lại biến: ${err.message}")
                }
        }
    }

    fun preparePortConfigForProject(project: GameProject): PendingPortConfig {
        val ws = File(project.internalWorkspacePath)
        val profile = AndroidPortBuilder.suggestProfile(project.engine, ws)
        return PendingPortConfig(
            profile = profile,
            appLabel = "${project.name} VN",
            packageName = BinaryAxmlPatcher.buildSafePackageName(project.name)
        )
    }

    fun setPendingPortConfig(config: PendingPortConfig?) {
        _uiState.update { it.copy(pendingPortConfig = config) }
    }

    fun executePortToStandaloneApk(destinationApkUri: Uri) {
        val projectId = _uiState.value.activeProjectId ?: return
        val cfg = _uiState.value.pendingPortConfig ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isPortingApk = true) }
            repository.portPcProjectToStandaloneApk(
                projectId = projectId,
                destinationApkUri = destinationApkUri,
                profile = cfg.profile,
                appLabel = cfg.appLabel,
                packageName = cfg.packageName,
                orientation = cfg.orientation,
                showGamepad = cfg.showGamepad,
                byoTemplateApkUri = cfg.byoTemplateApkUri
            ).onSuccess { res ->
                _uiState.update { it.copy(isPortingApk = false, pendingPortConfig = null) }
                _messages.tryEmit("Đã build & ký APK độc lập (${res.appLabel} • ${res.packageName}) thành công!")
            }.onFailure { err ->
                _uiState.update { it.copy(isPortingApk = false) }
                _messages.tryEmit("Lỗi Port PC → APK: ${err.message}")
            }
        }
    }

    fun translateActiveProjectModVariableNames() {
        val projectId = _uiState.value.activeProjectId ?: return
        if (_uiState.value.isTranslatingVarNames) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTranslatingVarNames = true) }
            repository.translateModVariableNamesWithAi(projectId)
                .onSuccess { count ->
                    _uiState.update { it.copy(isTranslatingVarNames = false) }
                    _messages.tryEmit(
                        if (count > 0) "Đã dịch tên $count biến Mod sang Tiếng Việt dễ hiểu!"
                        else "Không còn tên biến tiếng Nhật/Trung nào cần dịch."
                    )
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isTranslatingVarNames = false) }
                    _messages.tryEmit("Lỗi dịch tên biến AI: ${err.message}")
                }
        }
    }

    fun prepareLiveRun(projectId: String, onReady: () -> Unit) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(importProgress = ImportProgress("Đang áp dụng bản dịch & Mod vào game để chạy...", 0, 0))
            }
            try {
                repository.syncLiveManualTransJson(projectId, applyBinaryPatchForRunner = true)
            } finally {
                _uiState.update { it.copy(importProgress = null) }
            }
            onReady()
        }
    }
}
