package com.gamemodstudio.feature.runner

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
 * - Viewport auto-fit & 1-tap Landscape/Portrait switch
 * - O(1) MTool Pro Live Hook + 5-Tab Live Mod Sheet (Quick / Variables / Switches / Items & Party / Map & Pad)
 * - Multi-touch 4-Layout Virtual Gamepad (Analog Stick / Continuous Slide D-Pad / Compact RPG / Hidden)
 *   with Quick Pad Switcher strip, Auto-Dash lock, Haptics, Opacity & Scale persistence
 * - Safe lifecycle pause/resume & Back-button handling
 */
class GameRunnerActivity : ComponentActivity() {

    private var server: LocalGameHttpServer? = null
    private var webViewRef: WebView? = null
    private var openSheetCallback: (() -> Unit)? = null
    private var releaseAutoDashCallback: (() -> Unit)? = null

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

        val savedPadConfig = GamepadPreferencesStore.load(this)
        val initialPadConfig = if (!initialGamepad) {
            savedPadConfig.copy(layout = GamepadLayoutMode.HIDDEN)
        } else if (savedPadConfig.layout == GamepadLayoutMode.HIDDEN) {
            savedPadConfig.copy(layout = GamepadLayoutMode.ANALOG_STICK)
        } else {
            savedPadConfig
        }

        val workspaceDir = File(workspacePath)
        val manualTransFile = File(workspaceDir, "ManualTransFile.json")
        val byoRuntimeDir = ByoWoditorRuntimeManager(File(filesDir, "runtimes")).resolveServeRoot()

