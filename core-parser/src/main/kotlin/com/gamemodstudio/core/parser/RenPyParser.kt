package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.ValueDataType
import java.io.File

/**
 * Parser for Ren'Py `.rpy` scripts (labels, dialogue lines, menu choices, and
 * `default`/`define`/`$` variables). Also detects `.rpa` (RPA-3.0) archives.
 */
class RenPyParser : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.RENPY)

    private val labelRegex = Regex("""^\s*label\s+([A-Za-z0-9_]+)\s*:""")
    private val menuRegex = Regex("""^\s*menu(?:\s+[A-Za-z0-9_]+)?\s*:""")
    private val choiceRegex = Regex("""^\s*"((?:[^"\\]|\\.)+)"\s*(?:if\s+[^:]+)?:\s*$""")
    private val charDialogueRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_.]*)\s+"((?:[^"\\]|\\.)+)"(?:\s+.*)?$""")
    private val narrationRegex = Regex("""^\s*"((?:[^"\\]|\\.)+)"(?:\s+.*)?$""")
    private val varAssignRegex = Regex("""^\s*(?:default|define|\$)\s+([A-Za-z_][A-Za-z0-9_.]*)\s*=\s*(-?\d+(?:\.\d+)?|True|False|true|false)\s*(?:#.*)?$""")

    private val ignoredKeywords = setOf(
        "image", "scene", "show", "hide", "play", "stop", "queue",
        "voice", "window", "python", "init", "transform", "screen",
        "style", "translate", "old", "new", "return", "jump", "call", "if", "elif"
    )

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val gameDir = File(rootDir, "game").takeIf { it.isDirectory } ?: rootDir
        val rpyFiles = gameDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("rpy", ignoreCase = true) }
            .sortedBy { it.path }
            .toList()

        val warnings = mutableListOf<String>()
        val rpaFiles = gameDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("rpa", ignoreCase = true) }
            .toList()
        if (rpaFiles.isNotEmpty() && rpyFiles.isEmpty()) {
            warnings += "Tìm thấy ${rpaFiles.size} file .rpa (${rpaFiles.joinToString { it.name }}); cần giải nén .rpa (RPA-3.0) hoặc nạp script .rpy để sửa trực tiếp."
        }

        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()

        for (file in rpyFiles) {
            val relPath = file.relativeTo(rootDir).path.replace('\\', '/')
            val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: continue

            var currentLabel = file.nameWithoutExtension
            var eventIdx = 0
            var inMenuIndent = -1

            lines.forEachIndexed { zeroIdx, rawLine ->
                val lineNum = zeroIdx + 1
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed

                val indent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
                if (inMenuIndent >= 0 && indent <= inMenuIndent) {
                    inMenuIndent = -1
                }

                labelRegex.find(rawLine)?.let { match ->
                    currentLabel = match.groupValues[1]
                    eventIdx++
                    events += EventNode(
                        id = "$projectId:$relPath:label_$lineNum",
                        projectId = projectId,
                        sourceFile = file.name,
                        mapOrSectionName = currentLabel,
                        eventId = eventIdx,
                        eventName = currentLabel,
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 100,
                        commandType = EventCommandType.COMMON_EVENT_CALL,
                        rawSummary = "label $currentLabel:"
                    )
                    return@forEachIndexed
                }

                if (menuRegex.containsMatchIn(rawLine)) {
                    inMenuIndent = indent
                    events += EventNode(
                        id = "$projectId:$relPath:menu_$lineNum",
                        projectId = projectId,
                        sourceFile = file.name,
                        mapOrSectionName = currentLabel,
                        eventId = eventIdx,
                        eventName = currentLabel,
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 102,
                        commandType = EventCommandType.SHOW_CHOICES,
                        rawSummary = "menu:"
                    )
                    return@forEachIndexed
                }

                varAssignRegex.find(rawLine)?.let { match ->
                    val varName = match.groupValues[1]
                    val rawVal = match.groupValues[2]
                    val dataType = when {
                        rawVal.equals("true", true) || rawVal.equals("false", true) -> ValueDataType.BOOLEAN
                        rawVal.contains('.') -> ValueDataType.DOUBLE
                        else -> ValueDataType.INT
                    }
                    val normalized = when (dataType) {
                        ValueDataType.BOOLEAN -> rawVal.lowercase()
                        else -> rawVal
                    }
                    val pathKey = "$relPath::line=$lineNum:var=$varName"
                    values += GameValueRecord(
                        id = "$projectId:$pathKey",
                        projectId = projectId,
                        category = "RenPyVars",
                        sourceFile = file.name,
                        pathKey = pathKey,
                        displayName = "$currentLabel: $varName",
                        dataType = dataType,
                        originalValue = normalized
                    )
                    events += EventNode(
                        id = "$projectId:$relPath:var_$lineNum",
                        projectId = projectId,
                        sourceFile = file.name,
                        mapOrSectionName = currentLabel,
                        eventId = eventIdx,
                        eventName = currentLabel,
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 122,
                        commandType = EventCommandType.CONTROL_VARIABLE,
                        rawSummary = "$varName = $rawVal"
                    )
                    return@forEachIndexed
                }

                if (inMenuIndent >= 0) {
                    choiceRegex.find(rawLine)?.let { match ->
                        val choiceText = unescapeRpy(match.groupValues[1])
                        val path = "$relPath::line=$lineNum:kind=choice"
                        val nodeId = "$projectId:$relPath:ch_$lineNum"
                        events += EventNode(
                            id = nodeId,
                            projectId = projectId,
                            sourceFile = file.name,
                            mapOrSectionName = currentLabel,
                            eventId = eventIdx,
                            eventName = currentLabel,
                            pageIndex = 0,
                            commandIndex = lineNum,
                            commandCode = 102,
                            commandType = EventCommandType.SHOW_CHOICES,
                            rawSummary = "Choice: $choiceText"
                        )
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = "${file.name} • $currentLabel",
                            jsonOrBinaryPath = path,
                            speaker = "Menu Choice",
                            originalText = choiceText
                        )
                        return@forEachIndexed
                    }
                }

                charDialogueRegex.find(rawLine)?.let { match ->
                    val speakerId = match.groupValues[1]
                    if (speakerId in ignoredKeywords) return@forEachIndexed
                    val text = unescapeRpy(match.groupValues[2])
                    val path = "$relPath::line=$lineNum:kind=dialogue"
                    val nodeId = "$projectId:$relPath:dlg_$lineNum"
                    events += EventNode(
                        id = nodeId,
                        projectId = projectId,
                        sourceFile = file.name,
                        mapOrSectionName = currentLabel,
                        eventId = eventIdx,
                        eventName = currentLabel,
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 401,
                        commandType = EventCommandType.SHOW_TEXT,
                        rawSummary = "$speakerId: $text"
                    )
                    translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        eventNodeId = nodeId,
                        sourceFile = "${file.name} • $currentLabel",
                        jsonOrBinaryPath = path,
                        speaker = speakerId,
                        originalText = text
                    )
                    return@forEachIndexed
                }

                narrationRegex.find(rawLine)?.let { match ->
                    val text = unescapeRpy(match.groupValues[1])
                    val path = "$relPath::line=$lineNum:kind=narration"
                    val nodeId = "$projectId:$relPath:nar_$lineNum"
                    events += EventNode(
                        id = nodeId,
                        projectId = projectId,
                        sourceFile = file.name,
                        mapOrSectionName = currentLabel,
                        eventId = eventIdx,
                        eventName = currentLabel,
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 401,
                        commandType = EventCommandType.SHOW_TEXT,
                        rawSummary = text
                    )
                    translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        eventNodeId = nodeId,
                        sourceFile = "${file.name} • $currentLabel",
                        jsonOrBinaryPath = path,
                        speaker = "Narration",
                        originalText = text
                    )
                }
            }
        }

        return ParseResult(
            engine = GameEngine.RENPY,
            events = events,
            translations = translations,
            values = values,
            warnings = warnings
        )
    }

    private fun unescapeRpy(raw: String): String =
        raw.replace("\\\"", "\"").replace("\\n", "\n")
}
