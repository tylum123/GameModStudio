package com.gamemodstudio.feature.runner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gamemodstudio.core.ui.theme.StudioPalette
import kotlin.math.roundToInt

enum class MToolSheetTab(val label: String, val icon: ImageVector) {
    QUICK("Nhanh", Icons.Rounded.Bolt),
    VARIABLES("Biến", Icons.Rounded.Tune),
    SWITCHES("Công tắc", Icons.Rounded.ToggleOn),
    ITEMS_PARTY("Đồ & Đội", Icons.Rounded.Inventory2),
    MAP_PAD("Map & Pad", Icons.Rounded.SportsEsports)
}

/**
 * Full 5-Tab Live MTool Sheet modeled after official MTool + RPG-Maker-MV-MZ-Cheat-Menu-Control-Center:
 * - Live read/search/edit/freeze of real named Variables & Switches while the game is running
 * - Live Variable Delta Watcher ("Chụp mốc" + "Vừa đổi")
 * - Live Items/Weapons/Armors giver & Party stats editor
 * - Live Map Teleport & Save Anywhere
 * - 4-layout Virtual Gamepad Customizer (works on both RPG Maker and WOLF/HTML5 games)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MToolLiveSheet(
    projectName: String,
    initialTab: MToolSheetTab = MToolSheetTab.QUICK,
    capabilities: MToolCapabilities,
    gamepadConfig: GamepadConfig,
    onUpdateGamepadConfig: (GamepadConfig) -> Unit,
    onStartEditPadPositions: () -> Unit = {},
    evalJs: (script: String, onResult: (String?) -> Unit) -> Unit,
    onRefreshCapabilities: () -> Unit,
    onTapQuickKey: (GamepadKey) -> Unit,
    onReloadWebView: () -> Unit,
    onExitRunner: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableStateOf(initialTab) }

    // Live data lists fetched on-demand from running RPG Maker JS engine
    var variables by remember { mutableStateOf<List<LiveVariableItem>>(emptyList()) }
    var varQuery by remember { mutableStateOf("") }
    var varOnlyNamed by remember { mutableStateOf(true) }
    var varOnlyChanged by remember { mutableStateOf(false) }
    var showRamScannerMode by remember { mutableStateOf(false) }
    var ramSearchInput by remember { mutableStateOf("") }
    var ramScanResult by remember { mutableStateOf(RamScanResult()) }

    var switches by remember { mutableStateOf<List<LiveSwitchItem>>(emptyList()) }
    var switchQuery by remember { mutableStateOf("") }
    var switchOnlyNamed by remember { mutableStateOf(true) }
    var switchOnlyOn by remember { mutableStateOf(false) }

    var catalogKind by remember { mutableStateOf("item") } // item | weapon | armor | party
    var catalogQuery by remember { mutableStateOf("") }
    var catalogItems by remember { mutableStateOf<List<LiveCatalogItem>>(emptyList()) }
    var partyMembers by remember { mutableStateOf<List<LiveActorItem>>(emptyList()) }

    var mapQuery by remember { mutableStateOf("") }
    var mapList by remember { mutableStateOf<List<LiveMapItem>>(emptyList()) }
    var teleportX by remember { mutableStateOf("5") }
    var teleportY by remember { mutableStateOf("5") }

    var statusBanner by remember { mutableStateOf<String?>(null) }

    fun loadVariables() {
        val q = MToolLiveCodec.escapeJsString(varQuery)
        evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.listVariables('$q', $varOnlyNamed, $varOnlyChanged, 200) : '[]'") { raw ->
            variables = MToolLiveCodec.parseVariables(raw)
        }
    }

    fun loadRamAll() {
        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramReadAll ? window.__GMS_MOD__.ramReadAll() : null") { raw ->
            ramScanResult = MToolLiveCodec.parseRamScanResult(raw)
        }
    }

    fun loadSwitches() {
        val q = MToolLiveCodec.escapeJsString(switchQuery)
        evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.listSwitches('$q', $switchOnlyNamed, $switchOnlyOn, 200) : '[]'") { raw ->
            switches = MToolLiveCodec.parseSwitches(raw)
        }
    }

    fun loadCatalogOrParty() {
        if (catalogKind == "party") {
            evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.listParty() : '[]'") { raw ->
                partyMembers = MToolLiveCodec.parseParty(raw)
            }
        } else {
            val q = MToolLiveCodec.escapeJsString(catalogQuery)
            evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.listCatalog('$catalogKind', '$q', 150) : '[]'") { raw ->
                catalogItems = MToolLiveCodec.parseCatalogItems(raw)
            }
        }
    }

    fun loadMaps() {
        val q = MToolLiveCodec.escapeJsString(mapQuery)
        evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.listMaps('$q') : '[]'") { raw ->
            mapList = MToolLiveCodec.parseMaps(raw)
        }
    }

    LaunchedEffect(Unit) {
        onRefreshCapabilities()
    }

    LaunchedEffect(selectedTab, varQuery, varOnlyNamed, varOnlyChanged, capabilities.supportsLiveVars, showRamScannerMode) {
        if (selectedTab == MToolSheetTab.VARIABLES) {
            if (showRamScannerMode) loadRamAll() else if (capabilities.isRpgMaker || capabilities.supportsLiveVars) loadVariables()
        }
    }

    LaunchedEffect(selectedTab, switchQuery, switchOnlyNamed, switchOnlyOn, capabilities.supportsLiveVars) {
        if (selectedTab == MToolSheetTab.SWITCHES && (capabilities.isRpgMaker || capabilities.supportsLiveVars)) {
            loadSwitches()
        }
    }

    LaunchedEffect(selectedTab, catalogKind, catalogQuery) {
        if (selectedTab == MToolSheetTab.ITEMS_PARTY) loadCatalogOrParty()
    }

    LaunchedEffect(selectedTab, mapQuery) {
        if (selectedTab == MToolSheetTab.MAP_PAD && capabilities.isRpgMaker) loadMaps()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = StudioPalette.SurfaceElevated
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Top bar: Title + Engine badge + Reload + Exit
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MTool Live • $projectName",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioPalette.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            capabilities.isRpgMaker ->
                                "RPG Maker ${capabilities.engineVersion} • ${capabilities.varCount} biến • ${capabilities.switchCount} công tắc"
                            capabilities.wolfAnchored ->
                                "WOLF WASM Live • ${capabilities.varCount} biến RAM • ${capabilities.switchCount} cờ"
                            capabilities.supportsRamScan ->
                                "WASM RAM Live • Sẵn sàng quét biến trực tiếp"
                            else ->
                                "Web / WOLF WASM Runtime • Pad & Phím nhanh"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (capabilities.isRpgMaker || capabilities.wolfAnchored) StudioPalette.StatusSuccess else StudioPalette.AccentCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = {
                    onReloadWebView()
                    onDismiss()
                }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Tải lại", tint = StudioPalette.AccentCyan)
                }
                OutlinedButton(
                    onClick = onExitRunner,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Thoát", maxLines = 1)
                }
            }

            if (statusBanner != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StudioPalette.StatusSuccess.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, StudioPalette.StatusSuccess.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = statusBanner.orEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioPalette.StatusSuccess
                    )
                }
            }

            // 5-Tab selector strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MToolSheetTab.entries.forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        leadingIcon = {
                            Icon(tab.icon, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text(tab.label, maxLines = 1) }
                    )
                }
            }

            HorizontalDivider(color = StudioPalette.BorderSubtle)

            // Tab Body
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (selectedTab) {
                    MToolSheetTab.QUICK -> QuickCheatTab(
                        capabilities = capabilities,
                        evalJs = evalJs,
                        onRefreshCapabilities = onRefreshCapabilities,
                        onOpenTab = { targetTab -> selectedTab = targetTab },
                        onTapQuickKey = { key ->
                            onTapQuickKey(key)
                            onDismiss()
                        },
                        onToast = { statusBanner = it },
                        onDismiss = onDismiss
                    )

                    MToolSheetTab.VARIABLES -> LiveVariablesTab(
                        capabilities = capabilities,
                        variables = variables,
                        query = varQuery,
                        onQueryChange = { varQuery = it },
                        onlyNamed = varOnlyNamed,
                        onOnlyNamedChange = { varOnlyNamed = it },
                        onlyChanged = varOnlyChanged,
                        onOnlyChangedChange = { varOnlyChanged = it },
                        showRamScanner = showRamScannerMode,
                        onToggleRamScanner = { showRamScannerMode = it },
                        ramSearchInput = ramSearchInput,
                        onRamSearchInputChange = { ramSearchInput = it },
                        ramResult = ramScanResult,
                        onRamScan = { value ->
                            val esc = MToolLiveCodec.escapeJsString(value)
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramScan ? window.__GMS_MOD__.ramScan('$esc') : null") { raw ->
                                ramScanResult = MToolLiveCodec.parseRamScanResult(raw)
                                statusBanner = "Tìm thấy ${ramScanResult.total} ô RAM có giá trị $value"
                                onRefreshCapabilities()
                            }
                        },
                        onRamNarrow = { value ->
                            val esc = MToolLiveCodec.escapeJsString(value)
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramNarrow ? window.__GMS_MOD__.ramNarrow('$esc') : null") { raw ->
                                ramScanResult = MToolLiveCodec.parseRamScanResult(raw)
                                statusBanner = "Đã lọc còn ${ramScanResult.total} ô RAM khớp $value"
                                onRefreshCapabilities()
                            }
                        },
                        onRamReset = {
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramReset && window.__GMS_MOD__.ramReset()") {
                                loadRamAll()
                                statusBanner = "Đã xóa danh sách quét RAM tạm"
                                onRefreshCapabilities()
                            }
                        },
                        onRamWrite = { addr, newValue ->
                            val esc = MToolLiveCodec.escapeJsString(newValue)
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramWrite && window.__GMS_MOD__.ramWrite($addr, '$esc')") {
                                statusBanner = "Đã ghi RAM 0x${addr.toString(16).uppercase()} = $newValue"
                                loadRamAll()
                            }
                        },
                        onRamTogglePin = { entry ->
                            if (entry.pinned) {
                                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramUnpin && window.__GMS_MOD__.ramUnpin(${entry.addr})") {
                                    loadRamAll()
                                    onRefreshCapabilities()
                                }
                            } else {
                                val lbl = MToolLiveCodec.escapeJsString(entry.label)
                                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramPin && window.__GMS_MOD__.ramPin(${entry.addr}, '$lbl')") {
                                    statusBanner = "Đã ghim ô RAM ${entry.label}"
                                    loadRamAll()
                                    onRefreshCapabilities()
                                }
                            }
                        },
                        onRamToggleFreeze = { entry ->
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.ramToggleFreeze && window.__GMS_MOD__.ramToggleFreeze(${entry.addr}, ${entry.value})") {
                                statusBanner = if (entry.frozen) "Đã mở khóa RAM ${entry.label}" else "Đã khóa cứng RAM ${entry.label} = ${entry.value}"
                                loadRamAll()
                                onRefreshCapabilities()
                            }
                        },
                        onReanchorWolf = {
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.reanchorWolf ? window.__GMS_MOD__.reanchorWolf() : false") {
                                onRefreshCapabilities()
                                loadVariables()
                                statusBanner = "Đã quét lại bảng biến WOLF trong RAM!"
                            }
                        },
                        onCaptureSnapshot = {
                            evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.captureVarSnapshot() : 0") {
                                statusBanner = "Đã chụp mốc biến! Hãy chơi vài giây rồi bật lọc 'Vừa đổi'."
                                loadVariables()
                            }
                        },
                        onRefresh = { if (showRamScannerMode) loadRamAll() else loadVariables() },
                        onSetVariable = { id, newValue ->
                            val escaped = MToolLiveCodec.escapeJsString(newValue)
                            // Optimistic in-place update avoids re-scanning 200 variables on every tap (zero UI/game stutter)
                            variables = variables.map { v ->
                                if (v.id == id) v.copy(value = newValue, changed = newValue != v.prevValue) else v
                            }
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setVariable($id, '$escaped')") {
                                statusBanner = "Đã đặt Biến #$id = $newValue"
                            }
                        },
                        onToggleFreeze = { item ->
                            val escaped = MToolLiveCodec.escapeJsString(item.value)
                            val nextFrozen = !item.frozen
                            variables = variables.map { v ->
                                if (v.id == item.id) v.copy(frozen = nextFrozen) else v
                            }
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.toggleFreezeVariable(${item.id}, '$escaped')") {
                                statusBanner = if (!nextFrozen) "Đã mở khóa Biến #${item.id}" else "Đã khóa cứng Biến #${item.id} = ${item.value}"
                            }
                        }
                    )

                    MToolSheetTab.SWITCHES -> LiveSwitchesTab(
                        capabilities = capabilities,
                        switches = switches,
                        query = switchQuery,
                        onQueryChange = { switchQuery = it },
                        onlyNamed = switchOnlyNamed,
                        onOnlyNamedChange = { switchOnlyNamed = it },
                        onlyOn = switchOnlyOn,
                        onOnlyOnChange = { switchOnlyOn = it },
                        onReanchorWolf = {
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.reanchorWolf ? window.__GMS_MOD__.reanchorWolf() : false") {
                                onRefreshCapabilities()
                                loadSwitches()
                                statusBanner = "Đã quét lại bảng công tắc WOLF trong RAM!"
                            }
                        },
                        onRefresh = { loadSwitches() },
                        onSetSwitch = { id, newVal ->
                            switches = switches.map { s ->
                                if (s.id == id) s.copy(value = newVal) else s
                            }
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setSwitch($id, $newVal)") {
                                statusBanner = "Công tắc #$id → ${if (newVal) "BẬT (1 / ON)" else "TẮT (0 / OFF)"}"
                            }
                        },
                        onToggleFreeze = { item ->
                            val nextFrozen = !item.frozen
                            switches = switches.map { s ->
                                if (s.id == item.id) s.copy(frozen = nextFrozen) else s
                            }
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.toggleFreezeSwitch(${item.id}, ${item.value})") {
                                statusBanner = if (!nextFrozen) "Đã mở khóa Công tắc #${item.id}" else "Đã khóa cứng Công tắc #${item.id}"
                            }
                        }
                    )

                    MToolSheetTab.ITEMS_PARTY -> ItemsAndPartyTab(
                        isRpgMaker = capabilities.isRpgMaker,
                        selectedKind = catalogKind,
                        onKindChange = { catalogKind = it },
                        query = catalogQuery,
                        onQueryChange = { catalogQuery = it },
                        items = catalogItems,
                        party = partyMembers,
                        onGainItem = { item, delta ->
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.gainCatalogItem('${item.kind}', ${item.id}, $delta)") {
                                statusBanner = "Đã cộng ${if (delta > 0) "+$delta" else "$delta"} ${item.name}"
                                loadCatalogOrParty()
                            }
                        },
                        onActorStat = { actorId, stat, value, msg ->
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setActorStat($actorId, '$stat', $value)") {
                                statusBanner = msg
                                loadCatalogOrParty()
                            }
                        }
                    )

                    MToolSheetTab.MAP_PAD -> MapAndPadTab(
                        capabilities = capabilities,
                        gamepadConfig = gamepadConfig,
                        onUpdateGamepadConfig = onUpdateGamepadConfig,
                        onStartEditPadPositions = {
                            onDismiss()
                            onStartEditPadPositions()
                        },
                        mapQuery = mapQuery,
                        onMapQueryChange = { mapQuery = it },
                        maps = mapList,
                        teleportX = teleportX,
                        onTeleportXChange = { teleportX = it },
                        teleportY = teleportY,
                        onTeleportYChange = { teleportY = it },
                        onTeleport = { mapId, x, y ->
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.teleport($mapId, $x, $y)") {
                                statusBanner = "Đang dịch chuyển tới Map #$mapId ($x, $y)..."
                                onDismiss()
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickCheatTab(
    capabilities: MToolCapabilities,
    evalJs: (String, (String?) -> Unit) -> Unit,
    onRefreshCapabilities: () -> Unit,
    onOpenTab: (MToolSheetTab) -> Unit,
    onTapQuickKey: (GamepadKey) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var liveTranslate by remember(capabilities.liveTranslate) { mutableStateOf(capabilities.liveTranslate) }
    var noClip by remember(capabilities.noClip) { mutableStateOf(capabilities.noClip) }
    var godMode by remember(capabilities.godMode) { mutableStateOf(capabilities.godMode) }
    var oneHitKill by remember(capabilities.oneHitKill) { mutableStateOf(capabilities.oneHitKill) }
    var speedMult by remember(capabilities.speed) { mutableIntStateOf(capabilities.speed.coerceIn(1, 6)) }
    var goldInput by remember(capabilities.gold) { mutableStateOf(capabilities.gold.coerceAtLeast(99999L).toString()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!capabilities.isRpgMaker) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioPalette.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (capabilities.wolfAnchored) StudioPalette.StatusSuccess.copy(alpha = 0.6f)
                    else StudioPalette.AccentCyan.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (capabilities.wolfAnchored) {
                                "WOLF WASM Live (Ăn trực tiếp vào Save!)"
                            } else {
                                "Chế độ Game WOLF / WASM RAM"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (capabilities.wolfAnchored) StudioPalette.StatusSuccess else StudioPalette.AccentCyan,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.reanchorWolf ? window.__GMS_MOD__.reanchorWolf() : false") {
                                    onRefreshCapabilities()
                                    onToast("Đã đồng bộ lại bộ nhớ RAM của game!")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Đồng bộ RAM", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Text(
                        text = if (capabilities.wolfAnchored) {
                            "Đã kết nối trực tiếp ${capabilities.varCount} biến và ${capabilities.switchCount} công tắc đang chạy trong RAM. Sửa ở đây có tác dụng ngay trên file Save hiện tại!"
                        } else {
                            "Hãy vào màn hình chơi game (hoặc nạp file Save) rồi bấm 'Đồng bộ RAM' để mở toàn bộ Biến & Công tắc, hoặc dùng Quét RAM tự do ở tab Biến."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                }
            }

            if (capabilities.wolfAnchored) {
                // Live Money editor directly in WOLF WASM RAM
                Text(
                    text = "Tiền trong Save hiện tại (RAM): ${capabilities.gold}",
                    style = MaterialTheme.typography.labelMedium,
                    color = StudioPalette.StatusWarning,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = goldInput,
                        onValueChange = { goldInput = it },
                        label = { Text("Số tiền (Yên / Gold)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val amt = goldInput.toLongOrNull() ?: 0L
                        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setGold($amt)") {
                            onToast("Đã đặt Tiền trong Save = $amt")
                            onRefreshCapabilities()
                        }
                    }) {
                        Text("Đặt")
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(10_000L to "+10k", 100_000L to "+100k", 999_999L to "999k").forEach { (delta, label) ->
                        OutlinedButton(
                            onClick = {
                                val next = if (label == "999k") 999_999L else capabilities.gold + delta
                                goldInput = next.toString()
                                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setGold($next)") {
                                    onToast("Đã cập nhật Tiền trong Save = $next")
                                    onRefreshCapabilities()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onOpenTab(MToolSheetTab.VARIABLES) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.AccentCyan)
                    ) {
                        Text("Sửa Biến (${capabilities.varCount})", color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Button(
                        onClick = { onOpenTab(MToolSheetTab.SWITCHES) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusSuccess)
                    ) {
                        Text("Bật/Tắt Công tắc", color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }

            Text("Phím tắt WOLF / Game nhanh", style = MaterialTheme.typography.labelLarge, color = StudioPalette.TextPrimary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onTapQuickKey(GamepadKey.KEY_Z) }, modifier = Modifier.weight(1f)) { Text("Phím Z (OK)") }
                OutlinedButton(onClick = { onTapQuickKey(GamepadKey.KEY_X) }, modifier = Modifier.weight(1f)) { Text("Phím X (Menu)") }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onTapQuickKey(GamepadKey.KEY_C) }, modifier = Modifier.weight(1f)) { Text("Phím C") }
                OutlinedButton(onClick = { onTapQuickKey(GamepadKey.CANCEL) }, modifier = Modifier.weight(1f)) { Text("ESC") }
                OutlinedButton(onClick = { onTapQuickKey(GamepadKey.KEY_F12) }, modifier = Modifier.weight(1f)) { Text("F12") }
            }
        } else {
            // Core live toggles
            QuickToggleRow("Dịch trực tiếp Tiếng Việt (${capabilities.dictSize} câu)", liveTranslate) {
                liveTranslate = it
                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setLiveTranslate($it)") { onRefreshCapabilities() }
            }
            QuickToggleRow("Bất tử (God Mode - Không mất máu)", godMode) { enabled ->
                godMode = enabled
                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setGodMode($enabled)") {
                    onToast(if (enabled) "Đã bật Bất tử (God Mode)" else "Đã tắt God Mode")
                    onRefreshCapabilities()
                }
            }
            QuickToggleRow("Đánh 1 Hit diệt quái (999.999 sát thương)", oneHitKill) { enabled ->
                oneHitKill = enabled
                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setOneHitKill($enabled)") {
                    onToast(if (enabled) "Đã bật Đánh 1 Hit" else "Đã tắt Đánh 1 Hit")
                    onRefreshCapabilities()
                }
            }
            QuickToggleRow("Đi xuyên tường (No-Clip)", noClip) {
                noClip = it
                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setNoClip($it)") { onRefreshCapabilities() }
            }

            // Speed multiplier
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Speed, contentDescription = null, tint = StudioPalette.StatusWarning, modifier = Modifier.size(18.dp))
                Text("Tốc độ:", style = MaterialTheme.typography.labelMedium, color = StudioPalette.TextSecondary)
                listOf(1, 2, 4, 6).forEach { mult ->
                    FilterChip(
                        selected = speedMult == mult,
                        onClick = {
                            speedMult = mult
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setSpeed($mult)") { onRefreshCapabilities() }
                        },
                        label = { Text("${mult}x") }
                    )
                }
            }

            // 1-tap Recovery + Save Anywhere
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.healParty()") {
                            onToast("Đã hồi đầy 100% HP/MP toàn đội!")
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusSuccess)
                ) {
                    Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(16.dp), tint = StudioPalette.CanvasDeep)
                    Spacer(Modifier.width(4.dp))
                    Text("Hồi đầy HP", color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                Button(
                    onClick = {
                        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.saveAnywhere()") {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.AccentCyan)
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp), tint = StudioPalette.CanvasDeep)
                    Spacer(Modifier.width(4.dp))
                    Text("Lưu mọi lúc", color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }

            // Gold editor
            Text(
                text = "Tiền hiện tại: ${capabilities.gold}",
                style = MaterialTheme.typography.labelMedium,
                color = StudioPalette.StatusWarning,
                fontWeight = FontWeight.Bold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = goldInput,
                    onValueChange = { goldInput = it },
                    label = { Text("Số tiền (Gold)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = {
                    val amt = goldInput.toLongOrNull() ?: 0L
                    evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setGold($amt)") {
                        onToast("Đã đặt Tiền = $amt")
                        onRefreshCapabilities()
                    }
                }) {
                    Text("Đặt")
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(10_000L to "+10k", 100_000L to "+100k", 999_999L to "999k").forEach { (delta, label) ->
                    OutlinedButton(
                        onClick = {
                            val next = if (label == "999k") 999_999L else capabilities.gold + delta
                            goldInput = next.toString()
                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setGold($next)") {
                                onToast("Đã cập nhật Tiền = $next")
                                onRefreshCapabilities()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(label, maxLines = 1)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun LiveVariablesTab(
    capabilities: MToolCapabilities,
    variables: List<LiveVariableItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    onlyNamed: Boolean,
    onOnlyNamedChange: (Boolean) -> Unit,
    onlyChanged: Boolean,
    onOnlyChangedChange: (Boolean) -> Unit,
    showRamScanner: Boolean,
    onToggleRamScanner: (Boolean) -> Unit,
    ramSearchInput: String,
    onRamSearchInputChange: (String) -> Unit,
    ramResult: RamScanResult,
    onRamScan: (String) -> Unit,
    onRamNarrow: (String) -> Unit,
    onRamReset: () -> Unit,
    onRamWrite: (Long, String) -> Unit,
    onRamTogglePin: (LiveRamEntry) -> Unit,
    onRamToggleFreeze: (LiveRamEntry) -> Unit,
    onReanchorWolf: () -> Unit,
    onCaptureSnapshot: () -> Unit,
    onRefresh: () -> Unit,
    onSetVariable: (id: Int, value: String) -> Unit,
    onToggleFreeze: (LiveVariableItem) -> Unit
) {
    val canEditVars = capabilities.isRpgMaker || capabilities.supportsLiveVars
    if (!canEditVars && !capabilities.supportsRamScan) {
        NonRpgMakerNotice("Chỉnh Biến (Variables) trực tiếp trong RAM")
        return
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!capabilities.isRpgMaker && capabilities.supportsRamScan) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !showRamScanner,
                    onClick = { onToggleRamScanner(false) },
                    label = { Text("Biến WOLF (${capabilities.varCount})", maxLines = 1) },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = showRamScanner,
                    onClick = { onToggleRamScanner(true) },
                    label = { Text("Quét RAM tự do (${ramResult.total})", maxLines = 1) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (!capabilities.isRpgMaker && showRamScanner) {
            WasmRamScannerSection(
                searchInput = ramSearchInput,
                onSearchInputChange = onRamSearchInputChange,
                result = ramResult,
                onScan = onRamScan,
                onNarrow = onRamNarrow,
                onReset = onRamReset,
                onRefresh = onRefresh,
                onWrite = onRamWrite,
                onTogglePin = onRamTogglePin,
                onToggleFreeze = onRamToggleFreeze
            )
            return
        }

        if (!canEditVars) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioPalette.SurfaceCard,
                border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Chưa khóa được bảng biến WOLF trong RAM",
                        style = MaterialTheme.typography.titleSmall,
                        color = StudioPalette.AccentCyan,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Hãy bấm vào màn hình chơi game (hoặc mở Save) trước, sau đó bấm nút bên dưới để đọc toàn bộ danh sách biến. Bạn cũng có thể chuyển sang tab 'Quét RAM tự do' ở trên.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                    Button(onClick = onReanchorWolf) {
                        Text("Kết nối bảng biến WOLF ngay")
                    }
                }
            }
            return
        }

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("Tìm theo ID, tên biến hoặc giá trị...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = onlyNamed,
                onClick = { onOnlyNamedChange(!onlyNamed) },
                label = { Text("Có tên", maxLines = 1) }
            )
            FilterChip(
                selected = onlyChanged,
                onClick = { onOnlyChangedChange(!onlyChanged) },
                label = { Text("Vừa đổi", maxLines = 1) }
            )
            OutlinedButton(
                onClick = onCaptureSnapshot,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Chụp mốc", maxLines = 1)
            }
            OutlinedButton(
                onClick = onRefresh,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
            }
        }

        if (variables.isEmpty()) {
            Text(
                text = if (onlyChanged) {
                    "Chưa có biến nào thay đổi kể từ mốc vừa chụp. Hãy đóng menu, chơi vài bước (mua đồ / nói chuyện) rồi mở lại!"
                } else {
                    "Không tìm thấy biến khớp bộ lọc. Hãy thử tắt lọc 'Có tên' hoặc nhập ID biến trực tiếp."
                },
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(variables, key = { it.id }) { item ->
                    LiveVariableCard(
                        item = item,
                        onApply = { onSetVariable(item.id, it) },
                        onToggleFreeze = { onToggleFreeze(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun WasmRamScannerSection(
    searchInput: String,
    onSearchInputChange: (String) -> Unit,
    result: RamScanResult,
    onScan: (String) -> Unit,
    onNarrow: (String) -> Unit,
    onReset: () -> Unit,
    onRefresh: () -> Unit,
    onWrite: (Long, String) -> Unit,
    onTogglePin: (LiveRamEntry) -> Unit,
    onToggleFreeze: (LiveRamEntry) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Tìm & sửa mọi chỉ số khác (Năng lượng, Thể lực, CDB...): nhập số hiện tại → Tìm mới → đổi số trong game → Lọc lại → Ghi / Khóa cứng.",
            style = MaterialTheme.typography.bodySmall,
            color = StudioPalette.TextSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchInput,
                onValueChange = onSearchInputChange,
                placeholder = { Text("Ví dụ: 86 hoặc 70") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { if (searchInput.isNotBlank()) onScan(searchInput) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) { Text("Tìm mới") }
            OutlinedButton(
                onClick = { if (searchInput.isNotBlank()) onNarrow(searchInput) },
                enabled = result.total > 0,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) { Text("Lọc lại") }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Kết quả: ${result.total} ô RAM",
                style = MaterialTheme.typography.labelMedium,
                color = StudioPalette.AccentCyan,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = onRefresh, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Làm mới", modifier = Modifier.size(15.dp))
            }
            OutlinedButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                Text("Đặt lại", style = MaterialTheme.typography.labelSmall)
            }
        }
        if (result.entries.isEmpty()) {
            Text(
                text = "Chưa có địa chỉ RAM nào. Nhập giá trị số đang hiển thị trong game rồi bấm 'Tìm mới'.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextMuted,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(result.entries, key = { it.addr }) { entry ->
                    var draft by remember(entry.addr, entry.value) { mutableStateOf(entry.value.toString()) }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StudioPalette.SurfaceCard,
                        border = BorderStroke(
                            1.dp,
                            when {
                                entry.frozen -> StudioPalette.StatusWarning
                                entry.pinned -> StudioPalette.AccentCyan
                                else -> StudioPalette.BorderSubtle
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${entry.label} = ${entry.value}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = StudioPalette.TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { onTogglePin(entry) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(if (entry.pinned) "Bỏ ghim" else "Ghim", style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(onClick = { onToggleFreeze(entry) }, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        imageVector = if (entry.frozen) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                        contentDescription = "Khóa RAM",
                                        tint = if (entry.frozen) StudioPalette.StatusWarning else StudioPalette.TextMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = draft,
                                    onValueChange = { draft = it },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = { onWrite(entry.addr, draft) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) { Text("Ghi") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveVariableCard(
    item: LiveVariableItem,
    onApply: (String) -> Unit,
    onToggleFreeze: () -> Unit
) {
    var draft by remember(item.id, item.value) { mutableStateOf(item.value) }
    val numVal = item.value.toLongOrNull()

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StudioPalette.SurfaceCard,
        border = BorderStroke(
            1.dp,
            when {
                item.frozen -> StudioPalette.StatusWarning
                item.changed -> StudioPalette.StatusSuccess
                else -> StudioPalette.BorderSubtle
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "#${item.id} • ${item.name}",
                        style = MaterialTheme.typography.titleSmall,
                        color = StudioPalette.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.changed) {
                        Text(
                            text = "Vừa đổi: ${item.prevValue} → ${item.value}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioPalette.StatusSuccess
                        )
                    }
                }
                IconButton(onClick = onToggleFreeze, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = if (item.frozen) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = "Khóa biến",
                        tint = if (item.frozen) StudioPalette.StatusWarning else StudioPalette.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                if (numVal != null) {
                    OutlinedButton(
                        onClick = { onApply((numVal + 10L).toString()) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("+10") }
                    OutlinedButton(
                        onClick = { onApply((numVal + 100L).toString()) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("+100") }
                }
                Button(
                    onClick = { onApply(draft) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Ghi")
                }
            }
        }
    }
}

@Composable
private fun LiveSwitchesTab(
    capabilities: MToolCapabilities,
    switches: List<LiveSwitchItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    onlyNamed: Boolean,
    onOnlyNamedChange: (Boolean) -> Unit,
    onlyOn: Boolean,
    onOnlyOnChange: (Boolean) -> Unit,
    onReanchorWolf: () -> Unit,
    onRefresh: () -> Unit,
    onSetSwitch: (id: Int, value: Boolean) -> Unit,
    onToggleFreeze: (LiveSwitchItem) -> Unit
) {
    val canEditSwitches = capabilities.isRpgMaker || capabilities.supportsLiveVars
    if (!canEditSwitches) {
        if (capabilities.supportsRamScan) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioPalette.SurfaceCard,
                border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Kết nối Công tắc WOLF (0/1) trong RAM",
                        style = MaterialTheme.typography.titleSmall,
                        color = StudioPalette.AccentCyan,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Hãy vào màn hình chơi game hoặc mở Save trước, sau đó bấm nút bên dưới để đọc toàn bộ cờ/công tắc đang chạy.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioPalette.TextSecondary
                    )
                    Button(onClick = onReanchorWolf) {
                        Text("Đồng bộ Công tắc WOLF ngay")
                    }
                }
            }
            return
        }
        NonRpgMakerNotice("Bật / Tắt Công tắc (Switches) trực tiếp trong RAM")
        return
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!capabilities.isRpgMaker && capabilities.wolfAnchored) {
            Text(
                text = "Công tắc WOLF (giá trị 0/1 trong RAM) — bật/tắt ngay trên Save đang chơi.",
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.AccentCyan
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("Tìm theo ID hoặc tên công tắc...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(selected = onlyNamed, onClick = { onOnlyNamedChange(!onlyNamed) }, label = { Text("Có tên") })
            FilterChip(selected = onlyOn, onClick = { onOnlyOnChange(!onlyOn) }, label = { Text("Đang BẬT") })
            Spacer(Modifier.weight(1f))
            OutlinedButton(
                onClick = onRefresh,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }

        if (switches.isEmpty()) {
            Text(
                text = "Không có công tắc khớp bộ lọc. Hãy thử tắt 'Có tên' hoặc tìm theo số ID.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(switches, key = { it.id }) { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StudioPalette.SurfaceCard,
                        border = BorderStroke(
                            1.dp,
                            if (item.frozen) StudioPalette.StatusWarning else if (item.value) StudioPalette.StatusSuccess.copy(alpha = 0.6f) else StudioPalette.BorderSubtle
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "#${item.id} • ${item.name}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = StudioPalette.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (item.value) "ĐANG BẬT (ON)" else "ĐANG TẮT (OFF)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.value) StudioPalette.StatusSuccess else StudioPalette.TextMuted
                                )
                            }
                            IconButton(onClick = { onToggleFreeze(item) }, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    imageVector = if (item.frozen) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                    contentDescription = "Khóa công tắc",
                                    tint = if (item.frozen) StudioPalette.StatusWarning else StudioPalette.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Switch(
                                checked = item.value,
                                onCheckedChange = { onSetSwitch(item.id, it) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemsAndPartyTab(
    isRpgMaker: Boolean,
    selectedKind: String,
    onKindChange: (String) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    items: List<LiveCatalogItem>,
    party: List<LiveActorItem>,
    onGainItem: (LiveCatalogItem, Int) -> Unit,
    onActorStat: (actorId: Int, stat: String, value: Int, toast: String) -> Unit
) {
    if (!isRpgMaker) {
        NonRpgMakerNotice("Thêm Vật phẩm & Chỉnh chỉ số Đội hình trực tiếp")
        return
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "item" to "Vật phẩm",
                "weapon" to "Vũ khí",
                "armor" to "Giáp",
                "party" to "Đội hình"
            ).forEach { (key, label) ->
                FilterChip(
                    selected = selectedKind == key,
                    onClick = { onKindChange(key) },
                    label = { Text(label, maxLines = 1) }
                )
            }
        }

        if (selectedKind == "party") {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(party, key = { it.id }) { actor ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StudioPalette.SurfaceCard,
                        border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${actor.name} • Lv.${actor.level}",
                                style = MaterialTheme.typography.titleSmall,
                                color = StudioPalette.TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "HP ${actor.hp}/${actor.mhp} • MP ${actor.mp}/${actor.mmp} • ATK ${actor.atk} • DEF ${actor.def}",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioPalette.TextSecondary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = {
                                    onActorStat(actor.id, "level", (actor.level + 10).coerceAtMost(99), "Đã tăng +10 Level cho ${actor.name}")
                                }) { Text("+10 Lv") }
                                OutlinedButton(onClick = {
                                    onActorStat(actor.id, "atk", actor.atk + 100, "Đã +100 ATK cho ${actor.name}")
                                }) { Text("+100 ATK") }
                                OutlinedButton(onClick = {
                                    onActorStat(actor.id, "recover", 1, "Đã hồi đầy cho ${actor.name}")
                                }) { Text("Full HP") }
                            }
                        }
                    }
                }
            }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Tìm tên đồ cần thêm...") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(items, key = { "${it.kind}_${it.id}" }) { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StudioPalette.SurfaceCard,
                        border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "#${item.id} • ${item.name}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = StudioPalette.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Đang có: ${item.owned} • Giá gốc: ${item.price}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioPalette.TextSecondary
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { onGainItem(item, 1) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) { Text("+1") }
                                OutlinedButton(
                                    onClick = { onGainItem(item, 10) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) { Text("+10") }
                                Button(
                                    onClick = { onGainItem(item, 99) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) { Text("+99") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MapAndPadTab(
    capabilities: MToolCapabilities,
    gamepadConfig: GamepadConfig,
    onUpdateGamepadConfig: (GamepadConfig) -> Unit,
    onStartEditPadPositions: () -> Unit,
    mapQuery: String,
    onMapQueryChange: (String) -> Unit,
    maps: List<LiveMapItem>,
    teleportX: String,
    onTeleportXChange: (String) -> Unit,
    teleportY: String,
    onTeleportYChange: (String) -> Unit,
    onTeleport: (mapId: Int, x: Int, y: Int) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item(key = "pad_header") {
            Text(
                text = "Cài đặt Tay cầm ảo (4 chế độ mượt)",
                style = MaterialTheme.typography.titleSmall,
                color = StudioPalette.AccentCyan,
                fontWeight = FontWeight.Bold
            )
        }

        item(key = "pad_layouts") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GamepadLayoutMode.entries.forEach { mode ->
                    val selected = gamepadConfig.layout == mode
                    Surface(
                        onClick = { onUpdateGamepadConfig(gamepadConfig.copy(layout = mode)) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) StudioPalette.AccentCyan.copy(alpha = 0.16f) else StudioPalette.SurfaceCard,
                        border = BorderStroke(
                            if (selected) 1.5.dp else 1.dp,
                            if (selected) StudioPalette.AccentCyan else StudioPalette.BorderSubtle
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) StudioPalette.AccentCyan else StudioPalette.TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = mode.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioPalette.TextSecondary
                                )
                            }
                            if (selected) {
                                Text(
                                    text = "ĐANG DÙNG",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioPalette.StatusSuccess,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "pad_sliders") {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioPalette.SurfaceCard,
                border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Độ rõ tay cầm: ${(gamepadConfig.opacity * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioPalette.TextPrimary
                    )
                    Slider(
                        value = gamepadConfig.opacity,
                        onValueChange = { onUpdateGamepadConfig(gamepadConfig.copy(opacity = it).sanitized()) },
                        valueRange = GamepadConfig.MIN_OPACITY..GamepadConfig.MAX_OPACITY
                    )
                    Text(
                        text = "Kích thước tay cầm: ${(gamepadConfig.scale * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioPalette.TextPrimary
                    )
                    Slider(
                        value = gamepadConfig.scale,
                        onValueChange = { onUpdateGamepadConfig(gamepadConfig.copy(scale = it).sanitized()) },
                        valueRange = GamepadConfig.MIN_SCALE..GamepadConfig.MAX_SCALE
                    )
                    QuickToggleRow("Di chuyển 8 hướng (Cho phép đi chéo)", gamepadConfig.eightWayEnabled) {
                        onUpdateGamepadConfig(gamepadConfig.copy(eightWayEnabled = it))
                    }
                    QuickToggleRow("Rung phản hồi nhẹ khi chạm phím", gamepadConfig.hapticEnabled) {
                        onUpdateGamepadConfig(gamepadConfig.copy(hapticEnabled = it))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onStartEditPadPositions,
                            enabled = gamepadConfig.layout != GamepadLayoutMode.HIDDEN,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.AccentCyan)
                        ) {
                            Text("Kéo chỉnh vị trí nút", color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { onUpdateGamepadConfig(gamepadConfig.resetPositions()) }
                        ) {
                            Text("Đặt lại", maxLines = 1)
                        }
                    }
                }
            }
        }

        if (capabilities.isRpgMaker) {
            item(key = "map_divider") {
                HorizontalDivider(color = StudioPalette.BorderSubtle)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Explore, contentDescription = null, tint = StudioPalette.StatusWarning, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Dịch chuyển Map (Teleport)",
                            style = MaterialTheme.typography.titleSmall,
                            color = StudioPalette.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Hiện tại: #${capabilities.mapId} (${capabilities.playerX},${capabilities.playerY})",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioPalette.TextSecondary
                    )
                }
            }

            item(key = "map_search_xy") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = mapQuery,
                        onValueChange = onMapQueryChange,
                        placeholder = { Text("Tìm tên hoặc ID bản đồ...") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = teleportX,
                            onValueChange = onTeleportXChange,
                            label = { Text("Tọa độ X") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = teleportY,
                            onValueChange = onTeleportYChange,
                            label = { Text("Tọa độ Y") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            items(maps, key = { it.id }) { map ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StudioPalette.SurfaceCard,
                    border = BorderStroke(1.dp, StudioPalette.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "#${map.id} • ${map.name}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = StudioPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                onTeleport(map.id, teleportX.toIntOrNull() ?: 5, teleportY.toIntOrNull() ?: 5)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Bay tới")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = StudioPalette.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NonRpgMakerNotice(featureName: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StudioPalette.SurfaceCard,
        border = BorderStroke(1.dp, StudioPalette.BorderStrong)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "$featureName dành cho RPG Maker MV/MZ",
                style = MaterialTheme.typography.titleSmall,
                color = StudioPalette.StatusWarning,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Game hiện tại không phải lõi RPG Maker JS (đang là WOLF WASM hoặc HTML5 thuần). Với game WOLF, hãy quay lại tab Event & Mod để sửa trực tiếp 1.200+ biến và Shop đã được giải mã sẵn!",
                style = MaterialTheme.typography.bodySmall,
                color = StudioPalette.TextSecondary
            )
        }
    }
}
