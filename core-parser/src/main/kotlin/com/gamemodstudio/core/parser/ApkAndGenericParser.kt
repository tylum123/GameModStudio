package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Parses generic script/config files (`.json`, `.xml`, `.csv`, `.lua`, `.ini`, `.txt`,
 * `.cfg`, `.properties`, `.yaml`, `.yml`, `.js`, `.plist`)
 * for both string translation and key-value modding.
 */
class GenericScriptParser(
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.GENERIC_SCRIPT)

    private val xmlStringRegex = Regex("""<string\s+name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
    private val xmlIntegerRegex = Regex("""<integer\s+name="([^"]+)"[^>]*>\s*(-?\d+)\s*</integer>""")
    private val xmlBoolRegex = Regex("""<bool\s+name="([^"]+)"[^>]*>\s*(true|false)\s*</bool>""", RegexOption.IGNORE_CASE)
    private val plistIntRegex = Regex("""<key>([^<]+)</key>\s*<integer>\s*(-?\d+)\s*</integer>""")
    private val plistRealRegex = Regex("""<key>([^<]+)</key>\s*<real>\s*(-?\d+(?:\.\d+)?)\s*</real>""")
    private val xmlAttrNumericRegex = Regex("""\b([A-Za-z_][A-Za-z0-9_-]*)="(-?\d+(?:\.\d+)?)"""")

    private val luaKeyValRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.+?)\s*,?\s*(?:--.*)?$""")
    private val iniKeyValRegex = Regex("""^\s*([A-Za-z0-9_.-]+)\s*=\s*(.+?)\s*$""")
    private val yamlKeyValRegex = Regex("""^\s*([A-Za-z0-9_.-]+)\s*:\s*(.+?)\s*(?:#.*)?$""")
    private val jsVarRegex = Regex("""^\s*(?:export\s+)?(?:const|let|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(-?\d+(?:\.\d+)?|true|false)\s*;?\s*(?://.*)?$""")
    private val jsPropRegex = Regex("""^\s*(["']?)([A-Za-z_][A-Za-z0-9_]*)\1\s*:\s*(-?\d+(?:\.\d+)?|true|false)\s*,?\s*(?://.*)?$""")

    private val skippedXmlAttrs = setOf("version", "encoding", "id", "minSdkVersion", "targetSdkVersion", "compileSdkVersion")

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()
        val warnings = mutableListOf<String>()

        val supportedExts = setOf(
            "json", "xml", "csv", "lua", "ini", "txt",
            "cfg", "properties", "yaml", "yml", "js", "plist",
            "bytes", "asset"
        )

        val files = rootDir.walkTopDown()
            .filter {
                it.isFile &&
                    !isBuildToolMetadataNoise(it, rootDir) &&
                    it.extension.lowercase() in supportedExts &&
                    it.length() <= 10 * 1024 * 1024
            }
            .sortedBy { it.path }
            .toList()

        for (file in files) {
            if (isLikelyBinaryFile(file)) continue
            val relPath = file.relativeTo(rootDir).path.replace('\\', '/')
            when (file.extension.lowercase()) {
                "json" -> parseJsonFile(projectId, file, relPath, translations, values, warnings)
                "xml", "plist" -> parseXmlFile(projectId, file, relPath, translations, values)
                "csv" -> parseCsvFile(projectId, file, relPath, translations, values)
                "lua" -> parseLuaFile(projectId, file, relPath, events, translations, values)
                "yaml", "yml" -> parseYamlFile(projectId, file, relPath, translations, values)
                "js" -> parseJsFile(projectId, file, relPath, values)
                "ini", "txt", "cfg", "properties" -> parseIniOrTxtFile(projectId, file, relPath, translations, values)
                "bytes", "asset" -> parseTextAssetBySniffing(projectId, file, relPath, translations, values, warnings)
            }
        }

        val categorizedValues = values.map { v ->
            val smartCat = GameplaySmartCategorizer.categorize(v.displayName, v.pathKey, v.category)
            if (smartCat == v.category) v else v.copy(category = smartCat)
        }

        return ParseResult(
            engine = GameEngine.GENERIC_SCRIPT,
            events = events,
            translations = translations,
            values = categorizedValues,
            warnings = warnings
        )
    }

    private fun parseTextAssetBySniffing(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        warnings: MutableList<String>
    ) {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val trimmed = text.trimStart()
        when {
            trimmed.startsWith("{") || trimmed.startsWith("[") ->
                parseJsonFile(projectId, file, relPath, translations, values, warnings)
            trimmed.startsWith("<") ->
                parseXmlFile(projectId, file, relPath, translations, values)
            trimmed.lineSequence().firstOrNull { it.isNotBlank() }?.let { first ->
                first.count { it == ',' } >= 2 && !first.trimStart().startsWith("#")
            } == true ->
                parseCsvFile(projectId, file, relPath, translations, values)
            trimmed.contains("=") ->
                parseIniOrTxtFile(projectId, file, relPath, translations, values)
            else ->
                parseYamlFile(projectId, file, relPath, translations, values)
        }
    }

    private fun isBuildToolMetadataNoise(file: File, rootDir: File): Boolean {
        val rel = runCatching { file.relativeTo(rootDir).path.replace('\\', '/') }.getOrDefault(file.name).lowercase()
        val name = file.name.lowercase()
        if (rel.startsWith("meta-inf/") || rel.contains("/meta-inf/")) return true
        if (rel.startsWith("kotlin/") || rel.startsWith("google/") || rel.startsWith("okhttp3/") || rel.startsWith("org/bouncycastle/")) return true
        if (name == "kotlin-tooling-metadata.json" ||
            name == "build-data.properties" ||
            name == "debugprobeskt.bin" ||
            name == ".gms_stored_entries.txt" ||
            name == "manualtransfile.json" ||
            name == "runtimeinitializeonloads.json" ||
            name == "scriptingassemblies.json" ||
            name == "boot.config" ||
            name == "unity_app_guid" ||
            name.startsWith("firebase-") ||
            name.startsWith("play-services-") ||
            name.startsWith("transport-") ||
            name.endsWith(".version")
        ) return true
        return false
    }

    private fun isLikelyBinaryFile(file: File): Boolean {
        val sample = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(512)
                val read = input.read(buf)
                if (read <= 0) ByteArray(0) else buf.copyOf(read)
            }
        }.getOrNull() ?: return true
        if (sample.isEmpty()) return false

        // Compiled Android Binary XML (AXML) starts with 0x03 0x00 0x08 0x00
        if (sample.size >= 4 &&
            sample[0] == 0x03.toByte() &&
            sample[1] == 0x00.toByte() &&
            sample[2] == 0x08.toByte() &&
            sample[3] == 0x00.toByte()
        ) {
            return true
        }
        return sample.any { it == 0.toByte() }
    }

    private fun parseJsonFile(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        warnings: MutableList<String>
    ) {
        val element = runCatching { json.parseToJsonElement(file.readText(Charsets.UTF_8)) }
            .getOrElse {
                warnings += "Bỏ qua JSON lỗi $relPath: ${it.message}"
                return
            }

        fun walk(el: JsonElement, jsonPath: String, keyHint: String) {
            when (el) {
                is JsonObject -> {
                    for ((k, v) in el) {
                        val nextPath = if (jsonPath.isEmpty()) k else "$jsonPath.$k"
                        walk(v, nextPath, k)
                    }
                }
                is JsonArray -> {
                    el.forEachIndexed { idx, item ->
                        walk(item, "$jsonPath[$idx]", "$keyHint[$idx]")
                    }
                }
                is JsonPrimitive -> {
                    if (el is JsonNull) return
                    val fullPath = "$relPath::$jsonPath"
                    if (el.isString) {
                        val txt = el.contentOrNull.orEmpty()
                        if (txt.isNotBlank() && txt.any { it.isLetter() }) {
                            translations += TranslationEntry(
                                id = "$projectId:$fullPath",
                                projectId = projectId,
                                sourceFile = file.name,
                                jsonOrBinaryPath = fullPath,
                                speaker = keyHint.ifBlank { file.name },
                                originalText = txt
                            )
                        }
                    } else {
                        val boolVal = el.booleanOrNull
                        val intVal = el.intOrNull
                        val dblVal = el.doubleOrNull
                        val (dataType, rawStr) = when {
                            boolVal != null -> ValueDataType.BOOLEAN to boolVal.toString()
                            intVal != null -> ValueDataType.INT to intVal.toString()
                            dblVal != null -> ValueDataType.DOUBLE to dblVal.toString()
                            else -> return
                        }
                        values += GameValueRecord(
                            id = "$projectId:$fullPath",
                            projectId = projectId,
                            category = "JsonValues",
                            sourceFile = file.name,
                            pathKey = fullPath,
                            displayName = keyHint.ifBlank { jsonPath },
                            dataType = dataType,
                            originalValue = rawStr
                        )
                    }
                }
            }
        }

        walk(element, "", file.nameWithoutExtension)
    }

    private fun parseXmlFile(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        for (match in xmlStringRegex.findAll(text)) {
            val key = match.groupValues[1]
            val value = match.groupValues[2].trim()
            if (value.isNotBlank()) {
                val path = "$relPath::xml=$key"
                translations += TranslationEntry(
                    id = "$projectId:$path",
                    projectId = projectId,
                    sourceFile = file.name,
                    jsonOrBinaryPath = path,
                    speaker = key,
                    originalText = value
                )
            }
        }

        for (match in xmlIntegerRegex.findAll(text)) {
            val key = match.groupValues[1]
            val num = match.groupValues[2]
            val path = "$relPath::xml_int=$key"
            values += GameValueRecord(
                id = "$projectId:$path",
                projectId = projectId,
                category = "XmlValues",
                sourceFile = file.name,
                pathKey = path,
                displayName = key,
                dataType = ValueDataType.INT,
                originalValue = num
            )
        }

        for (match in xmlBoolRegex.findAll(text)) {
            val key = match.groupValues[1]
            val boolStr = match.groupValues[2].lowercase()
            val path = "$relPath::xml_bool=$key"
            values += GameValueRecord(
                id = "$projectId:$path",
                projectId = projectId,
                category = "XmlValues",
                sourceFile = file.name,
                pathKey = path,
                displayName = key,
                dataType = ValueDataType.BOOLEAN,
                originalValue = boolStr
            )
        }

        if (file.extension.equals("plist", ignoreCase = true) || text.contains("<plist")) {
            for (match in plistIntRegex.findAll(text)) {
                val key = match.groupValues[1].trim()
                val num = match.groupValues[2]
                val path = "$relPath::plist_int=$key"
                values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = "PlistValues",
                    sourceFile = file.name,
                    pathKey = path,
                    displayName = key,
                    dataType = ValueDataType.INT,
                    originalValue = num
                )
            }
            for (match in plistRealRegex.findAll(text)) {
                val key = match.groupValues[1].trim()
                val num = match.groupValues[2]
                val path = "$relPath::plist_real=$key"
                values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = "PlistValues",
                    sourceFile = file.name,
                    pathKey = path,
                    displayName = key,
                    dataType = ValueDataType.DOUBLE,
                    originalValue = num
                )
            }
        }

        // Numeric attributes in plain XML config files (skipping manifest/header metadata)
        val lines = text.lines()
        lines.forEachIndexed { zeroIdx, line ->
            val lineNum = zeroIdx + 1
            val trimmed = line.trim()
            if (trimmed.startsWith("<?xml") || trimmed.startsWith("<!--") || trimmed.contains("xmlns")) {
                return@forEachIndexed
            }
            for (match in xmlAttrNumericRegex.findAll(line)) {
                val attrName = match.groupValues[1]
                val numStr = match.groupValues[2]
                if (attrName in skippedXmlAttrs || attrName.startsWith("android:")) continue
                val path = "$relPath::line=$lineNum:attr=$attrName"
                val dataType = if (numStr.contains('.')) ValueDataType.DOUBLE else ValueDataType.INT
                values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = "XmlConfig",
                    sourceFile = file.name,
                    pathKey = path,
                    displayName = "$attrName (L$lineNum)",
                    dataType = dataType,
                    originalValue = numStr
                )
            }
        }
    }

    private fun parseCsvFile(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        lines.forEachIndexed { zeroIdx, line ->
            val lineNum = zeroIdx + 1
            if (line.isBlank()) return@forEachIndexed
            val cols = line.split(',')
            cols.forEachIndexed { colIdx, cell ->
                val trimmed = cell.trim().removeSurrounding("\"")
                if (trimmed.isBlank()) return@forEachIndexed
                val num = trimmed.toIntOrNull()
                if (num != null) {
                    val path = "$relPath::row=$lineNum:col=$colIdx"
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "CsvValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = "${file.name} R${lineNum}C${colIdx}",
                        dataType = ValueDataType.INT,
                        originalValue = trimmed
                    )
                } else if (trimmed.any { it.isLetter() } && lineNum > 1) {
                    val path = "$relPath::row=$lineNum:col=$colIdx"
                    translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        sourceFile = file.name,
                        jsonOrBinaryPath = path,
                        speaker = "Row $lineNum",
                        originalText = trimmed
                    )
                }
            }
        }
    }

    private fun parseLuaFile(
        projectId: String,
        file: File,
        relPath: String,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        lines.forEachIndexed { zeroIdx, rawLine ->
            val lineNum = zeroIdx + 1
            val match = luaKeyValRegex.find(rawLine) ?: return@forEachIndexed
            val key = match.groupValues[1]
            val rhs = match.groupValues[2].trim()
            val path = "$relPath::line=$lineNum:key=$key"

            when {
                (rhs.startsWith("\"") && rhs.endsWith("\"")) || (rhs.startsWith("'") && rhs.endsWith("'")) -> {
                    val txt = rhs.substring(1, rhs.length - 1)
                    if (txt.isNotBlank()) {
                        val nodeId = "$projectId:$relPath:lua_$lineNum"
                        events += EventNode(
                            id = nodeId,
                            projectId = projectId,
                            sourceFile = file.name,
                            mapOrSectionName = file.nameWithoutExtension,
                            eventId = lineNum,
                            eventName = key,
                            pageIndex = 0,
                            commandIndex = lineNum,
                            commandCode = 401,
                            commandType = EventCommandType.SCRIPT_CALL,
                            rawSummary = "$key = $rhs"
                        )
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            eventNodeId = nodeId,
                            sourceFile = file.name,
                            jsonOrBinaryPath = path,
                            speaker = key,
                            originalText = txt
                        )
                    }
                }
                rhs.equals("true", true) || rhs.equals("false", true) -> {
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "LuaValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = key,
                        dataType = ValueDataType.BOOLEAN,
                        originalValue = rhs.lowercase()
                    )
                }
                rhs.toIntOrNull() != null -> {
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "LuaValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = key,
                        dataType = ValueDataType.INT,
                        originalValue = rhs
                    )
                }
                rhs.toDoubleOrNull() != null -> {
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "LuaValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = key,
                        dataType = ValueDataType.DOUBLE,
                        originalValue = rhs
                    )
                }
            }
        }
    }

    private fun parseYamlFile(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        lines.forEachIndexed { zeroIdx, rawLine ->
            val lineNum = zeroIdx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("---")) return@forEachIndexed
            val match = yamlKeyValRegex.find(rawLine) ?: return@forEachIndexed
            val key = match.groupValues[1]
            val rhs = match.groupValues[2].trim().removeSurrounding("\"").removeSurrounding("'")
            val path = "$relPath::line=$lineNum:key=$key"

            when {
                rhs.equals("true", true) || rhs.equals("false", true) -> values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = "YamlValues",
                    sourceFile = file.name,
                    pathKey = path,
                    displayName = key,
                    dataType = ValueDataType.BOOLEAN,
                    originalValue = rhs.lowercase()
                )
                rhs.toIntOrNull() != null -> values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = "YamlValues",
                    sourceFile = file.name,
                    pathKey = path,
                    displayName = key,
                    dataType = ValueDataType.INT,
                    originalValue = rhs
                )
                rhs.toDoubleOrNull() != null -> values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = "YamlValues",
                    sourceFile = file.name,
                    pathKey = path,
                    displayName = key,
                    dataType = ValueDataType.DOUBLE,
                    originalValue = rhs
                )
                rhs.any { it.isLetter() } -> translations += TranslationEntry(
                    id = "$projectId:$path",
                    projectId = projectId,
                    sourceFile = file.name,
                    jsonOrBinaryPath = path,
                    speaker = key,
                    originalText = rhs
                )
            }
        }
    }

    private fun parseJsFile(
        projectId: String,
        file: File,
        relPath: String,
        values: MutableList<GameValueRecord>
    ) {
        if (file.length() > 512 * 1024) return
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        lines.forEachIndexed { zeroIdx, rawLine ->
            if (rawLine.length > 500) return@forEachIndexed
            val lineNum = zeroIdx + 1
            val varMatch = jsVarRegex.find(rawLine)
            val propMatch = if (varMatch == null) jsPropRegex.find(rawLine) else null
            val key = varMatch?.groupValues?.get(1) ?: propMatch?.groupValues?.get(2) ?: return@forEachIndexed
            val rhs = varMatch?.groupValues?.get(2) ?: propMatch?.groupValues?.get(3) ?: return@forEachIndexed
            val dataType = when {
                rhs.equals("true", true) || rhs.equals("false", true) -> ValueDataType.BOOLEAN
                rhs.toIntOrNull() != null -> ValueDataType.INT
                rhs.toDoubleOrNull() != null -> ValueDataType.DOUBLE
                else -> return@forEachIndexed
            }
            val path = "$relPath::line=$lineNum:key=$key"
            values += GameValueRecord(
                id = "$projectId:$path",
                projectId = projectId,
                category = "JsValues",
                sourceFile = file.name,
                pathKey = path,
                displayName = key,
                dataType = dataType,
                originalValue = rhs.lowercase().let { if (dataType == ValueDataType.BOOLEAN) it else rhs }
            )
        }
    }

    private fun parseIniOrTxtFile(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        lines.forEachIndexed { zeroIdx, line ->
            val lineNum = zeroIdx + 1
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";") || trimmed.startsWith("[")) {
                return@forEachIndexed
            }
            val kv = iniKeyValRegex.find(trimmed)
            if (kv != null) {
                val key = kv.groupValues[1]
                val v = kv.groupValues[2].trim()
                val path = "$relPath::line=$lineNum:key=$key"
                when {
                    v.toIntOrNull() != null -> values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "ConfigValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = key,
                        dataType = ValueDataType.INT,
                        originalValue = v
                    )
                    v.toDoubleOrNull() != null -> values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "ConfigValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = key,
                        dataType = ValueDataType.DOUBLE,
                        originalValue = v
                    )
                    v.equals("true", true) || v.equals("false", true) -> values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = "ConfigValues",
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = key,
                        dataType = ValueDataType.BOOLEAN,
                        originalValue = v.lowercase()
                    )
                    v.any { it.isLetter() } -> translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        sourceFile = file.name,
                        jsonOrBinaryPath = path,
                        speaker = key,
                        originalText = v
                    )
                }
            } else if (file.extension.equals("txt", true) && trimmed.any { it.isLetter() }) {
                val path = "$relPath::line=$lineNum"
                translations += TranslationEntry(
                    id = "$projectId:$path",
                    projectId = projectId,
                    sourceFile = file.name,
                    jsonOrBinaryPath = path,
                    speaker = "Line $lineNum",
                    originalText = trimmed
                )
            }
        }
    }
}

