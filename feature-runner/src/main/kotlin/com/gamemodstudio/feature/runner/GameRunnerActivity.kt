package com.gamemodstudio.feature.runner

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import fi.iki.elonen.NanoHTTPD
import java.io.File

/**
 * Hardware-accelerated immersive WebView runner with:
 * - Viewport auto-fit (`useWideViewPort` + `loadWithOverviewMode`) & 1-tap Landscape/Portrait switch
 * - O(1) MTool Live Translate hook + scrollable Floating Mod Menu
 * - Optional translucent touch Gamepad (D-Pad + OK / ESC / SHIFT)
 * - Safe lifecycle pause/resume & Back-button confirmation so gameplay progress is never lost
 */
class GameRunnerActivity : ComponentActivity() {

    private var server: LocalGameHttpServer? = null
    private var webViewRef: WebView? = null
    private var openSheetCallback: (() -> Unit)? = null

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val projectName = intent.getStringExtra(EXTRA_PROJECT_NAME) ?: "GameModStudio Runner"
        val workspacePath = intent.getStringExtra(EXTRA_WORKSPACE_PATH) ?: ""
        val engineName = intent.getStringExtra(EXTRA_ENGINE) ?: GameEngine.RPG_MAKER_MZ.name
        val engine = runCatching { GameEngine.valueOf(engineName) }.getOrDefault(GameEngine.RPG_MAKER_MZ)
        val initialLiveTranslate = intent.getBooleanExtra(EXTRA_LIVE_TRANSLATE, true)
        val showModButton = intent.getBooleanExtra(EXTRA_MOD_OVERLAY, true)
        val useHardwareAccel = intent.getBooleanExtra(EXTRA_GPU_ACCEL, true)
        val startLandscape = intent.getBooleanExtra(EXTRA_START_LANDSCAPE, true)
        val initialGamepad = intent.getBooleanExtra(EXTRA_SHOW_GAMEPAD, true)

