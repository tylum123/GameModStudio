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
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
    onLaunchGame: (liveTranslate: Boolean, modOverlay: Boolean, gpuAccel: Boolean) -> Unit,
    onImportBrowserWoditorRuntime: () -> Unit,
    onExportManualTransJson: () -> Unit,
    onExportPatchedFolder: () -> Unit,
    onRepackAndSignApk: () -> Unit,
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
    var enableSaveShim by remember { mutableStateOf(true) }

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
                        text = "Chạy Game & Xuất Bản Mod",
                        style = MaterialTheme.typography.headlineSmall,
                        color = StudioPalette.TextPrimary
                    )
                    Text(
                        text = projectName,
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                }
                EngineBadge(engine = engine)
            }
        }

        item(key = "webview_runner_card") {
            StudioCard(borderColor = StudioPalette.AccentIndigo.copy(alpha = 0.7f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Zero-Lag WebView Runner",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioPalette.TextPrimary
                    )
                    StatusPill(
                        text = "60 FPS Hook",
                        containerColor = StudioTheme.colors.reviewedBg,
                        contentColor = StudioTheme.colors.reviewedFg
                    )
                }

                RunnerToggleRow(
                    title = "Live Translate O(1) (Kiểu MTool)",
                    subtitle = "Nạp từ điển dịch vào JS Map, không quét vòng lặp",
                    checked = enableLiveTranslate,
                    onCheckedChange = { enableLiveTranslate = it }
                )
                RunnerToggleRow(
                    title = "Floating Mod Menu (Cheat / Biến / Speed)",
                    subtitle = "Sửa trực tiếp Variables, Switches, Gold, No-Clip khi chơi",
                    checked = enableFloatingModMenu,
                    onCheckedChange = { enableFloatingModMenu = it }
                )
                RunnerToggleRow(
                    title = "Ép tăng tốc phần cứng GPU / WebGL",
                    subtitle = "LAYER_TYPE_HARDWARE + NanoHTTPD Local Server",
                    checked = forceHardwareWebGl,
                    onCheckedChange = { forceHardwareWebGl = it }
                )
                RunnerToggleRow(
                    title = "Save-Data Shim (Chống lỗi ghi Android)",
                    subtitle = "Chuyển hướng file save vào thư mục nội bộ an toàn",
                    checked = enableSaveShim,
                    onCheckedChange = { enableSaveShim = it }
                )

                if (!isWebRunnable && engine == GameEngine.ANDROID_APK) {
                    Text(
                        text = "APK này là game Android Native / Unity (không có index.html để chạy thử trên WebView). Sau khi dịch hoặc sửa biến/file ở tab Event & Mod, hãy dùng nút \"Đóng gói & Ký lại APK (v2/v3)\" bên dưới để xuất file APK đã Mod và cài lên điện thoại.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.StatusWarning
                    )
                }

                Spacer(Modifier.height(4.dp))

                Button(
                    onClick = {
                        onLaunchGame(enableLiveTranslate, enableFloatingModMenu, forceHardwareWebGl)
                    },
                    enabled = isWebRunnable || engine != GameEngine.ANDROID_APK,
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
                        text = "Khởi chạy Game ngay trên WebView",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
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
                            text = "WOLF RPG Runtime (BYO)",
                            style = MaterialTheme.typography.titleSmall,
                            color = StudioPalette.TextPrimary
                        )
                    }
                    StatusPill(
                        text = "WebAssembly",
                        containerColor = StudioTheme.colors.moddedBg,
                        contentColor = StudioTheme.colors.moddedFg
                    )
                }
                Text(
                    text = "Nạp gói runtime Browser Woditor (woditor.wasm) hợp pháp của riêng bạn để chạy game Wolf RPG PC trực tiếp trên WebView không cần Winlator.",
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
                    Text("Chọn gói runtime Browser Woditor", color = StudioPalette.TextPrimary)
                }
            }
        }

        item(key = "export_card") {
            StudioCard {
                Text(
                    text = "Xuất Bản Dịch & Đóng Gói",
                    style = MaterialTheme.typography.titleMedium,
                    color = StudioPalette.TextPrimary
                )

                RunnerToggleRow(
                    title = "Nhúng Menu Mod nổi [MOD] vào game",
                    subtitle = "Tự thêm nút [MOD] to dễ bấm vào APK/Folder (Godot, RPG Maker MV/MZ, Ren'Py, HTML5) để chỉnh trực tiếp khi đang chơi",
                    checked = injectInGameModMenu,
                    onCheckedChange = onInjectInGameModMenuChange
                )

                ExportActionButton(
                    icon = Icons.Rounded.Code,
                    title = "Xuất ManualTransFile.json (Chuẩn MTool)",
                    subtitle = "Tương thích ngược MTool PC/Android & chia sẻ dễ dàng",
                    accent = StudioPalette.AccentCyan,
                    onClick = onExportManualTransJson
                )
                ExportActionButton(
                    icon = Icons.Rounded.FolderZip,
                    title = "Xuất Folder Game PC đã Patch",
                    subtitle = "Ghi bản dịch, Value đã Mod, Unity .assets & gói dịch XUnity (Winlator/PC)",
                    accent = StudioPalette.AccentViolet,
                    onClick = onExportPatchedFolder
                )
                ExportActionButton(
                    icon = Icons.Rounded.Android,
                    title = "Đóng gói & Ký lại APK (v2/v3)",
                    subtitle = "Tự động căn chỉnh zipalign + ký số để cài trực tiếp",
                    accent = StudioPalette.StatusSuccess,
                    onClick = onRepackAndSignApk
                )
                ExportActionButton(
                    icon = Icons.Rounded.UploadFile,
                    title = if (isPortingApk) "Đang build APK độc lập..." else "Port Game PC → APK độc lập (Cài ngoài màn hình)",
                    subtitle = "RPG Maker MV/MZ, WOLF (woditor.wasm), HTML5/NW.js, EasyRPG, Godot (.pck/.exe) & Ren'Py — tự đổi tên gói + ký v2",
                    accent = StudioPalette.StatusWarning,
                    onClick = { if (!isPortingApk) onOpenPortPcToApk() }
                )
            }
        }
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
            onLaunchGame = { _, _, _ -> },
            onImportBrowserWoditorRuntime = {},
            onExportManualTransJson = {},
            onExportPatchedFolder = {},
            onRepackAndSignApk = {}
        )
    }
}