        val missingEntryError = resolveEntryError(workspaceDir, engine, byoRuntimeDir)
        val isRpgWeb = isRpgMakerWebWorkspace(workspaceDir, engine)
        val wolfMetaJson = if (missingEntryError == null && !isRpgWeb) {
            WolfSysVarMetadataReader.extractJson(workspaceDir)
        } else {
            """{"vectorSizes":[],"moneyVarIndex":-1,"vars":[]}"""
        }
        val wasmBridgeBootstrapJs = if (!isRpgWeb) {
            MToolWasmBridgeScript.generate() + "\nif (window.__GMS_MOD__ && window.__GMS_MOD__.setWolfMeta) { window.__GMS_MOD__.setWolfMeta($wolfMetaJson); }"
        } else {
            null
        }
        var launchUrl: String? = null
        if (missingEntryError == null) {
            val preferredPort = LocalGameHttpServer.deterministicPortFor(workspaceDir)
            val httpServer = runCatching {
                LocalGameHttpServer(
                    gameRootDir = workspaceDir,
                    translationsJsonProvider = {
                        if (manualTransFile.isFile) manualTransFile.readText(Charsets.UTF_8) else "{}"
                    },
                    wolfMetaJsonProvider = { wolfMetaJson },
                    runtimeOverlayDir = if (engine == GameEngine.WOLF_RPG) byoRuntimeDir else null,
                    enableHookInjection = isRpgWeb,
                    initialLiveTranslate = initialLiveTranslate,
                    port = preferredPort
                ).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            }.getOrElse {
                LocalGameHttpServer(
                    gameRootDir = workspaceDir,
                    translationsJsonProvider = {
                        if (manualTransFile.isFile) manualTransFile.readText(Charsets.UTF_8) else "{}"
                    },
                    wolfMetaJsonProvider = { wolfMetaJson },
                    runtimeOverlayDir = if (engine == GameEngine.WOLF_RPG) byoRuntimeDir else null,
                    enableHookInjection = isRpgWeb,
                    initialLiveTranslate = initialLiveTranslate,
                    port = 0
                ).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            }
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
                var initialSheetTab by remember { mutableStateOf(MToolSheetTab.QUICK) }
                var showPadQuickStrip by remember { mutableStateOf(false) }
                var isEditingPadPositions by remember { mutableStateOf(false) }
                var gamepadConfig by remember { mutableStateOf(initialPadConfig) }
                var autoDashLocked by remember { mutableStateOf(false) }
                var isLandscape by remember { mutableStateOf(startLandscape) }
                var loadProgress by remember { mutableIntStateOf(0) }
                var capabilities by remember {
                    mutableStateOf(MToolCapabilities(liveTranslate = initialLiveTranslate))
                }

                fun evalJs(script: String, onResult: (String?) -> Unit = {}) {
                    val wv = webViewRef ?: run {
                        onResult(null)
                        return
                    }
                    wv.evaluateJavascript(script) { value -> onResult(value) }
                }

                fun refreshCapabilities() {
                    if (wasmBridgeBootstrapJs != null) {
                        evalJs(
                            """
                            (function(){
                              if (!window.__GMS_MOD__) {
                                $wasmBridgeBootstrapJs
                              }
                              return window.__GMS_MOD__ ? window.__GMS_MOD__.getCapabilities() : null;
                            })();
                            """.trimIndent()
                        ) { raw ->
                            capabilities = MToolLiveCodec.parseCapabilities(raw)
                        }
                    } else {
                        evalJs("window.__GMS_MOD__ ? window.__GMS_MOD__.getCapabilities() : null") { raw ->
                            capabilities = MToolLiveCodec.parseCapabilities(raw)
                        }
                    }
                }

                fun sendVirtualKey(key: GamepadKey, isDown: Boolean) {
                    val wv = webViewRef ?: return
                    val action = if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                    wv.dispatchKeyEvent(KeyEvent(action, key.androidKeyCode))
                    val evName = if (isDown) "keydown" else "keyup"
                    evalJs(
                        """
                        (function(){
                          if (window.__GMS_MOD__ && window.__GMS_MOD__.dispatchVirtualKey) {
                            window.__GMS_MOD__.dispatchVirtualKey('${key.jsKey}','${key.jsCode}',${key.jsKeyCode},'${key.rpgInputName}',$isDown);
                            return;
                          }
                          var ev = new KeyboardEvent('$evName', {key:'${key.jsKey}', code:'${key.jsCode}', keyCode:${key.jsKeyCode}, which:${key.jsKeyCode}, bubbles:true, cancelable:true});
                          try { Object.defineProperty(ev, 'keyCode', {get:function(){return ${key.jsKeyCode};}}); Object.defineProperty(ev, 'which', {get:function(){return ${key.jsKeyCode};}}); } catch(_) {}
                          window.dispatchEvent(ev);
                          document.dispatchEvent(ev);
                          var c = document.querySelector('canvas');
                          if (c) c.dispatchEvent(ev);
                        })();
                        """.trimIndent()
                    )
                }

                fun updatePadConfig(next: GamepadConfig) {
                    val clean = next.sanitized()
                    gamepadConfig = clean
                    GamepadPreferencesStore.save(this@GameRunnerActivity, clean)
                    if (clean.layout == GamepadLayoutMode.HIDDEN && autoDashLocked) {
                        autoDashLocked = false
                        sendVirtualKey(GamepadKey.SHIFT, false)
                    }
                }

                openSheetCallback = {
                    if (!showModSheet) {
                        initialSheetTab = MToolSheetTab.QUICK
                        refreshCapabilities()
                    }
                    showModSheet = !showModSheet
                }

                releaseAutoDashCallback = {
                    if (autoDashLocked) {
                        autoDashLocked = false
                        sendVirtualKey(GamepadKey.SHIFT, false)
                    }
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
                                    // Critical in Jetpack Compose AndroidView: without explicit MATCH_PARENT
                                    // LayoutParams, Chromium treats WebView as WRAP_CONTENT and collapses CSS
                                    // 100vh / 100dvh to 0px (hiding Browser Woditor / HTML5 game canvases!).
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    setBackgroundColor(android.graphics.Color.BLACK)
                                    // Keep WebView renderer process at top foreground priority on Android 12-14 OEMs (ColorOS/Realme)
                                    setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                    // Keep default LAYER_TYPE_NONE (Activity already has android:hardwareAccelerated="true");
                                    // forcing LAYER_TYPE_HARDWARE breaks WebGL2 canvas compositing (black screen) on Android 12-14.
                                    if (!useHardwareAccel) {
                                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                                    }
                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        databaseEnabled = true
                                        mediaPlaybackRequiresUserGesture = false
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        setSupportZoom(false)
                                        builtInZoomControls = false
                                        displayZoomControls = false
                                        allowFileAccess = true
                                        allowContentAccess = true
                                        cacheMode = WebSettings.LOAD_DEFAULT
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            loadProgress = newProgress
                                            if (newProgress == 100) {
                                                refreshCapabilities()
                                            }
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

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            super.onPageFinished(view, url)
                                            // Defensive guard if any OEM WebView still reports 0px on 100dvh containers
                                            view?.evaluateJavascript(
                                                """
                                                (function(){
                                                  var c = document.getElementById('container');
                                                  if (c && c.getBoundingClientRect().height < 10 && window.innerHeight > 50) {
                                                    c.style.height = window.innerHeight + 'px';
                                                    var m = document.getElementById('screen-holder-main');
                                                    if (m) m.style.height = window.innerHeight + 'px';
                                                    if (typeof adjustGameUI === 'function') adjustGameUI();
                                                  }
                                                })();
                                                """.trimIndent(),
                                                null
                                            )
                                        }
                                    }
                                    // Ensure global Blink timers & WebView instance are active before loading
                                    // (prevents second-launch freeze at readyState="loading").
                                    resumeTimers()
                                    onResume()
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

                        if (!showModSheet) {
                            VirtualGamepadOverlay(
                                config = gamepadConfig,
                                autoDashLocked = autoDashLocked,
                                isEditingPositions = isEditingPadPositions,
                                onUpdateConfig = { updatePadConfig(it) },
                                onFinishEditingPositions = {
                                    isEditingPadPositions = false
                                    applyImmersiveFullscreen()
                                },
                                onToggleAutoDash = {
                                    autoDashLocked = !autoDashLocked
                                    sendVirtualKey(GamepadKey.SHIFT, autoDashLocked)
                                },
                                onKeyChange = { key, isDown ->
                                    sendVirtualKey(key, isDown)
                                }
                            )
                        }

