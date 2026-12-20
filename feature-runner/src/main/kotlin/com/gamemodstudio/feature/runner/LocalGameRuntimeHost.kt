package com.gamemodstudio.feature.runner

import com.gamemodstudio.core.model.GameEngine
import java.io.File

/**
 * Phase 2 Runtime Host:
 * Serves PC game folders (RPG Maker MV/MZ or BYO Browser Woditor runtime)
 * via a multi-threaded local HTTP server to a hardware-accelerated WebView,
 * injecting O(1) dictionary translation & MTool live cheat hooks without FPS drops.
 */
interface LocalGameRuntimeHost {
    fun startServer(gameRootDir: File, engine: GameEngine): String
    fun stopServer()
    fun buildLiveHookScript(translationJsonPath: String): String
}
