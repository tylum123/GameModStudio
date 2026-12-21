package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import java.io.File

data class ParseResult(
    val engine: GameEngine,
    val events: List<EventNode>,
    val translations: List<TranslationEntry>,
    val values: List<GameValueRecord>,
    val warnings: List<String> = emptyList()
)

interface GameEngineParser {
    val supportedEngines: Set<GameEngine>
    suspend fun parse(projectId: String, rootDir: File): ParseResult
}

/**
 * Inspects a workspace directory (copied PC game folder or unpacked APK)
 * and identifies the target game engine without blocking the UI thread.
 */
class EngineDetector {
    fun detect(rootDir: File): GameEngine {
        if (!rootDir.exists()) return GameEngine.UNKNOWN
        if (rootDir.isFile && rootDir.extension.equals("apk", ignoreCase = true)) {
            return GameEngine.ANDROID_APK
        }
        if (!rootDir.isDirectory) return GameEngine.UNKNOWN

        val hasMvData = File(rootDir, "www/data/System.json").exists()
        if (hasMvData) return GameEngine.RPG_MAKER_MV

        val hasMzData = File(rootDir, "data/System.json").exists() &&
            (File(rootDir, "js/rmmz_core.js").exists() || File(rootDir, "data/MapInfos.json").exists())
        if (hasMzData) return GameEngine.RPG_MAKER_MZ

        val wolfCandidateRoots = listOf(
            rootDir,
            File(rootDir, "public"),
            File(rootDir, "www"),
            File(rootDir, "game")
        ).filter { it.isDirectory }
        val hasWolfArchive = wolfCandidateRoots.any { candidate ->
            candidate.listFiles()?.any {
                it.isFile && it.extension.equals("wolf", ignoreCase = true)
            } == true ||
                File(candidate, "Data/BasicData/DataBase.dat").exists() ||
                File(candidate, "Data/BasicData/CommonEvent.dat").exists() ||
                File(candidate, "data/BasicData/DataBase.dat").exists() ||
                File(candidate, "data/BasicData/CommonEvent.dat").exists() ||
                (File(candidate, "Data/MapData").listFiles()?.any { it.extension.equals("mps", ignoreCase = true) } == true)
        }
        if (hasWolfArchive) return GameEngine.WOLF_RPG

        val gameDir = File(rootDir, "game")
        val hasRenPy = gameDir.isDirectory &&
            (gameDir.walkTopDown().maxDepth(3).any {
                it.isFile && it.extension.lowercase() in setOf("rpy", "rpyc", "rpa")
            })
        if (hasRenPy) return GameEngine.RENPY

        val hasApkManifest = File(rootDir, "AndroidManifest.xml").exists() || File(rootDir, "resources.arsc").exists()
        if (hasApkManifest) return GameEngine.ANDROID_APK

        val hasGodot = File(rootDir, "project.godot").exists() ||
            File(rootDir, "project.binary").exists() ||
            File(rootDir, ".godot/global_script_class_cache.cfg").exists() ||
            File(rootDir, "global_script_class_cache.cfg").exists() ||
            rootDir.walkTopDown().maxDepth(3).any {
                it.isFile && it.extension.lowercase() in setOf("gd", "gdc", "pck")
            }
        if (hasGodot) return GameEngine.GODOT

        val hasUnity = File(rootDir, "UnityPlayer.dll").exists() ||
            File(rootDir, "bin/Data/globalgamemanagers").exists() ||
            File(rootDir, "bin/Data/data.unity3d").exists() ||
            File(rootDir, "bin/Data/Managed/Assembly-CSharp.dll").exists() ||
            (rootDir.listFiles()?.any { child ->
                child.isDirectory && child.name.endsWith("_Data", ignoreCase = true) && (
                    File(child, "globalgamemanagers").exists() ||
                        File(child, "data.unity3d").exists() ||
                        File(child, "resources.assets").exists() ||
                        File(child, "Managed/Assembly-CSharp.dll").exists()
                    )
            } == true)
        if (hasUnity) return GameEngine.UNITY

        val hasGenericScripts = rootDir.walkTopDown().maxDepth(4).any {
            it.isFile && it.extension.lowercase() in setOf("json", "xml", "csv", "lua", "ini", "txt")
        }
        return if (hasGenericScripts) GameEngine.GENERIC_SCRIPT else GameEngine.UNKNOWN
    }
}

