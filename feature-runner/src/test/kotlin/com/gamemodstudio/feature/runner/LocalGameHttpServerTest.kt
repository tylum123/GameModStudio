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
}
