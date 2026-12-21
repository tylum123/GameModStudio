package com.gamemodstudio.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gamemodstudio.app.data.ShizukuSaveBridge
import com.gamemodstudio.feature.exporter.AndroidPortBuilder
import com.gamemodstudio.feature.exporter.BinaryAxmlPatcher
import androidx.paging.compose.collectAsLazyPagingItems
import com.gamemodstudio.app.data.ImportProgress
import com.gamemodstudio.app.ui.ProjectsDashboardScreen
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.ModSafeRangeAdvisor
import com.gamemodstudio.core.model.RangeAssessment
import com.gamemodstudio.core.model.RangeStatus
import com.gamemodstudio.core.model.ValueDataType
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import com.gamemodstudio.feature.modder.EventAndValueModderPagingScreen
import com.gamemodstudio.feature.runner.GameRunnerActivity
import com.gamemodstudio.feature.runner.PlayAndExportScreen
import com.gamemodstudio.feature.translator.AiProviderType
import com.gamemodstudio.feature.translator.AutoTranslatePreflightReport
import com.gamemodstudio.feature.translator.TranslationFilterOptions
import com.gamemodstudio.feature.translator.TranslationStudioPagingScreen
import java.util.Locale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        val viewModel = ViewModelProvider(
            this,
            ViewModelProvider.AndroidViewModelFactory.getInstance(application)
        )[StudioViewModel::class.java]
        setContent {
            GameModStudioApp(viewModel = viewModel)
        }
    }
}

private enum class StudioTab(val label: String, val icon: ImageVector) {
    PROJECTS("Dự án", Icons.Rounded.FolderCopy),
    TRANSLATE("Dịch thuật", Icons.Rounded.Translate),
    MODDER("Event & Mod", Icons.Rounded.Tune),
    RUNNER("Chạy & Xuất", Icons.Rounded.PlayCircle)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameModStudioApp(
    viewModel: StudioViewModel
) {
    GameModStudioTheme {
        val context = LocalContext.current
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val projects by viewModel.projects.collectAsStateWithLifecycle()
        val activeProject by viewModel.activeProject.collectAsStateWithLifecycle()
        val events by viewModel.events.collectAsStateWithLifecycle()
        val categories by viewModel.categories.collectAsStateWithLifecycle()
        val glossary by viewModel.glossary.collectAsStateWithLifecycle()
        val quickModItems by viewModel.quickModItems.collectAsStateWithLifecycle()
        val workspaceFiles by viewModel.workspaceFiles.collectAsStateWithLifecycle()
        val pagedTranslations = viewModel.pagedTranslations.collectAsLazyPagingItems()
        val pagedValues = viewModel.pagedValues.collectAsLazyPagingItems()

        var currentTab by remember { mutableStateOf(StudioTab.PROJECTS) }
        var showGlossarySheet by remember { mutableStateOf(false) }
        var showAiSettingsDialog by remember { mutableStateOf(false) }

        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()

        LaunchedEffect(Unit) {
            viewModel.messages.collect { msg ->
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(msg)
            }
        }

        // Real Android SAF Launchers
        val importFolderLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocumentTree()
        ) { uri -> uri?.let { viewModel.importPcFolder(it) } }

        val importArchiveLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> uri?.let { viewModel.importApkOrZip(it) } }

