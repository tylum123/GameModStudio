package com.gamemodstudio.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameProject
import com.gamemodstudio.core.model.ProjectSourceType
import com.gamemodstudio.core.ui.components.EngineBadge
import com.gamemodstudio.core.ui.components.MetricChip
import com.gamemodstudio.core.ui.components.StatusPill
import com.gamemodstudio.core.ui.components.StudioCard
import com.gamemodstudio.core.ui.components.StudioProgressBar
import com.gamemodstudio.core.ui.components.StudioSearchBar
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import com.gamemodstudio.core.ui.theme.StudioTheme

@Composable
fun ProjectsDashboardScreen(
    projects: List<GameProject>,
    activeProjectId: String?,
    onSelectProject: (GameProject) -> Unit,
    onOpenTranslate: (GameProject) -> Unit,
    onOpenModder: (GameProject) -> Unit,
    onOpenRunner: (GameProject) -> Unit,
    onImportPcFolder: () -> Unit,
    onImportApk: () -> Unit,
    onCloseActiveProject: () -> Unit = {},
    onRescanProject: (GameProject) -> Unit = {},
    onDeleteProject: (GameProject) -> Unit = {},
    onSeedDemo: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(bottom = 96.dp),
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedEngine by remember { mutableStateOf<GameEngine?>(null) }
    var projectPendingDelete by remember { mutableStateOf<GameProject?>(null) }

    val activeProj = remember(projects, activeProjectId) {
        projects.firstOrNull { it.id == activeProjectId }
    }

    val filteredProjects = remember(projects, searchQuery, selectedEngine) {
        projects.filter { project ->
            val matchesQuery = searchQuery.isBlank() ||
                project.name.contains(searchQuery, ignoreCase = true) ||
                project.sourcePath.contains(searchQuery, ignoreCase = true)
            val matchesEngine = selectedEngine == null || project.engine == selectedEngine
            matchesQuery && matchesEngine
        }
    }

    val totalLines = remember(projects) { projects.sumOf { it.totalEntries } }
    val totalTranslated = remember(projects) { projects.sumOf { it.translatedEntries } }
    val totalModded = remember(projects) { projects.sumOf { it.moddedValues } }
    val totalTransPercent = remember(totalTranslated, totalLines) {
        if (totalLines > 0) ((totalTranslated.toFloat() / totalLines.toFloat()).coerceIn(0f, 1f) * 100).toInt() else 0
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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "GameModStudio",
                        style = MaterialTheme.typography.headlineSmall,
                        color = StudioPalette.TextPrimary
                    )
                    Text(
                        text = "Dịch thoại, soi Event & mod thông số game không lag",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                }
                IconButton(onClick = onSeedDemo) {
                    Icon(
                        imageVector = Icons.Rounded.Science,
                        contentDescription = "Nạp dự án Demo",
                        tint = StudioPalette.AccentCyan
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Cài đặt AI & Font",
                        tint = StudioPalette.TextSecondary
                    )
                }
            }
        }

        if (activeProj != null) {
            item(key = "active_banner") {
                StudioCard(borderColor = StudioPalette.AccentIndigo) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "ĐANG MỞ",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioPalette.AccentCyan,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = activeProj.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = StudioPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCloseActiveProject,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, StudioPalette.BorderStrong),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = StudioPalette.StatusWarning,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "Tắt dự án",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioPalette.TextPrimary
                            )
                        }
                    }
                }
            }
        }

        item(key = "quick_import") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onImportPcFolder,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StudioPalette.AccentIndigo,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(vertical = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Nhập Folder PC", style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = onImportApk,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, StudioPalette.BorderStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = StudioPalette.TextPrimary
                    ),
                    contentPadding = PaddingValues(vertical = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Android,
                        contentDescription = null,
                        tint = StudioPalette.StatusSuccess,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Nhập File APK", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        item(key = "metrics") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricChip(
                    label = "Dự án",
                    value = projects.size.toString(),
                    accent = StudioPalette.AccentCyan,
                    modifier = Modifier.weight(1f)
                )
                MetricChip(
                    label = "Đã dịch",
                    value = "$totalTransPercent%",
                    accent = StudioPalette.StatusSuccess,
                    modifier = Modifier.weight(1.2f)
                )
                MetricChip(
                    label = "Biến Mod",
                    value = totalModded.toString(),
                    accent = StudioPalette.StatusWarning,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item(key = "search_and_filter") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StudioSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = "Tìm game, đường dẫn folder hoặc APK..."
                )

                val filterEngines = listOf(
                    null to "Tất cả",
                    GameEngine.RPG_MAKER_MZ to "RPG Maker MZ",
                    GameEngine.RPG_MAKER_MV to "RPG Maker MV",
                    GameEngine.WOLF_RPG to "WOLF RPG",
                    GameEngine.GODOT to "Godot",
                    GameEngine.UNITY to "Unity",
                    GameEngine.ANDROID_APK to "APK"
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filterEngines, key = { it.second }) { (engine, label) ->
                        val selected = selectedEngine == engine
                        FilterChip(
                            selected = selected,
                            onClick = { selectedEngine = engine },
                            label = {
                                Text(label, style = MaterialTheme.typography.labelMedium)
                            },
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
        }

        if (filteredProjects.isEmpty()) {
            item(key = "empty_state") {
                StudioCard {
                    Text(
                        text = if (projects.isEmpty()) "Chưa có dự án game nào" else "Không tìm thấy dự án khớp bộ lọc",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioPalette.TextPrimary
                    )
                    Text(
                        text = "Bấm \"Nhập Folder PC\" hoặc \"Nhập File APK\" ở trên, hoặc nạp nhanh dự án mẫu RPG Maker MZ để dùng thử ngay.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                    if (projects.isEmpty()) {
                        Button(
                            onClick = onSeedDemo,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StudioPalette.AccentCyan,
                                contentColor = StudioPalette.CanvasDeep
                            )
                        ) {
                            Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Nạp dự án mẫu Demo", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        items(filteredProjects, key = { it.id }) { project ->
            ProjectWorkspaceCard(
                project = project,
                isActive = project.id == activeProjectId,
                onClick = { onSelectProject(project) },
                onCloseClick = onCloseActiveProject,
                onRescanClick = { onRescanProject(project) },
                onDeleteClick = { projectPendingDelete = project },
                onTranslateClick = { onOpenTranslate(project) },
                onModClick = { onOpenModder(project) },
                onPlayClick = { onOpenRunner(project) }
            )
        }
    }

    val pending = projectPendingDelete
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { projectPendingDelete = null },
            containerColor = StudioPalette.SurfaceElevated,
            title = {
                Text("Xóa dự án?", color = StudioPalette.TextPrimary)
            },
            text = {
                Text(
                    text = "Xóa \"${pending.name}\" sẽ xóa toàn bộ bản dịch, biến đã Mod và thư mục game giải nén bên trong ứng dụng để giải phóng bộ nhớ. (File gốc ngoài thẻ nhớ/Download không bị ảnh hưởng.)",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProject(pending)
                        projectPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StudioPalette.StatusDanger,
                        contentColor = Color.White
                    )
                ) {
                    Text("Xóa vĩnh viễn")
                }
            },
            dismissButton = {
                TextButton(onClick = { projectPendingDelete = null }) {
                    Text("Hủy")
                }
            }
        )
    }
}