/**
 * Unpacks an Android `.apk` (or inspects an already unpacked APK directory),
 * parses `res/` + binary `resources.arsc` string pool + `assets/` config/script/engine files,
 * and builds an APK Inspector architecture summary for Event & Mod visibility.
 */
class ApkArchiveParser(
    private val rpgMakerParser: RpgMakerParser = RpgMakerParser(),
    private val wolfParser: WolfRpgParser = WolfRpgParser(),
    private val renPyParser: RenPyParser = RenPyParser(),
    private val godotParser: GodotParser = GodotParser(),
    private val unityParser: UnityParser = UnityParser(),
    private val genericParser: GenericScriptParser = GenericScriptParser()
) : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.ANDROID_APK)

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val unpackedDir = if (rootDir.isFile && rootDir.extension.equals("apk", ignoreCase = true)) {
            val target = File(rootDir.parentFile, "${rootDir.nameWithoutExtension}_unpacked")
            unpackZip(rootDir, target)
            target
        } else {
            rootDir
        }

        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()
        val warnings = mutableListOf<String>()

        // 1. Parse res/ (plain XML/JSON/raw config files)
        val resDir = File(unpackedDir, "res")
        if (resDir.isDirectory) {
            val resResult = genericParser.parse(projectId, resDir)
            translations += prefixTranslations(projectId, "res", resResult.translations)
            values += prefixValues(projectId, "res", resResult.values)
            warnings += resResult.warnings
        }

        // 2. Inspect binary resources.arsc string pool (fallback read-only string discovery if no embedded game script strings exist)
        val arscFile = File(unpackedDir, "resources.arsc")
        val arscTranslations = mutableListOf<TranslationEntry>()
        var arscCount = 0
        if (arscFile.isFile) {
            val arscStrings = extractArscStringPool(arscFile)
            arscStrings.forEachIndexed { idx, s ->
                if (s.any { it.isLetter() } && !s.startsWith("res/") && !s.contains('/')) {
                    val path = "resources.arsc::pool[$idx]"
                    arscTranslations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        sourceFile = "resources.arsc",
                        jsonOrBinaryPath = path,
                        speaker = "APK Resource",
                        originalText = s
                    )
                    arscCount++
                }
            }
        }

        // 3. Parse assets/ (detect embedded RPG Maker, Wolf, Ren'Py, AND parse remaining configs)
        val assetsDir = File(unpackedDir, "assets")
        var detectedEmbeddedEngine: GameEngine? = null
        if (assetsDir.isDirectory) {
            val rpgRootDir = findRpgMakerRoot(assetsDir)
            if (rpgRootDir != null) {
                detectedEmbeddedEngine = if (File(rpgRootDir, "www/data/System.json").isFile) {
                    GameEngine.RPG_MAKER_MV
                } else {
                    GameEngine.RPG_MAKER_MZ
                }
                val rpgDataDir = if (File(rpgRootDir, "www/data/System.json").isFile) {
                    File(rpgRootDir, "www/data")
                } else {
                    File(rpgRootDir, "data")
                }
                val rpgDataPrefix = rpgDataDir.relativeTo(unpackedDir).path.replace('\\', '/')
                val rpgResult = rpgMakerParser.parse(projectId, rpgRootDir)
                events += rpgResult.events
                translations += prefixTranslations(projectId, rpgDataPrefix, rpgResult.translations)
                values += prefixValues(projectId, rpgDataPrefix, rpgResult.values)
                warnings += rpgResult.warnings

                // Also scan non-data config/script files inside assets/
                val genericAssets = genericParser.parse(projectId, assetsDir)
                val prefixedAssets = prefixTranslations(projectId, "assets", genericAssets.translations)
                    .filterNot { it.jsonOrBinaryPath.startsWith("$rpgDataPrefix/") }
                val prefixedAssetValues = prefixValues(projectId, "assets", genericAssets.values)
                    .filterNot { it.pathKey.startsWith("$rpgDataPrefix/") }
                translations += prefixedAssets
                values += prefixedAssetValues
            } else {
                val detector = EngineDetector()
                val assetsEngine = detector.detect(assetsDir)
                detectedEmbeddedEngine = assetsEngine
                val subResult = when (assetsEngine) {
                    GameEngine.WOLF_RPG -> wolfParser.parse(projectId, assetsDir)
                    GameEngine.RENPY -> renPyParser.parse(projectId, assetsDir)
                    GameEngine.GODOT -> godotParser.parse(projectId, assetsDir)
                    GameEngine.UNITY -> unityParser.parse(projectId, assetsDir)
                    else -> genericParser.parse(projectId, assetsDir)
                }
                events += subResult.events
                translations += prefixTranslations(projectId, "assets", subResult.translations)
                values += prefixValues(projectId, "assets", subResult.values)
                warnings += subResult.warnings

                if (assetsEngine == GameEngine.WOLF_RPG || assetsEngine == GameEngine.RENPY ||
                    assetsEngine == GameEngine.GODOT || assetsEngine == GameEngine.UNITY
                ) {
                    val extra = genericParser.parse(projectId, assetsDir)
                    val existingPaths = translations.mapTo(HashSet()) { it.jsonOrBinaryPath }
                    val existingValPaths = values.mapTo(HashSet()) { it.pathKey }
                    translations += prefixTranslations(projectId, "assets", extra.translations)
                        .filterNot { it.jsonOrBinaryPath in existingPaths }
                    values += prefixValues(projectId, "assets", extra.values)
                        .filterNot { it.pathKey in existingValPaths }
                }
            }
        }

        // 4. Scan any top-level script/config files outside res/, assets/, META-INF/
        val topLevelFiles = unpackedDir.listFiles { f ->
            f.isFile && f.extension.lowercase() in setOf("json", "ini", "cfg", "txt", "properties", "yaml", "yml")
        }.orEmpty()
        if (topLevelFiles.isNotEmpty()) {
            val tempRootResult = genericParser.parse(projectId, unpackedDir)
            val existingTransIds = translations.mapTo(HashSet()) { it.id }
            val existingValIds = values.mapTo(HashSet()) { it.id }
            translations += tempRootResult.translations.filter {
                !it.jsonOrBinaryPath.startsWith("res/") &&
                    !it.jsonOrBinaryPath.startsWith("assets/") &&
                    it.id !in existingTransIds
            }
            values += tempLevelFilterValues(tempRootResult.values, existingValIds)
        }

        // Only include read-only Android framework resources.arsc strings when the APK lacks real embedded game dialogue
        if (translations.size < 20 && arscTranslations.isNotEmpty()) {
            translations += arscTranslations
        }

        // 5. APK Inspector & Deep Read-Only Inspectors (Unity Metadata, DEX, Unity .assets)
        val inspection = inspectApkStructure(unpackedDir, detectedEmbeddedEngine, arscCount, values.size, translations.size)
        events += inspection.inspectorEvents.map { node ->
            node.copy(id = "$projectId:${node.id}", projectId = projectId)
        }
        warnings += inspection.warnings

        val metadataFile = unpackedDir.walkTopDown().maxDepth(6).firstOrNull {
            it.isFile && it.name.equals("global-metadata.dat", ignoreCase = true)
        }
        if (metadataFile != null) {
            events += UnityMetadataInspector.inspect(metadataFile).map { node ->
                node.copy(id = "$projectId:${node.id}", projectId = projectId)
            }
        }

        val topDexFiles = unpackedDir.listFiles { f ->
            f.isFile && f.extension.equals("dex", ignoreCase = true)
        }?.sortedBy { it.name }?.take(3).orEmpty()
        for (dex in topDexFiles) {
            events += DexSymbolInspector.inspect(dex).map { node ->
                node.copy(id = "$projectId:${node.id}", projectId = projectId)
            }
        }

        val unityBinData = File(unpackedDir, "assets/bin/Data")
        if (unityBinData.isDirectory) {
            val binaryAssets = unityBinData.listFiles { f ->
                f.isFile && f.extension.equals("assets", ignoreCase = true)
            }?.sortedBy { it.name }?.take(5).orEmpty()
            for (assetFile in binaryAssets) {
                UnityEmbeddedAssetsScanner.scanBinaryAssetsForJsonBlocks(assetFile)?.let { node ->
                    events += node.copy(id = "$projectId:${node.id}", projectId = projectId)
                }
            }
        }

        return ParseResult(
            engine = GameEngine.ANDROID_APK,
            events = events,
            translations = translations,
            values = values,
            warnings = warnings
        )
    }

    private fun tempLevelFilterValues(
        candidates: List<GameValueRecord>,
        existingIds: Set<String>
    ): List<GameValueRecord> = candidates.filter {
        !it.pathKey.startsWith("res/") &&
            !it.pathKey.startsWith("assets/") &&
            it.id !in existingIds
    }

    private fun findRpgMakerRoot(assetsDir: File): File? {
        if (File(assetsDir, "www/data/System.json").isFile || File(assetsDir, "data/System.json").isFile) {
            return assetsDir
        }
        val sysFile = assetsDir.walkTopDown().maxDepth(4).firstOrNull {
            it.isFile && it.name.equals("System.json", ignoreCase = true) &&
                it.parentFile?.name.equals("data", ignoreCase = true)
        } ?: return null
        val dataDir = sysFile.parentFile ?: return null
        return if (dataDir.parentFile?.name.equals("www", ignoreCase = true)) {
            dataDir.parentFile?.parentFile ?: dataDir.parentFile
        } else {
            dataDir.parentFile
        }
    }

    private fun prefixPath(prefix: String, path: String): String {
        if (prefix.isBlank() || path == prefix || path.startsWith("$prefix/")) return path
        return "$prefix/$path"
    }

    private fun prefixTranslations(
        projectId: String,
        prefix: String,
        items: List<TranslationEntry>
    ): List<TranslationEntry> = items.map { entry ->
        val newPath = prefixPath(prefix, entry.jsonOrBinaryPath)
        if (newPath == entry.jsonOrBinaryPath) entry
        else entry.copy(id = "$projectId:$newPath", jsonOrBinaryPath = newPath)
    }

    private fun prefixValues(
        projectId: String,
        prefix: String,
        items: List<GameValueRecord>
    ): List<GameValueRecord> = items.map { v ->
        val newPath = prefixPath(prefix, v.pathKey)
        if (newPath == v.pathKey) v
        else v.copy(id = "$projectId:$newPath", pathKey = newPath)
    }

    private data class ApkInspectionResult(
        val inspectorEvents: List<EventNode>,
        val warnings: List<String>
    )

    private fun inspectApkStructure(
        unpackedDir: File,
        embeddedEngine: GameEngine?,
        arscStringCount: Int,
        extractedValueCount: Int,
        extractedTransCount: Int
    ): ApkInspectionResult {
        val allFiles = unpackedDir.walkTopDown().filter { it.isFile }.toList()
        val dexFiles = allFiles.filter { it.extension.equals("dex", true) && !it.path.contains("${File.separator}assets${File.separator}") }
        val soFiles = allFiles.filter { it.extension.equals("so", true) }
        val il2cpp = soFiles.any { it.name.equals("libil2cpp.so", true) } ||
            allFiles.any { it.name.equals("global-metadata.dat", true) }
        val unityMono = allFiles.any { it.name.equals("Assembly-CSharp.dll", true) }
        val cocos = soFiles.any { it.name.contains("cocos", true) }
        val godot = embeddedEngine == GameEngine.GODOT ||
            allFiles.any {
                it.extension.equals("pck", true) ||
                    it.name.equals("project.godot", true) ||
                    it.name.equals("project.binary", true) ||
                    it.extension.equals("gd", true) ||
                    it.extension.equals("gdc", true)
            } ||
            soFiles.any { it.name.contains("godot", true) }

        val runtimeStack = buildList {
            if (embeddedEngine == GameEngine.RPG_MAKER_MV || embeddedEngine == GameEngine.RPG_MAKER_MZ) {
                add(embeddedEngine.name)
            }
            if (embeddedEngine == GameEngine.WOLF_RPG) add("WOLF RPG")
            if (embeddedEngine == GameEngine.RENPY) add("Ren'Py")
            if (il2cpp) add("Unity IL2CPP (Native C++)")
            if (unityMono) add("Unity Mono (.NET DLL)")
            if (cocos) add("Cocos2d-x Native")
            if (godot) add("Godot Engine")
            if (isEmpty()) add("Android Native DEX")
        }.joinToString(" + ")

        val nodes = mutableListOf<EventNode>()
        nodes += EventNode(
            id = "apk_inspect_1",
            projectId = "",
            sourceFile = "APK Inspector",
            mapOrSectionName = "Cấu trúc APK",
            eventId = 1,
            eventName = "Kiến trúc phát hiện",
            pageIndex = 0,
            commandIndex = 1,
            commandCode = 0,
            commandType = EventCommandType.OTHER,
            rawSummary = "Engine/Runtime: $runtimeStack • ${allFiles.size} file (${dexFiles.size} DEX, ${soFiles.size} .so)"
        )

        nodes += EventNode(
            id = "apk_inspect_2",
            projectId = "",
            sourceFile = "APK Inspector",
            mapOrSectionName = "Cấu trúc APK",
            eventId = 2,
            eventName = "Phạm vi Dịch & Mod",
            pageIndex = 0,
            commandIndex = 2,
            commandCode = 0,
            commandType = EventCommandType.SHOW_TEXT,
            rawSummary = "Dòng dịch: $extractedTransCount (gồm $arscStringCount chuỗi resources.arsc) • Biến Mod rời: $extractedValueCount"
        )

        val archs = soFiles.mapNotNull { it.parentFile?.name }.distinct().sorted()
        if (archs.isNotEmpty() || dexFiles.isNotEmpty()) {
            nodes += EventNode(
                id = "apk_inspect_3",
                projectId = "",
                sourceFile = "APK Inspector",
                mapOrSectionName = "Cấu trúc APK",
                eventId = 3,
                eventName = "Thư viện Native & DEX",
                pageIndex = 0,
                commandIndex = 3,
                commandCode = 0,
                commandType = EventCommandType.SCRIPT_CALL,
                rawSummary = buildString {
                    if (archs.isNotEmpty()) append("ABI: ${archs.joinToString(", ")}")
                    if (dexFiles.isNotEmpty()) {
                        if (isNotEmpty()) append(" | ")
                        append("DEX: ${dexFiles.joinToString(", ") { it.name }}")
                    }
                }
            )
        }

        val inspectWarnings = mutableListOf<String>()
        val hasUnityBinData = File(unpackedDir, "assets/bin/Data").isDirectory
        val isUnityApk = il2cpp || unityMono || hasUnityBinData
        if (isUnityApk) {
            val hasUnityNativeLib = soFiles.any {
                it.name.equals("libunity.so", true) || it.name.equals("libil2cpp.so", true) || it.name.equals("libmain.so", true)
            }
            val streamingDir = File(unpackedDir, "assets/StreamingAssets")
            val streamingCount = if (streamingDir.isDirectory) streamingDir.walkTopDown().count { it.isFile } else 0
            nodes += EventNode(
                id = "apk_inspect_unity_repack",
                projectId = "",
                sourceFile = "APK Inspector",
                mapOrSectionName = "Cấu trúc APK",
                eventId = 4,
                eventName = if (hasUnityNativeLib) "Chẩn đoán Unity APK" else "Cảnh báo Split APK (thiếu thư viện Unity)",
                pageIndex = 0,
                commandIndex = 4,
                commandCode = 0,
                commandType = EventCommandType.OTHER,
                rawSummary = if (!hasUnityNativeLib) {
                    "CẢNH BÁO: Đây là base.apk của gói Split APK/XAPK (thiếu libunity.so). Nếu xuất và cài riêng file này sẽ bị màn hình đen! Hãy gộp thành 1 file APK đầy đủ (Full APK) trước khi nhập."
                } else {
                    "Unity Full APK hợp lệ • StreamingAssets: $streamingCount file. Khi đóng gói APK sẽ tự động giữ nguyên chế độ không nén (STORED) cho assets/bin/Data để tránh màn hình đen."
                }
            )
            if (!hasUnityNativeLib) {
                inspectWarnings += "Phát hiện Split APK Unity thiếu libunity.so — cài riêng sẽ bị màn hình đen. Hãy dùng Full APK đã gộp đủ ABI."
            }
        }
        if (extractedValueCount == 0 && (il2cpp || unityMono || dexFiles.isNotEmpty())) {
            inspectWarnings += "APK dùng kiến trúc $runtimeStack (logic nằm trong .so/.dll/.dex đã biên dịch nên không có biến JSON/Lua rời). Bạn vẫn có thể xem toàn bộ cây file trong tab File APK/Game, sửa file text/config nếu có, dịch text rồi Đóng gói & Ký lại APK (v2/v3)."
        }

        return ApkInspectionResult(nodes, inspectWarnings)
    }

    /**
     * Reads UTF-8/UTF-16 strings from an Android binary ResTable / ResStringPool chunk (`0x0001`).
     */
    fun extractArscStringPool(arscFile: File): List<String> {
        val bytes = runCatching { arscFile.readBytes() }.getOrNull() ?: return emptyList()
        if (bytes.size < 28) return emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        // Locate ResStringPool_header: type = 0x0001, headerSize = 0x001C (28 bytes)
        var offset = 0
        while (offset + 28 <= bytes.size) {
            val type = buf.getShort(offset).toInt() and 0xFFFF
            val headerSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (type == 0x0001 && headerSize == 28 && chunkSize > 28 && offset + chunkSize <= bytes.size) {
                return readStringPoolChunk(bytes, buf, offset)
            }
            // If at ResTable_header (0x0002), advance past table header (12 bytes)
            if (offset == 0 && type == 0x0002 && headerSize >= 12) {
                offset = headerSize
            } else {
                offset += if (chunkSize >= 8 && headerSize > 0 && type == 0x0002) headerSize else 4
            }
        }
        return emptyList()
    }

    private fun readStringPoolChunk(bytes: ByteArray, buf: ByteBuffer, chunkStart: Int): List<String> {
        val stringCount = buf.getInt(chunkStart + 8)
        if (stringCount <= 0 || stringCount > 100_000) return emptyList()
        val flags = buf.getInt(chunkStart + 16)
        val stringsStart = buf.getInt(chunkStart + 20)
        val isUtf8 = (flags and 0x100) != 0
        val offsetsBase = chunkStart + 28
        val dataBase = chunkStart + stringsStart
        if (offsetsBase + stringCount * 4 > bytes.size || dataBase >= bytes.size) return emptyList()

        val result = ArrayList<String>(stringCount)
        for (i in 0 until stringCount) {
            val strRel = buf.getInt(offsetsBase + i * 4)
            var p = dataBase + strRel
            if (p < 0 || p >= bytes.size) continue
            if (isUtf8) {
                // Skip UTF-16 length (1-2 bytes), then read UTF-8 byte length (1-2 bytes)
                val u16 = bytes[p++].toInt() and 0xFF
                if ((u16 and 0x80) != 0 && p < bytes.size) p++
                if (p >= bytes.size) continue
                var byteLen = bytes[p++].toInt() and 0xFF
                if ((byteLen and 0x80) != 0 && p < bytes.size) {
                    byteLen = ((byteLen and 0x7F) shl 8) or (bytes[p++].toInt() and 0xFF)
                }
                if (byteLen > 0 && p + byteLen <= bytes.size) {
                    result += String(bytes, p, byteLen, Charsets.UTF_8)
                }
            } else {
                if (p + 2 > bytes.size) continue
                var charLen = buf.getShort(p).toInt() and 0xFFFF
                p += 2
                if ((charLen and 0x8000) != 0 && p + 2 <= bytes.size) {
                    charLen = ((charLen and 0x7FFF) shl 16) or (buf.getShort(p).toInt() and 0xFFFF)
                    p += 2
                }
                val byteLen = charLen * 2
                if (byteLen > 0 && p + byteLen <= bytes.size) {
                    result += String(bytes, p, byteLen, Charsets.UTF_16LE)
                }
            }
        }
        return result
    }

    companion object {
        const val STORED_ENTRIES_MANIFEST = ".gms_stored_entries.txt"

        fun unpackZip(zipFile: File, targetDir: File) {
            targetDir.mkdirs()
            val canonicalTarget = targetDir.canonicalPath
            val storedEntries = mutableListOf<String>()
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val dest = File(targetDir, entry.name).canonicalFile
                    if (!dest.path.startsWith(canonicalTarget)) {
                        throw SecurityException("Blocked Zip Slip entry: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        dest.mkdirs()
                    } else {
                        if (entry.method == java.util.zip.ZipEntry.STORED) {
                            storedEntries += entry.name.replace('\\', '/')
                        }
                        dest.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }
            if (storedEntries.isNotEmpty()) {
                runCatching {
                    File(targetDir, STORED_ENTRIES_MANIFEST).writeText(
                        storedEntries.joinToString("\n"),
                        Charsets.UTF_8
                    )
                }
            }
        }
    }
}
