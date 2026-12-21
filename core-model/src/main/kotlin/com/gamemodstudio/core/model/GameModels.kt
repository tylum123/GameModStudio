package com.gamemodstudio.core.model

import kotlinx.serialization.Serializable

/**
 * Supported game engines and archive formats.
 */
@Serializable
enum class GameEngine {
    RPG_MAKER_MV,
    RPG_MAKER_MZ,
    WOLF_RPG,
    RENPY,
    GODOT,
    UNITY,
    ANDROID_APK,
    GENERIC_SCRIPT,
    UNKNOWN
}

@Serializable
enum class ProjectSourceType {
    PC_FOLDER,
    ANDROID_APK,
    ARCHIVE_ZIP
}

@Serializable
data class GameProject(
    val id: String,
    val name: String,
    val engine: GameEngine,
    val sourceType: ProjectSourceType,
    val sourcePath: String,
    val internalWorkspacePath: String,
    val totalEntries: Int = 0,
    val translatedEntries: Int = 0,
    val moddedValues: Int = 0,
    val totalModValues: Int = 0,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
)

@Serializable
enum class EventCommandType {
    SHOW_TEXT,
    SHOW_CHOICES,
    CONTROL_SWITCH,
    CONTROL_VARIABLE,
    CHANGE_GOLD,
    CHANGE_ITEM,
    CONDITIONAL_BRANCH,
    SCRIPT_CALL,
    COMMON_EVENT_CALL,
    DATABASE_RECORD,
    OTHER
}

@Serializable
data class EventNode(
    val id: String,
    val projectId: String,
    val sourceFile: String,
    val mapOrSectionName: String,
    val eventId: Int,
    val eventName: String,
    val pageIndex: Int,
    val commandIndex: Int,
    val commandCode: Int,
    val commandType: EventCommandType,
    val rawSummary: String
)

@Serializable
enum class TranslationStatus {
    UNTRANSLATED,
    MACHINE_TRANSLATED,
    REVIEWED,
    LOCKED
}

@Serializable
data class TranslationEntry(
    val id: String,
    val projectId: String,
    val eventNodeId: String? = null,
    val sourceFile: String,
    val jsonOrBinaryPath: String,
    val speaker: String? = null,
    val originalText: String,
    val translatedText: String? = null,
    val status: TranslationStatus = TranslationStatus.UNTRANSLATED
)

@Serializable
enum class ValueDataType {
    INT,
    DOUBLE,
    BOOLEAN,
    STRING
}

@Serializable
data class GameValueRecord(
    val id: String,
    val projectId: String,
    val category: String, // e.g., "Variables", "Switches", "Actors", "Items", "Enemies", "EventParam"
    val sourceFile: String,
    val pathKey: String,
    val displayName: String,
    val dataType: ValueDataType,
    val originalValue: String,
    val moddedValue: String? = null
)

@Serializable
data class GlossaryTerm(
    val id: String,
    val projectId: String,
    val sourceTerm: String,
    val targetTerm: String,
    val category: String = "General",
    val note: String? = null
)
