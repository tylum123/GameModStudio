package com.gamemodstudio.feature.runner

import com.gamemodstudio.core.model.GameEngine
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * High-speed local HTTP server serving unpacked PC game workspaces (RPG Maker MV/MZ
 * or BYO Browser Woditor) over `127.0.0.1:<ephemeralPort>` to a hardware-accelerated WebView.
 */
class LocalGameHttpServer(
    private val gameRootDir: File,
    private val translationsJsonProvider: () -> String = { "{}" },
    private val wolfMetaJsonProvider: () -> String = { """{"vectorSizes":[],"moneyVarIndex":-1,"vars":[]}""" },
    private val savesDir: File = File(gameRootDir, "gms_saves"),
    private val runtimeOverlayDir: File? = null,
    private val enableHookInjection: Boolean = true,
    private val initialLiveTranslate: Boolean = true,
    port: Int = 0
) : NanoHTTPD("127.0.0.1", port) {

    private val resolvedPathCache = ConcurrentHashMap<String, File>()
    private val missingPathCache = ConcurrentHashMap.newKeySet<String>()

    fun baseUrl(): String = "http://127.0.0.1:$listeningPort"

    override fun serve(session: IHTTPSession): Response {
        val rawUri = session.uri ?: "/"
        val cleanUri = rawUri.substringBefore('?').trimStart('/')

        val response = when {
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

            cleanUri == "__gms/wolf_meta.json" -> {
                newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json; charset=utf-8",
                    wolfMetaJsonProvider()
                )
            }

            cleanUri.startsWith("__gms/saves/") -> handleSaveEndpoint(session, cleanUri)

            else -> serveGameAsset(cleanUri, session.method == Method.HEAD)
        }
        return applyCrossOriginIsolationHeaders(response)
    }

    private fun applyCrossOriginIsolationHeaders(response: Response): Response = response.apply {
        // Required by Browser Woditor (woditor.wasm) & Emscripten pthreads/SharedArrayBuffer
        addHeader("Cross-Origin-Opener-Policy", "same-origin")
        addHeader("Cross-Origin-Embedder-Policy", "require-corp")
        addHeader("Cross-Origin-Resource-Policy", "same-origin")
        addHeader("Access-Control-Allow-Origin", "*")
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

    private fun serveGameAsset(cleanUri: String, isHead: Boolean = false): Response {
        val relPath = if (cleanUri.isBlank()) "index.html" else cleanUri
        val target = resolveSafeFile(relPath)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404 Not Found: $relPath")

        val etag = "\"${target.length()}-${target.lastModified()}\""

        if (isHead) {
            return newFixedLengthResponse(
                Response.Status.OK,
                mimeTypeFor(target.name),
                java.io.ByteArrayInputStream(ByteArray(0)),
                target.length()
            ).apply {
                setRequestMethod(Method.HEAD)
                addHeader("ETag", etag)
                addHeader("Cache-Control", cacheControlFor(target.name))
            }
        }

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
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", injected).apply {
                addHeader("ETag", etag)
                addHeader("Cache-Control", "no-cache")
            }
        }

        val mime = mimeTypeFor(target.name)
        val stream = java.io.BufferedInputStream(target.inputStream(), 65536)
        return newFixedLengthResponse(Response.Status.OK, mime, stream, target.length()).apply {
            addHeader("ETag", etag)
            addHeader("Cache-Control", cacheControlFor(target.name))
        }
    }

    private fun resolveSafeFile(rawRelPath: String): File? {
        val normalized = normalizeRelativePath(rawRelPath)
        if (normalized.isEmpty() || normalized.contains("..")) return null
        if (missingPathCache.contains(normalized)) return null
        resolvedPathCache[normalized]?.takeIf { it.isFile }?.let { return it }

        val baseDirs = listOfNotNull(
            File(gameRootDir, "www").takeIf { File(gameRootDir, "www/index.html").isFile },
            File(gameRootDir, "public").takeIf { File(gameRootDir, "public/index.html").isFile },
            File(gameRootDir, "assets/www").takeIf { File(gameRootDir, "assets/www/index.html").isFile },
            File(gameRootDir, "assets/public").takeIf { File(gameRootDir, "assets/public/index.html").isFile },
            File(gameRootDir, "assets/game").takeIf { File(gameRootDir, "assets/game/index.html").isFile },
            File(gameRootDir, "assets").takeIf { File(gameRootDir, "assets/index.html").isFile },
            gameRootDir,
            runtimeOverlayDir
        )
        val allowedRoots = listOfNotNull(
            runCatching { gameRootDir.canonicalPath }.getOrNull(),
            runtimeOverlayDir?.let { runCatching { it.canonicalPath }.getOrNull() }
        )

        // 1. Fast exact-case lookup
        for (base in baseDirs) {
            val candidate = File(base, normalized)
            if (candidate.isFile) {
                val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
                if (allowedRoots.any { canonical.path.startsWith(it) }) {
                    resolvedPathCache[normalized] = canonical
                    return canonical
                }
            }
        }

        // 2. Case-insensitive fallback (Windows WOLF/RPG Maker paths on case-sensitive Linux/Android FS)
        for (base in baseDirs) {
            val found = resolveCaseInsensitive(base, normalized) ?: continue
            val canonical = runCatching { found.canonicalFile }.getOrNull() ?: continue
            if (allowedRoots.any { canonical.path.startsWith(it) } && canonical.isFile) {
                resolvedPathCache[normalized] = canonical
                return canonical
            }
        }

        // 3. Cross-format RPG Maker audio fallback (.rpgmvm <-> .rpgmvo, .m4a <-> .ogg)
        val altAudioRel = alternateAudioPath(normalized)
        if (altAudioRel != null) {
            for (base in baseDirs) {
                val candidate = File(base, altAudioRel).takeIf { it.isFile }
                    ?: resolveCaseInsensitive(base, altAudioRel)
                    ?: continue
                val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
                if (allowedRoots.any { canonical.path.startsWith(it) } && canonical.isFile) {
                    resolvedPathCache[normalized] = canonical
                    return canonical
                }
            }
        }

        missingPathCache.add(normalized)
        return null
    }

    private fun alternateAudioPath(relPath: String): String? = when {
        relPath.endsWith(".rpgmvm", ignoreCase = true) -> relPath.dropLast(7) + ".rpgmvo"
        relPath.endsWith(".rpgmvo", ignoreCase = true) -> relPath.dropLast(7) + ".rpgmvm"
        relPath.endsWith(".m4a", ignoreCase = true) -> relPath.dropLast(4) + ".ogg"
        relPath.endsWith(".ogg", ignoreCase = true) -> relPath.dropLast(4) + ".m4a"
        else -> null
    }

    private fun normalizeRelativePath(raw: String): String {
        val trimmed = raw.trimStart('/')
        if (!trimmed.contains('%')) return trimmed
        return runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrDefault(trimmed).trimStart('/')
    }

    private fun resolveCaseInsensitive(baseDir: File, relPath: String): File? {
        if (!baseDir.isDirectory) return null
        var current = baseDir
        val segments = relPath.split('/').filter { it.isNotEmpty() }
        for (seg in segments) {
            val exact = File(current, seg)
            if (exact.exists()) {
                current = exact
                continue
            }
            val match = current.listFiles()?.firstOrNull { it.name.equals(seg, ignoreCase = true) }
                ?: return null
            current = match
        }
        return current.takeIf { it.isFile }
    }

    companion object {
        /**
         * Deterministic loopback port per workspace (18100..18999) so Browser Woditor / RPG Maker
         * keep a stable origin (`http://127.0.0.1:<port>`) for IndexedDB saves and asset cache across launches.
         */
        fun deterministicPortFor(workspaceDir: File): Int {
            val hash = workspaceDir.name.hashCode() and 0x7FFFFFFF
            return 18100 + (hash % 900)
        }

        fun cacheControlFor(fileName: String): String {
            return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
                "png", "jpg", "jpeg", "webp", "gif", "svg",
                "rpgmvp", "rpgmvo", "rpgmvm",
                "ogg", "m4a", "mp3", "wav",
                "ttf", "otf", "woff", "woff2" -> "public, max-age=3600"
                else -> "no-cache"
            }
        }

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
        val shouldInjectRpgHook = GameRunnerActivity.isRpgMakerWebWorkspace(gameRootDir, engine)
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
