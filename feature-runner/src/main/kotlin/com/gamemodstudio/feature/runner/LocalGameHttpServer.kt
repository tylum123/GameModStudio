package com.gamemodstudio.feature.runner

import com.gamemodstudio.core.model.GameEngine
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.util.Locale

/**
 * High-speed local HTTP server serving unpacked PC game workspaces (RPG Maker MV/MZ
 * or BYO Browser Woditor) over `127.0.0.1:<ephemeralPort>` to a hardware-accelerated WebView.
 */
class LocalGameHttpServer(
    private val gameRootDir: File,
    private val translationsJsonProvider: () -> String = { "{}" },
    private val savesDir: File = File(gameRootDir, "gms_saves"),
    private val runtimeOverlayDir: File? = null,
    private val enableHookInjection: Boolean = true,
    private val initialLiveTranslate: Boolean = true
) : NanoHTTPD("127.0.0.1", 0) {

    fun baseUrl(): String = "http://127.0.0.1:$listeningPort"

    override fun serve(session: IHTTPSession): Response {
        val rawUri = session.uri ?: "/"
        val cleanUri = rawUri.substringBefore('?').trimStart('/')

        return when {
            cleanUri == "__gms/hook.js" -> {
                newFixedLengthResponse(
                    Response.Status.OK,
                    "application/javascript; charset=utf-8",
                    MToolLiveHookScript.generate(initialLiveTranslate = initialLiveTranslate)
                )
            }

            cleanUri == "__gms/translations.json" -> {
                newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json; charset=utf-8",
                    translationsJsonProvider()
                )
            }

            cleanUri.startsWith("__gms/saves/") -> handleSaveEndpoint(session, cleanUri)

            else -> serveGameAsset(cleanUri)
        }
    }

    private fun handleSaveEndpoint(session: IHTTPSession, cleanUri: String): Response {
        val slotName = cleanUri.removePrefix("__gms/saves/")
            .replace(Regex("""[^A-Za-z0-9_.-]"""), "_")
            .ifBlank { "slot0" }
        savesDir.mkdirs()
        val saveFile = File(savesDir, "$slotName.save")

        return when (session.method) {
            Method.POST, Method.PUT -> {
                val bodyMap = HashMap<String, String>()
                runCatching { session.parseBody(bodyMap) }
                val payload = bodyMap["postData"].orEmpty()
                saveFile.writeText(payload, Charsets.UTF_8)
                newFixedLengthResponse(Response.Status.OK, "application/json", """{"ok":true}""")
            }
            Method.GET -> {
                if (saveFile.isFile) {
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "text/plain; charset=utf-8",
                        saveFile.readText(Charsets.UTF_8)
                    )
                } else {
                    newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
                }
            }
            else -> newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "Method not allowed")
        }
    }

    private fun serveGameAsset(cleanUri: String): Response {
        val relPath = if (cleanUri.isBlank()) "index.html" else cleanUri
        val target = resolveSafeFile(relPath)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404 Not Found: $relPath")

        if (enableHookInjection && relPath.equals("index.html", ignoreCase = true)) {
            val html = target.readText(Charsets.UTF_8)
            val hookTag = """<script src="/__gms/hook.js"></script>"""
            val injected = when {
                html.contains("</head>", ignoreCase = true) ->
                    html.replaceFirst("</head>", "$hookTag\n</head>", ignoreCase = true)
                html.contains("<body>", ignoreCase = true) ->
                    html.replaceFirst("<body>", "<body>\n$hookTag", ignoreCase = true)
                else -> "$hookTag\n$html"
            }
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", injected)
        }

        val mime = mimeTypeFor(target.name)
        val stream = target.inputStream().buffered()
        return newFixedLengthResponse(Response.Status.OK, mime, stream, target.length()).apply {
            addHeader("Cache-Control", "no-cache")
            if (target.extension.equals("wasm", ignoreCase = true)) {
                addHeader("Access-Control-Allow-Origin", "*")
            }
        }
    }

    private fun resolveSafeFile(relPath: String): File? {
        val candidates = listOfNotNull(
            File(gameRootDir, "www/$relPath").takeIf { File(gameRootDir, "www/index.html").isFile },
            File(gameRootDir, "assets/www/$relPath").takeIf { File(gameRootDir, "assets/www/index.html").isFile },
            File(gameRootDir, "assets/$relPath").takeIf { File(gameRootDir, "assets/index.html").isFile },
            File(gameRootDir, relPath),
            runtimeOverlayDir?.let { File(it, relPath) }
        )
        for (candidate in candidates) {
            val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
            val allowedRoots = listOfNotNull(
                runCatching { gameRootDir.canonicalPath }.getOrNull(),
                runtimeOverlayDir?.let { runCatching { it.canonicalPath }.getOrNull() }
            )
            if (allowedRoots.any { canonical.path.startsWith(it) } && canonical.isFile) {
                return canonical
            }
        }
        return null
    }

    companion object {
        fun mimeTypeFor(fileName: String): String {
            return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
                "html", "htm" -> "text/html; charset=utf-8"
                "js", "mjs" -> "application/javascript; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "json" -> "application/json; charset=utf-8"
                "wasm" -> "application/wasm"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                "ogg" -> "audio/ogg"
                "m4a", "mp4" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "ttf" -> "font/ttf"
                "otf" -> "font/otf"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                else -> "application/octet-stream"
            }
        }
    }
}

class DefaultLocalGameRuntimeHost(
    private val translationsJsonProvider: () -> String = { "{}" },
    private val byoWoditorRuntimeDir: File? = null
) : LocalGameRuntimeHost {

    private var activeServer: LocalGameHttpServer? = null

    override fun startServer(gameRootDir: File, engine: GameEngine): String {
        stopServer()
        val overlay = if (engine == GameEngine.WOLF_RPG) byoWoditorRuntimeDir else null
        val shouldInjectRpgHook = engine == GameEngine.RPG_MAKER_MV ||
            engine == GameEngine.RPG_MAKER_MZ ||
            (engine == GameEngine.ANDROID_APK && (
                File(gameRootDir, "assets/www/data/System.json").isFile ||
                    File(gameRootDir, "assets/data/System.json").isFile
                ))
        val server = LocalGameHttpServer(
            gameRootDir = gameRootDir,
            translationsJsonProvider = translationsJsonProvider,
            runtimeOverlayDir = overlay,
            enableHookInjection = shouldInjectRpgHook
        )
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        activeServer = server
        return server.baseUrl() + "/index.html"
    }

    override fun stopServer() {
        activeServer?.stop()
        activeServer = null
    }

    override fun buildLiveHookScript(translationJsonPath: String): String =
        MToolLiveHookScript.generate(translationJsonUrl = translationJsonPath)
}
