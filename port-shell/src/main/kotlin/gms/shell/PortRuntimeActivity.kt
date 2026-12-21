package gms.shell

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.AssetManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.ServerSocket

/**
 * Ultra-lightweight standalone Android WebView + WASM game runtime shell (~250 KB DEX, zero Material/Compose bloat).
 * Serves bundled PC game assets (`assets/game/`) over local loopback `NanoHTTPD` with full MIME/WASM support,
 * optional NW.js PC API compatibility shim, persistent saves, and toggleable translucent touch gamepad.
 */
class PortRuntimeActivity : Activity() {

    private var server: AssetPortHttpServer? = null
    private var webView: WebView? = null
    private var gamepadOverlay: View? = null
    private var gamepadVisible: Boolean = true

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        val config = loadPortConfig()
        when (config.optString("orientation", "landscape").lowercase()) {
            "portrait" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            "sensor" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            else -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        val entryHtml = config.optString("entryHtml", "index.html").trimStart('/')
        val enableNwShim = config.optBoolean("enableNwShim", true)
        gamepadVisible = config.optBoolean("showGamepad", true)

        val port = findFreePort()
        val savesDir = File(filesDir, "saves").apply { mkdirs() }
        val httpServer = AssetPortHttpServer(
            port = port,
            assets = assets,
            savesDir = savesDir,
            enableNwShim = enableNwShim
        )
        httpServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        server = httpServer

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        val wv = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
            }
        }
        webView = wv
        root.addView(
            wv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val pad = buildVirtualGamepad(wv)
        pad.visibility = if (gamepadVisible) View.VISIBLE else View.GONE
        gamepadOverlay = pad
        root.addView(
            pad,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Small translucent toggle pill at top-right to hide/show touch gamepad anytime
        val toggleBtn = makeControlButton("PAD", 0x66161B26, 11f) {
            gamepadVisible = !gamepadVisible
            gamepadOverlay?.visibility = if (gamepadVisible) View.VISIBLE else View.GONE
        }
        root.addView(
            toggleBtn,
            FrameLayout.LayoutParams(dp(50), dp(30), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(8)
                marginEnd = dp(8)
            }
        )

        setContentView(root)
        wv.loadUrl("http://127.0.0.1:$port/$entryHtml")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        server?.stop()
        server = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    private fun loadPortConfig(): JSONObject = runCatching {
        val text = assets.open("gms_port_config.json").bufferedReader().use { it.readText() }
        JSONObject(text)
    }.getOrDefault(JSONObject())

    private fun findFreePort(): Int = runCatching {
        ServerSocket(0).use { it.localPort }
    }.getOrDefault(18765)

    private fun buildVirtualGamepad(targetWebView: WebView): View {
        val container = FrameLayout(this)

        // Left D-Pad
        val dpad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        dpad.addView(makeKeyHoldButton("▲", KeyEvent.KEYCODE_DPAD_UP, "ArrowUp", 38, targetWebView))
        val midRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        midRow.addView(makeKeyHoldButton("◀", KeyEvent.KEYCODE_DPAD_LEFT, "ArrowLeft", 37, targetWebView))
        midRow.addView(View(this), LinearLayout.LayoutParams(dp(44), dp(44)))
        midRow.addView(makeKeyHoldButton("▶", KeyEvent.KEYCODE_DPAD_RIGHT, "ArrowRight", 39, targetWebView))
        dpad.addView(midRow)
        dpad.addView(makeKeyHoldButton("▼", KeyEvent.KEYCODE_DPAD_DOWN, "ArrowDown", 40, targetWebView))

        container.addView(
            dpad,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                marginStart = dp(18)
                bottomMargin = dp(18)
            }
        )

        // Right Action buttons (OK / Cancel / Shift)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(makeKeyHoldButton("SHIFT", KeyEvent.KEYCODE_SHIFT_LEFT, "Shift", 16, targetWebView))
        actions.addView(View(this), LinearLayout.LayoutParams(dp(10), dp(1)))
        actions.addView(makeKeyHoldButton("ESC", KeyEvent.KEYCODE_ESCAPE, "Escape", 27, targetWebView))
        actions.addView(View(this), LinearLayout.LayoutParams(dp(10), dp(1)))
        actions.addView(makeKeyHoldButton("OK", KeyEvent.KEYCODE_ENTER, "Enter", 13, targetWebView))

        container.addView(
            actions,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                marginEnd = dp(18)
                bottomMargin = dp(24)
            }
        )

        return container
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeKeyHoldButton(
        label: String,
        androidKeyCode: Int,
        jsKey: String,
        jsKeyCode: Int,
        targetWebView: WebView
    ): View {
        val btn = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0x55121826)
                setStroke(dp(1), 0x8838BDF8.toInt())
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
        }
        btn.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.alpha = 0.6f
                    dispatchVirtualKey(targetWebView, androidKeyCode, jsKey, jsKeyCode, isDown = true)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1.0f
                    dispatchVirtualKey(targetWebView, androidKeyCode, jsKey, jsKeyCode, isDown = false)
                    true
                }
                else -> false
            }
        }
        return btn
    }

    private fun makeControlButton(label: String, bgColor: Int, textSp: Float, onClick: () -> Unit): View =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = textSp
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(bgColor)
                setStroke(dp(1), 0x8894A3B8.toInt())
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { onClick() }
        }

    private fun dispatchVirtualKey(
        targetWebView: WebView,
        androidKeyCode: Int,
        jsKey: String,
        jsKeyCode: Int,
        isDown: Boolean
    ) {
        val action = if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        targetWebView.dispatchKeyEvent(KeyEvent(action, androidKeyCode))
        val eventName = if (isDown) "keydown" else "keyup"
        val js = """
            (function(){
              var ev = new KeyboardEvent('$eventName', {key:'$jsKey', code:'$jsKey', keyCode:$jsKeyCode, which:$jsKeyCode, bubbles:true});
              Object.defineProperty(ev, 'keyCode', {get:function(){return $jsKeyCode;}});
              Object.defineProperty(ev, 'which', {get:function(){return $jsKeyCode;}});
              window.dispatchEvent(ev);
              document.dispatchEvent(ev);
            })();
        """.trimIndent()
        targetWebView.evaluateJavascript(js, null)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private class AssetPortHttpServer(
    port: Int,
    private val assets: AssetManager,
    private val savesDir: File,
    private val enableNwShim: Boolean
) : NanoHTTPD("127.0.0.1", port) {

    override fun serve(session: IHTTPSession): Response {
        val rawPath = session.uri.trimStart('/').ifBlank { "index.html" }
        val cleanPath = rawPath.substringBefore('?').replace("..", "")

        if (cleanPath == "__gms/nw-shim.js") {
            return newFixedLengthResponse(Response.Status.OK, "application/javascript; charset=utf-8", NW_SHIM_JS)
        }

        if (cleanPath.startsWith("__gms/saves/")) {
            val saveName = cleanPath.removePrefix("__gms/saves/").replace('/', '_')
            val target = File(savesDir, saveName)
            return if (session.method == Method.POST || session.method == Method.PUT) {
                val body = HashMap<String, String>()
                runCatching { session.parseBody(body) }
                val content = body["postData"] ?: ""
                target.writeText(content, Charsets.UTF_8)
                newFixedLengthResponse(Response.Status.OK, "application/json", """{"ok":true}""")
            } else if (target.isFile) {
                newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", target.readText(Charsets.UTF_8))
            } else {
                newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
            }
        }

        val assetPath = "game/$cleanPath"
        var stream: InputStream? = runCatching { assets.open(assetPath) }.getOrNull()
        if (stream == null) {
            val altPath = when {
                cleanPath.endsWith(".rpgmvm", ignoreCase = true) -> cleanPath.dropLast(7) + ".rpgmvo"
                cleanPath.endsWith(".rpgmvo", ignoreCase = true) -> cleanPath.dropLast(7) + ".rpgmvm"
                cleanPath.endsWith(".m4a", ignoreCase = true) -> cleanPath.dropLast(4) + ".ogg"
                cleanPath.endsWith(".ogg", ignoreCase = true) -> cleanPath.dropLast(4) + ".m4a"
                else -> null
            }
            if (altPath != null) {
                stream = runCatching { assets.open("game/$altPath") }.getOrNull()
            }
        }
        if (stream == null) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Asset not found: $cleanPath")
        }

        val mime = guessMimeType(cleanPath)
        if (enableNwShim && cleanPath.endsWith(".html", ignoreCase = true)) {
            val html = stream.bufferedReader().use { it.readText() }
            val shimTag = """<script src="/__gms/nw-shim.js"></script>"""
            val injected = when {
                html.contains("<head>", ignoreCase = true) ->
                    html.replaceFirst(Regex("<head>", RegexOption.IGNORE_CASE), "<head>\n$shimTag")
                else -> "$shimTag\n$html"
            }
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", injected).apply {
                addHeader("Cross-Origin-Opener-Policy", "same-origin")
                addHeader("Cross-Origin-Embedder-Policy", "require-corp")
            }
        }

        val bytes = stream.use { it.readBytes() }
        return newFixedLengthResponse(
            Response.Status.OK,
            mime,
            ByteArrayInputStream(bytes),
            bytes.size.toLong()
        ).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Cross-Origin-Resource-Policy", "cross-origin")
        }
    }

    private fun guessMimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "js", "mjs" -> "application/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "wasm" -> "application/wasm"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "ogg" -> "audio/ogg"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }

    companion object {
        private val NW_SHIM_JS = """
            (function(){
              if (typeof HTMLCanvasElement !== 'undefined' && HTMLCanvasElement.prototype) {
                var origGetCtx = HTMLCanvasElement.prototype.getContext;
                if (origGetCtx && !origGetCtx.__gmsOpt) {
                  var wrappedCtx = function(type, attrs) {
                    if (type === '2d') {
                      var next = attrs ? Object.assign({}, attrs, { willReadFrequently: true }) : { willReadFrequently: true };
                      return origGetCtx.call(this, type, next);
                    }
                    return origGetCtx.call(this, type, attrs);
                  };
                  wrappedCtx.__gmsOpt = true;
                  HTMLCanvasElement.prototype.getContext = wrappedCtx;
                }
              }
              if (typeof window.nw === 'undefined') {
                var noopWin = {
                  show: function(){}, hide: function(){}, close: function(){},
                  enterFullscreen: function(){}, leaveFullscreen: function(){},
                  toggleFullscreen: function(){}, resizeTo: function(){}, moveTo: function(){},
                  on: function(){}, once: function(){}, off: function(){},
                  removeListener: function(){}, removeAllListeners: function(){},
                  setResizable: function(){}, title: document.title || ''
                };
                window.nw = { Window: { get: function(){ return noopWin; } }, App: { argv: [], dataPath: '/saves', quit: function(){} } };
              }
              if (typeof window.process === 'undefined') {
                window.process = {
                  platform: 'android',
                  versions: { node: '16.0.0', nw: '0.48.0' },
                  env: {},
                  argv: [],
                  cwd: function(){ return '/game/www'; },
                  mainModule: { filename: '/game/www/index.html' }
                };
              } else if (!window.process.mainModule) {
                window.process.mainModule = { filename: '/game/www/index.html' };
              }
              if (typeof window.require === 'undefined') {
                var pathMod = {
                  sep: '/',
                  join: function(){ return Array.prototype.slice.call(arguments).filter(function(s){ return s != null && String(s).length > 0; }).join('/').replace(/\/+/g, '/'); },
                  resolve: function(){ return pathMod.join.apply(null, arguments); },
                  normalize: function(p){ return String(p || '').replace(/\\/g, '/').replace(/\/+/g, '/'); },
                  dirname: function(p){ var s = String(p || '').replace(/\\/g, '/'); var i = s.lastIndexOf('/'); return i > 0 ? s.slice(0, i) : '/'; },
                  basename: function(p){ var s = String(p || '').replace(/\\/g, '/'); var i = s.lastIndexOf('/'); return i >= 0 ? s.slice(i + 1) : s; },
                  extname: function(p){ var b = pathMod.basename(p); var i = b.lastIndexOf('.'); return i > 0 ? b.slice(i) : ''; }
                };
                var fsMod = {
                  existsSync: function(){ return false; },
                  readdirSync: function(){ return []; },
                  statSync: function(){ var e = new Error('ENOENT'); e.code = 'ENOENT'; throw e; },
                  mkdirSync: function(){},
                  readFileSync: function(){ return ''; },
                  writeFileSync: function(){},
                  appendFileSync: function(){},
                  unlinkSync: function(){}
                };
                window.require = function(mod) {
                  if (mod === 'nw.gui') return window.nw;
                  if (mod === 'os') return { platform: function(){ return 'android'; }, homedir: function(){ return '/'; }, tmpdir: function(){ return '/tmp'; } };
                  if (mod === 'path') return pathMod;
                  if (mod === 'fs') return fsMod;
                  return {};
                };
              }
              function patchStorageMode() {
                if (typeof StorageManager !== 'undefined' && !StorageManager.__gmsPortPatched) {
                  StorageManager.__gmsPortPatched = true;
                  StorageManager.isLocalMode = function(){ return false; };
                }
                if (typeof AudioManager !== 'undefined' && !AudioManager.__gmsPortAudioPatched) {
                  AudioManager.__gmsPortAudioPatched = true;
                  AudioManager.audioFileExt = function() {
                    if (typeof WebAudio !== 'undefined' && WebAudio.canPlayOgg && WebAudio.canPlayOgg()) return '.ogg';
                    return '.m4a';
                  };
                  AudioManager.shouldUseHtml5Audio = function(){ return false; };
                }
              }
              document.addEventListener('DOMContentLoaded', patchStorageMode);
              window.addEventListener('load', patchStorageMode);
            })();
        """.trimIndent()
    }
}
