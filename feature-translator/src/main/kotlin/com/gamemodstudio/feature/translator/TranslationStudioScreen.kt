package com.gamemodstudio.feature.translator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.ui.components.ControlCodeAnnotatedText
import com.gamemodstudio.core.ui.components.StatusPill
import com.gamemodstudio.core.ui.components.StudioCard
import com.gamemodstudio.core.ui.components.StudioSearchBar
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import com.gamemodstudio.core.ui.theme.StudioTheme

@Composable
fun TranslationStudioPagingScreen(
    projectName: String,
    totalCount: Int,
    pagedEntries: LazyPagingItems<TranslationEntry>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedStatus: TranslationStatus?,
    onSelectedStatusChange: (TranslationStatus?) -> Unit,
    onUpdateTranslation: (entryId: String, newText: String, markReviewed: Boolean) -> Unit,
    onRunAiBatchTranslate: () -> Unit,
    onOpenGlossary: () -> Unit,
    onImportMToolJson: () -> Unit,
    onOpenAutoTranslate: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {},
    activeAiLabel: String = "DeepSeek V4",
    contentPadding: PaddingValues = PaddingValues(bottom = 96.dp),
    modifier: Modifier = Modifier
) {
    var editingEntryId by remember { mutableStateOf<String?>(null) }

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
            TranslationHeaderBlock(
                projectName = projectName,
                activeAiLabel = activeAiLabel,
                onOpenAiSettings = onOpenAiSettings
            )
        }

        item(key = "toolbar_actions") {
            TranslationToolbarRow(
                onRunAiBatchTranslate = onRunAiBatchTranslate,
                onOpenAutoTranslate = onOpenAutoTranslate,
                onOpenGlossary = onOpenGlossary,
                onImportMToolJson = onImportMToolJson
            )
        }

        item(key = "search_and_filters") {
            TranslationSearchAndFilters(
                totalCount = totalCount,
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                selectedStatus = selectedStatus,
                onSelectedStatusChange = onSelectedStatusChange
            )
        }

        items(
            count = pagedEntries.itemCount,
            key = pagedEntries.itemKey { it.id }
        ) { index ->
            val entry = pagedEntries[index] ?: return@items
            TranslationBilingualCard(
                entry = entry,
                isEditing = editingEntryId == entry.id,
                onToggleEdit = {
                    editingEntryId = if (editingEntryId == entry.id) null else entry.id
                },
                onSave = { newText, reviewed ->
                    onUpdateTranslation(entry.id, newText, reviewed)
                    editingEntryId = null
                }
            )
        }
    }
}

@Composable
fun TranslationStudioScreen(
    projectName: String,
    entries: List<TranslationEntry>,
    onUpdateTranslation: (entryId: String, newText: String, markReviewed: Boolean) -> Unit,
    onRunAiBatchTranslate: () -> Unit,
    onOpenGlossary: () -> Unit,
    onImportMToolJson: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(bottom = 96.dp),
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedStatus by remember { mutableStateOf<TranslationStatus?>(null) }
    var editingEntryId by remember { mutableStateOf<String?>(null) }

    val filteredEntries = remember(entries, searchQuery, selectedStatus) {
        entries.filter { entry ->
            val matchesQuery = searchQuery.isBlank() ||
                entry.originalText.contains(searchQuery, ignoreCase = true) ||
                (entry.translatedText?.contains(searchQuery, ignoreCase = true) == true) ||
                (entry.speaker?.contains(searchQuery, ignoreCase = true) == true) ||
                entry.sourceFile.contains(searchQuery, ignoreCase = true)
            val matchesStatus = selectedStatus == null || entry.status == selectedStatus
            matchesQuery && matchesStatus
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
            TranslationHeaderBlock(
                projectName = projectName,
                activeAiLabel = "DeepSeek V4",
                onOpenAiSettings = {}
            )
        }

        item(key = "toolbar_actions") {
            TranslationToolbarRow(
                onRunAiBatchTranslate = onRunAiBatchTranslate,
                onOpenAutoTranslate = {},
                onOpenGlossary = onOpenGlossary,
                onImportMToolJson = onImportMToolJson
            )
        }

        item(key = "search_and_filters") {
            TranslationSearchAndFilters(
                totalCount = entries.size,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                selectedStatus = selectedStatus,
                onSelectedStatusChange = { selectedStatus = it }
            )
        }

        items(filteredEntries, key = { it.id }) { entry ->
            TranslationBilingualCard(
                entry = entry,
                isEditing = editingEntryId == entry.id,
                onToggleEdit = {
                    editingEntryId = if (editingEntryId == entry.id) null else entry.id
                },
                onSave = { newText, reviewed ->
                    onUpdateTranslation(entry.id, newText, reviewed)
                    editingEntryId = null
                }
            )
        }
    }
}

