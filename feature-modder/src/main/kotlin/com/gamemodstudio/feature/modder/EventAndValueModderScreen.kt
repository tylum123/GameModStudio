package com.gamemodstudio.feature.modder

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.ModSafeRangeAdvisor
import com.gamemodstudio.core.model.RangeAssessment
import com.gamemodstudio.core.model.RangeStatus
import com.gamemodstudio.core.model.ValueDataType
import com.gamemodstudio.core.ui.components.StatusPill
import com.gamemodstudio.core.ui.components.StudioCard
import com.gamemodstudio.core.ui.components.StudioSearchBar
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import com.gamemodstudio.core.ui.theme.StudioTheme

data class WorkspaceFileEntry(
    val relativePath: String,
    val sizeBytes: Long,
    val isEditableText: Boolean,
    val category: String,
    val group: String = "OTHER",
    val extractedValuesCount: Int = 0,
    val extractedTransCount: Int = 0,
    val matchedSnippet: String? = null
)

@Composable
fun EventAndValueModderPagingScreen(
    projectName: String,
    categories: List<String>,
    events: List<EventNode>,
    pagedValues: LazyPagingItems<GameValueRecord>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedCategory: String?,
    onSelectedCategoryChange: (String?) -> Unit,
    onOverrideValue: (recordId: String, newValue: String) -> Unit,
    onBatchMultiply: (category: String?, factor: Double) -> Unit,
    onOpenSaveEditor: () -> Unit,
    onRescanModValues: () -> Unit = {},
    isRescanningModValues: Boolean = false,
    onTranslateVarNames: () -> Unit = {},
    isTranslatingVarNames: Boolean = false,
    hasActiveProject: Boolean = true,
    projectEngine: GameEngine = GameEngine.UNKNOWN,
    quickModItems: List<QuickModItem> = emptyList(),
    onApplyQuickPreset: (presetId: String) -> Unit = {},
    workspaceFiles: List<WorkspaceFileEntry> = emptyList(),
    onOpenWorkspaceFile: (WorkspaceFileEntry) -> Unit = {},
    onResetValue: (recordId: String) -> Unit = {},
    onResetAllValues: () -> Unit = {},
    onNavigateToProjects: () -> Unit = {},
    onNavigateToRunner: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(bottom = 96.dp),
    modifier: Modifier = Modifier
) {
    var activeSubTab by remember { mutableIntStateOf(0) } // 0 = Mod nhanh, 1 = Tất cả Value, 2 = Event, 3 = File
    var selectedQuickBucket by remember { mutableStateOf<QuickModBucket?>(null) }
    var safeOnlyQuickFilter by remember { mutableStateOf(true) }
    var selectedEventFilter by remember { mutableStateOf("ALL") }
    var selectedFileGroup by remember { mutableStateOf<String?>(null) }
    val allCategories = remember(categories) { listOf(null) + categories }

    val safeQuickCount = remember(quickModItems) {
        quickModItems.count { it.safetyLevel == ModSafetyLevel.SAFE }
    }

    val filteredQuickMods = remember(quickModItems, searchQuery, selectedQuickBucket, safeOnlyQuickFilter) {
        quickModItems.filter { item ->
            val matchesSafety = !safeOnlyQuickFilter || item.safetyLevel == ModSafetyLevel.SAFE
            val matchesBucket = selectedQuickBucket == null || item.bucket == selectedQuickBucket
            val matchesQuery = searchQuery.isBlank() ||
                item.friendlyTitle.contains(searchQuery, ignoreCase = true) ||
                item.record.displayName.contains(searchQuery, ignoreCase = true) ||
                item.record.sourceFile.contains(searchQuery, ignoreCase = true)
            matchesSafety && matchesBucket && matchesQuery
        }
    }

    val filteredEvents = remember(events, searchQuery, selectedEventFilter) {
        events.filter { node ->
            val matchesQuery = searchQuery.isBlank() ||
                node.eventName.contains(searchQuery, ignoreCase = true) ||
                node.rawSummary.contains(searchQuery, ignoreCase = true) ||
                node.mapOrSectionName.contains(searchQuery, ignoreCase = true) ||
                node.sourceFile.contains(searchQuery, ignoreCase = true)
            val matchesFilter = when (selectedEventFilter) {
                "INSPECTOR" -> node.mapOrSectionName in setOf("Cấu trúc APK", "Unity Metadata", "DEX Inspector", "Unity Assets")
                "MOD" -> node.commandType in setOf(
                    EventCommandType.CONTROL_VARIABLE,
                    EventCommandType.CONTROL_SWITCH,
                    EventCommandType.CHANGE_GOLD,
                    EventCommandType.CHANGE_ITEM,
                    EventCommandType.CONDITIONAL_BRANCH,
                    EventCommandType.DATABASE_RECORD
                )
                "DIALOGUE" -> node.commandType in setOf(EventCommandType.SHOW_TEXT, EventCommandType.SHOW_CHOICES)
                else -> true
            }
            matchesQuery && matchesFilter
        }
    }

    val filteredFiles = remember(workspaceFiles, searchQuery, selectedFileGroup) {
        workspaceFiles.filter { file ->
            val matchesQuery = searchQuery.isBlank() ||
                file.relativePath.contains(searchQuery, ignoreCase = true) ||
                file.category.contains(searchQuery, ignoreCase = true) ||
                file.matchedSnippet != null
            val matchesGroup = selectedFileGroup == null || file.group == selectedFileGroup
            matchesQuery && matchesGroup
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(StudioPalette.CanvasDeep),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Event & Mod",
                            style = MaterialTheme.typography.headlineSmall,
                            color = StudioPalette.TextPrimary,
                            maxLines = 1
                        )
                        Text(
                            text = projectName,
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (hasActiveProject) {
                            OutlinedButton(
                                onClick = onTranslateVarNames,
                                enabled = !isTranslatingVarNames,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.65f)),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (isTranslatingVarNames) "Đang dịch..." else "Dịch tên AI",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioPalette.AccentCyan,
                                    maxLines = 1
                                )
                            }
                            OutlinedButton(
                                onClick = onRescanModValues,
                                enabled = !isRescanningModValues,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, StudioPalette.BorderStrong),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (isRescanningModValues) "Đang quét..." else "Quét",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioPalette.StatusWarning,
                                    maxLines = 1
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onOpenSaveEditor,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, StudioPalette.BorderStrong),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, tint = StudioPalette.AccentCyan, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Save", style = MaterialTheme.typography.labelSmall, color = StudioPalette.TextPrimary, maxLines = 1)
                        }
                    }
                }
            }
        }

        if (!hasActiveProject) {
            item(key = "no_active_project") {
                StudioCard(borderColor = StudioPalette.AccentIndigo.copy(alpha = 0.6f)) {
                    Text(
                        text = "Chưa có dự án nào đang mở",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioPalette.TextPrimary
                    )
                    Text(
                        text = "Bạn vừa tắt dự án hoặc chưa chọn dự án. Hãy quay lại tab Dự án để mở một Folder PC, APK hoặc nạp Demo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                    Button(
                        onClick = onNavigateToProjects,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioPalette.AccentIndigo,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Về tab Dự án")
                    }
                }
            }
            return@LazyColumn
        }

        item(key = "mode_switch") {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "seg_quick") {
                    ModeSegmentButton(
                        icon = Icons.Rounded.Bolt,
                        label = "Mod nhanh (${quickModItems.size})",
                        selected = activeSubTab == 0,
                        onClick = { activeSubTab = 0 }
                    )
                }
                item(key = "seg_all") {
                    ModeSegmentButton(
                        icon = Icons.Rounded.Tune,
                        label = "Tất cả (${pagedValues.itemCount})",
                        selected = activeSubTab == 1,
                        onClick = { activeSubTab = 1 }
                    )
                }
                item(key = "seg_event") {
                    ModeSegmentButton(
                        icon = Icons.Rounded.AccountTree,
                        label = "Event (${events.size})",
                        selected = activeSubTab == 2,
                        onClick = { activeSubTab = 2 }
                    )
                }
                item(key = "seg_file") {
                    ModeSegmentButton(
                        icon = Icons.Rounded.Description,
                        label = "File (${workspaceFiles.size})",
                        selected = activeSubTab == 3,
                        onClick = { activeSubTab = 3 }
                    )
                }
            }
        }

        item(key = "search") {
            StudioSearchBar(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                placeholder = when (activeSubTab) {
                    0 -> "Tìm nhanh tiền, giá, máu, thanh đo, mở khóa..."
                    1 -> "Tìm HP, Gold, Variable, Switch, Item..."
                    2 -> "Tìm tên Map, Event, Unity Metadata, DEX..."
                    else -> "Tìm tên file HOẶC nội dung bên trong (vd: gold, hp, switch)..."
                }
            )
        }

        when (activeSubTab) {
            0 -> {
                item(key = "quick_presets") {
                    QuickModPresetStrip(
                        selectedBucket = selectedQuickBucket,
                        onSelectBucket = { selectedQuickBucket = it },
                        safeOnly = safeOnlyQuickFilter,
                        safeCount = safeQuickCount,
                        totalQuickCount = quickModItems.size,
                        onToggleSafeOnly = { safeOnlyQuickFilter = !safeOnlyQuickFilter },
                        onApplyPreset = onApplyQuickPreset,
                        onResetAllValues = onResetAllValues,
                        onOpenAllValues = { activeSubTab = 1 }
                    )
                }

                if (filteredQuickMods.isEmpty()) {
                    item(key = "empty_quick") {
                        if (safeOnlyQuickFilter && quickModItems.isNotEmpty() && searchQuery.isBlank() && selectedQuickBucket == null) {
                            StudioCard(borderColor = StudioPalette.StatusSuccess.copy(alpha = 0.55f)) {
                                Text(
                                    text = "Chưa có biến An toàn rõ tên để sửa tĩnh",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = StudioPalette.TextPrimary
                                )
                                Text(
                                    text = "Các biến còn lại (${quickModItems.size} biến) thuộc nhóm Cẩn thận/Rủi ro cao — sửa tĩnh dễ gây lỗi khi vào game. Khuyên bạn sang tab Chạy & Xuất bật Menu [MOD] nổi để chỉnh trực tiếp khi đang chơi, hoặc bấm nút dưới nếu vẫn muốn xem biến Cẩn thận.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioPalette.TextSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onNavigateToRunner,
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = StudioPalette.StatusSuccess,
                                            contentColor = StudioPalette.CanvasDeep
                                        )
                                    ) {
                                        Text("Dùng Menu [MOD] nổi", fontWeight = FontWeight.Bold)
                                    }
                                    OutlinedButton(
                                        onClick = { safeOnlyQuickFilter = false },
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, StudioPalette.BorderStrong)
                                    ) {
                                        Text("Hiện thêm Cẩn thận", color = StudioPalette.TextPrimary)
                                    }
                                }
                            }
                        } else {
                            EmptyValuesGuidanceCard(
                                projectEngine = projectEngine,
                                hasQueryOrFilter = searchQuery.isNotBlank() || selectedQuickBucket != null,
                                onOpenFileBrowser = { activeSubTab = 3 },
                                onOpenRunner = onNavigateToRunner
                            )
                        }
                    }
                } else {
                    items(filteredQuickMods, key = { "quick_${it.record.id}" }) { quickItem ->
                        QuickModItemCard(
                            item = quickItem,
                            onValueChange = { newVal -> onOverrideValue(quickItem.record.id, newVal) },
                            onReset = { onResetValue(quickItem.record.id) }
                        )
                    }
                }
            }

            1 -> {
                item(key = "value_controls") {
                    ValueFilterAndMultiplierBar(
                        categories = allCategories,
                        selectedCategory = selectedCategory,
                        onSelectedCategoryChange = onSelectedCategoryChange,
                        onBatchMultiply = onBatchMultiply
                    )
                }

                if (pagedValues.itemCount == 0) {
                    item(key = "empty_values") {
                        EmptyValuesGuidanceCard(
                            projectEngine = projectEngine,
                            hasQueryOrFilter = searchQuery.isNotBlank() || selectedCategory != null,
                            onOpenFileBrowser = { activeSubTab = 3 },
                            onOpenRunner = onNavigateToRunner
                        )
                    }
                } else {
                    items(
                        count = pagedValues.itemCount,
                        key = pagedValues.itemKey { it.id }
                    ) { index ->
                        val record = pagedValues[index] ?: return@items
                        ValueModRecordCard(
                            record = record,
                            onValueChange = { newValue -> onOverrideValue(record.id, newValue) },
                            onReset = { onResetValue(record.id) }
                        )
                    }
                }
            }

            2 -> {
                item(key = "event_filter_chips") {
                    val eventFilters = listOf(
                        "ALL" to "Tất cả",
                        "INSPECTOR" to "APK / Unity / DEX",
                        "MOD" to "Biến / Switch / Gold",
                        "DIALOGUE" to "Hội thoại"
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(eventFilters, key = { it.first }) { (key, label) ->
                            val selected = selectedEventFilter == key
                            FilterChip(
                                selected = selected,
                                onClick = { selectedEventFilter = key },
                                label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                                shape = RoundedCornerShape(10.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = StudioPalette.SurfaceCard,
                                    labelColor = StudioPalette.TextSecondary,
                                    selectedContainerColor = StudioPalette.AccentIndigoSoft,
                                    selectedLabelColor = Color(0xFFC7D2FE)
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = StudioPalette.BorderSubtle,
                                    selectedBorderColor = StudioPalette.AccentIndigo
                                )
                            )
                        }
                    }
                }
                if (filteredEvents.isEmpty()) {
                    item(key = "empty_events") {
                        StudioCard {
                            Text(
                                text = "Không tìm thấy Event nào",
                                style = MaterialTheme.typography.titleMedium,
                                color = StudioPalette.TextPrimary
                            )
                            Text(
                                text = "Thử xóa từ khóa tìm kiếm hoặc chuyển sang tab File để xem toàn bộ tệp bên trong game.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    items(filteredEvents, key = { it.id }) { node ->
                        EventTreeNodeCard(node = node)
                    }
                }
            }

            else -> {
                item(key = "file_group_chips") {
                    val fileFilters = listOf(
                        null to "Tất cả",
                        "RECOMMENDED" to "★ Nên sửa (Biến/Event)",
                        "SCRIPT" to "Script/Config",
                        "ENGINE" to "Unity/Engine",
                        "NATIVE" to "Native (.dex/.so)"
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(fileFilters, key = { it.first ?: "ALL_FILES" }) { (groupKey, label) ->
                            val selected = selectedFileGroup == groupKey
                            FilterChip(
                                selected = selected,
                                onClick = { selectedFileGroup = groupKey },
                                label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                                shape = RoundedCornerShape(10.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = StudioPalette.SurfaceCard,
                                    labelColor = StudioPalette.TextSecondary,
                                    selectedContainerColor = StudioPalette.AccentCyanSoft,
                                    selectedLabelColor = StudioPalette.AccentCyan
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = StudioPalette.BorderSubtle,
                                    selectedBorderColor = StudioPalette.AccentCyan
                                )
                            )
                        }
                    }
                }
                if (filteredFiles.isEmpty()) {
                    item(key = "empty_files") {
                        StudioCard {
                            Text(
                                text = "Không có tệp nào khớp từ khóa",
                                style = MaterialTheme.typography.titleMedium,
                                color = StudioPalette.TextPrimary
                            )
                            Text(
                                text = "Kiểm tra lại bộ lọc nhóm tệp/từ khóa hoặc mở tab Chạy & Xuất để đóng gói APK.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    items(filteredFiles, key = { it.relativePath }) { fileEntry ->
                        WorkspaceFileCard(
                            entry = fileEntry,
                            onClick = { onOpenWorkspaceFile(fileEntry) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickModPresetStrip(
    selectedBucket: QuickModBucket?,
    onSelectBucket: (QuickModBucket?) -> Unit,
    safeOnly: Boolean,
    safeCount: Int,
    totalQuickCount: Int,
    onToggleSafeOnly: () -> Unit,
    onApplyPreset: (String) -> Unit,
    onResetAllValues: () -> Unit,
    onOpenAllValues: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StudioCard(borderColor = StudioPalette.AccentIndigo.copy(alpha = 0.55f)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Mod 1 chạm (An toàn)",
                        style = MaterialTheme.typography.titleSmall,
                        color = StudioPalette.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onResetAllValues,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("Hoàn tác", style = MaterialTheme.typography.labelSmall, color = StudioPalette.StatusWarning, maxLines = 1)
                        }
                        TextButton(
                            onClick = onOpenAllValues,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("Tất cả", style = MaterialTheme.typography.labelSmall, color = StudioPalette.AccentCyan, maxLines = 1)
                        }
                    }
                }
                Text(
                    text = "Chỉ sửa các biến nhãn An toàn (xanh lá). Đổi xong qua tab Chạy & Xuất để đóng gói APK.",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextSecondary
                )
                // 2x2 portrait-friendly grid so all 4 presets fit cleanly without clipping
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickPresetChip(
                        label = "+10k Tiền",
                        accent = StudioPalette.StatusSuccess,
                        modifier = Modifier.weight(1f)
                    ) { onApplyPreset(QuickModClassifier.PRESET_ADD_10K_MONEY) }
                    QuickPresetChip(
                        label = "Giá Shop = 1",
                        accent = StudioPalette.AccentCyan,
                        modifier = Modifier.weight(1f)
                    ) { onApplyPreset(QuickModClassifier.PRESET_PRICE_TO_1) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickPresetChip(
                        label = "x5 Chỉ số",
                        accent = StudioPalette.StatusWarning,
                        modifier = Modifier.weight(1f)
                    ) { onApplyPreset(QuickModClassifier.PRESET_STATS_X5) }
                    QuickPresetChip(
                        label = "Mở khóa Shop",
                        accent = StudioPalette.AccentViolet,
                        modifier = Modifier.weight(1f)
                    ) { onApplyPreset(QuickModClassifier.PRESET_UNLOCK_ALL_ON) }
                }
            }
        }

        val bucketOptions = listOf(
            null to "Tất cả nhóm",
            QuickModBucket.ECONOMY to "Tiền & Giá",
            QuickModBucket.STATS to "Chỉ số & Thanh đo",
            QuickModBucket.UNLOCKS to "Mở khóa & Switch"
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "safe_only_toggle") {
                FilterChip(
                    selected = safeOnly,
                    onClick = onToggleSafeOnly,
                    label = {
                        Text(
                            if (safeOnly) "Chỉ An toàn ($safeCount)" else "Tất cả mức ($totalQuickCount)",
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = StudioPalette.SurfaceCard,
                        labelColor = StudioPalette.TextSecondary,
                        selectedContainerColor = StudioPalette.StatusSuccess.copy(alpha = 0.2f),
                        selectedLabelColor = StudioPalette.StatusSuccess
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = safeOnly,
                        borderColor = StudioPalette.BorderSubtle,
                        selectedBorderColor = StudioPalette.StatusSuccess
                    )
                )
            }
            items(bucketOptions, key = { it.second }) { (bucket, label) ->
                val selected = selectedBucket == bucket
                FilterChip(
                    selected = selected,
                    onClick = { onSelectBucket(bucket) },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = StudioPalette.SurfaceCard,
                        labelColor = StudioPalette.TextSecondary,
                        selectedContainerColor = StudioPalette.StatusWarningSoft,
                        selectedLabelColor = StudioPalette.StatusWarning
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = StudioPalette.BorderSubtle,
                        selectedBorderColor = StudioPalette.StatusWarning
                    )
                )
            }
        }
    }
}

@Composable
private fun QuickPresetChip(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QuickModItemCard(
    item: QuickModItem,
    onValueChange: (String) -> Unit,
    onReset: () -> Unit
) {
    val record = item.record
    val isModded = record.moddedValue != null && record.moddedValue != record.originalValue
    val currentVal = record.moddedValue ?: record.originalValue
    var inputText by remember(record.id, currentVal) { mutableStateOf(currentVal) }

    val bucketAccent = when (item.bucket) {
        QuickModBucket.ECONOMY -> StudioPalette.StatusSuccess
        QuickModBucket.STATS -> StudioPalette.StatusWarning
        QuickModBucket.UNLOCKS -> StudioPalette.AccentViolet
    }

    StudioCard(
        borderColor = if (isModded) StudioPalette.StatusWarning else bucketAccent.copy(alpha = 0.35f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.friendlyTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = StudioPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            val safetyColor = when (item.safetyLevel) {
                ModSafetyLevel.SAFE -> StudioPalette.StatusSuccess
                ModSafetyLevel.CAUTION -> StudioPalette.StatusWarning
                ModSafetyLevel.RISKY -> StudioPalette.StatusDanger
            }
            StatusPill(
                text = item.safetyLevel.label,
                containerColor = safetyColor.copy(alpha = 0.16f),
                contentColor = safetyColor
            )
        }
        if (item.actionHint.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = StudioPalette.AccentCyan.copy(alpha = 0.11f),
                border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.35f))
            ) {
                Text(
                    text = item.actionHint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.AccentCyan
                )
            }
        }
        if (item.safetyReason.isNotBlank()) {
            Text(
                text = item.safetyReason,
                style = MaterialTheme.typography.labelSmall,
                color = when (item.safetyLevel) {
                    ModSafetyLevel.SAFE -> StudioPalette.StatusSuccess.copy(alpha = 0.9f)
                    ModSafetyLevel.CAUTION -> StudioPalette.StatusWarning.copy(alpha = 0.9f)
                    ModSafetyLevel.RISKY -> StudioPalette.StatusDanger.copy(alpha = 0.9f)
                }
            )
        }

        if (record.dataType == ValueDataType.BOOLEAN) {
            val checked = currentVal.equals("true", ignoreCase = true) || currentVal == "1"
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (checked) "Trạng thái: ĐÃ BẬT (ON)" else "Trạng thái: ĐANG TẮT (OFF)",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (checked) StudioPalette.StatusSuccess else StudioPalette.TextSecondary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isModded) {
                        TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text("Hoàn tác", style = MaterialTheme.typography.labelSmall, color = StudioPalette.TextSecondary)
                        }
                    }
                    Switch(
                        checked = checked,
                        onCheckedChange = { onValueChange(it.toString()) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = StudioPalette.CanvasDeep,
                            checkedTrackColor = StudioPalette.StatusSuccess
                        )
                    )
                }
            }
        } else {
            val rangeAssessment = remember(record.id, inputText, record.originalValue, record.dataType) {
                ModSafeRangeAdvisor.evaluateInput(
                    input = inputText,
                    name = record.displayName,
                    pathKey = record.pathKey,
                    category = record.category,
                    dataType = record.dataType,
                    originalValue = record.originalValue
                )
            }
            val fieldBorderColor = when (rangeAssessment.status) {
                RangeStatus.DANGER, RangeStatus.INVALID -> StudioPalette.StatusDanger
                RangeStatus.CAUTION -> StudioPalette.StatusWarning
                RangeStatus.SAFE -> if (isModded) StudioPalette.StatusSuccess else StudioPalette.BorderStrong
            }
            Text(
                text = "An toàn: ${rangeAssessment.range.safeRangeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.AccentCyan
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = {
                        inputText = it
                        onValueChange(it)
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    label = { Text("Gốc: ${record.originalValue}") },
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = fieldBorderColor,
                        unfocusedBorderColor = fieldBorderColor,
                        focusedTextColor = StudioPalette.TextPrimary,
                        unfocusedTextColor = StudioPalette.TextPrimary
                    )
                )
                QuickPresetChip("+1k", StudioPalette.StatusSuccess) {
                    val next = ModSafeRangeAdvisor.clampStepDelta(currentVal, 1_000.0, rangeAssessment.range)
                        ?: return@QuickPresetChip
                    inputText = next
                    onValueChange(next)
                }
                QuickPresetChip("x5", StudioPalette.StatusWarning) {
                    val next = ModSafeRangeAdvisor.clampMultiply(currentVal, 5.0, rangeAssessment.range)
                        ?: return@QuickPresetChip
                    inputText = next
                    onValueChange(next)
                }
            }
            if (rangeAssessment.status != RangeStatus.SAFE) {
                SafeRangeWarningBanner(
                    assessment = rangeAssessment,
                    onClampToSafe = { safeVal ->
                        inputText = safeVal
                        onValueChange(safeVal)
                    }
                )
            }
            if (isModded) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = StudioPalette.TextSecondary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Hoàn tác về ${record.originalValue}", style = MaterialTheme.typography.labelSmall, color = StudioPalette.TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyValuesGuidanceCard(
    projectEngine: GameEngine,
    hasQueryOrFilter: Boolean,
    onOpenFileBrowser: () -> Unit,
    onOpenRunner: () -> Unit
) {
    StudioCard(borderColor = StudioPalette.StatusWarning.copy(alpha = 0.5f)) {
        if (hasQueryOrFilter) {
            Text(
                text = "Không có biến nào khớp bộ lọc",
                style = MaterialTheme.typography.titleMedium,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = "Hãy xóa từ khóa tìm kiếm hoặc chọn lại chip \"Tất cả\" ở trên.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary
            )
        } else if (projectEngine == GameEngine.ANDROID_APK) {
            Text(
                text = "APK này chưa có biến rời dạng JSON/XML/Lua",
                style = MaterialTheme.typography.titleMedium,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = "Nhiều APK game Android (như Unity IL2CPP `libil2cpp.so` hoặc Native DEX) biên dịch chỉ số thành mã máy nên không lộ biến số rời.\n\nBạn vẫn có thể:\n1. Mở tab File để kiểm tra & sửa trực tiếp các file text/config (.json, .xml, .ini, .js, .cfg) bên trong APK.\n2. Qua tab Dịch thuật để sửa text trong resources.arsc / assets.\n3. Qua tab Chạy & Xuất để Đóng gói & Ký lại APK (v2/v3).",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenFileBrowser,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StudioPalette.AccentCyan,
                        contentColor = StudioPalette.CanvasDeep
                    )
                ) {
                    Text("Mở tab File APK/Game", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onOpenRunner,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, StudioPalette.BorderStrong)
                ) {
                    Text("Đóng gói APK", color = StudioPalette.TextPrimary, maxLines = 1)
                }
            }
        } else {
            Text(
                text = "Chưa phát hiện biến số hoặc Switch nào",
                style = MaterialTheme.typography.titleMedium,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = "Chuyển sang tab File để duyệt toàn bộ thư mục game đã giải nén và chỉnh sửa trực tiếp các file cấu hình.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary
            )
            OutlinedButton(
                onClick = onOpenFileBrowser,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, StudioPalette.BorderStrong)
            ) {
                Text("Xem danh sách File Game", color = StudioPalette.AccentCyan)
            }
        }
    }
}