/**
 * Protects engine control codes (RPG Maker, Wolf RPG, printf/format tokens)
 * before sending dialogue to machine/LLM translation and restores them afterward.
 */
object ControlCodeProtector {
    private val tokenRegex = Regex(
        """(\\[A-Za-z]+\[-?\d+\]|\\cself\[\d+\]|\\self\[\d+\]|\\sys\[\d+\]|\\cdb\[[^\]]+\]|\\udb\[[^\]]+\]|\\sdb\[[^\]]+\]|\\font\[[^\]]+\]|\\s\[\d+\]|\\v\[\d+\]|\\f\[\d+\]|\\n|\\r|\\[\{\}G$.|!><\^\\E@]|(?<!\d)%\d+\$[sdif]|(?<!\d)%[sdif]|(?<!\d)%\d+(?!%)|\{[A-Za-z0-9_.-]+\}|</?(?:br|b|i|u|color|size|ruby|rt)(?:=[^>\s]+)?\s*/?>)""",
        RegexOption.IGNORE_CASE
    )

    data class ProtectedPayload(
        val maskedText: String,
        val placeholders: Map<String, String>
    )

    fun mask(input: String): ProtectedPayload {
        val map = LinkedHashMap<String, String>()
        var index = 0
        val masked = tokenRegex.replace(input) { match ->
            val key = "[[CTRL_${index++}]]"
            map[key] = match.value
            key
        }
        return ProtectedPayload(masked, map)
    }

    fun unmask(translated: String, placeholders: Map<String, String>): String {
        var result = translated
        for ((key, originalToken) in placeholders) {
            result = result.replace(key, originalToken)
        }
        return result
    }

    fun extractTokens(input: String): List<String> =
        tokenRegex.findAll(input).map { it.value }.toList()

    /**
     * Returns a list of control codes present in [original] that are missing
     * or under-represented in [translated]. Empty list means 100% intact.
     */
    fun validatePreservation(original: String, translated: String): List<String> {
        val expectedCounts = extractTokens(original).groupingBy { it }.eachCount()
        val actualCounts = extractTokens(translated).groupingBy { it }.eachCount()
        val missing = mutableListOf<String>()
        for ((token, expectedCount) in expectedCounts) {
            val actualCount = actualCounts[token] ?: 0
            if (actualCount < expectedCount) {
                repeat(expectedCount - actualCount) { missing.add(token) }
            }
        }
        return missing
    }
}

/**
 * JNI bridge contract backed by `rust-core` (compiled via cargo-ndk to libgamemod_core.so)
 * for high-speed Wolf RPG DXArchive (.wolf), .mps, .dat, and large archive operations.
 */
interface NativeWolfBridge {
    fun isNativeLibraryLoaded(): Boolean
    fun extractWolfArchive(archivePath: String, outputDir: String): Int
    fun parseWolfDataToJson(dataDir: String): String
}

object OptionalNativeWolfBridge : NativeWolfBridge {
    private val loaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("gamemod_core")
            true
        }.getOrDefault(false)
    }

    override fun isNativeLibraryLoaded(): Boolean = loaded

    override fun extractWolfArchive(archivePath: String, outputDir: String): Int =
        if (!loaded) -1 else nativeExtractWolfArchive(archivePath, outputDir)

    override fun parseWolfDataToJson(dataDir: String): String =
        if (!loaded) "" else nativeParseWolfDataToJson(dataDir)

    @JvmStatic
    private external fun nativeExtractWolfArchive(archivePath: String, outputDir: String): Int

    @JvmStatic
    private external fun nativeParseWolfDataToJson(dataDir: String): String
}
