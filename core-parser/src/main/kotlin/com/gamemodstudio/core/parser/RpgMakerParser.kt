package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.model.ValueDataType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Full RPG Maker MV & MZ parser extracting:
 * - Map & CommonEvent command trees (`EventNode`)
 * - Multi-line ShowText (401), Choices (102/402), ScrollText (405) & Database texts (`TranslationEntry`)
 * - Switches (121), Variables (122), Gold/Item events (125/126) & Database numeric stats (`GameValueRecord`)
 */
class RpgMakerParser(
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(
        GameEngine.RPG_MAKER_MV,
        GameEngine.RPG_MAKER_MZ
    )

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val (engine, dataDir) = resolveDataDir(rootDir)
        if (!dataDir.isDirectory) {
            return ParseResult(
                engine = engine,
                events = emptyList(),
                translations = emptyList(),
                values = emptyList(),
                warnings = listOf("Không tìm thấy thư mục data của RPG Maker trong ${rootDir.name}")
            )
        }

        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()
        val warnings = mutableListOf<String>()

        val switchNames = mutableMapOf<Int, String>()
        val variableNames = mutableMapOf<Int, String>()
        val mapNames = mutableMapOf<Int, String>()

        val systemFile = File(dataDir, "System.json")
        if (systemFile.isFile) {
            parseSystemJson(
                projectId = projectId,
                systemFile = systemFile,
                switchNames = switchNames,
                variableNames = variableNames,
                translations = translations,
                values = values,
                warnings = warnings
            )
        }

        val mapInfosFile = File(dataDir, "MapInfos.json")
        if (mapInfosFile.isFile) {
            parseMapInfos(mapInfosFile, mapNames)
        }

        val mapFiles = dataDir.listFiles { file ->
            file.isFile && Regex("""Map\d+\.json""", RegexOption.IGNORE_CASE).matches(file.name)
        }?.sortedBy { it.name } ?: emptyList()

        for (mapFile in mapFiles) {
            val mapId = mapFile.nameWithoutExtension.removePrefix("Map").toIntOrNull() ?: 0
            val mapLabel = mapNames[mapId]?.takeIf { it.isNotBlank() } ?: mapFile.nameWithoutExtension
            parseMapFile(
                projectId = projectId,
                mapFile = mapFile,
                mapLabel = mapLabel,
                switchNames = switchNames,
                variableNames = variableNames,
                events = events,
                translations = translations,
                values = values,
                warnings = warnings
            )
        }

        val commonEventsFile = File(dataDir, "CommonEvents.json")
        if (commonEventsFile.isFile) {
            parseCommonEventsFile(
                projectId = projectId,
                file = commonEventsFile,
                switchNames = switchNames,
                variableNames = variableNames,
                events = events,
                translations = translations,
                values = values,
                warnings = warnings
            )
        }

        val databaseFiles = listOf(
            "Actors.json" to "Actors",
            "Classes.json" to "Classes",
            "Skills.json" to "Skills",
            "Items.json" to "Items",
            "Weapons.json" to "Weapons",
            "Armors.json" to "Armors",
            "Enemies.json" to "Enemies",
            "States.json" to "States"
        )
        for ((fileName, category) in databaseFiles) {
            val dbFile = File(dataDir, fileName)
            if (dbFile.isFile) {
                parseDatabaseArrayFile(
                    projectId = projectId,
                    file = dbFile,
                    category = category,
                    translations = translations,
                    values = values,
                    warnings = warnings
                )
            }
        }

        return ParseResult(
            engine = engine,
            events = events,
            translations = translations,
            values = values,
            warnings = warnings
        )
    }

    private fun resolveDataDir(rootDir: File): Pair<GameEngine, File> {
        val mvData = File(rootDir, "www/data")
        if (File(mvData, "System.json").isFile) {
            return GameEngine.RPG_MAKER_MV to mvData
        }
        val mzData = File(rootDir, "data")
        if (File(mzData, "System.json").isFile) {
            val engine = if (File(rootDir, "js/rmmz_core.js").isFile) {
                GameEngine.RPG_MAKER_MZ
            } else {
                GameEngine.RPG_MAKER_MZ
            }
            return engine to mzData
        }
        if (File(rootDir, "System.json").isFile) {
            return GameEngine.RPG_MAKER_MZ to rootDir
        }
        return GameEngine.RPG_MAKER_MV to mvData
    }

    private fun parseSystemJson(
        projectId: String,
        systemFile: File,
        switchNames: MutableMap<Int, String>,
        variableNames: MutableMap<Int, String>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        warnings: MutableList<String>
    ) {
        val obj = runCatching { json.parseToJsonElement(systemFile.readText()).jsonObject }
            .getOrElse {
                warnings += "Lỗi đọc System.json: ${it.message}"
                return
            }

        obj["gameTitle"]?.asNonBlankString()?.let { title ->
            translations += TranslationEntry(
                id = "$projectId:System.json:gameTitle",
                projectId = projectId,
                sourceFile = "System.json",
                jsonOrBinaryPath = "System.json::gameTitle",
                speaker = "Title",
                originalText = title,
                status = TranslationStatus.UNTRANSLATED
            )
        }
        obj["currencyUnit"]?.asNonBlankString()?.let { currency ->
            translations += TranslationEntry(
                id = "$projectId:System.json:currencyUnit",
                projectId = projectId,
                sourceFile = "System.json",
                jsonOrBinaryPath = "System.json::currencyUnit",
                speaker = "UI",
                originalText = currency
            )
        }

        obj["switches"]?.jsonArrayOrNull()?.forEachIndexed { idx, el ->
            val name = el.asNonBlankString()
            if (idx > 0 && name != null) {
                switchNames[idx] = name
                values += GameValueRecord(
                    id = "$projectId:System.json:switches[$idx]",
                    projectId = projectId,
                    category = "Switches",
                    sourceFile = "System.json",
                    pathKey = "System.json::switches[$idx]",
                    displayName = "S#${idx.toString().padStart(4, '0')}: $name",
                    dataType = ValueDataType.BOOLEAN,
                    originalValue = "false"
                )
            }
        }

        obj["variables"]?.jsonArrayOrNull()?.forEachIndexed { idx, el ->
            val name = el.asNonBlankString()
            if (idx > 0 && name != null) {
                variableNames[idx] = name
                values += GameValueRecord(
                    id = "$projectId:System.json:variables[$idx]",
                    projectId = projectId,
                    category = "Variables",
                    sourceFile = "System.json",
                    pathKey = "System.json::variables[$idx]",
                    displayName = "V#${idx.toString().padStart(4, '0')}: $name",
                    dataType = ValueDataType.INT,
                    originalValue = "0"
                )
            }
        }

        val termsObj = obj["terms"] as? JsonObject ?: return
        for (groupKey in listOf("basic", "commands", "params")) {
            termsObj[groupKey]?.jsonArrayOrNull()?.forEachIndexed { idx, el ->
                val text = el.asNonBlankString() ?: return@forEachIndexed
                translations += TranslationEntry(
                    id = "$projectId:System.json:terms.$groupKey[$idx]",
                    projectId = projectId,
                    sourceFile = "System.json",
                    jsonOrBinaryPath = "System.json::terms.$groupKey[$idx]",
                    speaker = "System:$groupKey",
                    originalText = text
                )
            }
        }
        val messagesObj = termsObj["messages"] as? JsonObject ?: return
        for ((msgKey, msgVal) in messagesObj) {
            val text = msgVal.asNonBlankString() ?: continue
            translations += TranslationEntry(
                id = "$projectId:System.json:terms.messages.$msgKey",
                projectId = projectId,
                sourceFile = "System.json",
                jsonOrBinaryPath = "System.json::terms.messages.$msgKey",
                speaker = "System:message",
                originalText = text
            )
        }
    }

    private fun parseMapInfos(file: File, mapNames: MutableMap<Int, String>) {
        val arr = runCatching { json.parseToJsonElement(file.readText()).jsonArray }.getOrNull() ?: return
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val id = obj["id"]?.asIntOrNull() ?: continue
            val name = obj["name"]?.asNonBlankString() ?: continue
            mapNames[id] = name
        }
    }

    private fun parseMapFile(
        projectId: String,
        mapFile: File,
        mapLabel: String,
        switchNames: Map<Int, String>,
        variableNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        warnings: MutableList<String>
    ) {
        val obj = runCatching { json.parseToJsonElement(mapFile.readText()).jsonObject }
            .getOrElse {
                warnings += "Lỗi đọc ${mapFile.name}: ${it.message}"
                return
            }

        obj["displayName"]?.asNonBlankString()?.let { displayName ->
            translations += TranslationEntry(
                id = "$projectId:${mapFile.name}:displayName",
                projectId = projectId,
                sourceFile = mapFile.name,
                jsonOrBinaryPath = "${mapFile.name}::displayName",
                speaker = "Map Name",
                originalText = displayName
            )
        }

        val eventsArr = obj["events"]?.jsonArrayOrNull() ?: return
        for (evEl in eventsArr) {
            val evObj = evEl as? JsonObject ?: continue
            val evId = evObj["id"]?.asIntOrNull() ?: continue
            val evName = evObj["name"]?.asNonBlankString() ?: "EV$evId"
            val pages = evObj["pages"]?.jsonArrayOrNull() ?: continue
            pages.forEachIndexed { pageIdx, pageEl ->
                val list = (pageEl as? JsonObject)?.get("list")?.jsonArrayOrNull() ?: return@forEachIndexed
                parseCommandList(
                    projectId = projectId,
                    sourceFile = mapFile.name,
                    mapOrSectionName = mapLabel,
                    eventId = evId,
                    eventName = evName,
                    pageIndex = pageIdx,
                    pathPrefix = "${mapFile.name}::events[$evId].pages[$pageIdx].list",
                    commands = list,
                    switchNames = switchNames,
                    variableNames = variableNames,
                    events = events,
                    translations = translations,
                    values = values
                )
            }
        }
    }

    private fun parseCommonEventsFile(
        projectId: String,
        file: File,
        switchNames: Map<Int, String>,
        variableNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        warnings: MutableList<String>
    ) {
        val arr = runCatching { json.parseToJsonElement(file.readText()).jsonArray }
            .getOrElse {
                warnings += "Lỗi đọc CommonEvents.json: ${it.message}"
                return
            }

        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val id = obj["id"]?.asIntOrNull() ?: continue
            val name = obj["name"]?.asNonBlankString() ?: "CommonEvent#$id"
            val list = obj["list"]?.jsonArrayOrNull() ?: continue
            parseCommandList(
                projectId = projectId,
                sourceFile = "CommonEvents.json",
                mapOrSectionName = "CommonEvents",
                eventId = id,
                eventName = name,
                pageIndex = 0,
                pathPrefix = "CommonEvents.json::[$id].list",
                commands = list,
                switchNames = switchNames,
                variableNames = variableNames,
                events = events,
                translations = translations,
                values = values
            )
        }
    }

    private fun parseCommandList(
        projectId: String,
        sourceFile: String,
        mapOrSectionName: String,
        eventId: Int,
        eventName: String,
        pageIndex: Int,
        pathPrefix: String,
        commands: JsonArray,
        switchNames: Map<Int, String>,
        variableNames: Map<Int, String>,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        var currentSpeaker: String? = null
        var i = 0
        while (i < commands.size) {
            val cmdObj = commands[i] as? JsonObject
            if (cmdObj == null) {
                i++
                continue
            }
            val code = cmdObj["code"]?.asIntOrNull() ?: 0
            val params = cmdObj["parameters"]?.jsonArrayOrNull() ?: JsonArray(emptyList())

            when (code) {
                101 -> {
                    currentSpeaker = params.getOrNull(4)?.asNonBlankString()
                        ?: params.getOrNull(0)?.asNonBlankString()
                    events += buildEventNode(
                        projectId, sourceFile, mapOrSectionName, eventId, eventName, pageIndex, i, code,
                        EventCommandType.SHOW_TEXT,
                        "TextHeader: speaker=${currentSpeaker ?: "-"}"
                    )
                    i++
                }

                401 -> {
                    val startIdx = i
                    val lines = mutableListOf<String>()
                    while (i < commands.size) {
                        val next = commands[i] as? JsonObject ?: break
                        if (next["code"]?.asIntOrNull() != 401) break
                        val line = next["parameters"]?.jsonArrayOrNull()?.getOrNull(0)?.asStringOrNull() ?: ""
                        lines += line
                        i++
                    }
                    val joined = lines.joinToString("\n")
                    if (joined.isNotBlank()) {
                        val endIdx = i - 1
                        val nodeId = "$projectId:$sourceFile:ev${eventId}_p${pageIndex}_c${startIdx}"
                        events += EventNode(
                            id = nodeId,
                            projectId = projectId,
                            sourceFile = sourceFile,
                            mapOrSectionName = mapOrSectionName,
                            eventId = eventId,
                            eventName = eventName,
                            pageIndex = pageIndex,
                            commandIndex = startIdx,
                            commandCode = 401,
                            commandType = EventCommandType.SHOW_TEXT,
                            rawSummary = "ShowText: ${joined.replace("\n", " / ")}"
                        )
                        translations += TranslationEntry(
                            id = "$projectId:$pathPrefix[$startIdx..$endIdx]",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = "$sourceFile • $eventName",
                            jsonOrBinaryPath = "$pathPrefix[$startIdx..$endIdx]",
                            speaker = currentSpeaker,
                            originalText = joined
                        )
                    }
                }

                102 -> {
                    val choices = params.getOrNull(0)?.jsonArrayOrNull().orEmpty()
                    val nodeId = "$projectId:$sourceFile:ev${eventId}_p${pageIndex}_c$i"
                    val summary = choices.mapNotNull { it.asStringOrNull() }.joinToString(" | ")
                    events += EventNode(
                        id = nodeId,
                        projectId = projectId,
                        sourceFile = sourceFile,
                        mapOrSectionName = mapOrSectionName,
                        eventId = eventId,
                        eventName = eventName,
                        pageIndex = pageIndex,
                        commandIndex = i,
                        commandCode = 102,
                        commandType = EventCommandType.SHOW_CHOICES,
                        rawSummary = "Choices: [$summary]"
                    )
                    choices.forEachIndexed { choiceIdx, choiceEl ->
                        val choiceText = choiceEl.asNonBlankString() ?: return@forEachIndexed
                        translations += TranslationEntry(
                            id = "$projectId:$pathPrefix[$i].choices[$choiceIdx]",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = "$sourceFile • Choice",
                            jsonOrBinaryPath = "$pathPrefix[$i].choices[$choiceIdx]",
                            speaker = "Lựa chọn #${choiceIdx + 1}",
                            originalText = choiceText
                        )
                    }
                    i++
                }

                405 -> {
                    val startIdx = i
                    val lines = mutableListOf<String>()
                    while (i < commands.size) {
                        val next = commands[i] as? JsonObject ?: break
                        if (next["code"]?.asIntOrNull() != 405) break
                        val line = next["parameters"]?.jsonArrayOrNull()?.getOrNull(0)?.asStringOrNull() ?: ""
                        lines += line
                        i++
                    }
                    val joined = lines.joinToString("\n")
                    if (joined.isNotBlank()) {
                        val endIdx = i - 1
                        val nodeId = "$projectId:$sourceFile:ev${eventId}_p${pageIndex}_c${startIdx}"
                        events += EventNode(
                            id = nodeId,
                            projectId = projectId,
                            sourceFile = sourceFile,
                            mapOrSectionName = mapOrSectionName,
                            eventId = eventId,
                            eventName = eventName,
                            pageIndex = pageIndex,
                            commandIndex = startIdx,
                            commandCode = 405,
                            commandType = EventCommandType.SHOW_TEXT,
                            rawSummary = "ScrollText: ${joined.replace("\n", " / ")}"
                        )
                        translations += TranslationEntry(
                            id = "$projectId:$pathPrefix[$startIdx..$endIdx]",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = "$sourceFile • Scroll",
                            jsonOrBinaryPath = "$pathPrefix[$startIdx..$endIdx]",
                            speaker = "Scroll",
                            originalText = joined
                        )
                    }
                }

                121 -> {
                    val startId = params.getOrNull(0)?.asIntOrNull() ?: 0
                    val endId = params.getOrNull(1)?.asIntOrNull() ?: startId
                    val switchVal = params.getOrNull(2)?.asIntOrNull() ?: 0 // 0=ON, 1=OFF
                    val swLabel = switchNames[startId] ?: "Switch#$startId"
                    events += buildEventNode(
                        projectId, sourceFile, mapOrSectionName, eventId, eventName, pageIndex, i, code,
                        EventCommandType.CONTROL_SWITCH,
                        "Switch #$startId..#$endId ($swLabel) = ${if (switchVal == 0) "ON" else "OFF"}"
                    )
                    values += GameValueRecord(
                        id = "$projectId:$pathPrefix[$i].params[2]",
                        projectId = projectId,
                        category = "EventSwitches",
                        sourceFile = sourceFile,
                        pathKey = "$pathPrefix[$i].params[2]",
                        displayName = "$eventName: S#$startId ($swLabel)",
                        dataType = ValueDataType.INT,
                        originalValue = switchVal.toString()
                    )
                    i++
                }

                122 -> {
                    val startId = params.getOrNull(0)?.asIntOrNull() ?: 0
                    val endId = params.getOrNull(1)?.asIntOrNull() ?: startId
                    val op = params.getOrNull(2)?.asIntOrNull() ?: 0
                    val operandType = params.getOrNull(3)?.asIntOrNull() ?: 0
                    val operand = params.getOrNull(4)?.asIntOrNull()
                    val varLabel = variableNames[startId] ?: "Var#$startId"
                    val opStr = when (op) {
                        0 -> "="
                        1 -> "+="
                        2 -> "-="
                        3 -> "*="
                        4 -> "/="
                        else -> "%="
                    }
                    events += buildEventNode(
                        projectId, sourceFile, mapOrSectionName, eventId, eventName, pageIndex, i, code,
                        EventCommandType.CONTROL_VARIABLE,
                        "Variable #$startId..#$endId ($varLabel) $opStr ${operand ?: "?"}"
                    )
                    if (operandType == 0 && operand != null) {
                        values += GameValueRecord(
                            id = "$projectId:$pathPrefix[$i].params[4]",
                            projectId = projectId,
                            category = "EventVariables",
                            sourceFile = sourceFile,
                            pathKey = "$pathPrefix[$i].params[4]",
                            displayName = "$eventName: V#$startId ($varLabel) $opStr",
                            dataType = ValueDataType.INT,
                            originalValue = operand.toString()
                        )
                    }
                    i++
                }

                125 -> {
                    val op = params.getOrNull(0)?.asIntOrNull() ?: 0
                    val operandType = params.getOrNull(1)?.asIntOrNull() ?: 0
                    val amount = params.getOrNull(2)?.asIntOrNull()
                    val sign = if (op == 0) "+" else "-"
                    events += buildEventNode(
                        projectId, sourceFile, mapOrSectionName, eventId, eventName, pageIndex, i, code,
                        EventCommandType.CHANGE_GOLD,
                        "Change Gold: $sign${amount ?: "?"}"
                    )
                    if (operandType == 0 && amount != null) {
                        values += GameValueRecord(
                            id = "$projectId:$pathPrefix[$i].params[2]",
                            projectId = projectId,
                            category = "EventGold",
                            sourceFile = sourceFile,
                            pathKey = "$pathPrefix[$i].params[2]",
                            displayName = "$eventName: Change Gold ($sign)",
                            dataType = ValueDataType.INT,
                            originalValue = amount.toString()
                        )
                    }
                    i++
                }

                126 -> {
                    val itemId = params.getOrNull(0)?.asIntOrNull() ?: 0
                    val op = params.getOrNull(1)?.asIntOrNull() ?: 0
                    val operandType = params.getOrNull(2)?.asIntOrNull() ?: 0
                    val amount = params.getOrNull(3)?.asIntOrNull()
                    val sign = if (op == 0) "+" else "-"
                    events += buildEventNode(
                        projectId, sourceFile, mapOrSectionName, eventId, eventName, pageIndex, i, code,
                        EventCommandType.CHANGE_ITEM,
                        "Change Item #$itemId: $sign${amount ?: "?"}"
                    )
                    if (operandType == 0 && amount != null) {
                        values += GameValueRecord(
                            id = "$projectId:$pathPrefix[$i].params[3]",
                            projectId = projectId,
                            category = "EventItems",
                            sourceFile = sourceFile,
                            pathKey = "$pathPrefix[$i].params[3]",
                            displayName = "$eventName: Item #$itemId ($sign)",
                            dataType = ValueDataType.INT,
                            originalValue = amount.toString()
                        )
                    }
                    i++
                }

                111, 117, 355, 655 -> {
                    val type = when (code) {
                        111 -> EventCommandType.CONDITIONAL_BRANCH
                        117 -> EventCommandType.COMMON_EVENT_CALL
                        else -> EventCommandType.SCRIPT_CALL
                    }
                    events += buildEventNode(
                        projectId, sourceFile, mapOrSectionName, eventId, eventName, pageIndex, i, code,
                        type,
                        "Cmd #$code ${params.take(2).joinToString()}"
                    )
                    i++
                }

                else -> i++
            }
        }
    }

    private fun buildEventNode(
        projectId: String,
        sourceFile: String,
        mapOrSectionName: String,
        eventId: Int,
        eventName: String,
        pageIndex: Int,
        commandIndex: Int,
        commandCode: Int,
        commandType: EventCommandType,
        summary: String
    ) = EventNode(
        id = "$projectId:$sourceFile:ev${eventId}_p${pageIndex}_c${commandIndex}",
        projectId = projectId,
        sourceFile = sourceFile,
        mapOrSectionName = mapOrSectionName,
        eventId = eventId,
        eventName = eventName,
        pageIndex = pageIndex,
        commandIndex = commandIndex,
        commandCode = commandCode,
        commandType = commandType,
        rawSummary = summary
    )

    private fun parseDatabaseArrayFile(
        projectId: String,
        file: File,
        category: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        warnings: MutableList<String>
    ) {
        val arr = runCatching { json.parseToJsonElement(file.readText()).jsonArray }
            .getOrElse {
                warnings += "Lỗi đọc ${file.name}: ${it.message}"
                return
            }

        val textFields = listOf("name", "nickname", "profile", "description", "message1", "message2", "message3", "message4")
        val numericFields = listOf("price", "exp", "gold", "initialLevel", "maxLevel", "tpGain", "speed", "repeats")

        arr.forEachIndexed { idx, el ->
            val obj = el as? JsonObject ?: return@forEachIndexed
            val recordName = obj["name"]?.asNonBlankString() ?: "$category#$idx"

            for (field in textFields) {
                val value = obj[field]?.asNonBlankString() ?: continue
                translations += TranslationEntry(
                    id = "$projectId:${file.name}:[$idx].$field",
                    projectId = projectId,
                    sourceFile = file.name,
                    jsonOrBinaryPath = "${file.name}::[$idx].$field",
                    speaker = "$category • $recordName",
                    originalText = value
                )
            }

            for (numField in numericFields) {
                val num = obj[numField]?.asNumericString() ?: continue
                values += GameValueRecord(
                    id = "$projectId:${file.name}:[$idx].$numField",
                    projectId = projectId,
                    category = category,
                    sourceFile = file.name,
                    pathKey = "${file.name}::[$idx].$numField",
                    displayName = "$recordName — $numField",
                    dataType = ValueDataType.INT,
                    originalValue = num
                )
            }

            // Enemy / Weapon / Armor params: flat Int array [mhp, mmp, atk, def, mat, mdf, agi, luk]
            // Classes params: 2D Int array params[statIndex][level]
            val paramsArr = obj["params"]?.jsonArrayOrNull()
            if (paramsArr != null) {
                val statNames = listOf("MaxHP", "MaxMP", "ATK", "DEF", "MAT", "MDF", "AGI", "LUK")
                val first = paramsArr.firstOrNull()
                if (first is JsonPrimitive) {
                    paramsArr.forEachIndexed { statIdx, pEl ->
                        val v = pEl.asNumericString() ?: return@forEachIndexed
                        val label = statNames.getOrElse(statIdx) { "Param$statIdx" }
                        values += GameValueRecord(
                            id = "$projectId:${file.name}:[$idx].params[$statIdx]",
                            projectId = projectId,
                            category = category,
                            sourceFile = file.name,
                            pathKey = "${file.name}::[$idx].params[$statIdx]",
                            displayName = "$recordName — $label",
                            dataType = ValueDataType.INT,
                            originalValue = v
                        )
                    }
                } else if (first is JsonArray) {
                    paramsArr.forEachIndexed { statIdx, innerEl ->
                        val inner = innerEl.jsonArrayOrNull() ?: return@forEachIndexed
                        val lvl1 = inner.getOrNull(1)?.asNumericString() ?: return@forEachIndexed
                        val label = statNames.getOrElse(statIdx) { "Param$statIdx" }
                        values += GameValueRecord(
                            id = "$projectId:${file.name}:[$idx].params[$statIdx][1]",
                            projectId = projectId,
                            category = category,
                            sourceFile = file.name,
                            pathKey = "${file.name}::[$idx].params[$statIdx][1]",
                            displayName = "$recordName — Lv1 $label",
                            dataType = ValueDataType.INT,
                            originalValue = lvl1
                        )
                    }
                }
            }

            // Enemy dropItems denominator (1/N drop chance)
            obj["dropItems"]?.jsonArrayOrNull()?.forEachIndexed { dropIdx, dropEl ->
                val dropObj = dropEl as? JsonObject ?: return@forEachIndexed
                val kind = dropObj["kind"]?.asIntOrNull() ?: 0
                if (kind > 0) {
                    val denom = dropObj["denominator"]?.asNumericString() ?: return@forEachIndexed
                    values += GameValueRecord(
                        id = "$projectId:${file.name}:[$idx].dropItems[$dropIdx].denominator",
                        projectId = projectId,
                        category = "DropRates",
                        sourceFile = file.name,
                        pathKey = "${file.name}::[$idx].dropItems[$dropIdx].denominator",
                        displayName = "$recordName — Drop #$dropIdx (1/N)",
                        dataType = ValueDataType.INT,
                        originalValue = denom
                    )
                }
            }
        }
    }

    private fun JsonElement.asStringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull

    private fun JsonElement.asNonBlankString(): String? =
        asStringOrNull()?.takeIf { it.isNotBlank() }

    private fun JsonElement.asIntOrNull(): Int? =
        (this as? JsonPrimitive)?.intOrNull

    private fun JsonElement.asNumericString(): String? {
        val prim = this as? JsonPrimitive ?: return null
        if (prim.isString || prim.booleanOrNull != null) return null
        return prim.intOrNull?.toString() ?: prim.doubleOrNull?.toString()
    }

    private fun JsonElement.jsonArrayOrNull(): JsonArray? = this as? JsonArray
}