@Composable
private fun WorkspaceFileCard(
    entry: WorkspaceFileEntry,
    onClick: () -> Unit
) {
    val sizeLabel = remember(entry.sizeBytes) {
        when {
            entry.sizeBytes < 1024 -> "${entry.sizeBytes} B"
            entry.sizeBytes < 1024 * 1024 -> "${entry.sizeBytes / 1024} KB"
            else -> String.format("%.1f MB", entry.sizeBytes / (1024f * 1024f))
        }
    }

    StudioCard(
        borderColor = when {
            entry.matchedSnippet != null -> StudioPalette.AccentCyan
            entry.group == "RECOMMENDED" -> StudioPalette.StatusWarning.copy(alpha = 0.65f)
            entry.isEditableText -> StudioPalette.AccentCyan.copy(alpha = 0.45f)
            else -> StudioTheme.colors.cardBorder
        },
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = entry.relativePath,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = StudioPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${entry.category} • $sizeLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextMuted
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusPill(
                text = if (entry.isEditableText) "Sửa trực tiếp" else "Nhị phân",
                containerColor = if (entry.isEditableText) StudioTheme.colors.reviewedBg else StudioPalette.SurfaceElevated,
                contentColor = if (entry.isEditableText) StudioTheme.colors.reviewedFg else StudioPalette.TextMuted
            )
        }

        if (entry.extractedValuesCount > 0 || entry.extractedTransCount > 0 || entry.group == "RECOMMENDED") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (entry.group == "RECOMMENDED") {
                    StatusPill(
                        text = "★ Nên xem",
                        containerColor = StudioPalette.StatusWarningSoft,
                        contentColor = StudioPalette.StatusWarning
                    )
                }
                if (entry.extractedValuesCount > 0 || entry.extractedTransCount > 0) {
                    StatusPill(
                        text = "${entry.extractedValuesCount} biến • ${entry.extractedTransCount} chuỗi",
                        containerColor = StudioPalette.SurfaceElevated,
                        contentColor = StudioPalette.AccentCyan
                    )
                }
            }
        }

        if (!entry.matchedSnippet.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = StudioPalette.AccentCyanSoft,
                border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.35f))
            ) {
                Text(
                    text = entry.matchedSnippet,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = StudioPalette.AccentCyan,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun ValueFilterAndMultiplierBar(
    categories: List<String?>,
    selectedCategory: String?,
    onSelectedCategoryChange: (String?) -> Unit,
    onBatchMultiply: (category: String?, factor: Double) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(categories, key = { it ?: "ALL" }) { category ->
                val selected = selectedCategory == category
                FilterChip(
                    selected = selected,
                    onClick = { onSelectedCategoryChange(category) },
                    label = {
                        Text(category ?: "Tất cả", style = MaterialTheme.typography.labelMedium)
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = StudioPalette.SurfaceCard,
                        labelColor = StudioPalette.TextSecondary,
                        selectedContainerColor = StudioPalette.StatusWarningSoft,
                        selectedLabelColor = StudioPalette.StatusWarning
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = StudioPalette.BorderSubtle,
                        selectedBorderColor = StudioPalette.StatusWarning
                    )
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = StudioPalette.StatusWarning,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Nhân nhanh:",
                style = MaterialTheme.typography.labelMedium,
                color = StudioPalette.TextSecondary
            )
            listOf(2.0 to "x2", 5.0 to "x5", 10.0 to "x10").forEach { (factor, label) ->
                Surface(
                    onClick = { onBatchMultiply(selectedCategory, factor) },
                    shape = RoundedCornerShape(8.dp),
                    color = StudioPalette.StatusWarningSoft,
                    border = BorderStroke(1.dp, StudioPalette.StatusWarning.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.StatusWarning,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun EventAndValueModderScreen(
    projectName: String,
    events: List<EventNode>,
    values: List<GameValueRecord>,
    onOverrideValue: (recordId: String, newValue: String) -> Unit,
    onBatchMultiply: (category: String?, factor: Double) -> Unit,
    contentPadding: PaddingValues = PaddingValues(bottom = 96.dp),
    modifier: Modifier = Modifier
) {
    var activeSubTab by remember { mutableIntStateOf(0) } // 0 = Value Modder, 1 = Event Tree
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<String?>(null) }

    val categories = remember(values) {
        listOf(null) + values.map { it.category }.distinct()
    }

    val filteredValues = remember(values, searchQuery, selectedCategory) {
        values.filter { record ->
            val matchesQuery = searchQuery.isBlank() ||
                record.displayName.contains(searchQuery, ignoreCase = true) ||
                record.pathKey.contains(searchQuery, ignoreCase = true) ||
                record.sourceFile.contains(searchQuery, ignoreCase = true)
            val matchesCat = selectedCategory == null || record.category == selectedCategory
            matchesQuery && matchesCat
        }
    }

    val filteredEvents = remember(events, searchQuery) {
        events.filter { node ->
            searchQuery.isBlank() ||
                node.eventName.contains(searchQuery, ignoreCase = true) ||
                node.rawSummary.contains(searchQuery, ignoreCase = true) ||
                node.mapOrSectionName.contains(searchQuery, ignoreCase = true)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(StudioPalette.CanvasDeep),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Events & Value Modder",
                    style = MaterialTheme.typography.headlineSmall,
                    color = StudioPalette.TextPrimary
                )
                Text(
                    text = "$projectName • Chỉnh biến, Switch, chỉ số & soi Event kiểu MTool",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        item(key = "mode_switch") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ModeSegmentButton(
                    icon = Icons.Rounded.Tune,
                    label = "Value & Biến (${values.size})",
                    selected = activeSubTab == 0,
                    onClick = { activeSubTab = 0 },
                    modifier = Modifier.weight(1f)
                )
                ModeSegmentButton(
                    icon = Icons.Rounded.AccountTree,
                    label = "Cây Event (${events.size})",
                    selected = activeSubTab == 1,
                    onClick = { activeSubTab = 1 },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item(key = "search") {
            StudioSearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                placeholder = if (activeSubTab == 0) {
                    "Tìm HP, Gold, Variable, Switch, Item..."
                } else {
                    "Tìm tên Map, Event, mã lệnh (ShowText, Variable...)"
                }
            )
        }

        if (activeSubTab == 0) {
            item(key = "value_controls") {
                ValueFilterAndMultiplierBar(
                    categories = categories,
                    selectedCategory = selectedCategory,
                    onSelectedCategoryChange = { selectedCategory = it },
                    onBatchMultiply = onBatchMultiply
                )
            }

            items(filteredValues, key = { it.id }) { record ->
                ValueModRecordCard(
                    record = record,
                    onValueChange = { newValue -> onOverrideValue(record.id, newValue) },
                    onReset = { onOverrideValue(record.id, record.originalValue) }
                )
            }
        } else {
            items(filteredEvents, key = { it.id }) { node ->
                EventTreeNodeCard(node = node)
            }
        }
    }
}

@Composable
private fun ModeSegmentButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) StudioPalette.AccentIndigoSoft else StudioPalette.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (selected) StudioPalette.AccentIndigo else StudioPalette.BorderSubtle
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Color(0xFFC7D2FE) else StudioPalette.TextSecondary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) Color(0xFFC7D2FE) else StudioPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ValueModRecordCard(
    record: GameValueRecord,
    onValueChange: (String) -> Unit,
    onReset: () -> Unit
) {
    val isModded = record.moddedValue != null && record.moddedValue != record.originalValue
    val currentVal = record.moddedValue ?: record.originalValue
    var numericInput by remember(record.id, currentVal) { mutableStateOf(currentVal) }
    val (safetyLevel, safetyReason) = remember(record.id, record.displayName, record.pathKey, record.category) {
        QuickModClassifier.assessSafety(record)
    }
    val safetyColor = when (safetyLevel) {
        ModSafetyLevel.SAFE -> StudioPalette.StatusSuccess
        ModSafetyLevel.CAUTION -> StudioPalette.StatusWarning
        ModSafetyLevel.RISKY -> StudioPalette.StatusDanger
    }

    StudioCard(
        borderColor = if (isModded) StudioPalette.StatusWarning else StudioTheme.colors.cardBorder
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = record.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = StudioPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${record.sourceFile} • ${record.pathKey}",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusPill(
                text = safetyLevel.label,
                containerColor = safetyColor.copy(alpha = 0.16f),
                contentColor = safetyColor
            )
        }
        Text(
            text = safetyReason,
            style = MaterialTheme.typography.labelSmall,
            color = safetyColor.copy(alpha = 0.9f)
        )

        if (record.dataType == ValueDataType.BOOLEAN) {
            val checked = currentVal.equals("true", ignoreCase = true) || currentVal == "1"
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Gốc: ${record.originalValue.uppercase()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.TextMuted
                    )
                    if (isModded) {
                        StatusPill(
                            text = "MOD: ${if (checked) "ON" else "OFF"}",
                            containerColor = StudioTheme.colors.moddedBg,
                            contentColor = StudioTheme.colors.moddedFg
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isModded) {
                        TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text("Hoàn tác", style = MaterialTheme.typography.labelSmall, color = StudioPalette.TextSecondary)
                        }
                    }
                    Switch(
                        checked = checked,
                        onCheckedChange = { onValueChange(it.toString()) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = StudioPalette.CanvasDeep,
                            checkedTrackColor = StudioPalette.StatusWarning
                        )
                    )
                }
            }
        } else {
            val rangeAssessment = remember(record.id, numericInput, record.originalValue, record.dataType) {
                ModSafeRangeAdvisor.evaluateInput(
                    input = numericInput,
                    name = record.displayName,
                    pathKey = record.pathKey,
                    category = record.category,
                    dataType = record.dataType,
                    originalValue = record.originalValue
                )
            }
            val fieldBorderColor = when (rangeAssessment.status) {
                RangeStatus.DANGER, RangeStatus.INVALID -> StudioPalette.StatusDanger
                RangeStatus.CAUTION -> StudioPalette.StatusWarning
                RangeStatus.SAFE -> if (isModded) StudioPalette.StatusSuccess else StudioPalette.BorderStrong
            }
            Text(
                text = "An toàn: ${rangeAssessment.range.safeRangeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.AccentCyan
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(0.9f)) {
                    Text(
                        text = "Gốc",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.TextMuted
                    )
                    Text(
                        text = record.originalValue,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                        color = StudioPalette.TextSecondary
                    )
                }

                OutlinedTextField(
                    value = numericInput,
                    onValueChange = {
                        numericInput = it
                        onValueChange(it)
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f),
                    label = { Text(if (isModded) "Giá trị đã Mod" else "Chỉnh giá trị") },
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = fieldBorderColor,
                        unfocusedBorderColor = fieldBorderColor,
                        focusedTextColor = StudioPalette.TextPrimary,
                        unfocusedTextColor = StudioPalette.TextPrimary
                    )
                )
            }
            if (rangeAssessment.status != RangeStatus.SAFE) {
                SafeRangeWarningBanner(
                    assessment = rangeAssessment,
                    onClampToSafe = { safeVal ->
                        numericInput = safeVal
                        onValueChange(safeVal)
                    }
                )
            }
            if (isModded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onReset,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = StudioPalette.TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Hoàn tác về ${record.originalValue}", style = MaterialTheme.typography.labelSmall, color = StudioPalette.TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun SafeRangeWarningBanner(
    assessment: RangeAssessment,
    onClampToSafe: (String) -> Unit
) {
    val isDanger = assessment.status == RangeStatus.DANGER || assessment.status == RangeStatus.INVALID
    val accent = if (isDanger) StudioPalette.StatusDanger else StudioPalette.StatusWarning
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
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
                    onClick = { onClampToSafe(clamped) },
                    shape = RoundedCornerShape(8.dp),
                    color = accent.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.65f))
                ) {
                    Text(
                        text = "Kẹp về $clamped",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EventTreeNodeCard(node: EventNode) {
    val (badgeLabel, bg, fg) = when (node.commandType) {
        EventCommandType.SHOW_TEXT -> Triple("ShowText #${node.commandCode}", StudioPalette.AccentCyanSoft, StudioPalette.AccentCyan)
        EventCommandType.SHOW_CHOICES -> Triple("Choices #${node.commandCode}", StudioPalette.AccentVioletSoft, StudioPalette.AccentViolet)
        EventCommandType.CONTROL_VARIABLE -> Triple("Variable #${node.commandCode}", StudioPalette.StatusWarningSoft, StudioPalette.StatusWarning)
        EventCommandType.CONTROL_SWITCH -> Triple("Switch #${node.commandCode}", StudioPalette.StatusSuccessSoft, StudioPalette.StatusSuccess)
        EventCommandType.CHANGE_GOLD -> Triple("Gold #${node.commandCode}", StudioPalette.StatusWarningSoft, StudioPalette.StatusWarning)
        else -> Triple("Cmd #${node.commandCode}", StudioPalette.SurfaceElevated, StudioPalette.TextSecondary)
    }

    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${node.mapOrSectionName} → EV${node.eventId} (${node.eventName})",
                style = MaterialTheme.typography.labelMedium,
                color = StudioPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            StatusPill(text = badgeLabel, containerColor = bg, contentColor = fg)
        }
        Text(
            text = "Page ${node.pageIndex + 1} • Line ${node.commandIndex} • ${node.sourceFile}",
            style = MaterialTheme.typography.labelSmall,
            color = StudioPalette.TextMuted
        )
        Text(
            text = node.rawSummary,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = StudioPalette.TextSecondary
        )
    }
}