@Composable
private fun TranslationHeaderBlock(
    projectName: String,
    activeAiLabel: String,
    onOpenAiSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Translation Studio",
                style = MaterialTheme.typography.headlineSmall,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = "$projectName • $activeAiLabel",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        OutlinedButton(
            onClick = onOpenAiSettings,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, StudioPalette.BorderStrong),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = "Cài đặt AI",
                tint = StudioPalette.AccentCyan,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text("API", style = MaterialTheme.typography.labelMedium, color = StudioPalette.TextPrimary)
        }
    }
}

@Composable
private fun TranslationToolbarRow(
    onRunAiBatchTranslate: () -> Unit,
    onOpenAutoTranslate: () -> Unit,
    onOpenGlossary: () -> Unit,
    onImportMToolJson: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onOpenAutoTranslate,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = StudioPalette.AccentIndigo,
                contentColor = Color.White
            )
        ) {
            Icon(
                imageVector = Icons.Rounded.RocketLaunch,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("Dịch toàn bộ câu chưa dịch (Chống trùng)", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onRunAiBatchTranslate,
                modifier = Modifier.weight(1.1f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioPalette.AccentIndigo),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = StudioPalette.TextPrimary)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = StudioPalette.AccentIndigo,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("Dịch 1 lô", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }

            OutlinedButton(
                onClick = onOpenGlossary,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioPalette.BorderStrong),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = StudioPalette.TextPrimary)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Book,
                    contentDescription = null,
                    tint = StudioPalette.AccentViolet,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("Từ điển", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }

            OutlinedButton(
                onClick = onImportMToolJson,
                modifier = Modifier.weight(0.9f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioPalette.BorderStrong),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = StudioPalette.TextPrimary)
            ) {
                Icon(
                    imageVector = Icons.Rounded.FileOpen,
                    contentDescription = null,
                    tint = StudioPalette.AccentCyan,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("MTool", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun TranslationSearchAndFilters(
    totalCount: Int,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedStatus: TranslationStatus?,
    onSelectedStatusChange: (TranslationStatus?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StudioSearchBar(
            query = searchQuery,
            onQueryChange = onSearchQueryChange,
            placeholder = "Tìm nhanh FTS: lời thoại, nhân vật, Map001..."
        )

        val filters = listOf(
            null to "Tất cả ($totalCount)",
            TranslationStatus.UNTRANSLATED to "Chưa dịch",
            TranslationStatus.MACHINE_TRANSLATED to "AI đã dịch",
            TranslationStatus.REVIEWED to "Đã duyệt"
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filters, key = { it.second }) { (status, label) ->
                val selected = selectedStatus == status
                FilterChip(
                    selected = selected,
                    onClick = { onSelectedStatusChange(status) },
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
}

@Composable
private fun TranslationBilingualCard(
    entry: TranslationEntry,
    isEditing: Boolean,
    onToggleEdit: () -> Unit,
    onSave: (String, Boolean) -> Unit
) {
    val colors = StudioTheme.colors
    var draft by remember(entry.id, entry.translatedText) {
        mutableStateOf(entry.translatedText.orEmpty())
    }

    val (statusLabel, statusBg, statusFg) = when (entry.status) {
        TranslationStatus.UNTRANSLATED -> Triple("Chưa dịch", StudioPalette.SurfaceElevated, StudioPalette.TextMuted)
        TranslationStatus.MACHINE_TRANSLATED -> Triple("AI Dịch", colors.aiBadgeBg, colors.aiBadgeFg)
        TranslationStatus.REVIEWED -> Triple("Đã duyệt", colors.reviewedBg, colors.reviewedFg)
        TranslationStatus.LOCKED -> Triple("Khóa", colors.moddedBg, colors.moddedFg)
    }

    StudioCard(
        borderColor = if (isEditing) StudioPalette.AccentCyan else colors.cardBorder
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (!entry.speaker.isNullOrBlank()) {
                    StatusPill(
                        text = entry.speaker!!,
                        containerColor = StudioPalette.AccentIndigoSoft,
                        contentColor = Color(0xFFC7D2FE)
                    )
                }
                Text(
                    text = entry.sourceFile,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(text = statusLabel, containerColor = statusBg, contentColor = statusFg)
                IconButton(onClick = onToggleEdit, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Chỉnh sửa bản dịch",
                        tint = if (isEditing) StudioPalette.AccentCyan else StudioPalette.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "GỐC",
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.TextMuted
            )
            ControlCodeAnnotatedText(
                text = entry.originalText,
                baseColor = StudioPalette.TextSecondary
            )
        }

        if (isEditing) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Bản dịch tiếng Việt") },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = StudioPalette.AccentCyan,
                    unfocusedBorderColor = StudioPalette.BorderStrong,
                    focusedTextColor = StudioPalette.TextPrimary,
                    unfocusedTextColor = StudioPalette.TextPrimary
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                OutlinedButton(
                    onClick = onToggleEdit,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, StudioPalette.BorderStrong)
                ) {
                    Text("Hủy", color = StudioPalette.TextSecondary)
                }
                Button(
                    onClick = { onSave(draft, true) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StudioPalette.StatusSuccess,
                        contentColor = StudioPalette.CanvasDeep
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Lưu & Duyệt", fontWeight = FontWeight.Bold)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "BẢN DỊCH",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.AccentCyan
                )
                if (entry.translatedText.isNullOrBlank()) {
                    Text(
                        text = "Chạm biểu tượng bút để dịch hoặc dùng Dịch AI...",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextMuted
                    )
                } else {
                    ControlCodeAnnotatedText(
                        text = entry.translatedText!!,
                        baseColor = StudioPalette.TextPrimary
                    )
                }
            }
        }
    }
}

val SampleTranslationEntries = listOf(
    TranslationEntry(
        id = "tr_01",
        projectId = "proj_rpg_mz_01",
        eventNodeId = "ev_01",
        sourceFile = "Map001.json • Event #4",
        jsonOrBinaryPath = "events[4].pages[0].list[1]",
        speaker = "Aria",
        originalText = """\C[1]\N[1]\C[0]、この遺跡の奥には\V[12]体の魔物が眠っているわ！""",
        translatedText = """\C[1]\N[1]\C[0], sâu trong di tích này có tới \V[12] con ma vật đang ngủ yên đấy!""",
        status = TranslationStatus.REVIEWED
    ),
    TranslationEntry(
        id = "tr_02",
        projectId = "proj_rpg_mz_01",
        eventNodeId = "ev_02",
        sourceFile = "Map001.json • Event #4 (Choices)",
        jsonOrBinaryPath = "events[4].pages[0].list[2]",
        speaker = "Lựa chọn",
        originalText = "このまま進む / 街へ戻る",
        translatedText = "Tiếp tục tiến lên / Quay về thị trấn",
        status = TranslationStatus.MACHINE_TRANSLATED
    ),
    TranslationEntry(
        id = "tr_03",
        projectId = "proj_wolf_02",
        eventNodeId = "ev_03",
        sourceFile = "CommonEvent.dat • #018",
        jsonOrBinaryPath = "common[18].cmd[4]",
        speaker = "Hệ thống",
        originalText = """所持金が\cself[5]G足りないため、購入できません。""",
        translatedText = null,
        status = TranslationStatus.UNTRANSLATED
    )
)

@Preview(showBackground = true, backgroundColor = 0xFF0B0E14, widthDp = 390, heightDp = 844)
@Composable
private fun TranslationStudioPreview() {
    GameModStudioTheme {
        TranslationStudioScreen(
            projectName = "Chronicles of Aethelgard (PC)",
            entries = SampleTranslationEntries,
            onUpdateTranslation = { _, _, _ -> },
            onRunAiBatchTranslate = {},
            onOpenGlossary = {}
        )
    }
}