@Composable
private fun ProjectWorkspaceCard(
    project: GameProject,
    isActive: Boolean,
    onClick: () -> Unit,
    onCloseClick: () -> Unit,
    onRescanClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onTranslateClick: () -> Unit,
    onModClick: () -> Unit,
    onPlayClick: () -> Unit
) {
    val progress = if (project.totalEntries > 0) {
        (project.translatedEntries.toFloat() / project.totalEntries.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val percent = (progress * 100).toInt()

    StudioCard(
        borderColor = if (isActive) StudioPalette.AccentIndigo else StudioTheme.colors.cardBorder,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = StudioPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = project.sourcePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(6.dp))
            EngineBadge(engine = project.engine)
            IconButton(onClick = onRescanClick, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Quét lại dự án",
                    tint = StudioPalette.AccentCyan,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (isActive) {
                IconButton(onClick = onCloseClick, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Tắt dự án",
                        tint = StudioPalette.StatusWarning,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            IconButton(onClick = onDeleteClick, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Xóa dự án",
                    tint = StudioPalette.StatusDanger,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val sourceLabel = when (project.sourceType) {
                ProjectSourceType.PC_FOLDER -> "Folder PC"
                ProjectSourceType.ANDROID_APK -> "Gói APK"
                ProjectSourceType.ARCHIVE_ZIP -> "File ZIP"
            }
            StatusPill(
                text = sourceLabel,
                containerColor = StudioPalette.SurfaceElevated,
                contentColor = StudioPalette.TextSecondary
            )
            if (isActive) {
                StatusPill(
                    text = "Đang mở",
                    containerColor = StudioPalette.AccentIndigoSoft,
                    contentColor = Color(0xFFC7D2FE)
                )
            }
            if (project.moddedValues > 0) {
                StatusPill(
                    text = "${project.moddedValues} biến đã Mod",
                    containerColor = StudioTheme.colors.moddedBg,
                    contentColor = StudioTheme.colors.moddedFg
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.titleSmall,
                color = if (percent >= 80) StudioPalette.StatusSuccess else StudioPalette.AccentCyan,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tiến độ dịch • ${project.translatedEntries}/${project.totalEntries} dòng",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioPalette.TextSecondary
                )
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (percent >= 80) StudioPalette.StatusSuccess else StudioPalette.AccentCyan,
                    fontWeight = FontWeight.Bold
                )
            }
            StudioProgressBar(
                progress = progress,
                accentColor = if (percent >= 80) StudioPalette.StatusSuccess else StudioPalette.AccentIndigo
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickActionPill(
                icon = Icons.Rounded.Translate,
                label = "Dịch",
                tint = StudioPalette.AccentCyan,
                onClick = onTranslateClick,
                modifier = Modifier.weight(1f)
            )
            QuickActionPill(
                icon = Icons.Rounded.Tune,
                label = "Mod",
                tint = StudioPalette.StatusWarning,
                onClick = onModClick,
                modifier = Modifier.weight(1f)
            )
            QuickActionPill(
                icon = Icons.Rounded.PlayArrow,
                label = "Xuất",
                tint = StudioPalette.StatusSuccess,
                onClick = onPlayClick,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun QuickActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(10.dp),
        color = StudioPalette.SurfaceElevated,
        border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.TextPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

val SampleProjects = listOf(
    GameProject(
        id = "proj_rpg_mz_01",
        name = "Chronicles of Aethelgard (PC)",
        engine = GameEngine.RPG_MAKER_MZ,
        sourceType = ProjectSourceType.PC_FOLDER,
        sourcePath = "/Download/Games/Aethelgard_v1.4/data",
        internalWorkspacePath = "workspaces/proj_rpg_mz_01",
        totalEntries = 14820,
        translatedEntries = 9640,
        moddedValues = 12,
        totalModValues = 20
    ),
    GameProject(
        id = "proj_wolf_02",
        name = "Shadow Labyrinth (Woditor)",
        engine = GameEngine.WOLF_RPG,
        sourceType = ProjectSourceType.PC_FOLDER,
        sourcePath = "/Download/Games/ShadowLabyrinth/Data.wolf",
        internalWorkspacePath = "workspaces/proj_wolf_02",
        totalEntries = 8450,
        translatedEntries = 2150,
        moddedValues = 5,
        totalModValues = 10
    ),
    GameProject(
        id = "proj_apk_03",
        name = "Dungeon Tactics Mobile",
        engine = GameEngine.ANDROID_APK,
        sourceType = ProjectSourceType.ANDROID_APK,
        sourcePath = "/Download/DungeonTactics_v2.1.apk",
        internalWorkspacePath = "workspaces/proj_apk_03",
        totalEntries = 3120,
        translatedEntries = 2890,
        moddedValues = 3,
        totalModValues = 6
    )
)

@Preview(showBackground = true, backgroundColor = 0xFF0B0E14, widthDp = 390, heightDp = 844)
@Composable
private fun ProjectsDashboardPreview() {
    GameModStudioTheme {
        ProjectsDashboardScreen(
            projects = SampleProjects,
            activeProjectId = SampleProjects.first().id,
            onSelectProject = {},
            onOpenTranslate = {},
            onOpenModder = {},
            onOpenRunner = {},
            onImportPcFolder = {},
            onImportApk = {}
        )
    }
}