        requestedOrientation = if (startLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        applyImmersiveFullscreen()

        val workspaceDir = File(workspacePath)
        val manualTransFile = File(workspaceDir, "ManualTransFile.json")
        val byoRuntimeDir = ByoWoditorRuntimeManager(File(filesDir, "runtimes")).resolveServeRoot()

        val missingEntryError = resolveEntryError(workspaceDir, engine, byoRuntimeDir)
        var launchUrl: String? = null
        if (missingEntryError == null) {
            val isRpgWeb = engine == GameEngine.RPG_MAKER_MV ||
                engine == GameEngine.RPG_MAKER_MZ ||
                (engine == GameEngine.ANDROID_APK && (
                    File(workspaceDir, "assets/www/data/System.json").isFile ||
                        File(workspaceDir, "assets/data/System.json").isFile
                    ))
            val httpServer = LocalGameHttpServer(
                gameRootDir = workspaceDir,
                translationsJsonProvider = {
                    if (manualTransFile.isFile) manualTransFile.readText(Charsets.UTF_8) else "{}"
                },
                runtimeOverlayDir = if (engine == GameEngine.WOLF_RPG) byoRuntimeDir else null,
                enableHookInjection = isRpgWeb,
                initialLiveTranslate = initialLiveTranslate
            )
            httpServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = httpServer
            launchUrl = "${httpServer.baseUrl()}/index.html"
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (missingEntryError != null) {
                        finish()
                    } else {
                        openSheetCallback?.invoke() ?: finish()
                    }
                }
            }
        )

        setContent {
            GameModStudioTheme {
                var showModSheet by remember { mutableStateOf(false) }
                var showGamepad by remember { mutableStateOf(initialGamepad && missingEntryError == null) }
                var isLandscape by remember { mutableStateOf(startLandscape) }
                var loadProgress by remember { mutableIntStateOf(0) }
                var liveTranslate by remember { mutableStateOf(initialLiveTranslate) }
                var speedMult by remember { mutableIntStateOf(1) }
                var noClip by remember { mutableStateOf(false) }
                var goldInput by remember { mutableStateOf("99999") }
                var varIdInput by remember { mutableStateOf("1") }
                var varValInput by remember { mutableStateOf("100") }
                var switchIdInput by remember { mutableStateOf("1") }
                var switchVal by remember { mutableStateOf(true) }

                openSheetCallback = { showModSheet = !showModSheet }

                fun evalJs(script: String) {
                    webViewRef?.evaluateJavascript(script, null)
                }

                fun sendVirtualKey(androidKeyCode: Int, jsKey: String, jsKeyCode: Int, isDown: Boolean) {
                    val wv = webViewRef ?: return
                    val action = if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                    wv.dispatchKeyEvent(KeyEvent(action, androidKeyCode))
                    val eventName = if (isDown) "keydown" else "keyup"
                    evalJs(
                        """
                        (function(){
                          var ev = new KeyboardEvent('$eventName', {key:'$jsKey', code:'$jsKey', keyCode:$jsKeyCode, which:$jsKeyCode, bubbles:true});
                          Object.defineProperty(ev, 'keyCode', {get:function(){return $jsKeyCode;}});
                          Object.defineProperty(ev, 'which', {get:function(){return $jsKeyCode;}});
                          window.dispatchEvent(ev);
                          document.dispatchEvent(ev);
                        })();
                        """.trimIndent()
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    if (missingEntryError != null) {
                        MissingWebEntryState(
                            projectName = projectName,
                            reason = missingEntryError,
                            onClose = { finish() }
                        )
                    } else {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    setBackgroundColor(android.graphics.Color.BLACK)
                                    // Keep default LAYER_TYPE_NONE (Activity already has android:hardwareAccelerated="true");
                                    // forcing LAYER_TYPE_HARDWARE breaks WebGL2 canvas compositing (black screen) on Android 12-14.
                                    if (!useHardwareAccel) {
                                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                                    }
                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        mediaPlaybackRequiresUserGesture = false
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        setSupportZoom(false)
                                        builtInZoomControls = false
                                        displayZoomControls = false
                                        allowFileAccess = true
                                        cacheMode = WebSettings.LOAD_DEFAULT
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            loadProgress = newProgress
                                        }

                                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                            if (consoleMessage != null) {
                                                Log.d(
                                                    "GMS_WebView",
                                                    "[${consoleMessage.messageLevel()}] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                                                )
                                            }
                                            return true
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean = false
                                    }
                                    launchUrl?.let { loadUrl(it) }
                                    webViewRef = this
                                }
                            }
                        )

                        if (loadProgress in 1..99) {
                            LinearProgressIndicator(
                                progress = { loadProgress / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopCenter),
                                color = StudioPalette.AccentCyan,
                                trackColor = Color.Transparent
                            )
                        }

                        if (showGamepad) {
                            VirtualGamepadOverlay(
                                onKeyEvent = { code, jsKey, jsCode, isDown ->
                                    sendVirtualKey(code, jsKey, jsCode, isDown)
                                }
                            )
                        }

                        // Compact translucent top-right HUD pills (PAD / Rotate / MTool)
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .statusBarsPadding()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RunnerHudPill(
                                icon = Icons.Rounded.SportsEsports,
                                label = "PAD",
                                active = showGamepad,
                                onClick = { showGamepad = !showGamepad }
                            )
                            RunnerHudPill(
                                icon = Icons.Rounded.ScreenRotation,
                                label = if (isLandscape) "Ngang" else "Dọc",
                                active = false,
                                onClick = {
                                    isLandscape = !isLandscape
                                    requestedOrientation = if (isLandscape) {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    } else {
                                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                    }
                                    applyImmersiveFullscreen()
                                }
                            )
                            if (showModButton) {
                                RunnerHudPill(
                                    icon = Icons.Rounded.Tune,
                                    label = "MTool",
                                    active = showModSheet,
                                    onClick = { showModSheet = true }
                                )
                            }
                        }
                    }

                    if (showModSheet) {
                        ModalBottomSheet(
                            onDismissRequest = {
                                showModSheet = false
                                applyImmersiveFullscreen()
                            },
                            containerColor = StudioPalette.SurfaceElevated
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "MTool Live • $projectName",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = StudioPalette.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = { finish() },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Thoát", maxLines = 1)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            sendVirtualKey(KeyEvent.KEYCODE_ESCAPE, "Escape", 27, true)
                                            sendVirtualKey(KeyEvent.KEYCODE_ESCAPE, "Escape", 27, false)
                                            showModSheet = false
                                            applyImmersiveFullscreen()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Gửi phím ESC", color = StudioPalette.TextPrimary, maxLines = 1)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            webViewRef?.reload()
                                            showModSheet = false
                                            applyImmersiveFullscreen()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Tải lại", color = StudioPalette.AccentCyan, maxLines = 1)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Live Translate (O(1) Map)", color = StudioPalette.TextPrimary)
                                    Switch(
                                        checked = liveTranslate,
                                        onCheckedChange = {
                                            liveTranslate = it
                                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setLiveTranslate($it)")
                                        }
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Đi xuyên tường (No-Clip)", color = StudioPalette.TextPrimary)
                                    Switch(
                                        checked = noClip,
                                        onCheckedChange = {
                                            noClip = it
                                            evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setNoClip($it)")
                                        }
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Speed, contentDescription = null, tint = StudioPalette.StatusWarning, modifier = Modifier.size(18.dp))
                                    listOf(1, 2, 4).forEach { mult ->
                                        FilterChip(
                                            selected = speedMult == mult,
                                            onClick = {
                                                speedMult = mult
                                                evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setSpeed($mult)")
                                            },
                                            label = { Text("${mult}x") }
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                    Button(
                                        onClick = { evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.healParty()") },
                                        colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusSuccess),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Full HP", color = StudioPalette.CanvasDeep, maxLines = 1)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = goldInput,
                                        onValueChange = { goldInput = it },
                                        label = { Text("Gold") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(onClick = {
                                        val amt = goldInput.toLongOrNull() ?: 0L
                                        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setGold($amt)")
                                    }) {
                                        Text("Đặt Gold")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = varIdInput,
                                        onValueChange = { varIdInput = it },
                                        label = { Text("Var ID") },
                                        singleLine = true,
                                        modifier = Modifier.weight(0.7f)
                                    )
                                    OutlinedTextField(
                                        value = varValInput,
                                        onValueChange = { varValInput = it },
                                        label = { Text("Giá trị") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(onClick = {
                                        val vid = varIdInput.toIntOrNull() ?: 1
                                        val vval = varValInput.toIntOrNull() ?: 0
                                        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setVariable($vid, $vval)")
                                    }) {
                                        Text("Ghi")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = switchIdInput,
                                        onValueChange = { switchIdInput = it },
                                        label = { Text("Switch ID") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(checked = switchVal, onCheckedChange = { switchVal = it })
                                    Button(onClick = {
                                        val sid = switchIdInput.toIntOrNull() ?: 1
                                        evalJs("window.__GMS_MOD__ && window.__GMS_MOD__.setSwitch($sid, $switchVal)")
                                    }) {
                                        Text("Ghi")
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        webViewRef?.onResume()
        webViewRef?.resumeTimers()
        applyImmersiveFullscreen()
    }

    override fun onPause() {
        webViewRef?.onPause()
        webViewRef?.pauseTimers()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    override fun onDestroy() {
        webViewRef?.destroy()
        webViewRef = null
        server?.stop()
        server = null
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    companion object {
        private const val EXTRA_PROJECT_NAME = "project_name"
        private const val EXTRA_WORKSPACE_PATH = "workspace_path"
        private const val EXTRA_ENGINE = "engine"
        private const val EXTRA_LIVE_TRANSLATE = "live_translate"
        private const val EXTRA_MOD_OVERLAY = "mod_overlay"
        private const val EXTRA_GPU_ACCEL = "gpu_accel"
        private const val EXTRA_START_LANDSCAPE = "start_landscape"
        private const val EXTRA_SHOW_GAMEPAD = "show_gamepad"

        fun resolveEntryError(
            workspaceDir: File,
            engine: GameEngine,
            byoWoditorDir: File?
        ): String? {
            if (!workspaceDir.isDirectory) {
                return "Thư mục dự án không còn tồn tại trong bộ nhớ."
            }
            val hasBundledWebEntry = File(workspaceDir, "index.html").isFile ||
                File(workspaceDir, "public/index.html").isFile ||
                File(workspaceDir, "www/index.html").isFile ||
                File(workspaceDir, "assets/public/index.html").isFile ||
                File(workspaceDir, "assets/www/index.html").isFile ||
                File(workspaceDir, "assets/game/index.html").isFile ||
                File(workspaceDir, "assets/index.html").isFile
            if (hasBundledWebEntry) {
                return null
            }
            if (engine == GameEngine.WOLF_RPG) {
                return if (byoWoditorDir == null || !File(byoWoditorDir, "index.html").isFile) {
                    "Game WOLF RPG cần bạn nạp gói runtime Browser Woditor (ZIP có woditor.wasm & index.html) ở tab Chạy & Xuất trước khi khởi chạy."
                } else null
            }
            return "Dự án này là game Native (${engine.name.replace('_', ' ')}), không có index.html để chạy trên WebView. Hãy quay lại tab Chạy & Xuất và dùng nút Đóng gói APK hoặc Port PC → APK."
        }

        fun createIntent(
            context: Context,
            projectName: String,
            workspacePath: String,
            engine: GameEngine,
            liveTranslate: Boolean,
            modOverlay: Boolean,
            gpuAccel: Boolean,
            startLandscape: Boolean = true,
            showGamepad: Boolean = true
        ): Intent = Intent(context, GameRunnerActivity::class.java).apply {
            putExtra(EXTRA_PROJECT_NAME, projectName)
            putExtra(EXTRA_WORKSPACE_PATH, workspacePath)
            putExtra(EXTRA_ENGINE, engine.name)
            putExtra(EXTRA_LIVE_TRANSLATE, liveTranslate)
            putExtra(EXTRA_MOD_OVERLAY, modOverlay)
            putExtra(EXTRA_GPU_ACCEL, gpuAccel)
            putExtra(EXTRA_START_LANDSCAPE, startLandscape)
            putExtra(EXTRA_SHOW_GAMEPAD, showGamepad)
        }
    }
}

@Composable
private fun RunnerHudPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val accent = if (active) StudioPalette.AccentCyan else StudioPalette.TextSecondary
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = StudioPalette.SurfaceElevated.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, if (active) StudioPalette.AccentCyan else StudioPalette.BorderStrong.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = accent, modifier = Modifier.size(15.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = StudioPalette.TextPrimary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun MissingWebEntryState(
    projectName: String,
    reason: String,
    onClose: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioPalette.CanvasDeep)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = StudioPalette.SurfaceElevated,
            border = BorderStroke(1.dp, StudioPalette.BorderStrong)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Không thể chạy WebView • $projectName",
                    style = MaterialTheme.typography.titleMedium,
                    color = StudioPalette.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioPalette.TextSecondary
                )
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.AccentCyan)
                ) {
                    Text("Quay lại Studio", color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun VirtualGamepadOverlay(
    onKeyEvent: (androidKeyCode: Int, jsKey: String, jsKeyCode: Int, isDown: Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 14.dp)
    ) {
        // Bottom-left D-Pad
        Column(
            modifier = Modifier.align(Alignment.BottomStart),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            GamepadHoldKey("▲") { down -> onKeyEvent(KeyEvent.KEYCODE_DPAD_UP, "ArrowUp", 38, down) }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                GamepadHoldKey("◀") { down -> onKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, "ArrowLeft", 37, down) }
                Spacer(Modifier.size(44.dp))
                GamepadHoldKey("▶") { down -> onKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, "ArrowRight", 39, down) }
            }
            GamepadHoldKey("▼") { down -> onKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN, "ArrowDown", 40, down) }
        }

        // Bottom-right Action keys
        Row(
            modifier = Modifier.align(Alignment.BottomEnd),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GamepadHoldKey("SHIFT", widthDp = 56) { down ->
                onKeyEvent(KeyEvent.KEYCODE_SHIFT_LEFT, "Shift", 16, down)
            }
            GamepadHoldKey("ESC", widthDp = 52) { down ->
                onKeyEvent(KeyEvent.KEYCODE_ESCAPE, "Escape", 27, down)
            }
            GamepadHoldKey("OK", widthDp = 56, accent = StudioPalette.StatusSuccess) { down ->
                onKeyEvent(KeyEvent.KEYCODE_ENTER, "Enter", 13, down)
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun GamepadHoldKey(
    label: String,
    widthDp: Int = 46,
    accent: Color = StudioPalette.AccentCyan,
    onStateChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .size(width = widthDp.dp, height = 46.dp)
            .pointerInteropFilter { ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        if (!pressed) {
                            pressed = true
                            onStateChange(true)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (pressed) {
                            pressed = false
                            onStateChange(false)
                        }
                        true
                    }
                    else -> false
                }
            },
        shape = RoundedCornerShape(12.dp),
        color = if (pressed) accent.copy(alpha = 0.42f) else StudioPalette.SurfaceElevated.copy(alpha = 0.48f),
        border = BorderStroke(1.dp, accent.copy(alpha = if (pressed) 0.95f else 0.55f))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}