val SampleGameValues = listOf(
    GameValueRecord(
        id = "val_01",
        projectId = "proj_rpg_mz_01",
        category = "Variables",
        sourceFile = "System.json / Map001.json",
        pathKey = "variables[12]",
        displayName = "V#0012: Monster Count",
        dataType = ValueDataType.INT,
        originalValue = "15",
        moddedValue = "3"
    ),
    GameValueRecord(
        id = "val_02",
        projectId = "proj_rpg_mz_01",
        category = "Switches",
        sourceFile = "System.json",
        pathKey = "switches[42]",
        displayName = "S#0042: Unlock All CG Gallery",
        dataType = ValueDataType.BOOLEAN,
        originalValue = "false",
        moddedValue = "true"
    ),
    GameValueRecord(
        id = "val_03",
        projectId = "proj_rpg_mz_01",
        category = "Items",
        sourceFile = "Items.json",
        pathKey = "items[7].price",
        displayName = "Elixir of Dawn — Price",
        dataType = ValueDataType.INT,
        originalValue = "1200",
        moddedValue = "100"
    ),
    GameValueRecord(
        id = "val_04",
        projectId = "proj_rpg_mz_01",
        category = "Actors",
        sourceFile = "Classes.json",
        pathKey = "classes[1].params[0][1]",
        displayName = "Hero Base Max HP",
        dataType = ValueDataType.INT,
        originalValue = "450",
        moddedValue = "4500"
    )
)

