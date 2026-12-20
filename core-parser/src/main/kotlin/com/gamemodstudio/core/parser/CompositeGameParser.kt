package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.GameEngine
import java.io.File

/**
 * Facade that detects the game engine of a workspace directory (or `.apk`)
 * and delegates parsing to the matching engine parser.
 */
class CompositeGameParser(
    private val detector: EngineDetector = EngineDetector(),
    private val rpgMakerParser: RpgMakerParser = RpgMakerParser(),
    private val wolfRpgParser: WolfRpgParser = WolfRpgParser(),
    private val renPyParser: RenPyParser = RenPyParser(),
    private val godotParser: GodotParser = GodotParser(),
    private val unityParser: UnityParser = UnityParser(),
    private val apkArchiveParser: ApkArchiveParser = ApkArchiveParser(),
    private val genericScriptParser: GenericScriptParser = GenericScriptParser()
) {
    suspend fun parseWorkspace(projectId: String, workspaceDir: File): ParseResult {
        return when (val engine = detector.detect(workspaceDir)) {
            GameEngine.RPG_MAKER_MV, GameEngine.RPG_MAKER_MZ -> rpgMakerParser.parse(projectId, workspaceDir)
            GameEngine.WOLF_RPG -> wolfRpgParser.parse(projectId, workspaceDir)
            GameEngine.RENPY -> renPyParser.parse(projectId, workspaceDir)
            GameEngine.GODOT -> godotParser.parse(projectId, workspaceDir)
            GameEngine.UNITY -> unityParser.parse(projectId, workspaceDir)
            GameEngine.ANDROID_APK -> apkArchiveParser.parse(projectId, workspaceDir)
            GameEngine.GENERIC_SCRIPT -> genericScriptParser.parse(projectId, workspaceDir)
            GameEngine.UNKNOWN -> ParseResult(
                engine = GameEngine.UNKNOWN,
                events = emptyList(),
                translations = emptyList(),
                values = emptyList(),
                warnings = listOf("Không nhận diện được định dạng engine trong ${workspaceDir.name}")
            )
        }
    }
}