                        // Compact translucent top-right HUD pills + 1-tap Pad Style Strip
                        if (!isEditingPadPositions) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .statusBarsPadding()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RunnerHudPill(
                                    icon = Icons.Rounded.SportsEsports,
                                    label = when (gamepadConfig.layout) {
                                        GamepadLayoutMode.ANALOG_STICK -> "Analog"
                                        GamepadLayoutMode.SLIDE_DPAD -> "D-Pad"
                                        GamepadLayoutMode.COMPACT_RPG -> "Gọn"
                                        GamepadLayoutMode.HIDDEN -> "PAD: Tắt"
                                    },
                                    active = gamepadConfig.layout != GamepadLayoutMode.HIDDEN || showPadQuickStrip,
                                    onClick = { showPadQuickStrip = !showPadQuickStrip }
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
                                        onClick = {
                                            showPadQuickStrip = false
                                            initialSheetTab = MToolSheetTab.QUICK
                                            refreshCapabilities()
                                            showModSheet = true
                                        }
                                    )
                                }
                            }

                            if (showPadQuickStrip) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = StudioPalette.SurfaceElevated.copy(alpha = 0.90f),
                                    border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.65f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        listOf(
                                            GamepadLayoutMode.ANALOG_STICK to "Analog",
                                            GamepadLayoutMode.SLIDE_DPAD to "D-Pad",
                                            GamepadLayoutMode.COMPACT_RPG to "Gọn",
                                            GamepadLayoutMode.HIDDEN to "Ẩn"
                                        ).forEach { (mode, shortLabel) ->
                                            val active = gamepadConfig.layout == mode
                                            Surface(
                                                onClick = {
                                                    updatePadConfig(gamepadConfig.copy(layout = mode))
                                                    showPadQuickStrip = false
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (active) StudioPalette.AccentCyan else Color.Transparent
                                            ) {
                                                Text(
                                                    text = shortLabel,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (active) StudioPalette.CanvasDeep else StudioPalette.TextPrimary,
                                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                                )
                                            }
                                        }
                                        Surface(
                                            onClick = {
                                                showPadQuickStrip = false
                                                if (gamepadConfig.layout == GamepadLayoutMode.HIDDEN) {
                                                    updatePadConfig(gamepadConfig.copy(layout = GamepadLayoutMode.ANALOG_STICK))
                                                }
                                                isEditingPadPositions = true
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            color = StudioPalette.SurfaceCard
                                        ) {
                                            Text(
                                                text = "Vị trí",
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = StudioPalette.StatusSuccess,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        Surface(
                                            onClick = {
                                                showPadQuickStrip = false
                                                initialSheetTab = MToolSheetTab.MAP_PAD
                                                refreshCapabilities()
                                                showModSheet = true
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            color = StudioPalette.SurfaceCard
                                        ) {
                                            Text(
                                                text = "Cỡ/Mờ",
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = StudioPalette.StatusWarning,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        }
                    }

                    if (showModSheet) {
                        MToolLiveSheet(
                            projectName = projectName,
                            initialTab = initialSheetTab,
                            capabilities = capabilities,
                            gamepadConfig = gamepadConfig,
                            onUpdateGamepadConfig = { updatePadConfig(it) },
                            onStartEditPadPositions = {
                                if (gamepadConfig.layout == GamepadLayoutMode.HIDDEN) {
                                    updatePadConfig(gamepadConfig.copy(layout = GamepadLayoutMode.ANALOG_STICK))
                                }
                                isEditingPadPositions = true
                            },
                            evalJs = { js, cb -> evalJs(js, cb) },
                            onRefreshCapabilities = { refreshCapabilities() },
                            onTapQuickKey = { key ->
                                sendVirtualKey(key, true)
                                sendVirtualKey(key, false)
                            },
                            onReloadWebView = { webViewRef?.reload() },
                            onExitRunner = { finish() },
                            onDismiss = {
                                showModSheet = false
                                applyImmersiveFullscreen()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        webViewRef?.resumeTimers()
        webViewRef?.onResume()
        applyImmersiveFullscreen()
    }

    override fun onPause() {
        releaseAutoDashCallback?.invoke()
        // Never call WebView.pauseTimers() here: pauseTimers() is process-global across all WebViews
        // and freezes subsequent GameRunnerActivity launches at readyState="loading"!
        webViewRef?.onPause()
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

        fun isRpgMakerWebWorkspace(workspaceDir: File, engine: GameEngine): Boolean {
            if (engine == GameEngine.RPG_MAKER_MV || engine == GameEngine.RPG_MAKER_MZ) return true
            if (engine == GameEngine.WOLF_RPG) return false
            val systemCandidates = listOf(
                "data/System.json",
                "www/data/System.json",
                "public/data/System.json",
                "assets/www/data/System.json",
                "assets/public/data/System.json",
                "assets/game/data/System.json",
                "assets/data/System.json"
            )
            return systemCandidates.any { File(workspaceDir, it).isFile }
        }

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
