package com.gamemodstudio.feature.runner

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.ui.theme.GameModStudioTheme
import com.gamemodstudio.core.ui.theme.StudioPalette
import fi.iki.elonen.NanoHTTPD
import java.io.File

/**
 * Hardware-accelerated WebView runner activity with O(1) MTool Live Translate hook
 * and an on-demand Haze Floating Mod Menu.
 */
class GameRunnerActivity : ComponentActivity() {

    private var server: LocalGameHttpServer? = null
    private var webViewRef: WebView? = null

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val projectName = intent.getStringExtra(EXTRA_PROJECT_NAME) ?: "GameModStudio Runner"
        val workspacePath = intent.getStringExtra(EXTRA_WORKSPACE_PATH) ?: ""
        val engineName = intent.getStringExtra(EXTRA_ENGINE) ?: GameEngine.RPG_MAKER_MZ.name
        val engine = runCatching { GameEngine.valueOf(engineName) }.getOrDefault(GameEngine.RPG_MAKER_MZ)
        val initialLiveTranslate = intent.getBooleanExtra(EXTRA_LIVE_TRANSLATE, true)
        val showModButton = intent.getBooleanExtra(EXTRA_MOD_OVERLAY, true)
        val useHardwareAccel = intent.getBooleanExtra(EXTRA_GPU_ACCEL, true)

        val workspaceDir = File(workspacePath)
        val manualTransFile = File(workspaceDir, "ManualTransFile.json")
        val byoRuntimeDir = ByoWoditorRuntimeManager(File(filesDir, "runtimes")).resolveServeRoot()

        val httpServer = LocalGameHttpServer(
            gameRootDir = workspaceDir,
            translationsJsonProvider = {
                if (manualTransFile.isFile) manualTransFile.readText(Charsets.UTF_8) else "{}"
            },
            runtimeOverlayDir = if (engine == GameEngine.WOLF_RPG) byoRuntimeDir else null,
            enableHookInjection = engine == GameEngine.RPG_MAKER_MV || engine == GameEngine.RPG_MAKER_MZ,
            initialLiveTranslate = initialLiveTranslate
        )
        httpServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        server = httpServer
        val launchUrl = "${httpServer.baseUrl()}/index.html"

        setContent {
            GameModStudioTheme {
                var showModSheet by remember { mutableStateOf(false) }
                var liveTranslate by remember { mutableStateOf(initialLiveTranslate) }
                var speedMult by remember { mutableIntStateOf(1) }
                var noClip by remember { mutableStateOf(false) }
                var goldInput by remember { mutableStateOf("99999") }
                var varIdInput by remember { mutableStateOf("1") }
                var varValInput by remember { mutableStateOf("100") }
                var switchIdInput by remember { mutableStateOf("1") }
                var switchVal by remember { mutableStateOf(true) }

                fun evalJs(script: String) {
                    webViewRef?.evaluateJavascript(script, null)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                if (useHardwareAccel) {
                                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                                }
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    mediaPlaybackRequiresUserGesture = false
                                    setSupportZoom(false)
                                    allowFileAccess = false
                                }
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean = false
                                }
                                loadUrl(launchUrl)
                                webViewRef = this
                            }
                        }
                    )

                    if (showModButton) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .statusBarsPadding()
                                .padding(12.dp)
                                .clip(CircleShape)
                                .clickable { showModSheet = true },
                            shape = CircleShape,
                            shadowElevation = 8.dp,
                            color = StudioPalette.SurfaceElevated.copy(alpha = 0.92f),
                            border = BorderStroke(1.dp, StudioPalette.AccentCyan.copy(alpha = 0.8f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = "MTool Mod Menu",
                                    tint = StudioPalette.AccentCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "MTool",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StudioPalette.TextPrimary
                                )
                            }
                        }
                    }

                    if (showModSheet) {
                        ModalBottomSheet(
                            onDismissRequest = { showModSheet = false },
                            containerColor = StudioPalette.SurfaceElevated
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "MTool Live Mod • $projectName",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = StudioPalette.TextPrimary
                                    )
                                    OutlinedButton(onClick = { finish() }) {
                                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Thoát Game")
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
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Speed, contentDescription = null, tint = StudioPalette.StatusWarning)
                                    Text("Tốc độ:", color = StudioPalette.TextSecondary)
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
                                        colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusSuccess)
                                    ) {
                                        Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Full HP/MP")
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
                                        Text("Ghi Var")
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
                                        Text("Ghi Switch")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        webViewRef?.destroy()
        webViewRef = null
        server?.stop()
        server = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_PROJECT_NAME = "project_name"
        private const val EXTRA_WORKSPACE_PATH = "workspace_path"
        private const val EXTRA_ENGINE = "engine"
        private const val EXTRA_LIVE_TRANSLATE = "live_translate"
        private const val EXTRA_MOD_OVERLAY = "mod_overlay"
        private const val EXTRA_GPU_ACCEL = "gpu_accel"

        fun createIntent(
            context: Context,
            projectName: String,
            workspacePath: String,
            engine: GameEngine,
            liveTranslate: Boolean,
            modOverlay: Boolean,
            gpuAccel: Boolean
        ): Intent = Intent(context, GameRunnerActivity::class.java).apply {
            putExtra(EXTRA_PROJECT_NAME, projectName)
            putExtra(EXTRA_WORKSPACE_PATH, workspacePath)
            putExtra(EXTRA_ENGINE, engine.name)
            putExtra(EXTRA_LIVE_TRANSLATE, liveTranslate)
            putExtra(EXTRA_MOD_OVERLAY, modOverlay)
            putExtra(EXTRA_GPU_ACCEL, gpuAccel)
        }
    }
}
