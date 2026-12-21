package com.gamemodstudio.feature.runner

import com.gamemodstudio.core.model.GameEngine
import fi.iki.elonen.NanoHTTPD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class LocalGameHttpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun servesApkAssetsWwwIndexAndInjectsHook() {
        val apkDir = tempFolder.newFolder("apk_mv")
        val wwwDir = File(apkDir, "assets/www").apply { mkdirs() }
        File(wwwDir, "data").apply { mkdirs() }
        File(wwwDir, "data/System.json").writeText("{}")
        File(wwwDir, "index.html").writeText("<html><head></head><body>APK MV</body></html>")

        val host = DefaultLocalGameRuntimeHost()
        val url = host.startServer(apkDir, GameEngine.ANDROID_APK)
        try {
            val html = URL(url).readText()
            assertTrue(html.contains("""<script src="/__gms/hook.js"></script>"""))
            assertTrue(html.contains("APK MV"))
        } finally {
            host.stopServer()
        }
    }

    @Test
    fun servesIndexWithHookInjectsTranslationsHandlesSavesAndWasmMime() {
        val gameDir = tempFolder.newFolder("mz_game")
        File(gameDir, "index.html").writeText("<html><head><title>Game</title></head><body>OK</body></html>")
        File(gameDir, "woditor.wasm").writeBytes(byteArrayOf(0x00, 0x61, 0x73, 0x6D))

        val server = LocalGameHttpServer(
            gameRootDir = gameDir,
            translationsJsonProvider = { """{"Hello":"Xin chào"}""" }
        )
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        try {
            val base = server.baseUrl()

            val html = URL("$base/index.html").readText()
            assertTrue(html.contains("""<script src="/__gms/hook.js"></script>"""))

            val hookJs = URL("$base/__gms/hook.js").readText()
            assertTrue(hookJs.contains("__GMS_MOD__"))
            assertTrue(hookJs.contains("Game_Message"))

            val trans = URL("$base/__gms/translations.json").readText()
            assertEquals("""{"Hello":"Xin chào"}""", trans)

            // Save POST -> GET round-trip
            val postConn = (URL("$base/__gms/saves/file1").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "text/plain")
            }
            postConn.outputStream.use { it.write("""{"gold":9999}""".toByteArray()) }
            assertEquals(200, postConn.responseCode)

            val savedText = URL("$base/__gms/saves/file1").readText()
            assertEquals("""{"gold":9999}""", savedText)

            // WASM MIME type check
            val wasmConn = URL("$base/woditor.wasm").openConnection() as HttpURLConnection
            assertEquals(200, wasmConn.responseCode)
            assertEquals("application/wasm", wasmConn.contentType.substringBefore(';'))
        } finally {
            server.stop()
        }
    }

    @Test
    fun servesBrowserWoditorWithCoopCoepHeadersAndCaseInsensitivePaths() {
        val wolfDir = tempFolder.newFolder("wolf_bw")
        File(wolfDir, "index.html").writeText("<html><head></head><body>Woditor</body></html>")
        File(wolfDir, "woditor.wasm").writeBytes(byteArrayOf(0x00, 0x61, 0x73, 0x6D))
        File(wolfDir, "Data/BasicData").apply { mkdirs() }
        File(wolfDir, "Data/BasicData/DataBase.dat").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(wolfDir, "Save").apply { mkdirs() }
        File(wolfDir, "Save/System.sav").writeBytes(byteArrayOf(5, 6, 7, 8))

        // Self-contained Browser Woditor project MUST pass entry check even when byoWoditorDir is null!
        assertEquals(null, GameRunnerActivity.resolveEntryError(wolfDir, GameEngine.WOLF_RPG, byoWoditorDir = null))

        val server = LocalGameHttpServer(
            gameRootDir = wolfDir,
            enableHookInjection = false
        )
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        try {
            val base = server.baseUrl()
            val htmlConn = URL("$base/index.html").openConnection() as HttpURLConnection
            assertEquals(200, htmlConn.responseCode)
            assertEquals("same-origin", htmlConn.getHeaderField("Cross-Origin-Opener-Policy"))
            assertEquals("require-corp", htmlConn.getHeaderField("Cross-Origin-Embedder-Policy"))

            // Case-insensitive lookup (WOLF scripts request lowercase paths like save/system.sav or data/basicdata/database.dat)
            val lowerSaveConn = URL("$base/save/system.sav").openConnection() as HttpURLConnection
            assertEquals(200, lowerSaveConn.responseCode)
            assertEquals(4, lowerSaveConn.inputStream.readBytes().size)

            val lowerDbConn = URL("$base/data/basicdata/database.dat").openConnection() as HttpURLConnection
            assertEquals(200, lowerDbConn.responseCode)
            assertEquals(4, lowerDbConn.inputStream.readBytes().size)

            // HEAD request must return valid ETag + Content-Length with 0 body bytes and never corrupt subsequent GETs
            val headConn = (URL("$base/data/basicdata/database.dat").openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
            }
            assertEquals(200, headConn.responseCode)
            assertTrue(headConn.getHeaderField("ETag")?.isNotBlank() == true)
            assertEquals(4, headConn.contentLength)
            assertEquals(0, headConn.inputStream.readBytes().size)

            val port = LocalGameHttpServer.deterministicPortFor(wolfDir)
            assertTrue("Deterministic port out of range: $port", port in 18100..18999)
            assertEquals(port, LocalGameHttpServer.deterministicPortFor(wolfDir))
        } finally {
            server.stop()
        }
    }

    @Test
    fun servesImmutableMediaWithLongCacheAndDynamicDataWithNoCache() {
        val dir = tempFolder.newFolder("cache_test")
        File(dir, "index.html").writeText("<html><body>OK</body></html>")
        File(dir, "img").apply { mkdirs() }
        File(dir, "img/hero.rpgmvp").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(dir, "data").apply { mkdirs() }
        File(dir, "data/System.json").writeText("{}")

        val server = LocalGameHttpServer(gameRootDir = dir, enableHookInjection = false)
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        try {
            val base = server.baseUrl()
            val imgConn = URL("$base/img/hero.rpgmvp").openConnection() as HttpURLConnection
            assertEquals(200, imgConn.responseCode)
            assertTrue(
                "Static media should allow WebView RAM cache",
                imgConn.getHeaderField("Cache-Control")?.contains("max-age=3600") == true
            )

            val jsonConn = URL("$base/data/System.json").openConnection() as HttpURLConnection
            assertEquals(200, jsonConn.responseCode)
            assertEquals("no-cache", jsonConn.getHeaderField("Cache-Control"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun fallsBackBetweenOggAndM4aEncryptedAudioExtensions() {
        val dir = tempFolder.newFolder("audio_fallback")
        File(dir, "index.html").writeText("<html><body>OK</body></html>")
        File(dir, "audio/bgm").apply { mkdirs() }
        File(dir, "audio/bgm/pc_only.rpgmvo").writeBytes(byteArrayOf(11, 22, 33))
        File(dir, "audio/bgm/mobile_only.rpgmvm").writeBytes(byteArrayOf(44, 55, 66, 77))

        val server = LocalGameHttpServer(gameRootDir = dir, enableHookInjection = false)
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        try {
            val base = server.baseUrl()
            // Requesting .rpgmvm when only .rpgmvo exists must transparently serve .rpgmvo
            val c1 = URL("$base/audio/bgm/pc_only.rpgmvm").openConnection() as HttpURLConnection
            assertEquals(200, c1.responseCode)
            assertEquals(3, c1.inputStream.readBytes().size)

            // Requesting .rpgmvo when only .rpgmvm exists must transparently serve .rpgmvm
            val c2 = URL("$base/audio/bgm/mobile_only.rpgmvo").openConnection() as HttpURLConnection
            assertEquals(200, c2.responseCode)
            assertEquals(4, c2.inputStream.readBytes().size)
        } finally {
            server.stop()
        }
    }
}