val SampleEventNodes = listOf(
    EventNode(
        id = "ev_01",
        projectId = "proj_rpg_mz_01",
        sourceFile = "Map001.json",
        mapOrSectionName = "Thị trấn Khởi Đầu",
        eventId = 4,
        eventName = "Aria_NPC",
        pageIndex = 0,
        commandIndex = 1,
        commandCode = 401,
        commandType = EventCommandType.SHOW_TEXT,
        rawSummary = """ShowText: \C[1]\N[1]\C[0]、この遺跡の奥には\V[12]体の魔物が..."""
    ),
    EventNode(
        id = "ev_02",
        projectId = "proj_rpg_mz_01",
        sourceFile = "Map001.json",
        mapOrSectionName = "Thị trấn Khởi Đầu",
        eventId = 4,
        eventName = "Aria_NPC",
        pageIndex = 0,
        commandIndex = 3,
        commandCode = 122,
        commandType = EventCommandType.CONTROL_VARIABLE,
        rawSummary = "Set Variable #0012 (Monster Count) = 15"
    ),
    EventNode(
        id = "ev_03",
        projectId = "proj_rpg_mz_01",
        sourceFile = "CommonEvents.json",
        mapOrSectionName = "CommonEvents",
        eventId = 9,
        eventName = "Shop_Reward",
        pageIndex = 0,
        commandIndex = 0,
        commandCode = 125,
        commandType = EventCommandType.CHANGE_GOLD,
        rawSummary = "Change Gold: +500 G"
    )
)

@Preview(showBackground = true, backgroundColor = 0xFF0B0E14, widthDp = 390, heightDp = 844)
@Composable
private fun EventAndValueModderPreview() {
    GameModStudioTheme {
        EventAndValueModderScreen(
            projectName = "Chronicles of Aethelgard (PC)",
            events = SampleEventNodes,
            values = SampleGameValues,
            onOverrideValue = { _, _ -> },
            onBatchMultiply = { _, _ -> }
        )
    }
}