        val importMToolJsonLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> uri?.let { viewModel.importMToolJson(it) } }

        val openSaveFileLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> uri?.let { viewModel.openSaveFileForEdit(it) } }

        val importByoRuntimeLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri -> uri?.let { viewModel.importByoWoditorRuntime(it) } }

        val exportManualTransLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri -> uri?.let { viewModel.exportManualTransJson(it) } }

        val exportPatchedFolderLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocumentTree()
        ) { uri -> uri?.let { viewModel.exportPatchedFolder(it) } }

        val exportSignedApkLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
        ) { uri -> uri?.let { viewModel.repackAndSignApk(it) } }

        val pickByoTemplateApkLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val current = uiState.pendingPortConfig
            if (uri != null && current != null) {
                viewModel.setPendingPortConfig(current.copy(byoTemplateApkUri = uri))
            }
        }

        val exportPortedApkLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
        ) { uri -> uri?.let { viewModel.executePortToStandaloneApk(it) } }

        fun notifyNoProject() {
            scope.launch {
                snackbarHostState.showSnackbar("Hãy nhập dự án hoặc bấm biểu tượng bình thí nghiệm để nạp Demo trước.")
            }
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = StudioPalette.CanvasDeep,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    val bottomSpace = PaddingValues(bottom = 96.dp)
                    val project = activeProject

                    when (currentTab) {
                        StudioTab.PROJECTS -> ProjectsDashboardScreen(
                            projects = projects,
                            activeProjectId = project?.id,
                            onSelectProject = { viewModel.selectProject(it) },
                            onOpenTranslate = {
                                viewModel.selectProject(it)
                                currentTab = StudioTab.TRANSLATE
                            },
                            onOpenModder = {
                                viewModel.selectProject(it)
                                currentTab = StudioTab.MODDER
                            },
                            onOpenRunner = {
                                viewModel.selectProject(it)
                                currentTab = StudioTab.RUNNER
                            },
                            onImportPcFolder = { importFolderLauncher.launch(null) },
                            onImportApk = {
                                importArchiveLauncher.launch(
                                    arrayOf(
                                        "application/vnd.android.package-archive",
                                        "application/zip",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            onCloseActiveProject = viewModel::closeActiveProject,
                            onRescanProject = viewModel::rescanProject,
                            onDeleteProject = viewModel::deleteProject,
                            onSeedDemo = { viewModel.seedDemoProject() },
                            onOpenSettings = { showAiSettingsDialog = true },
                            contentPadding = bottomSpace
                        )

                        StudioTab.TRANSLATE -> TranslationStudioPagingScreen(
                            projectName = project?.name ?: "Chưa chọn dự án",
                            totalCount = project?.totalEntries ?: 0,
                            pagedEntries = pagedTranslations,
                            searchQuery = uiState.translationQuery,
                            onSearchQueryChange = viewModel::setTranslationQuery,
                            selectedStatus = uiState.translationStatusFilter,
                            onSelectedStatusChange = viewModel::setTranslationStatusFilter,
                            onUpdateTranslation = viewModel::updateTranslation,
                            onRunAiBatchTranslate = {
                                if (project == null) notifyNoProject() else viewModel.runAiBatchTranslate()
                            },
                            onOpenAutoTranslate = {
                                if (project == null) notifyNoProject() else viewModel.openAutoTranslatePreflight()
                            },
                            onOpenAiSettings = {
                                viewModel.clearBalanceStatus()
                                showAiSettingsDialog = true
                            },
                            activeAiLabel = when (uiState.aiProvider) {
                                AiProviderType.DEEPSEEK -> "DeepSeek (${uiState.deepseekModel})"
                                AiProviderType.GEMINI -> "Gemini Flash"
                                AiProviderType.OPENAI_COMPATIBLE -> "Custom (${uiState.customOpenAiModel})"
                            },
                            onOpenGlossary = {
                                if (project == null) notifyNoProject() else showGlossarySheet = true
                            },
                            onImportMToolJson = {
                                if (project == null) notifyNoProject()
                                else importMToolJsonLauncher.launch(arrayOf("application/json", "*/*"))
                            },
                            contentPadding = bottomSpace
                        )

                        StudioTab.MODDER -> EventAndValueModderPagingScreen(
                            projectName = project?.name ?: "Chưa chọn dự án",
                            categories = categories,
                            events = events,
                            pagedValues = pagedValues,
                            searchQuery = uiState.modderQuery,
                            onSearchQueryChange = viewModel::setModderQuery,
                            selectedCategory = uiState.modderCategoryFilter,
                            onSelectedCategoryChange = viewModel::setModderCategoryFilter,
                            onOverrideValue = viewModel::overrideValue,
                            onBatchMultiply = viewModel::batchMultiply,
                            onOpenSaveEditor = { viewModel.openSaveHub() },
                            onRescanModValues = viewModel::rescanActiveProjectModValues,
                            isRescanningModValues = uiState.isRescanningModValues,
                            onTranslateVarNames = viewModel::translateActiveProjectModVariableNames,
                            isTranslatingVarNames = uiState.isTranslatingVarNames,
                            hasActiveProject = project != null,
                            projectEngine = project?.engine ?: GameEngine.UNKNOWN,
                            quickModItems = quickModItems,
                            onApplyQuickPreset = viewModel::applyQuickModPreset,
                            workspaceFiles = workspaceFiles,
                            onOpenWorkspaceFile = viewModel::openWorkspaceFileForEdit,
                            onResetValue = viewModel::resetValue,
                            onResetAllValues = viewModel::resetAllValues,
                            onNavigateToProjects = { currentTab = StudioTab.PROJECTS },
                            onNavigateToRunner = { currentTab = StudioTab.RUNNER },
                            contentPadding = bottomSpace
                        )

                        StudioTab.RUNNER -> PlayAndExportScreen(
                            projectName = project?.name ?: "Chưa chọn dự án",
                            engine = project?.engine ?: GameEngine.UNKNOWN,
                            isWebRunnable = viewModel.isWebRunnable(project),
                            injectInGameModMenu = uiState.injectInGameModMenu,
                            onInjectInGameModMenuChange = viewModel::setInjectInGameModMenu,
                            onLaunchGame = { live, mod, gpu, landscape, gamepad ->
                                if (project == null) {
                                    notifyNoProject()
                                } else {
                                    viewModel.prepareLiveRun(project.id) {
                                        val intent = GameRunnerActivity.createIntent(
                                            context = context,
                                            projectName = project.name,
                                            workspacePath = project.internalWorkspacePath,
                                            engine = project.engine,
                                            liveTranslate = live,
                                            modOverlay = mod,
                                            gpuAccel = gpu,
                                            startLandscape = landscape,
                                            showGamepad = gamepad
                                        )
                                        context.startActivity(intent)
                                    }
                                }
                            },
                            onImportBrowserWoditorRuntime = {
                                importByoRuntimeLauncher.launch(arrayOf("application/zip", "*/*"))
                            },
                            onExportManualTransJson = {
                                if (project == null) notifyNoProject()
                                else exportManualTransLauncher.launch("ManualTransFile.json")
                            },
                            onExportPatchedFolder = {
                                if (project == null) notifyNoProject()
                                else exportPatchedFolderLauncher.launch(null)
                            },
                            onRepackAndSignApk = {
                                if (project == null) notifyNoProject()
                                else exportSignedApkLauncher.launch("${project.name.replace(' ', '_')}_modded.apk")
                            },
                            onOpenSaveBackupHub = {
                                viewModel.openSaveHub()
                            },
                            onOpenPortPcToApk = {
                                if (project == null) notifyNoProject()
                                else viewModel.setPendingPortConfig(viewModel.preparePortConfigForProject(project))
                            },
                            isPortingApk = uiState.isPortingApk,
                            contentPadding = bottomSpace
                        )
                    }
                }

                GlassBottomNavigationBar(
                    currentTab = currentTab,
                    onSelectTab = { currentTab = it },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
            }
        }

        // Full-Game Auto-Translate Progress Dialog (with Safe Pause/Cancel)
        val autoProg = uiState.autoTranslateProgress
        if (autoProg != null) {
            AlertDialog(
                onDismissRequest = {},
                containerColor = StudioPalette.SurfaceElevated,
                title = { Text("Đang tự động dịch toàn game", color = StudioPalette.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Tệp: ${autoProg.currentFile}",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioPalette.AccentCyan
                        )
                        LinearProgressIndicator(
                            progress = {
                                if (autoProg.totalEligible > 0) {
                                    (autoProg.translatedEntries.toFloat() / autoProg.totalEligible.toFloat()).coerceIn(0f, 1f)
                                } else 0f
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Đã dịch: ${autoProg.translatedEntries} / ${autoProg.totalEligible} dòng (Lô ${autoProg.completedBatches}/${autoProg.totalBatches})",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioPalette.TextPrimary
                        )
                        Text(
                            text = "Đã chặn ${autoProg.skippedTechnical} biến hệ thống • Bỏ qua ${autoProg.skippedNonCjk} dòng không có CJK" +
                                if (autoProg.failedBatches > 0) " • Lỗi ${autoProg.failedBatches} lô" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioPalette.TextSecondary
                        )
                        Text(
                            text = "Mỗi lô dịch xong đều tự động lưu vào máy — bạn có thể dừng bất cứ lúc nào và dịch tiếp sau.",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioPalette.TextMuted
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = viewModel::cancelAutoTranslate,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioPalette.StatusDanger,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Dừng (giữ tiến độ)")
                    }
                }
            )
        }

        // Import / Export / Single-Batch AI Progress Dialog
        val activeProgress: ImportProgress? = uiState.importProgress
            ?: if (uiState.isTranslatingAi) {
                ImportProgress("${uiState.aiProvider.displayName} đang dịch 1 lô kèm Glossary...", 0, 0)
            } else null
        if (activeProgress != null && autoProg == null) {
            AlertDialog(
                onDismissRequest = {},
                containerColor = StudioPalette.SurfaceElevated,
                title = { Text("Đang xử lý", color = StudioPalette.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(activeProgress.phase, color = StudioPalette.TextSecondary)
                        if (activeProgress.total > 0) {
                            LinearProgressIndicator(
                                progress = {
                                    (activeProgress.processed.toFloat() / activeProgress.total.toFloat()).coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                },
                confirmButton = {}
            )
        }

        // Auto-Translate Preflight Preview & Cost Estimator Dialog
        val preflight = uiState.preflightReport
        if (preflight != null) {
            AutoTranslatePreflightDialog(
                report = preflight,
                filterOptions = uiState.preflightFilterOptions,
                providerLabel = when (uiState.aiProvider) {
                    AiProviderType.DEEPSEEK -> "DeepSeek (${uiState.deepseekModel})"
                    AiProviderType.GEMINI -> "Google Gemini"
                    AiProviderType.OPENAI_COMPATIBLE -> "Custom (${uiState.customOpenAiModel})"
                },
                onToggleFilters = viewModel::updatePreflightFilter,
                onOpenSettings = {
                    viewModel.dismissAutoTranslatePreflight()
                    viewModel.clearBalanceStatus()
                    showAiSettingsDialog = true
                },
                onDismiss = viewModel::dismissAutoTranslatePreflight,
                onConfirmStart = viewModel::startAutoTranslateFullGame
            )
        }

        // AI Settings Dialog (DeepSeek V4 / Gemini / OpenRouter / Ollama Local)
        if (showAiSettingsDialog) {
            AiSettingsDialog(
                uiState = uiState,
                onCheckBalance = viewModel::checkDeepSeekBalance,
                onDismiss = {
                    viewModel.clearBalanceStatus()
                    showAiSettingsDialog = false
                },
                onSave = { provider, dsKey, dsUrl, dsModel, gemKey, custKey, custUrl, custModel, lang, batch, conc, skipTech, cjk, noThink, vnFont ->
                    viewModel.saveAiSettings(
                        provider = provider,
                        deepseekKey = dsKey,
                        deepseekBaseUrl = dsUrl,
                        deepseekModel = dsModel,
                        geminiKey = gemKey,
                        customKey = custKey,
                        customBaseUrl = custUrl,
                        customModel = custModel,
                        targetLang = lang,
                        batchSize = batch,
                        concurrency = conc,
                        skipTechnical = skipTech,
                        cjkOnly = cjk,
                        disableThinking = noThink,
                        injectVnFont = vnFont
                    )
                    showAiSettingsDialog = false
                }
            )
        }

        // Glossary Manager Sheet
        if (showGlossarySheet) {
            GlossaryBottomSheet(
                terms = glossary,
                onAddTerm = viewModel::addGlossaryTerm,
                onDeleteTerm = viewModel::deleteGlossaryTerm,
                onDismiss = { showGlossarySheet = false }
            )
        }

        // Shizuku & SAF Save Hub Sheet
        if (uiState.showSaveHubSheet) {
            SaveHubBottomSheet(
                shizukuStatus = uiState.shizukuStatus,
                discoveredSaves = uiState.discoveredSaves,
                vaultBackups = uiState.vaultBackups,
                isScanning = uiState.isScanningSaves,
                onRequestShizuku = viewModel::requestShizukuPermission,
                onRescan = { viewModel.openSaveHub(it) },
                onBackupPackageToVault = viewModel::backupPackageSavesToVault,
                onRestorePackageFromVault = viewModel::restorePackageSavesFromVault,
                onSelectAndroidSave = viewModel::openAndroidDataSaveForEdit,
                onRestoreBackup = viewModel::restoreAndroidDataSaveBackup,
                onPickManualSafFile = {
                    viewModel.dismissSaveHub()
                    openSaveFileLauncher.launch(arrayOf("*/*"))
                },
                onDismiss = viewModel::dismissSaveHub
            )
        }

        // PC-to-Android Standalone APK Port Builder Dialog
        val portConfig = uiState.pendingPortConfig
        if (portConfig != null) {
            PortPcToApkDialog(
                config = portConfig,
                isBuilding = uiState.isPortingApk,
                byoWoditorInstalled = uiState.byoWoditorInstalled,
                onUpdateConfig = viewModel::setPendingPortConfig,
                onPickByoTemplateApk = {
                    pickByoTemplateApkLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                },
                onDismiss = { viewModel.setPendingPortConfig(null) },
                onStartBuild = {
                    val safeFileName = "${portConfig.appLabel.replace(Regex("[^A-Za-z0-9._-]+"), "_")}_AndroidPort.apk"
                    exportPortedApkLauncher.launch(safeFileName)
                }
            )
        }

        // Save File Editor Sheet (.rpgsave / .rmmzsave / JSON / GZip / Zlib / PlayerPrefs / SQLite)
        val saveState = uiState.saveEditorState
        if (saveState != null) {
            SaveEditorBottomSheet(
                saveState = saveState,
                onSaveChanges = viewModel::saveEditedSaveFile,
                onDismiss = viewModel::dismissSaveEditor
            )
        }

        // Raw Workspace Script/Config Editor Sheet
        val rawEditorState = uiState.rawFileEditorState
        if (rawEditorState != null) {
            RawFileEditorBottomSheet(
                editorState = rawEditorState,
                onSave = viewModel::saveEditedWorkspaceFile,
                onDismiss = viewModel::dismissRawFileEditor
            )
        }
    }
}

@Composable
private fun AutoTranslatePreflightDialog(
    report: AutoTranslatePreflightReport,
    filterOptions: TranslationFilterOptions,
    providerLabel: String,
    onToggleFilters: (skipTechnical: Boolean, cjkOnly: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    onConfirmStart: () -> Unit
) {
    val offPeakVnd = (report.estimatedOffPeakUsd * 25_500.0).toLong()
    val peakVnd = (report.estimatedPeakUsd * 25_500.0).toLong()
    val offPeakUsdText = String.format(Locale.US, "%.3f", report.estimatedOffPeakUsd)
    val peakUsdText = String.format(Locale.US, "%.3f", report.estimatedPeakUsd)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioPalette.SurfaceElevated,
        title = { Text("Chuẩn bị tự động dịch game", color = StudioPalette.TextPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Engine đang chọn: $providerLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = StudioPalette.AccentCyan
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StudioPalette.SurfaceCard,
                    border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("Tổng dòng chưa dịch: ${report.totalUntranslated}", style = MaterialTheme.typography.bodySmall, color = StudioPalette.TextSecondary)
                        Text("Đã chặn biến hệ thống / đường dẫn: ${report.skippedTechnicalCount}", style = MaterialTheme.typography.bodySmall, color = StudioPalette.StatusSuccess)
                        Text("Đã bỏ qua dòng không có CJK: ${report.skippedNonCjkCount}", style = MaterialTheme.typography.bodySmall, color = StudioPalette.TextSecondary)
                        Text("Gộp dòng trùng tiết kiệm: ${report.duplicateStringsSaved} dòng", style = MaterialTheme.typography.bodySmall, color = StudioPalette.AccentCyan)
                        Text(
                            text = "Thực tế gửi API: ${report.uniqueStringsToSend} câu duy nhất (phủ ${report.eligibleCount} dòng)",
                            style = MaterialTheme.typography.titleSmall,
                            color = StudioPalette.TextPrimary
                        )
                    }
                }
                if (report.uniqueStringsToSend == 0 && report.skippedNonCjkCount > 0 && filterOptions.cjkOnly) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StudioPalette.AccentIndigoSoft,
                        border = BorderStroke(1.dp, StudioPalette.AccentCyan)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Game này có ${report.skippedNonCjkCount} dòng tiếng Anh/Latin đang bị ẩn do bật lọc \"Chỉ dịch CJK\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioPalette.TextPrimary
                            )
                            Button(
                                onClick = { onToggleFilters(filterOptions.skipTechnicalStrings, false) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StudioPalette.AccentCyan,
                                    contentColor = StudioPalette.CanvasDeep
                                )
                            ) {
                                Text("Bật dịch cả tiếng Anh / Latin")
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StudioPalette.SurfaceCard,
                    border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Ước tính DeepSeek V4 Flash",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioPalette.AccentViolet
                        )
                        Text(
                            text = "Off-Peak (17h-8h / T7-CN): ~\$$offPeakUsdText (~${offPeakVnd}đ)",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioPalette.StatusSuccess
                        )
                        Text(
                            text = "Giờ Peak (T2-T6 hành chính): ~\$$peakUsdText (~${peakVnd}đ)",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioPalette.TextSecondary
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chặn biến hệ thống / tên file / code",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = filterOptions.skipTechnicalStrings,
                        onCheckedChange = { onToggleFilters(it, filterOptions.cjkOnly) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chỉ dịch dòng có ký tự Nhật / Trung / Hàn",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = filterOptions.cjkOnly,
                        onCheckedChange = { onToggleFilters(filterOptions.skipTechnicalStrings, it) }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirmStart,
                enabled = report.uniqueStringsToSend > 0
            ) {
                Text("Bắt đầu dịch")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onOpenSettings) { Text("Cài API") }
                TextButton(onClick = onDismiss) { Text("Đóng") }
            }
        }
    )
}

@Composable
private fun AiSettingsDialog(
    uiState: StudioUiState,
    onCheckBalance: (apiKey: String, baseUrl: String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (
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
    ) -> Unit
) {
    var provider by remember { mutableStateOf(uiState.aiProvider) }
    var deepseekKey by remember { mutableStateOf(uiState.deepseekApiKey) }
    var deepseekBaseUrl by remember { mutableStateOf(uiState.deepseekBaseUrl) }
    var deepseekModel by remember { mutableStateOf(uiState.deepseekModel) }
    var geminiKey by remember { mutableStateOf(uiState.geminiApiKey) }
    var customKey by remember { mutableStateOf(uiState.customOpenAiApiKey) }
    var customBaseUrl by remember { mutableStateOf(uiState.customOpenAiBaseUrl) }
    var customModel by remember { mutableStateOf(uiState.customOpenAiModel) }
    var targetLang by remember { mutableStateOf(uiState.targetLanguage) }
    var batchSize by remember { mutableStateOf(uiState.aiBatchSize) }
    var concurrency by remember { mutableStateOf(uiState.aiConcurrency) }
    var skipTechnical by remember { mutableStateOf(uiState.aiSkipTechnicalStrings) }
    var cjkOnly by remember { mutableStateOf(uiState.aiCjkOnly) }
    var disableThinking by remember { mutableStateOf(uiState.aiDisableThinking) }
    var injectVnFont by remember { mutableStateOf(uiState.injectVietnameseFont) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioPalette.SurfaceElevated,
        title = { Text("Cài đặt AI & DeepSeek API", color = StudioPalette.TextPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Chọn nhà cung cấp AI", style = MaterialTheme.typography.labelMedium, color = StudioPalette.TextSecondary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(AiProviderType.entries) { item ->
                        val selected = provider == item
                        val label = when (item) {
                            AiProviderType.DEEPSEEK -> "DeepSeek V4"
                            AiProviderType.GEMINI -> "Gemini"
                            AiProviderType.OPENAI_COMPATIBLE -> "OpenRouter/Ollama"
                        }
                        FilterChip(
                            selected = selected,
                            onClick = { provider = item },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = StudioPalette.SurfaceCard,
                                labelColor = StudioPalette.TextSecondary,
                                selectedContainerColor = StudioPalette.AccentCyanSoft,
                                selectedLabelColor = StudioPalette.AccentCyan
                            )
                        )
                    }
                }

                when (provider) {
                    AiProviderType.DEEPSEEK -> {
                        OutlinedTextField(
                            value = deepseekKey,
                            onValueChange = { deepseekKey = it },
                            label = { Text("DeepSeek API Key (sk-...)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = deepseekBaseUrl,
                            onValueChange = { deepseekBaseUrl = it },
                            label = { Text("Base URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = deepseekModel,
                            onValueChange = { deepseekModel = it },
                            label = { Text("Model (mặc định: deepseek-v4-flash)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = { onCheckBalance(deepseekKey, deepseekBaseUrl) },
                            enabled = !uiState.isCheckingBalance && deepseekKey.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(if (uiState.isCheckingBalance) "Đang kiểm tra..." else "Kiểm tra kết nối & Số dư DeepSeek")
                        }
                        if (!uiState.balanceCheckStatus.isNullOrBlank()) {
                            Text(
                                text = uiState.balanceCheckStatus!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (uiState.balanceCheckStatus!!.startsWith("Kết nối OK")) {
                                    StudioPalette.StatusSuccess
                                } else {
                                    StudioPalette.StatusDanger
                                }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Tắt Thinking V4 (nhanh & tiết kiệm ~4x)",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioPalette.TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(checked = disableThinking, onCheckedChange = { disableThinking = it })
                        }
                    }

                    AiProviderType.GEMINI -> {
                        OutlinedTextField(
                            value = geminiKey,
                            onValueChange = { geminiKey = it },
                            label = { Text("Gemini API Key") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    AiProviderType.OPENAI_COMPATIBLE -> {
                        OutlinedTextField(
                            value = customBaseUrl,
                            onValueChange = { customBaseUrl = it },
                            label = { Text("Base URL (OpenRouter / Ollama http://IP:11434/v1)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customKey,
                            onValueChange = { customKey = it },
                            label = { Text("API Key (để trống nếu dùng Ollama local)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customModel,
                            onValueChange = { customModel = it },
                            label = { Text("Model (vd: qwen3:14b, hy-mt3:7b)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                OutlinedTextField(
                    value = targetLang,
                    onValueChange = { targetLang = it },
                    label = { Text("Ngôn ngữ dịch") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Số dòng / lô: $batchSize • Luồng song song: $concurrency", style = MaterialTheme.typography.labelSmall, color = StudioPalette.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (sizeOpt in listOf(15, 30, 50)) {
                        FilterChip(
                            selected = batchSize == sizeOpt,
                            onClick = { batchSize = sizeOpt },
                            label = { Text("$sizeOpt/lô", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    for (concOpt in listOf(1, 3, 5)) {
                        FilterChip(
                            selected = concurrency == concOpt,
                            onClick = { concurrency = concOpt },
                            label = { Text("${concOpt}x", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chặn biến hệ thống / đường dẫn / code",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = skipTechnical, onCheckedChange = { skipTechnical = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chỉ dịch chuỗi có ký tự Nhật / Trung / Hàn",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = cjkOnly, onCheckedChange = { cjkOnly = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Nhúng Font VN & WordWrap (MV/MZ)",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = injectVnFont, onCheckedChange = { injectVnFont = it })
                }
                Text(
                    text = if (uiState.byoWoditorInstalled) "BYO Browser Woditor: Đã nạp" else "BYO Browser Woditor: Chưa nạp",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (uiState.byoWoditorInstalled) StudioPalette.StatusSuccess else StudioPalette.TextMuted
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        provider,
                        deepseekKey,
                        deepseekBaseUrl,
                        deepseekModel,
                        geminiKey,
                        customKey,
                        customBaseUrl,
                        customModel,
                        targetLang,
                        batchSize,
                        concurrency,
                        skipTechnical,
                        cjkOnly,
                        disableThinking,
                        injectVnFont
                    )
                }
            ) {
                Text("Lưu")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlossaryBottomSheet(
    terms: List<GlossaryTerm>,
    onAddTerm: (String, String) -> Unit,
    onDeleteTerm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var source by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = StudioPalette.SurfaceElevated
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Glossary (Từ điển thuật ngữ AI)", style = MaterialTheme.typography.titleMedium, color = StudioPalette.TextPrimary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = source,
                    onValueChange = { source = it },
                    label = { Text("Từ gốc") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = target,
                    onValueChange = { target = it },
                    label = { Text("Nghĩa chuẩn") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            Button(
                onClick = {
                    onAddTerm(source, target)
                    source = ""
                    target = ""
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Thêm thuật ngữ")
            }
            LazyColumn(
                modifier = Modifier.height(220.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(terms, key = { it.id }) { term ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(StudioPalette.SurfaceCard)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${term.sourceTerm} → ${term.targetTerm}", color = StudioPalette.TextPrimary)
                        IconButton(onClick = { onDeleteTerm(term.id) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Xóa", tint = StudioPalette.StatusDanger)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SaveEditorBottomSheet(
    saveState: SaveEditorUiState,
    onSaveChanges: (Map<String, String>, Int?, Map<Int, Boolean>, Map<Int, String>) -> Unit,
    onDismiss: () -> Unit
) {
    val decoded = saveState.decoded
    val rpg = decoded.rpgSave
    var goldText by remember(saveState) { mutableStateOf(rpg?.gold?.toString() ?: "") }
    var varIdText by remember { mutableStateOf("1") }
    var varValText by remember(saveState) { mutableStateOf(rpg?.variables?.get(1) ?: "0") }
    var switchIdText by remember { mutableStateOf("1") }
    var switchState by remember(saveState) { mutableStateOf(rpg?.switches?.get(1) ?: false) }

    var searchQuery by remember(saveState) { mutableStateOf("") }
    var editedMap by remember(saveState) { mutableStateOf<Map<String, String>>(emptyMap()) }
    val filteredFields = remember(decoded.fields, searchQuery) {
        decoded.fields.filter { f ->
            searchQuery.isBlank() || f.displayLabel.contains(searchQuery, ignoreCase = true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = StudioPalette.SurfaceElevated
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Universal Save Editor",
                style = MaterialTheme.typography.titleMedium,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = "${decoded.format.label} • ${decoded.fields.size} biến đọc được • Tự sao lưu bản gốc vào Save Vault",
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.AccentCyan
            )

            if (decoded.hasIntegrityChecksum && !decoded.safetyWarning.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StudioPalette.StatusWarning.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, StudioPalette.StatusWarning.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = decoded.safetyWarning!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.StatusWarning,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (rpg != null) {
                val goldAssessment = remember(goldText, rpg.gold) {
                    ModSafeRangeAdvisor.evaluateInput(
                        input = goldText,
                        name = "gold",
                        dataType = ValueDataType.INT,
                        originalValue = rpg.gold.toString()
                    )
                }
                val goldBorder = when (goldAssessment.status) {
                    RangeStatus.DANGER, RangeStatus.INVALID -> StudioPalette.StatusDanger
                    RangeStatus.CAUTION -> StudioPalette.StatusWarning
                    RangeStatus.SAFE -> StudioPalette.BorderStrong
                }
                Text(
                    text = "Gold gốc: ${rpg.gold} • An toàn: ${goldAssessment.range.safeRangeLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.AccentCyan
                )
                OutlinedTextField(
                    value = goldText,
                    onValueChange = { goldText = it },
                    label = { Text("Gold (RPG Maker)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = goldBorder,
                        unfocusedBorderColor = goldBorder,
                        focusedTextColor = StudioPalette.TextPrimary,
                        unfocusedTextColor = StudioPalette.TextPrimary
                    )
                )
                if (goldAssessment.status != RangeStatus.SAFE) {
                    SaveSafeRangeWarningBanner(
                        assessment = goldAssessment,
                        onClamp = { goldText = it }
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = varIdText,
                        onValueChange = { v ->
                            varIdText = v
                            v.toIntOrNull()?.let { id -> varValText = rpg.variables[id] ?: "0" }
                        },
                        label = { Text("Var ID") },
                        singleLine = true,
                        modifier = Modifier.weight(0.7f)
                    )
                    OutlinedTextField(
                        value = varValText,
                        onValueChange = { varValText = it },
                        label = { Text("Giá trị Var") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = switchIdText,
                        onValueChange = { s ->
                            switchIdText = s
                            s.toIntOrNull()?.let { id -> switchState = rpg.switches[id] ?: false }
                        },
                        label = { Text("Switch ID") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = switchState, onCheckedChange = { switchState = it })
                }
            } else {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Tìm biến save (money, gold, yen, hp, unlock...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredFields, key = { it.key }) { field ->
                        val curVal = editedMap[field.key] ?: field.currentValue
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = StudioPalette.SurfaceCard,
                            border = BorderStroke(
                                1.dp,
                                if (field.isHighPriority) StudioPalette.StatusSuccess.copy(alpha = 0.5f)
                                else StudioPalette.BorderSubtle
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = field.displayLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (field.isHighPriority) StudioPalette.StatusSuccess else StudioPalette.TextPrimary
                                )
                                if (field.dataType == ValueDataType.BOOLEAN) {
                                    val checked = curVal.equals("true", ignoreCase = true)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (checked) "ĐANG BẬT (ON)" else "ĐANG TẮT (OFF)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = StudioPalette.TextSecondary
                                        )
                                        Switch(
                                            checked = checked,
                                            onCheckedChange = { v ->
                                                editedMap = editedMap + (field.key to v.toString())
                                            }
                                        )
                                    }
                                } else {
                                    val assessment = remember(field.key, curVal, field.currentValue, field.dataType) {
                                        ModSafeRangeAdvisor.evaluateInput(
                                            input = curVal,
                                            name = field.displayLabel,
                                            pathKey = field.key,
                                            dataType = field.dataType,
                                            originalValue = field.currentValue
                                        )
                                    }
                                    val borderCol = when (assessment.status) {
                                        RangeStatus.DANGER, RangeStatus.INVALID -> StudioPalette.StatusDanger
                                        RangeStatus.CAUTION -> StudioPalette.StatusWarning
                                        RangeStatus.SAFE -> if (curVal != field.currentValue) StudioPalette.StatusSuccess else StudioPalette.BorderStrong
                                    }
                                    Text(
                                        text = "Gốc: ${field.currentValue} • An toàn: ${assessment.range.safeRangeLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioPalette.AccentCyan
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = curVal,
                                            onValueChange = { nv -> editedMap = editedMap + (field.key to nv) },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = borderCol,
                                                unfocusedBorderColor = borderCol,
                                                focusedTextColor = StudioPalette.TextPrimary,
                                                unfocusedTextColor = StudioPalette.TextPrimary
                                            )
                                        )
                                        OutlinedButton(
                                            onClick = {
                                                val nv = ModSafeRangeAdvisor.clampStepDelta(curVal, 10_000.0, assessment.range)
                                                    ?: return@OutlinedButton
                                                editedMap = editedMap + (field.key to nv)
                                            }
                                        ) {
                                            Text("+10k")
                                        }
                                    }
                                    if (assessment.status != RangeStatus.SAFE) {
                                        SaveSafeRangeWarningBanner(
                                            assessment = assessment,
                                            onClamp = { safeVal -> editedMap = editedMap + (field.key to safeVal) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("Đóng")
                }
                Button(
                    onClick = {
                        val g = goldText.toIntOrNull()
                        val vid = varIdText.toIntOrNull()
                        val sid = switchIdText.toIntOrNull()
                        onSaveChanges(
                            editedMap,
                            if (rpg != null) g else null,
                            if (rpg != null && sid != null) mapOf(sid to switchState) else emptyMap(),
                            if (rpg != null && vid != null) mapOf(vid to varValText) else emptyMap()
                        )
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Ghi File Save")
                }
            }
        }
    }
}

@Composable
private fun SaveSafeRangeWarningBanner(
    assessment: RangeAssessment,
    onClamp: (String) -> Unit
) {
    val isDanger = assessment.status == RangeStatus.DANGER || assessment.status == RangeStatus.INVALID
    val accent = if (isDanger) StudioPalette.StatusDanger else StudioPalette.StatusWarning
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = assessment.message,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                modifier = Modifier.weight(1f)
            )
            val clamped = assessment.clampedSafeValue
            if (!clamped.isNullOrBlank()) {
                Surface(
                    onClick = { onClamp(clamped) },
                    shape = RoundedCornerShape(8.dp),
                    color = accent.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.65f))
                ) {
                    Text(
                        text = "Kẹp về $clamped",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RawFileEditorBottomSheet(
    editorState: RawFileEditorUiState,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var contentDraft by remember(editorState.projectId, editorState.relativePath) {
        mutableStateOf(editorState.content)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = StudioPalette.SurfaceElevated
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Sửa tệp trong APK/Game",
                style = MaterialTheme.typography.titleMedium,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = editorState.relativePath,
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.AccentCyan
            )
            OutlinedTextField(
                value = contentDraft,
                onValueChange = { contentDraft = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                ),
                shape = RoundedCornerShape(12.dp)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("Đóng")
                }
                Button(
                    onClick = { onSave(contentDraft) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Lưu thay đổi")
                }
            }
        }
    }
}

@Composable
private fun GlassBottomNavigationBar(
    currentTab: StudioTab,
    onSelectTab: (StudioTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(22.dp)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        shadowElevation = 12.dp,
        color = StudioPalette.SurfaceElevated.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, StudioPalette.BorderStrong.copy(alpha = 0.85f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StudioTab.entries.forEach { tab ->
                val selected = tab == currentTab
                val itemBg = if (selected) StudioPalette.AccentIndigoSoft else Color.Transparent
                val itemColor = if (selected) StudioPalette.AccentCyan else StudioPalette.TextMuted

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(itemBg)
                        .clickable { onSelectTab(tab) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = itemColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = itemColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SaveHubBottomSheet(
    shizukuStatus: ShizukuSaveBridge.ShizukuStatus,
    discoveredSaves: List<ShizukuSaveBridge.DiscoveredSaveFile>,
    vaultBackups: List<ShizukuSaveBridge.VaultBackupSummary>,
    isScanning: Boolean,
    onRequestShizuku: () -> Unit,
    onRescan: (String?) -> Unit,
    onBackupPackageToVault: (String) -> Unit,
    onRestorePackageFromVault: (String) -> Unit,
    onSelectAndroidSave: (String) -> Unit,
    onRestoreBackup: (String) -> Unit,
    onPickManualSafFile: () -> Unit,
    onDismiss: () -> Unit
) {
    var filterPkg by remember { mutableStateOf("") }
    val discoveredPackages = remember(discoveredSaves) {
        discoveredSaves
            .map { it.packageName }
            .filter { !it.startsWith("Dự án:") && it.contains('.') }
            .distinct()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = StudioPalette.SurfaceElevated
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Universal Save Hub (Shizuku + SAF)",
                style = MaterialTheme.typography.titleMedium,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = "Hỗ trợ RPG Maker, Unity PlayerPrefs/JSON/ES3/GZip/Zlib, Godot .cfg và SQLite .db — luôn tự sao lưu bản gốc (.bak) trước khi ghi.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary
            )

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioPalette.SurfaceCard,
                border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = shizukuStatus.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (shizukuStatus == ShizukuSaveBridge.ShizukuStatus.READY) {
                            StudioPalette.StatusSuccess
                        } else {
                            StudioPalette.StatusWarning
                        }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shizukuStatus == ShizukuSaveBridge.ShizukuStatus.PERMISSION_REQUIRED) {
                            Button(
                                onClick = onRequestShizuku,
                                colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.AccentCyan)
                            ) {
                                Text("Cấp quyền Shizuku", color = StudioPalette.CanvasDeep)
                            }
                        }
                        OutlinedButton(onClick = { onRescan(filterPkg.ifBlank { null }) }) {
                            Text(if (isScanning) "Đang quét..." else "Quét Android/data", color = StudioPalette.TextPrimary)
                        }
                    }
                }
            }

            OutlinedTextField(
                value = filterPkg,
                onValueChange = { filterPkg = it },
                label = { Text("Lọc theo tên gói game (vd: Nekomimi, rpg...)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Save Vault: 1-tap backup before uninstalling original APK & 1-tap restore after installing modded APK
            if (vaultBackups.isNotEmpty() || discoveredPackages.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StudioPalette.SurfaceCard,
                    border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Kho Chống Mất Save (Save Vault)",
                            style = MaterialTheme.typography.titleSmall,
                            color = StudioPalette.AccentCyan
                        )
                        Text(
                            text = "Sao lưu trước khi gỡ APK gốc; cài bản Mod xong mở game 1 lần rồi bấm Khôi phục.",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioPalette.TextSecondary
                        )
                        if (discoveredPackages.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(discoveredPackages.take(6), key = { "bak_$it" }) { pkg ->
                                    OutlinedButton(
                                        onClick = { onBackupPackageToVault(pkg) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("Sao lưu: ${pkg.substringAfterLast('.')}", style = MaterialTheme.typography.labelSmall, color = StudioPalette.StatusSuccess)
                                    }
                                }
                            }
                        }
                        if (vaultBackups.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(vaultBackups.take(6), key = { "res_${it.packageName}" }) { vb ->
                                    Button(
                                        onClick = { onRestorePackageFromVault(vb.packageName) },
                                        colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusWarning),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            "Khôi phục: ${vb.packageName.substringAfterLast('.')} (${vb.fileCount} file)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = StudioPalette.CanvasDeep
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (isScanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = StudioPalette.AccentCyan)
            } else if (discoveredSaves.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(210.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(discoveredSaves, key = { it.absolutePath }) { item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StudioPalette.SurfaceCard,
                            border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectAndroidSave(item.absolutePath) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = StudioPalette.TextPrimary
                                    )
                                    Text(
                                        text = item.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioPalette.TextMuted
                                    )
                                }
                                if (item.hasBackup) {
                                    TextButton(onClick = { onRestoreBackup(item.absolutePath) }) {
                                        Text("Khôi phục .bak", color = StudioPalette.StatusWarning)
                                    }
                                }
                                Text("Sửa", style = MaterialTheme.typography.labelMedium, color = StudioPalette.AccentCyan)
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "Chưa thấy file save nào trong Android/data. Bạn có thể cấp quyền Shizuku hoặc chọn file Save thủ công bên dưới.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextMuted
                )
            }

            Button(
                onClick = onPickManualSafFile,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.AccentCyan)
            ) {
                Text("Chọn file Save thủ công từ máy (SAF)", color = StudioPalette.CanvasDeep)
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun PortPcToApkDialog(
    config: PendingPortConfig,
    isBuilding: Boolean,
    byoWoditorInstalled: Boolean,
    onUpdateConfig: (PendingPortConfig) -> Unit,
    onPickByoTemplateApk: () -> Unit,
    onDismiss: () -> Unit,
    onStartBuild: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isBuilding) onDismiss() },
        containerColor = StudioPalette.SurfaceElevated,
        title = { Text("Port Game PC → APK độc lập", color = StudioPalette.TextPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Đóng gói thư mục game PC (đã gộp bản dịch & mod) thành file APK cài riêng ngoài màn hình chính không xung đột gói.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextSecondary
                )

                Text("Chọn Engine Port:", style = MaterialTheme.typography.labelMedium, color = StudioPalette.AccentCyan)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(AndroidPortBuilder.PortProfile.entries) { p ->
                        val shortLabel = when (p) {
                            AndroidPortBuilder.PortProfile.RPG_MAKER_MV_MZ -> "RPG Maker MV/MZ"
                            AndroidPortBuilder.PortProfile.WOLF_RPG_WASM -> "WOLF (woditor)"
                            AndroidPortBuilder.PortProfile.HTML5_NWJS -> "HTML5 / NW.js"
                            AndroidPortBuilder.PortProfile.EASYRPG_WASM -> "RM2K/2K3 WASM"
                            AndroidPortBuilder.PortProfile.GODOT_PCK_NATIVE -> "Godot PCK (BYO)"
                            AndroidPortBuilder.PortProfile.RENPY_NATIVE -> "Ren'Py (BYO)"
                        }
                        FilterChip(
                            selected = config.profile == p,
                            onClick = { onUpdateConfig(config.copy(profile = p)) },
                            label = { Text(shortLabel) }
                        )
                    }
                }

                OutlinedTextField(
                    value = config.appLabel,
                    onValueChange = { label ->
                        onUpdateConfig(
                            config.copy(
                                appLabel = label,
                                packageName = BinaryAxmlPatcher.buildSafePackageName(label)
                            )
                        )
                    },
                    label = { Text("Tên App trên điện thoại (hỗ trợ Tiếng Việt)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = config.packageName,
                    onValueChange = { pkg -> onUpdateConfig(config.copy(packageName = pkg)) },
                    label = { Text("Package ID duy nhất (tránh xung đột gói)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!config.profile.requiresByoTemplateApk) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Hiện tay cầm ảo (D-Pad / OK / ESC)", color = StudioPalette.TextPrimary, style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = config.showGamepad,
                            onCheckedChange = { onUpdateConfig(config.copy(showGamepad = it)) }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("landscape" to "Màn hình ngang", "portrait" to "Màn hình dọc", "sensor" to "Tự xoay").forEach { (key, title) ->
                            FilterChip(
                                selected = config.orientation == key,
                                onClick = { onUpdateConfig(config.copy(orientation = key)) },
                                label = { Text(title) }
                            )
                        }
                    }
                }

                if (config.profile.requiresByoWasmRuntime && !byoWoditorInstalled) {
                    Text(
                        text = "Lưu ý: Profile này cần bạn nạp trước gói ZIP WASM Runtime (vd: Browser Woditor) ở thẻ Runtime bên trên.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.StatusWarning
                    )
                }

                if (config.profile.requiresByoTemplateApk) {
                    OutlinedButton(
                        onClick = onPickByoTemplateApk,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (config.byoTemplateApkUri != null) {
                                "Đã chọn Template APK (bấm để đổi)"
                            } else {
                                "Chọn Template APK chính chủ (Godot / Ren'Py)"
                            },
                            color = StudioPalette.AccentCyan
                        )
                    }
                }

                if (isBuilding) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = StudioPalette.StatusSuccess)
                    Text("Đang đóng gói, patch AXML & ký số APK v2...", style = MaterialTheme.typography.labelSmall, color = StudioPalette.AccentCyan)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isBuilding && (!config.profile.requiresByoTemplateApk || config.byoTemplateApkUri != null),
                onClick = onStartBuild,
                colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusSuccess)
            ) {
                Text("Build & Ký APK", color = StudioPalette.CanvasDeep)
            }
        },
        dismissButton = {
            TextButton(enabled = !isBuilding, onClick = onDismiss) {
                Text("Đóng", color = StudioPalette.TextMuted)
            }
        }
    )
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0E14, widthDp = 390, heightDp = 844)
@Composable
private fun GlassBottomNavPreview() {
    GameModStudioTheme {
        Box(modifier = Modifier.fillMaxSize().background(StudioPalette.CanvasDeep)) {
            GlassBottomNavigationBar(
                currentTab = StudioTab.PROJECTS,
                onSelectTab = {},
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
            )
        }
    }
}
