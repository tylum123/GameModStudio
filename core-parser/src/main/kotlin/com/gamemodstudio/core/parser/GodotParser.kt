package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.model.ValueDataType
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Full Godot 3/4 parser supporting:
 * - `project.godot` (`[autoload]` Singletons + `[application]` name)
 * - `.godot/global_script_class_cache.cfg` (`class_name` -> script path mapping)
 * - GDScript `.gd` (`const`, `@export var`, `var`, Dictionary catalogs/tables, `func`/`signal` events)
 * - Godot text resources `.tres` / `.tscn` and `.po` Gettext translations
 * - Optional extraction of unencrypted `GDPC` `.pck` archives (`text` scripts/configs)
 */
class GodotParser : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.GODOT)

    private val autoloadEntryRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"\*?res://([^"]+)"\s*$""")
    private val projectNameRegex = Regex("""^\s*config/name\s*=\s*"((?:[^"\\]|\\.)*)"\s*$""")
    private val cacheClassRegex = Regex(""""class"\s*:\s*&?"([^"]+)"""")
    private val cachePathRegex = Regex(""""path"\s*:\s*"res://([^"]+)"""")

    private val gdClassNameRegex = Regex("""^\s*class_name\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val gdSignalRegex = Regex("""^\s*signal\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val gdFuncRegex = Regex("""^\s*(?:static\s+)?func\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
    private val gdVarNumBoolRegex = Regex(
        """^\s*(?:@(?:export(?:_[A-Za-z0-9_]+)?(?:\([^)]*\))?|onready)\s+)*(?:static\s+)?(const|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*[A-Za-z_][A-Za-z0-9_.]*\s*)?(?::=|=)(?!=)\s*(-?\d+(?:\.\d+)?|true|false)\b"""
    )
    private val gdVarStrRegex = Regex(
        """^\s*(?:@(?:export(?:_[A-Za-z0-9_]+)?(?:\([^)]*\))?)\s+)*(?:static\s+)?(const|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*String\s*)?(?::=|=)(?!=)\s*"((?:[^"\\]|\\.)*)"\s*(?:#.*)?$"""
    )
    private val gdDictNumBoolRegex = Regex(""""([A-Za-z0-9_.-]+)"\s*:\s*(-?\d+(?:\.\d+)?|true|false)\b""")
    private val gdDictUnquotedNumBoolRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(-?\d+(?:\.\d+)?|true|false)\s*,\s*(?:#.*)?$""")
    private val gdDictStrRegex = Regex(""""([A-Za-z0-9_.-]+)"\s*:\s*"((?:[^"\\]|\\.)*)"""")

    private val resPropNumBoolRegex = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(-?\d+(?:\.\d+)?|true|false)\s*$""")
    private val resPropStrRegex = Regex("""^(text|title|dialog_text|label|description|placeholder_text|tooltip_text)\s*=\s*"((?:[^"\\]|\\.)*)"\s*$""")

    private val ignoredVarNames = setOf("i", "j", "k", "x", "y", "z", "idx", "index", "_")
    private val ignoredResourceProps = setOf(
        "format", "load_steps", "uid", "id", "position", "scale", "rotation",
        "offset_left", "offset_top", "offset_right", "offset_bottom",
        "anchor_left", "anchor_top", "anchor_right", "anchor_bottom",
        "grow_horizontal", "grow_vertical", "z_index", "layout_mode",
        "theme_override_font_sizes", "size_flags_horizontal", "size_flags_vertical",
        "custom_minimum_size", "visible", "process_mode"
    )
    private val translatableDictKeys = setOf(
        "name", "title", "desc", "description", "text", "label",
        "message", "dialogue", "summary", "hint", "condition_text", "tooltip"
    )
    private val importantFuncHints = listOf(
        "unlock", "event", "save", "load", "add_", "set_", "buy",
        "reward", "gauge", "start", "end", "_ready", "trigger", "achieve", "money", "gold"
    )

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()
        val warnings = mutableListOf<String>()

        if (!rootDir.isDirectory) {
            return ParseResult(GameEngine.GODOT, events, translations, values, listOf("Không tìm thấy thư mục Godot."))
        }

        // If no loose .gd files exist, check for unencrypted .pck archive
        val hasLooseGd = rootDir.walkTopDown().maxDepth(4).any {
            it.isFile && it.extension.equals("gd", ignoreCase = true)
        }
        if (!hasLooseGd) {
            val pckFile = rootDir.walkTopDown().maxDepth(3).firstOrNull {
                it.isFile && it.extension.equals("pck", ignoreCase = true)
            }
            if (pckFile != null) {
                extractUnencryptedPckTextAssets(projectId, pckFile, rootDir, events, warnings)
            }
        }

        val autoloadByRelPath = LinkedHashMap<String, String>().apply {
            putAll(parseProjectGodot(projectId, rootDir, events, translations))
            if (isEmpty()) {
                putAll(parseProjectBinary(projectId, rootDir, events, translations))
            }
        }
        val classNamesByRelPath = parseClassCache(rootDir)

        val supportedExts = setOf("gd", "gdc", "tres", "tscn", "po")
        val files = rootDir.walkTopDown()
            .filter {
                it.isFile &&
                    !it.path.contains("${File.separator}META-INF${File.separator}") &&
                    it.extension.lowercase() in supportedExts &&
                    it.length() <= 5 * 1024 * 1024
            }
            .sortedBy { it.path }
            .toList()

        var compressedGdcCount = 0
        var decodedGdcCount = 0
        for (file in files) {
            val ext = file.extension.lowercase()
            val relPath = file.relativeTo(rootDir).path.replace('\\', '/')
            val logicalResPath = relPath.removePrefix("_gms_pck_extracted/")
            if (ext == "gdc") {
                val gdEquivalent = logicalResPath.removeSuffix(".gdc") + ".gd"
                val gdcStatus = parseGdcBytecode(
                    projectId = projectId,
                    file = file,
                    relPath = relPath,
                    autoloadName = autoloadByRelPath[gdEquivalent] ?: autoloadByRelPath[logicalResPath],
                    cachedClassName = classNamesByRelPath[gdEquivalent] ?: classNamesByRelPath[logicalResPath],
                    translations = translations,
                    values = values
                )
                when (gdcStatus) {
                    GdcParseStatus.DECODED -> decodedGdcCount++
                    GdcParseStatus.COMPRESSED_UNSUPPORTED -> compressedGdcCount++
                    GdcParseStatus.IGNORED -> Unit
                }
                continue
            }
            if (looksBinary(file)) continue
            when (ext) {
                "gd" -> parseGdScript(
                    projectId = projectId,
                    file = file,
                    relPath = relPath,
                    autoloadName = autoloadByRelPath[logicalResPath] ?: autoloadByRelPath[relPath],
                    cachedClassName = classNamesByRelPath[logicalResPath] ?: classNamesByRelPath[relPath],
                    events = events,
                    translations = translations,
                    values = values
                )
                "tres", "tscn" -> parseTextResource(
                    projectId = projectId,
                    file = file,
                    relPath = relPath,
                    translations = translations,
                    values = values
                )
                "po" -> parsePoFile(
                    projectId = projectId,
                    file = file,
                    relPath = relPath,
                    translations = translations
                )
            }
        }

        if (decodedGdcCount > 0) {
            events += EventNode(
                id = "$projectId:godot_gdc_decoded_summary",
                projectId = projectId,
                sourceFile = "Godot Bytecode",
                mapOrSectionName = "Godot Bytecode",
                eventId = 1,
                eventName = "Đã giải mã $decodedGdcCount script .gdc",
                pageIndex = 0,
                commandIndex = 1,
                commandCode = 0,
                commandType = EventCommandType.DATABASE_RECORD,
                rawSummary = "Đã đọc & ánh xạ biến trực tiếp từ $decodedGdcCount file bytecode .gdc. Có thể sửa ngay ở tab Mod nhanh / Tất cả hoặc bật Menu [MOD] nổi khi xuất APK."
            )
        }
        if (compressedGdcCount > 0) {
            events += EventNode(
                id = "$projectId:godot_gdc_compressed_notice",
                projectId = projectId,
                sourceFile = "Godot Bytecode",
                mapOrSectionName = "Godot Bytecode",
                eventId = 2,
                eventName = "$compressedGdcCount file .gdc không thể giải nén",
                pageIndex = 0,
                commandIndex = 2,
                commandCode = 0,
                commandType = EventCommandType.OTHER,
                rawSummary = "Có $compressedGdcCount script .gdc dùng định dạng nén/mã hóa riêng. Hãy bật \"Nhúng Menu Mod nổi [MOD]\" ở tab Chạy & Xuất để chỉnh trực tiếp trong game."
            )
        }

        return ParseResult(
            engine = GameEngine.GODOT,
            events = events,
            translations = translations,
            values = values,
            warnings = warnings
        )
    }

    private fun parseProjectGodot(
        projectId: String,
        rootDir: File,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val projectFile = rootDir.walkTopDown().maxDepth(3).firstOrNull {
            it.isFile && it.name.equals("project.godot", ignoreCase = true)
        } ?: return result

        val relProjectPath = projectFile.relativeTo(rootDir).path.replace('\\', '/')
        var currentSection = ""
        var autoloadIdx = 1

        projectFile.readLines(Charsets.UTF_8).forEachIndexed { zeroIdx, rawLine ->
            val lineNum = zeroIdx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(";")) return@forEachIndexed
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                currentSection = trimmed.substring(1, trimmed.length - 1).trim().lowercase()
                return@forEachIndexed
            }

            if (currentSection == "autoload") {
                autoloadEntryRegex.find(trimmed)?.let { m ->
                    val singletonName = m.groupValues[1]
                    val targetRel = m.groupValues[2].trimStart('/')
                    result[targetRel] = singletonName
                    val nodeId = "$projectId:$relProjectPath:autoload:$singletonName"
                    events += EventNode(
                        id = nodeId,
                        projectId = projectId,
                        sourceFile = projectFile.name,
                        mapOrSectionName = "Godot Autoload",
                        eventId = autoloadIdx++,
                        eventName = singletonName,
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 117,
                        commandType = EventCommandType.COMMON_EVENT_CALL,
                        rawSummary = "Autoload $singletonName → res://$targetRel"
                    )
                }
            } else if (currentSection == "application") {
                projectNameRegex.find(trimmed)?.let { m ->
                    val title = unescapeGdString(m.groupValues[1])
                    if (title.isNotBlank()) {
                        val path = "$relProjectPath::gd_str=$lineNum:key=config/name"
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            sourceFile = projectFile.name,
                            jsonOrBinaryPath = path,
                            speaker = "Godot App Title",
                            originalText = title
                        )
                    }
                }
            }
        }
        return result
    }

    private fun parseClassCache(rootDir: File): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val cacheFile = listOf(
            File(rootDir, ".godot/global_script_class_cache.cfg"),
            File(rootDir, "global_script_class_cache.cfg"),
            File(rootDir, "_gms_pck_extracted/.godot/global_script_class_cache.cfg")
        ).firstOrNull { it.isFile } ?: return map

        var pendingClass: String? = null
        for (rawLine in cacheFile.readLines(Charsets.UTF_8)) {
            cacheClassRegex.find(rawLine)?.let { m ->
                pendingClass = m.groupValues[1]
            }
            cachePathRegex.find(rawLine)?.let { m ->
                val rel = m.groupValues[1].trimStart('/')
                val cls = pendingClass
                if (!cls.isNullOrBlank()) {
                    map[rel] = cls
                }
                pendingClass = null
            }
        }
        return map
    }

    private fun parseGdScript(
        projectId: String,
        file: File,
        relPath: String,
        autoloadName: String?,
        cachedClassName: String?,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        var detectedClassName = cachedClassName ?: autoloadName
        val isSingleton = autoloadName != null || relPath.contains("singleton", ignoreCase = true)
        val isTableFile = relPath.contains("/data/", ignoreCase = true) ||
            relPath.startsWith("data/", ignoreCase = true) ||
            file.nameWithoutExtension.contains("catalog", ignoreCase = true) ||
            file.nameWithoutExtension.contains("table", ignoreCase = true)
        val isConstFile = file.nameWithoutExtension.contains("const", ignoreCase = true)

        var eventCounter = 1
        lines.forEachIndexed { zeroIdx, rawLine ->
            val lineNum = zeroIdx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed

            gdClassNameRegex.find(rawLine)?.let { m ->
                detectedClassName = m.groupValues[1]
            }

            val scopeLabel = detectedClassName ?: file.nameWithoutExtension

            // Signal / important function -> EventNode
            gdSignalRegex.find(rawLine)?.let { m ->
                val sigName = m.groupValues[1]
                events += EventNode(
                    id = "$projectId:$relPath:sig:$lineNum",
                    projectId = projectId,
                    sourceFile = file.name,
                    mapOrSectionName = scopeLabel,
                    eventId = eventCounter++,
                    eventName = "signal $sigName",
                    pageIndex = 0,
                    commandIndex = lineNum,
                    commandCode = 121,
                    commandType = EventCommandType.CONDITIONAL_BRANCH,
                    rawSummary = "signal $sigName ($relPath:$lineNum)"
                )
            }

            gdFuncRegex.find(rawLine)?.let { m ->
                val fnName = m.groupValues[1]
                val lowerFn = fnName.lowercase()
                if (importantFuncHints.any { lowerFn.contains(it) }) {
                    val cmdType = when {
                        lowerFn.contains("money") || lowerFn.contains("gold") || lowerFn.contains("buy") -> EventCommandType.CHANGE_GOLD
                        lowerFn.contains("unlock") || lowerFn.contains("event") || lowerFn.contains("achieve") -> EventCommandType.CONTROL_SWITCH
                        else -> EventCommandType.SCRIPT_CALL
                    }
                    events += EventNode(
                        id = "$projectId:$relPath:fn:$lineNum",
                        projectId = projectId,
                        sourceFile = file.name,
                        mapOrSectionName = scopeLabel,
                        eventId = eventCounter++,
                        eventName = "func $fnName()",
                        pageIndex = 0,
                        commandIndex = lineNum,
                        commandCode = 355,
                        commandType = cmdType,
                        rawSummary = "func $fnName() • $relPath:$lineNum"
                    )
                }
            }

            val isTopLevel = rawLine.firstOrNull()?.isWhitespace() != true
            val hasExportAnnotation = trimmed.startsWith("@export") || trimmed.startsWith("export")

            // 1. const / @export var / top-level var numeric or bool
            val varMatch = gdVarNumBoolRegex.find(rawLine)
            if (varMatch != null && (isTopLevel || hasExportAnnotation || varMatch.groupValues[1] == "const")) {
                val keyword = varMatch.groupValues[1]
                val varName = varMatch.groupValues[2]
                val rawVal = varMatch.groupValues[3]
                if (varName.lowercase() !in ignoredVarNames) {
                    val path = "$relPath::gd_line=$lineNum:var=$varName"
                    val baseCategory = when {
                        isSingleton -> "★ Godot Autoload"
                        isTableFile -> "Godot Tables"
                        keyword == "const" || isConstFile -> "Godot Const"
                        else -> "Godot Vars"
                    }
                    val display = "$scopeLabel.$varName"
                    val smartCategory = GameplaySmartCategorizer.categorize(display, path, baseCategory)
                    val (dt, normVal) = classifyScalarValue(rawVal)
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = smartCategory,
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = display,
                        dataType = dt,
                        originalValue = normVal
                    )
                }
                return@forEachIndexed
            }

            // 2. const / @export var / top-level var String -> TranslationEntry
            val strVarMatch = gdVarStrRegex.find(rawLine)
            if (strVarMatch != null && (isTopLevel || hasExportAnnotation || strVarMatch.groupValues[1] == "const")) {
                val varName = strVarMatch.groupValues[2]
                val rawText = unescapeGdString(strVarMatch.groupValues[3])
                if (isTranslatableText(varName, rawText)) {
                    val path = "$relPath::gd_str=$lineNum:key=$varName"
                    translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        sourceFile = file.name,
                        jsonOrBinaryPath = path,
                        speaker = "$scopeLabel.$varName",
                        originalText = rawText
                    )
                }
                return@forEachIndexed
            }

            // 3. Dictionary entries — supports multi-line AND 1-line dicts like {"name": "Drink", "price": 500, "unlocked": false}
            val dictMatches = gdDictNumBoolRegex.findAll(rawLine).toList()
            val unquotedDict = if (dictMatches.isEmpty()) gdDictUnquotedNumBoolRegex.find(rawLine) else null
            val allNumMatches = if (dictMatches.isNotEmpty()) dictMatches else listOfNotNull(unquotedDict)
            for (dictMatch in allNumMatches) {
                val key = dictMatch.groupValues[1]
                val rawVal = dictMatch.groupValues[2]
                if (key.lowercase() !in ignoredVarNames && key.lowercase() != "id") {
                    val path = "$relPath::gd_dict=$lineNum:key=$key"
                    val baseCategory = when {
                        isSingleton -> "★ Godot Autoload"
                        isTableFile -> "Godot Tables"
                        else -> "Godot Dict"
                    }
                    val display = "$scopeLabel[$key] (L$lineNum)"
                    val smartCategory = GameplaySmartCategorizer.categorize(key, path, baseCategory)
                    val (dt, normVal) = classifyScalarValue(rawVal)
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = smartCategory,
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = display,
                        dataType = dt,
                        originalValue = normVal
                    )
                }
            }

            // 4. Dictionary string entries ("name": "Energy Drink") — supports 1-line dicts alongside numbers
            for (dictStrMatch in gdDictStrRegex.findAll(rawLine)) {
                val key = dictStrMatch.groupValues[1]
                val rawText = unescapeGdString(dictStrMatch.groupValues[2])
                if (isTranslatableDictKeyOrText(key, rawText)) {
                    val path = "$relPath::gd_str=$lineNum:key=$key"
                    translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        sourceFile = file.name,
                        jsonOrBinaryPath = path,
                        speaker = "$scopeLabel.$key",
                        originalText = rawText
                    )
                }
            }
        }
    }

    private fun parseTextResource(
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
            if (trimmed.isEmpty() || trimmed.startsWith("[") || trimmed.startsWith(";")) return@forEachIndexed

            resPropNumBoolRegex.find(trimmed)?.let { m ->
                val key = m.groupValues[1]
                val rawVal = m.groupValues[2]
                if (key.lowercase() !in ignoredResourceProps) {
                    val path = "$relPath::gd_prop=$lineNum:key=$key"
                    val display = "${file.nameWithoutExtension}.$key (L$lineNum)"
                    val smartCat = GameplaySmartCategorizer.categorize(key, path, "Godot Resource")
                    val (dt, normVal) = classifyScalarValue(rawVal)
                    values += GameValueRecord(
                        id = "$projectId:$path",
                        projectId = projectId,
                        category = smartCat,
                        sourceFile = file.name,
                        pathKey = path,
                        displayName = display,
                        dataType = dt,
                        originalValue = normVal
                    )
                }
                return@forEachIndexed
            }

            resPropStrRegex.find(trimmed)?.let { m ->
                val key = m.groupValues[1]
                val rawText = unescapeGdString(m.groupValues[2])
                if (rawText.isNotBlank() && rawText.any { it.isLetter() } && !rawText.startsWith("res://")) {
                    val path = "$relPath::gd_str=$lineNum:key=$key"
                    translations += TranslationEntry(
                        id = "$projectId:$path",
                        projectId = projectId,
                        sourceFile = file.name,
                        jsonOrBinaryPath = path,
                        speaker = "${file.nameWithoutExtension}.$key",
                        originalText = rawText
                    )
                }
            }
        }
    }

    private fun parsePoFile(
        projectId: String,
        file: File,
        relPath: String,
        translations: MutableList<TranslationEntry>
    ) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        var currentMsgId: StringBuilder? = null
        var currentMsgStr: StringBuilder? = null
        var msgStrLineNum = -1
        var mode = 0 // 1 = msgid, 2 = msgstr

        fun flush() {
            val idText = currentMsgId?.toString().orEmpty()
            val strText = currentMsgStr?.toString().orEmpty()
            if (idText.isNotBlank() && msgStrLineNum > 0 && idText.any { it.isLetter() }) {
                val path = "$relPath::po_line=$msgStrLineNum"
                translations += TranslationEntry(
                    id = "$projectId:$path",
                    projectId = projectId,
                    sourceFile = file.name,
                    jsonOrBinaryPath = path,
                    speaker = "PO Gettext",
                    originalText = idText,
                    translatedText = strText.ifBlank { null },
                    status = if (strText.isNotBlank()) TranslationStatus.REVIEWED else TranslationStatus.UNTRANSLATED
                )
            }
            currentMsgId = null
            currentMsgStr = null
            msgStrLineNum = -1
            mode = 0
        }

        lines.forEachIndexed { zeroIdx, rawLine ->
            val lineNum = zeroIdx + 1
            val trimmed = rawLine.trim()
            when {
                trimmed.isEmpty() || trimmed.startsWith("#") -> {
                    if (trimmed.isEmpty()) flush()
                }
                trimmed.startsWith("msgid ") -> {
                    flush()
                    mode = 1
                    currentMsgId = StringBuilder(extractPoQuoted(trimmed.removePrefix("msgid ").trim()))
                }
                trimmed.startsWith("msgstr ") -> {
                    mode = 2
                    msgStrLineNum = lineNum
                    currentMsgStr = StringBuilder(extractPoQuoted(trimmed.removePrefix("msgstr ").trim()))
                }
                trimmed.startsWith("\"") && trimmed.endsWith("\"") -> {
                    val part = extractPoQuoted(trimmed)
                    if (mode == 1) currentMsgId?.append(part)
                    else if (mode == 2) currentMsgStr?.append(part)
                }
            }
        }
        flush()
    }

    private fun extractUnencryptedPckTextAssets(
        projectId: String,
        pckFile: File,
        rootDir: File,
        events: MutableList<EventNode>,
        warnings: MutableList<String>
    ) {
        if (pckFile.length() < 100 || pckFile.length() > 250L * 1024 * 1024) return
        val textExts = setOf("gd", "godot", "cfg", "tres", "tscn", "json", "csv", "po")

        runCatching {
            RandomAccessFile(pckFile, "r").use { raf ->
                val header = ByteArray(100)
                if (raf.read(header) < 96) return@use
                if (header[0] != 'G'.code.toByte() ||
                    header[1] != 'D'.code.toByte() ||
                    header[2] != 'P'.code.toByte() ||
                    header[3] != 'C'.code.toByte()
                ) return@use

                val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val formatVer = buf.getInt(4)
                val flags = if (formatVer >= 2) buf.getInt(20) else 0
                val filesBase = if (formatVer >= 2) buf.getLong(24) else 0L
                val fileCountPos = if (formatVer >= 2) 92L else 84L
                if ((flags and 1) != 0) {
                    warnings += "File ${pckFile.name} đã bật mã hóa thư mục PCK (DIR_ENCRYPTED), cần khóa giải mã của game."
                    return@use
                }

                raf.seek(fileCountPos)
                val countBytes = ByteArray(4)
                raf.readFully(countBytes)
                val fileCount = ByteBuffer.wrap(countBytes).order(ByteOrder.LITTLE_ENDIAN).int
                if (fileCount <= 0 || fileCount > 50_000) return@use

                val outBase = File(rootDir, "_gms_pck_extracted").canonicalFile
                var extractedCount = 0

                for (i in 0 until fileCount) {
                    val lenBytes = ByteArray(4)
                    raf.readFully(lenBytes)
                    val pathLen = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).int
                    if (pathLen <= 0 || pathLen > 2048) break
                    val pathBytes = ByteArray(pathLen)
                    raf.readFully(pathBytes)
                    val rawPath = String(pathBytes, Charsets.UTF_8).trimEnd('\u0000')
                    val metaSize = if (formatVer >= 2) 36 else 32
                    val meta = ByteArray(metaSize)
                    raf.readFully(meta)
                    val mBuf = ByteBuffer.wrap(meta).order(ByteOrder.LITTLE_ENDIAN)
                    val relOffset = mBuf.getLong(0)
                    val fileSize = mBuf.getLong(8)

                    val cleanRel = rawPath.removePrefix("res://").trimStart('/').replace('\\', '/')
                    val ext = cleanRel.substringAfterLast('.', "").lowercase()
                    if (ext in textExts && fileSize in 1..(2L * 1024 * 1024)) {
                        val dest = File(outBase, cleanRel).canonicalFile
                        if (dest.path.startsWith(outBase.path + File.separator)) {
                            val absOff = if (formatVer >= 2) filesBase + relOffset else relOffset
                            if (absOff >= 0 && absOff + fileSize <= raf.length()) {
                                val savedPos = raf.filePointer
                                val data = ByteArray(fileSize.toInt())
                                raf.seek(absOff)
                                raf.readFully(data)
                                raf.seek(savedPos)
                                dest.parentFile?.mkdirs()
                                dest.writeBytes(data)
                                extractedCount++
                            }
                        }
                    }
                }

                if (extractedCount > 0) {
                    events += EventNode(
                        id = "$projectId:pck_extract:${pckFile.name}",
                        projectId = projectId,
                        sourceFile = pckFile.name,
                        mapOrSectionName = "Godot PCK",
                        eventId = 1,
                        eventName = "Đã trích xuất script từ ${pckFile.name}",
                        pageIndex = 0,
                        commandIndex = 1,
                        commandCode = 0,
                        commandType = EventCommandType.OTHER,
                        rawSummary = "Đã bóc $extractedCount tệp script/config từ ${pckFile.name} sang _gms_pck_extracted/"
                    )
                }
            }
        }
    }

    private fun extractPoQuoted(quoted: String): String {
        if (quoted.length < 2) return ""
        return unescapeGdString(quoted.removeSurrounding("\""))
    }

    private fun classifyScalarValue(raw: String): Pair<ValueDataType, String> = when {
        raw.equals("true", true) || raw.equals("false", true) -> ValueDataType.BOOLEAN to raw.lowercase()
        raw.toIntOrNull() != null -> ValueDataType.INT to raw
        else -> ValueDataType.DOUBLE to raw
    }

    private fun isTranslatableText(key: String, text: String): Boolean {
        if (text.isBlank() || text.startsWith("res://") || text.startsWith("user://")) return false
        if (!text.any { it.isLetter() }) return false
        val lowerKey = key.lowercase()
        if (lowerKey.contains("path") || lowerKey.contains("scene") || lowerKey.contains("uid")) return false
        return true
    }

    private fun isTranslatableDictKeyOrText(key: String, text: String): Boolean {
        if (!isTranslatableText(key, text)) return false
        if (key.lowercase() in translatableDictKeys) return true
        return text.contains(' ') || text.any { it.code > 127 }
    }

    private fun unescapeGdString(raw: String): String =
        raw.replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")

    private fun looksBinary(file: File): Boolean {
        val buf = ByteArray(256)
        val n = runCatching { file.inputStream().use { it.read(buf) } }.getOrDefault(-1)
        if (n <= 0) return false
        for (i in 0 until n) {
            if (buf[i] == 0.toByte()) return true
        }
        return false
    }

    private enum class GdcParseStatus { DECODED, COMPRESSED_UNSUPPORTED, IGNORED }

    /**
     * Parses Godot's compiled `project.binary` (`ECFG` magic) to recover `[autoload]` Singletons
     * and `application/config/name` when `project.godot` text is not present in exported APKs.
     *
     * Standard Godot 3/4 ECFG layout (`core/config/project_settings.cpp`):
     * - `0..3`: `"ECFG"`
     * - `4..7`: `count` (uint32 LE)
     * - `8..end`: `count` entries of `(keyLen: u32, keyUtf8, valLen: u32, Variant)`
     */
    private fun parseProjectBinary(
        projectId: String,
        rootDir: File,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val binFile = rootDir.walkTopDown().maxDepth(3).firstOrNull {
            it.isFile && it.name.equals("project.binary", ignoreCase = true)
        } ?: return result

        val bytes = runCatching { binFile.readBytes() }.getOrNull() ?: return result
        if (bytes.size < 12 ||
            bytes[0] != 'E'.code.toByte() ||
            bytes[1] != 'C'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() ||
            bytes[3] != 'G'.code.toByte()
        ) return result

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val relBinPath = binFile.relativeTo(rootDir).path.replace('\\', '/')

        // Try real Godot layout (count at offset 4, entries start at 8) first;
        // fall back to offset 8 only if offset 4 does not yield a valid entry header.
        val countAndStart = resolveEcfgHeader(bytes, buf) ?: return result
        val count = countAndStart.first
        var pos = countAndStart.second
        var autoloadIdx = 1

        for (i in 0 until count) {
            if (pos + 4 > bytes.size) break
            val keyLen = buf.getInt(pos)
            pos += 4
            if (keyLen <= 0 || keyLen > 4096 || pos + keyLen + 4 > bytes.size) break
            val key = String(bytes, pos, keyLen, Charsets.UTF_8)
            pos += keyLen

            val valLen = buf.getInt(pos)
            pos += 4
            if (valLen < 0 || pos + valLen > bytes.size) break
            val valStart = pos
            pos += valLen

            if (valLen >= 8) {
                val vType = buf.getInt(valStart) and 0xFFFF
                if (vType == 4) { // Godot Variant.STRING
                    val sLen = buf.getInt(valStart + 4)
                    if (sLen in 1..4096 && valStart + 8 + sLen <= valStart + valLen) {
                        val strVal = String(bytes, valStart + 8, sLen, Charsets.UTF_8).trimEnd('\u0000')
                        if (key.startsWith("autoload/")) {
                            val singletonName = key.removePrefix("autoload/")
                            val cleanRel = strVal.removePrefix("*").removePrefix("res://").trimStart('/')
                            result[cleanRel] = singletonName
                            events += EventNode(
                                id = "$projectId:$relBinPath:autoload:$singletonName",
                                projectId = projectId,
                                sourceFile = binFile.name,
                                mapOrSectionName = "Godot Autoload",
                                eventId = autoloadIdx++,
                                eventName = singletonName,
                                pageIndex = 0,
                                commandIndex = i + 1,
                                commandCode = 117,
                                commandType = EventCommandType.COMMON_EVENT_CALL,
                                rawSummary = "Autoload $singletonName → res://$cleanRel (project.binary)"
                            )
                        } else if (key == "application/config/name" && strVal.isNotBlank()) {
                            val path = "$relBinPath::ecfg_name"
                            translations += TranslationEntry(
                                id = "$projectId:$path",
                                projectId = projectId,
                                sourceFile = binFile.name,
                                jsonOrBinaryPath = path,
                                speaker = "Godot App Title",
                                originalText = strVal
                            )
                        }
                    }
                }
            }
        }
        return result
    }

    private fun resolveEcfgHeader(bytes: ByteArray, buf: ByteBuffer): Pair<Int, Int>? {
        fun isValidAt(countOffset: Int, startPos: Int): Boolean {
            if (startPos + 8 > bytes.size) return false
            val count = buf.getInt(countOffset)
            if (count <= 0 || count > 50_000) return false
            val firstKeyLen = buf.getInt(startPos)
            if (firstKeyLen !in 1..512 || startPos + 4 + firstKeyLen + 4 > bytes.size) return false
            val sampleKey = String(bytes, startPos + 4, firstKeyLen, Charsets.UTF_8)
            return sampleKey.all { it in '\u0020'..'\u007E' } && (sampleKey.contains('/') || sampleKey.all { it.isLetterOrDigit() || it == '_' })
        }
        if (isValidAt(4, 8)) return buf.getInt(4) to 8
        if (bytes.size >= 16 && isValidAt(8, 12)) return buf.getInt(8) to 12
        return null
    }

    /**
     * Parses Godot 3 & Godot 4 `.gdc` (`GDSC` tokenized GDScript bytecode) — including
     * Godot 4 Zstd-compressed `.gdc` files (`decompressed_size > 0`) — to extract:
     * - Identifier table (auto-detecting UTF-32 LE XOR 0xB6, UTF-8 XOR 0xB6, or plain UTF-8)
     * - Constant table (skipping all Godot 4 Variant types without aborting early)
     * - Token stream correlation (`IDENTIFIER` / `STRING_KEY` -> adjacent `LITERAL` constant)
     *   so binary constants get human-readable variable names (e.g. `ItemCatalog.price`, `PleasureGauge.MAX_GAUGE`).
     */
    private fun parseGdcBytecode(
        projectId: String,
        file: File,
        relPath: String,
        autoloadName: String?,
        cachedClassName: String?,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ): GdcParseStatus {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return GdcParseStatus.IGNORED
        if (bytes.size < 20) return GdcParseStatus.IGNORED
        if (bytes[0] != 'G'.code.toByte() ||
            bytes[1] != 'D'.code.toByte() ||
            bytes[2] != 'S'.code.toByte() ||
            bytes[3] != 'C'.code.toByte()
        ) return GdcParseStatus.IGNORED

        val outerBuf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = outerBuf.getInt(4)
        val isV4 = version >= 100

        val payloadBytes: ByteArray = if (isV4) {
            val decompressedSize = outerBuf.getInt(8)
            val rawBody = bytes.copyOfRange(12, bytes.size)
            if (decompressedSize > 0) {
                ZstdCodec.decompress(rawBody, decompressedSize)
                    ?: return GdcParseStatus.COMPRESSED_UNSUPPORTED
            } else {
                rawBody
            }
        } else {
            bytes.copyOfRange(8, bytes.size)
        }

        if (payloadBytes.size < 16) return GdcParseStatus.IGNORED
        val buf = ByteBuffer.wrap(payloadBytes).order(ByteOrder.LITTLE_ENDIAN)

        val identifierCount = buf.getInt(0)
        val constantCount = buf.getInt(4)
        val lineCount = buf.getInt(8)
        if (identifierCount < 0 || identifierCount > 50_000 || constantCount < 0 || constantCount > 50_000) {
            return GdcParseStatus.IGNORED
        }

        val headerSize: Int
        val columnCount: Int
        val tokenCount: Int
        if (isV4 && payloadBytes.size >= 20) {
            // Standard Godot 4 GDSC contents header is 20 bytes:
            // [0] identifier_count, [4] constant_count, [8] token_line_count,
            // [12] token_column_count (v101+) / reserved (v100), [16] token_count
            val candidateCol = if (version >= 101) buf.getInt(12).coerceIn(0, 500_000) else 0
            val candidateTok = buf.getInt(16)
            val looksValid20 = identifierCount == 0 || looksLikeValidIdLen(payloadBytes, buf, 20)
            if (looksValid20 && candidateTok in 0..2_000_000) {
                headerSize = 20
                columnCount = candidateCol
                tokenCount = candidateTok
            } else {
                headerSize = 16
                columnCount = 0
                tokenCount = buf.getInt(12).coerceIn(0, 2_000_000)
            }
        } else {
            headerSize = 16
            columnCount = 0
            tokenCount = buf.getInt(12).coerceIn(0, 2_000_000)
        }

        var pos = headerSize
        val identifiers = ArrayList<String>(identifierCount.coerceAtMost(4096))
        var detectedIdMode: Int? = null // 1 = UTF32-XOR, 2 = UTF32-RAW, 3 = UTF8-XOR, 4 = UTF8-RAW
        for (i in 0 until identifierCount) {
            if (pos + 4 > payloadBytes.size) return GdcParseStatus.IGNORED
            val len = buf.getInt(pos)
            pos += 4
            if (len < 0 || len > 4096) return GdcParseStatus.IGNORED
            if (len == 0) {
                identifiers += ""
                continue
            }
            if (detectedIdMode == null) {
                detectedIdMode = detectIdentifierEncoding(payloadBytes, pos, len)
            }
            val (decoded, consumed) = decodeIdentifier(payloadBytes, pos, len, detectedIdMode)
                ?: return GdcParseStatus.IGNORED
            pos += consumed
            identifiers += decoded
        }

        val scopeLabel = cachedClassName ?: autoloadName ?: file.nameWithoutExtension
        val isSingleton = autoloadName != null || relPath.contains("singleton", ignoreCase = true)
        val isHighPriorityScript = isSingleton ||
            relPath.contains("/data/", ignoreCase = true) ||
            relPath.startsWith("data/", ignoreCase = true) ||
            file.nameWithoutExtension.contains("const", ignoreCase = true) ||
            file.nameWithoutExtension.contains("catalog", ignoreCase = true) ||
            file.nameWithoutExtension.contains("table", ignoreCase = true) ||
            file.nameWithoutExtension.contains("gauge", ignoreCase = true) ||
            file.nameWithoutExtension.contains("session", ignoreCase = true) ||
            file.nameWithoutExtension.contains("card", ignoreCase = true) ||
            file.nameWithoutExtension.contains("save", ignoreCase = true) ||
            file.nameWithoutExtension.contains("player", ignoreCase = true) ||
            file.nameWithoutExtension.contains("shop", ignoreCase = true) ||
            file.nameWithoutExtension.contains("item", ignoreCase = true) ||
            file.nameWithoutExtension.contains("event", ignoreCase = true) ||
            file.nameWithoutExtension.contains("unlock", ignoreCase = true)
        val baseCategory = when {
            isSingleton -> "★ Godot Autoload"
            isHighPriorityScript -> "Godot Tables"
            else -> "Godot Bytecode"
        }

        data class ExtractedConst(
            val constIdx: Int,
            val tag: String,
            val payloadOff: Int,
            val dataType: ValueDataType,
            val rawValue: String
        )

        val extractedConsts = mutableListOf<ExtractedConst>()
        val stringConstByIdx = HashMap<Int, String>()
        var parsedAllConstants = true

        for (cIdx in 0 until constantCount) {
            if (pos + 4 > payloadBytes.size) {
                parsedAllConstants = false
                break
            }
            val header = buf.getInt(pos)
            pos += 4
            val vType = header and 0xFFFF
            val vFlags = header ushr 16
            val is64 = (vFlags and 1) != 0

            when (vType) {
                0 -> Unit // NIL
                1 -> { // BOOL
                    if (pos + 4 > payloadBytes.size) { parsedAllConstants = false; break }
                    val payloadOff = pos
                    val boolVal = buf.getInt(pos) != 0
                    pos += 4
                    extractedConsts += ExtractedConst(cIdx, "gd_bin_bool", payloadOff, ValueDataType.BOOLEAN, boolVal.toString())
                }
                2 -> { // INT
                    val byteCount = if (is64) 8 else 4
                    if (pos + byteCount > payloadBytes.size) { parsedAllConstants = false; break }
                    val payloadOff = pos
                    val numVal = if (is64) buf.getLong(pos) else buf.getInt(pos).toLong()
                    pos += byteCount
                    extractedConsts += ExtractedConst(
                        cIdx,
                        if (is64) "gd_bin_i64" else "gd_bin_i32",
                        payloadOff,
                        ValueDataType.INT,
                        numVal.toString()
                    )
                }
                3 -> { // FLOAT
                    val byteCount = if (is64) 8 else 4
                    if (pos + byteCount > payloadBytes.size) { parsedAllConstants = false; break }
                    val payloadOff = pos
                    val dblVal = if (is64) buf.getDouble(pos) else buf.getFloat(pos).toDouble()
                    pos += byteCount
                    if (dblVal.isFinite()) {
                        extractedConsts += ExtractedConst(
                            cIdx,
                            if (is64) "gd_bin_f64" else "gd_bin_f32",
                            payloadOff,
                            ValueDataType.DOUBLE,
                            dblVal.toString()
                        )
                    }
                }
                4 -> { // STRING
                    if (pos + 4 > payloadBytes.size) { parsedAllConstants = false; break }
                    val sLen = buf.getInt(pos)
                    pos += 4
                    val padded = (sLen + 3) and 3.inv()
                    if (sLen < 0 || pos + padded > payloadBytes.size) { parsedAllConstants = false; break }
                    val strVal = String(payloadBytes, pos, sLen, Charsets.UTF_8).trimEnd('\u0000')
                    pos += padded
                    stringConstByIdx[cIdx] = strVal
                    if (strVal.isNotBlank() && strVal.any { it.isLetter() } &&
                        !strVal.startsWith("res://") && !strVal.startsWith("user://") &&
                        (strVal.contains(' ') || strVal.any { it.code > 127 })
                    ) {
                        val path = "$relPath::gd_bin_str#$cIdx"
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            sourceFile = file.name,
                            jsonOrBinaryPath = path,
                            speaker = scopeLabel,
                            originalText = strVal
                        )
                    }
                }
                5 -> pos += if (is64) 16 else 8 // VECTOR2
                6 -> pos += 8 // VECTOR2I
                7 -> pos += if (is64) 32 else 16 // RECT2
                8 -> pos += 16 // RECT2I
                9 -> pos += if (is64) 24 else 12 // VECTOR3
                10 -> pos += 12 // VECTOR3I
                11 -> pos += if (is64) 48 else 24 // TRANSFORM2D
                12 -> pos += if (is64) 32 else 16 // VECTOR4
                13 -> pos += 16 // VECTOR4I
                14 -> pos += if (is64) 32 else 16 // PLANE
                15 -> pos += if (is64) 32 else 16 // QUATERNION
                16 -> pos += if (is64) 48 else 24 // AABB
                17 -> pos += if (is64) 72 else 36 // BASIS
                18 -> pos += if (is64) 96 else 48 // TRANSFORM3D
                19 -> pos += if (is64) 128 else 64 // PROJECTION
                20 -> pos += 16 // COLOR (4 floats)
                21 -> { // STRING_NAME
                    if (pos + 4 > payloadBytes.size) { parsedAllConstants = false; break }
                    val sLen = buf.getInt(pos)
                    pos += 4
                    val padded = (sLen + 3) and 3.inv()
                    if (sLen < 0 || pos + padded > payloadBytes.size) { parsedAllConstants = false; break }
                    val strVal = String(payloadBytes, pos, sLen, Charsets.UTF_8).trimEnd('\u0000')
                    pos += padded
                    stringConstByIdx[cIdx] = strVal
                }
                22 -> { // NODE_PATH
                    val nextPos = skipVariantNodePath(payloadBytes, buf, pos)
                    if (nextPos < 0) { parsedAllConstants = false; break }
                    pos = nextPos
                }
                23 -> pos += 8 // RID
                24 -> pos += 4 // OBJECT (null)
                else -> {
                    parsedAllConstants = false
                    break
                }
            }
            if (pos > payloadBytes.size) {
                parsedAllConstants = false
                break
            }
        }

        // Correlate token stream (IDENTIFIER / dict string key -> adjacent LITERAL constant)
        val constNames = if (parsedAllConstants && isV4 && tokenCount > 0) {
            correlateGodot4ConstantNames(
                payloadBytes = payloadBytes,
                buf = buf,
                afterConstantsPos = pos,
                lineCount = lineCount,
                columnCount = columnCount,
                tokenCount = tokenCount,
                identifiers = identifiers,
                stringConstByIdx = stringConstByIdx
            )
        } else {
            emptyMap()
        }

        for (c in extractedConsts) {
            val matchedName = constNames[c.constIdx]
            if (matchedName != null && (matchedName.lowercase() in ignoredVarNames || matchedName.lowercase() in ignoredResourceProps)) {
                continue
            }
            // Keep all named gameplay variables; for unnamed constants, avoid trivial 0/1/-1 or UI noise booleans
            if (matchedName == null) {
                when (c.dataType) {
                    ValueDataType.INT -> {
                        val n = c.rawValue.toLongOrNull() ?: 0L
                        if (n in -1L..1L) continue
                        if (!isHighPriorityScript && n in -10L..10L) continue
                    }
                    ValueDataType.DOUBLE -> {
                        val d = c.rawValue.toDoubleOrNull() ?: 0.0
                        if (d == 0.0 || d == 1.0 || d == -1.0) continue
                    }
                    ValueDataType.BOOLEAN -> {
                        if (!isHighPriorityScript) continue
                    }
                    else -> continue
                }
            }

            val varLabel = matchedName ?: when (c.dataType) {
                ValueDataType.BOOLEAN -> "const_bool#${c.constIdx}"
                ValueDataType.INT -> "const_int#${c.constIdx}"
                ValueDataType.DOUBLE -> "const_float#${c.constIdx}"
                else -> "const#${c.constIdx}"
            }
            val display = "$scopeLabel.$varLabel"
            val path = "$relPath::${c.tag}@${c.payloadOff}"
            val smartCategory = GameplaySmartCategorizer.categorize(
                displayName = matchedName ?: display,
                pathKey = matchedName ?: path,
                defaultCategory = baseCategory
            )
            values += GameValueRecord(
                id = "$projectId:$path",
                projectId = projectId,
                category = smartCategory,
                sourceFile = file.name,
                pathKey = path,
                displayName = display,
                dataType = c.dataType,
                originalValue = c.rawValue
            )
        }

        return GdcParseStatus.DECODED
    }

    private fun looksLikeValidIdLen(bytes: ByteArray, buf: ByteBuffer, pos: Int): Boolean {
        if (pos + 4 > bytes.size) return false
        val len = buf.getInt(pos)
        return len in 1..256 && (pos + 4 + len <= bytes.size)
    }

    private fun detectIdentifierEncoding(bytes: ByteArray, pos: Int, len: Int): Int {
        // 1 = UTF-32 LE XOR 0xB6, 2 = UTF-32 LE raw, 3 = UTF-8 XOR 0xB6, 4 = UTF-8 raw
        if (pos + len * 4 <= bytes.size) {
            val b1 = bytes[pos + 1].toInt() and 0xFF
            val b2 = bytes[pos + 2].toInt() and 0xFF
            val b3 = bytes[pos + 3].toInt() and 0xFF
            if (b1 == 0xB6 && b2 == 0xB6 && b3 == 0xB6) return 1
            if (b1 == 0x00 && b2 == 0x00 && b3 == 0x00) return 2
        }
        if (pos + len <= bytes.size) {
            val xorOk = (0 until minOf(len, 16)).all { i ->
                val ch = (bytes[pos + i].toInt() and 0xFF) xor 0xB6
                ch in 0x20..0x7E || ch >= 0x80
            }
            if (xorOk) return 3
        }
        return 4
    }

    private fun decodeIdentifier(bytes: ByteArray, pos: Int, len: Int, mode: Int): Pair<String, Int>? {
        return when (mode) {
            1, 2 -> {
                val byteCount = len * 4
                if (pos + byteCount > bytes.size) return null
                val xorMask = if (mode == 1) 0xB6 else 0
                val sb = StringBuilder(len)
                for (i in 0 until len) {
                    val base = pos + i * 4
                    val c0 = (bytes[base].toInt() and 0xFF) xor xorMask
                    val c1 = (bytes[base + 1].toInt() and 0xFF) xor xorMask
                    val c2 = (bytes[base + 2].toInt() and 0xFF) xor xorMask
                    val c3 = (bytes[base + 3].toInt() and 0xFF) xor xorMask
                    val cp = c0 or (c1 shl 8) or (c2 shl 16) or (c3 shl 24)
                    if (cp in 1..0x10FFFF && Character.isValidCodePoint(cp)) {
                        sb.appendCodePoint(cp)
                    }
                }
                sb.toString() to byteCount
            }
            3 -> {
                if (pos + len > bytes.size) return null
                val raw = ByteArray(len) { idx -> ((bytes[pos + idx].toInt() and 0xFF) xor 0xB6).toByte() }
                String(raw, Charsets.UTF_8).trimEnd('\u0000') to len
            }
            else -> {
                if (pos + len > bytes.size) return null
                String(bytes, pos, len, Charsets.UTF_8).trimEnd('\u0000') to len
            }
        }
    }

    private fun skipVariantNodePath(bytes: ByteArray, buf: ByteBuffer, startPos: Int): Int {
        var pos = startPos
        if (pos + 4 > bytes.size) return -1
        val nameCountRaw = buf.getInt(pos)
        pos += 4
        if ((nameCountRaw and 0x80000000.toInt()) != 0) {
            val nameCount = nameCountRaw and 0x7FFFFFFF
            if (pos + 8 > bytes.size) return -1
            val subCount = buf.getInt(pos)
            pos += 8 // subCount + flags
            val totalStrings = nameCount + subCount
            if (totalStrings < 0 || totalStrings > 1024) return -1
            for (i in 0 until totalStrings) {
                if (pos + 4 > bytes.size) return -1
                val sLen = buf.getInt(pos)
                pos += 4
                val padded = (sLen + 3) and 3.inv()
                if (sLen < 0 || pos + padded > bytes.size) return -1
                pos += padded
            }
            return pos
        } else {
            val padded = (nameCountRaw + 3) and 3.inv()
            if (nameCountRaw < 0 || pos + padded > bytes.size) return -1
            return pos + padded
        }
    }

    /**
     * Walks the Godot 4 token stream after line/column maps to associate each `LITERAL`
     * constant index with the nearest preceding `IDENTIFIER` or dictionary `STRING` key.
     * In Godot 4 `GDScriptTokenizer::Token::Type`: `IDENTIFIER = 2`, `LITERAL = 3`.
     */
    private fun correlateGodot4ConstantNames(
        payloadBytes: ByteArray,
        buf: ByteBuffer,
        afterConstantsPos: Int,
        lineCount: Int,
        columnCount: Int,
        tokenCount: Int,
        identifiers: List<String>,
        stringConstByIdx: Map<Int, String>
    ): Map<Int, String> {
        val result = HashMap<Int, String>()
        val skipBytes = (lineCount.toLong() + columnCount.toLong()) * 8L
        if (skipBytes < 0 || afterConstantsPos + skipBytes >= payloadBytes.size) return result

        var pos = (afterConstantsPos + skipBytes).toInt()
        var lastCandidateName: String? = null
        var distanceSinceName = 99
        val dictKeyRegex = Regex("""^[A-Za-z_][A-Za-z0-9_.-]{1,40}$""")

        for (t in 0 until tokenCount) {
            if (pos >= payloadBytes.size) break
            val b = payloadBytes[pos].toInt() and 0xFF
            if ((b and 0x80) != 0) {
                if (pos + 4 > payloadBytes.size) break
                val word = buf.getInt(pos)
                pos += 4
                val tokType = word and 0x7F
                val tokData = word ushr 8
                when (tokType) {
                    2 -> { // Token::IDENTIFIER
                        val idName = identifiers.getOrNull(tokData)
                        if (!idName.isNullOrBlank() && idName !in setOf("int", "float", "bool", "String", "Dictionary", "Array", "Node", "var", "const")) {
                            lastCandidateName = idName
                            distanceSinceName = 0
                        } else {
                            distanceSinceName++
                        }
                    }
                    3 -> { // Token::LITERAL
                        val strKey = stringConstByIdx[tokData]
                        if (strKey != null) {
                            if (dictKeyRegex.matches(strKey)) {
                                lastCandidateName = strKey
                                distanceSinceName = 0
                            } else {
                                distanceSinceName++
                            }
                        } else {
                            if (lastCandidateName != null && distanceSinceName <= 4 && !result.containsKey(tokData)) {
                                result[tokData] = lastCandidateName
                            }
                            distanceSinceName++
                        }
                    }
                    else -> distanceSinceName++
                }
            } else {
                pos += 1
                distanceSinceName++
            }
            if (distanceSinceName > 6) {
                lastCandidateName = null
            }
        }
        return result
    }

    companion object {
        /**
         * Patches numeric/boolean constants inside either uncompressed or Godot 4 Zstd-compressed
         * `.gdc` (`GDSC`) bytecode files. Offsets in `patches` are relative to the decompressed
         * GDSC payload (`contents`). Re-compresses with Zstd when the source file was compressed.
         */
        fun patchGdcBinaryBytes(original: ByteArray, patches: List<Pair<String, String>>): ByteArray {
            if (original.size < 16 ||
                original[0] != 'G'.code.toByte() ||
                original[1] != 'D'.code.toByte() ||
                original[2] != 'S'.code.toByte() ||
                original[3] != 'C'.code.toByte()
            ) return original

            val outerBuf = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
            val version = outerBuf.getInt(4)
            val isV4 = version >= 100
            val wasCompressed = isV4 && outerBuf.getInt(8) > 0
            val headerLen = if (isV4) 12 else 8

            val payload: ByteArray = if (wasCompressed) {
                val expectedSize = outerBuf.getInt(8)
                ZstdCodec.decompress(original.copyOfRange(12, original.size), expectedSize) ?: return original
            } else {
                original.copyOfRange(headerLen, original.size)
            }

            val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
            for ((subPath, rawVal) in patches) {
                when {
                    subPath.startsWith("gd_bin_bool@") -> {
                        val off = subPath.removePrefix("gd_bin_bool@").toIntOrNull() ?: continue
                        if (off >= 0 && off + 4 <= payload.size) {
                            val b = if (rawVal.equals("true", true) || rawVal == "1") 1 else 0
                            buf.putInt(off, b)
                        }
                    }
                    subPath.startsWith("gd_bin_i32@") -> {
                        val off = subPath.removePrefix("gd_bin_i32@").toIntOrNull() ?: continue
                        val v = rawVal.toIntOrNull() ?: continue
                        if (off >= 0 && off + 4 <= payload.size) buf.putInt(off, v)
                    }
                    subPath.startsWith("gd_bin_i64@") -> {
                        val off = subPath.removePrefix("gd_bin_i64@").toIntOrNull() ?: continue
                        val v = rawVal.toLongOrNull() ?: continue
                        if (off >= 0 && off + 8 <= payload.size) buf.putLong(off, v)
                    }
                    subPath.startsWith("gd_bin_f32@") -> {
                        val off = subPath.removePrefix("gd_bin_f32@").toIntOrNull() ?: continue
                        val v = rawVal.toFloatOrNull() ?: continue
                        if (off >= 0 && off + 4 <= payload.size) buf.putFloat(off, v)
                    }
                    subPath.startsWith("gd_bin_f64@") -> {
                        val off = subPath.removePrefix("gd_bin_f64@").toIntOrNull() ?: continue
                        val v = rawVal.toDoubleOrNull() ?: continue
                        if (off >= 0 && off + 8 <= payload.size) buf.putDouble(off, v)
                    }
                }
            }

            return if (isV4) {
                val compressedBody = if (wasCompressed) ZstdCodec.compress(payload) else null
                val outBody = compressedBody ?: payload
                val outSizeField = if (compressedBody != null) payload.size else 0
                val out = ByteArray(12 + outBody.size)
                out[0] = 'G'.code.toByte()
                out[1] = 'D'.code.toByte()
                out[2] = 'S'.code.toByte()
                out[3] = 'C'.code.toByte()
                ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(4, version)
                    putInt(8, outSizeField)
                }
                System.arraycopy(outBody, 0, out, 12, outBody.size)
                out
            } else {
                val out = ByteArray(8 + payload.size)
                System.arraycopy(original, 0, out, 0, 8)
                System.arraycopy(payload, 0, out, 8, payload.size)
                out
            }
        }
    }
}
