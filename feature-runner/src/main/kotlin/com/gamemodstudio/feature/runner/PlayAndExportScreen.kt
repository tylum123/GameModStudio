package com.gamemodstudio.feature.runner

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.ui.components.EngineBadge
import com.gamemodstudio.core.ui.components.StatusPill
import com.gamemodstudio.core.ui.components.StudioCard
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import com.gamemodstudio.core.ui.theme.StudioTheme

@Composable
fun PlayAndExportScreen(
    projectName: String,
    engine: GameEngine,
    onLaunchGame: (liveTranslate: Boolean, modOverlay: Boolean, gpuAccel: Boolean, startLandscape: Boolean, showGamepad: Boolean) -> Unit,
    onImportBrowserWoditorRuntime: () -> Unit,
    onExportManualTransJson: () -> Unit,
    onExportPatchedFolder: () -> Unit,
    onRepackAndSignApk: () -> Unit,
    onOpenSaveBackupHub: () -> Unit = {},
    onOpenPortPcToApk: () -> Unit = {},
    isPortingApk: Boolean = false,
    isWebRunnable: Boolean = true,
    injectInGameModMenu: Boolean = true,
    onInjectInGameModMenuChange: (Boolean) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(bottom = 96.dp),
    modifier: Modifier = Modifier
) {
    var enableLiveTranslate by remember { mutableStateOf(true) }
    var enableFloatingModMenu by remember { mutableStateOf(true) }
    var forceHardwareWebGl by remember { mutableStateOf(true) }
    var showVirtualGamepad by remember { mutableStateOf(true) }
    var startLandscape by remember { mutableStateOf(true) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Chạy & Xuất",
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
                EngineBadge(engine = engine)
            }
        }

        // For non-web games (Unity / Godot / Ren'Py / Native APK), prioritize Export & Port card first on portrait screen!
        if (!isWebRunnable) {
            item(key = "export_card_first") {
                ExportAndPortCard(
                    injectInGameModMenu = injectInGameModMenu,
                    onInjectInGameModMenuChange = onInjectInGameModMenuChange,
                    onExportManualTransJson = onExportManualTransJson,
                    onExportPatchedFolder = onExportPatchedFolder,
                    onRepackAndSignApk = onRepackAndSignApk,
                    onOpenSaveBackupHub = onOpenSaveBackupHub,
                    onOpenPortPcToApk = onOpenPortPcToApk,
                    isPortingApk = isPortingApk
                )
            }
        }

        item(key = "webview_runner_card") {
            StudioCard(
                borderColor = if (isWebRunnable) {
                    StudioPalette.AccentIndigo.copy(alpha = 0.7f)
                } else {
                    StudioPalette.BorderSubtle
                }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chế độ WebView Runner",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(
                        text = if (isWebRunnable) "Sẵn sàng" else "Game Native",
                        containerColor = if (isWebRunnable) StudioTheme.colors.reviewedBg else StudioPalette.SurfaceCard,
                        contentColor = if (isWebRunnable) StudioTheme.colors.reviewedFg else StudioPalette.TextMuted
                    )
                }

                if (!isWebRunnable) {
                    Text(
                        text = "Dự án hiện tại (${engine.name.replace('_', ' ')}) không có index.html nên không chạy trực tiếp trong WebView. Hãy dùng mục Đóng gói & Ký lại APK (hoặc Port PC → APK) ở ngay bên trên để cài ra máy và chơi với 60 FPS Native.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                } else {
                    RunnerToggleRow(
                        title = "Dịch trực tiếp O(1) (Kiểu MTool)",
                        subtitle = "Nạp từ điển Tiếng Việt vào JS Map khi chạy",
                        checked = enableLiveTranslate,
                        onCheckedChange = { enableLiveTranslate = it }
                    )
                    RunnerToggleRow(
                        title = "Menu nổi MTool Pro (5 Tab Live)",
                        subtitle = "Đọc & sửa Biến/Switch có tên thật, Khóa biến, Đồ, God Mode & Dịch chuyển Map",
                        checked = enableFloatingModMenu,
                        onCheckedChange = { enableFloatingModMenu = it }
                    )
                    RunnerToggleRow(
                        title = "Tay cầm ảo 4 chế độ (Analog / D-Pad trượt)",
                        subtitle = "Đổi kiểu Pad 1 chạm trên màn hình, đa điểm mượt, hỗ trợ Auto-Chạy & chỉnh cỡ/mờ",
                        checked = showVirtualGamepad,
                        onCheckedChange = { showVirtualGamepad = it }
                    )
                    RunnerToggleRow(
                        title = "Tăng tốc GPU / WebGL",
                        subtitle = "Toàn màn hình Immersive + tự tắt tiếng khi ẩn app",
                        checked = forceHardwareWebGl,
                        onCheckedChange = { forceHardwareWebGl = it }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Hướng game:",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioPalette.TextSecondary
                        )
                        FilterChip(
                            selected = startLandscape,
                            onClick = { startLandscape = true },
                            label = { Text("Ngang", maxLines = 1) }
                        )
                        FilterChip(
                            selected = !startLandscape,
                            onClick = { startLandscape = false },
                            label = { Text("Dọc", maxLines = 1) }
                        )
                    }

                    Spacer(Modifier.height(2.dp))

                    Button(
                        onClick = {
                            onLaunchGame(
                                enableLiveTranslate,
                                enableFloatingModMenu,
                                forceHardwareWebGl,
                                startLandscape,
                                showVirtualGamepad
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioPalette.StatusSuccess,
                            contentColor = StudioPalette.CanvasDeep
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Khởi chạy trên WebView",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        if (isWebRunnable) {
            item(key = "export_card_second") {
                ExportAndPortCard(
                    injectInGameModMenu = injectInGameModMenu,
                    onInjectInGameModMenuChange = onInjectInGameModMenuChange,
                    onExportManualTransJson = onExportManualTransJson,
                    onExportPatchedFolder = onExportPatchedFolder,
                    onRepackAndSignApk = onRepackAndSignApk,
                    onOpenSaveBackupHub = onOpenSaveBackupHub,
                    onOpenPortPcToApk = onOpenPortPcToApk,
                    isPortingApk = isPortingApk
                )
            }
        }

        item(key = "byo_woditor") {
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = StudioPalette.StatusWarning,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "WOLF / EasyRPG Runtime (BYO)",
                            style = MaterialTheme.typography.titleSmall,
                            color = StudioPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    StatusPill(
                        text = "WASM",
                        containerColor = StudioTheme.colors.moddedBg,
                        contentColor = StudioTheme.colors.moddedFg
                    )
                }
                Text(
                    text = "Nạp gói ZIP Browser Woditor (woditor.wasm) hoặc EasyRPG WASM để chạy game trên WebView và Port thành APK độc lập.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextSecondary
                )
                OutlinedButton(
                    onClick = onImportBrowserWoditorRuntime,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, StudioPalette.BorderStrong)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.UploadFile,
                        contentDescription = null,
                        tint = StudioPalette.StatusWarning,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Chọn gói ZIP WASM Runtime", color = StudioPalette.TextPrimary, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ExportAndPortCard(
    injectInGameModMenu: Boolean,
    onInjectInGameModMenuChange: (Boolean) -> Unit,
    onExportManualTransJson: () -> Unit,
    onExportPatchedFolder: () -> Unit,
    onRepackAndSignApk: () -> Unit,
    onOpenSaveBackupHub: () -> Unit,
    onOpenPortPcToApk: () -> Unit,
    isPortingApk: Boolean
) {
    StudioCard {
        Text(
            text = "Xuất Bản Dịch & Đóng Gói APK",
            style = MaterialTheme.typography.titleMedium,
            color = StudioPalette.TextPrimary
        )

        RunnerToggleRow(
            title = "Nhúng Menu Mod nổi [MOD]",
            subtitle = "Thêm nút [MOD] cho RPG Maker MV/MZ, Godot, Ren'Py & HTML5",
            checked = injectInGameModMenu,
            onCheckedChange = onInjectInGameModMenuChange
        )

        ExportActionButton(
            icon = Icons.Rounded.Android,
            title = "Đóng gói & Ký lại APK (v2/v3)",
            subtitle = "Gộp bản dịch, biến Mod & ký cố định bằng khóa riêng (cập nhật đè giữ nguyên Save)",
            accent = StudioPalette.StatusSuccess,
            onClick = onRepackAndSignApk
        )
        ExportActionButton(
            icon = Icons.Rounded.Save,
            title = "Kho Sao lưu & Khôi phục Save (Chống mất Save)",
            subtitle = "Bấm Sao lưu trước khi gỡ APK gốc lần đầu; mở game mới 1 lần rồi bấm Khôi phục",
            accent = StudioPalette.AccentCyan,
            onClick = onOpenSaveBackupHub
        )
        ExportActionButton(
            icon = Icons.Rounded.UploadFile,
            title = if (isPortingApk) "Đang build APK độc lập..." else "Port Game PC → APK độc lập",
            subtitle = "RPG Maker MV/MZ, WOLF (woditor), HTML5/NW.js, Godot (.pck/.exe), Ren'Py",
            accent = StudioPalette.StatusWarning,
            onClick = { if (!isPortingApk) onOpenPortPcToApk() }
        )
        ExportActionButton(
            icon = Icons.Rounded.FolderZip,
            title = "Xuất Folder Game PC đã Patch",
            subtitle = "Ghi bản dịch, Value đã Mod, Unity .assets & gói XUnity (Winlator/PC)",
            accent = StudioPalette.AccentViolet,
            onClick = onExportPatchedFolder
        )
        ExportActionButton(
            icon = Icons.Rounded.Code,
            title = "Xuất ManualTransFile.json (MTool)",
            subtitle = "Sao lưu hoặc chia sẻ toàn bộ từ điển dịch đã hoàn thiện",
            accent = StudioPalette.AccentCyan,
            onClick = onExportManualTransJson
        )
    }
}

@Composable
private fun RunnerToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = StudioPalette.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextMuted
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = StudioPalette.CanvasDeep,
                checkedTrackColor = StudioPalette.AccentCyan
            )
        )
    }
}

@Composable
private fun ExportActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, StudioPalette.BorderSubtle),
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = StudioPalette.TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextMuted
                )
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0E14, widthDp = 390, heightDp = 844)
@Composable
private fun PlayAndExportPreview() {
    GameModStudioTheme {
        PlayAndExportScreen(
            projectName = "Chronicles of Aethelgard (PC)",
            engine = GameEngine.RPG_MAKER_MZ,
            onLaunchGame = { _, _, _, _, _ -> },
            onImportBrowserWoditorRuntime = {},
            onExportManualTransJson = {},
            onExportPatchedFolder = {},
            onRepackAndSignApk = {}
        )
    }
}
