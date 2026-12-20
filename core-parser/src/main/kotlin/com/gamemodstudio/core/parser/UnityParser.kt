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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Full Unity Engine parser for BOTH PC game folders (`*_Data/`) and Android APKs (`assets/bin/Data/`):
 * 1. Unity Mono `.NET DLL` (`Assembly-CSharp.dll`) ECMA-335 metadata reader (`#US` User Strings + `#Strings` gameplay symbols)
 * 2. Unity `SerializedFile` (`.assets`, format >= 17) `TextAsset` (ClassID 49) extractor & safe binary patcher
 * 3. `StreamingAssets/` & loose text/config extraction (JSON, XML, CSV, INI, YAML, Lua, TXT)
 */
class UnityParser(
    private val genericParser: GenericScriptParser = GenericScriptParser(),
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) : GameEngineParser {

    override val supportedEngines: Set<GameEngine> = setOf(GameEngine.UNITY)

    override suspend fun parse(projectId: String, rootDir: File): ParseResult {
        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()
        val values = mutableListOf<GameValueRecord>()
        val warnings = mutableListOf<String>()

        if (!rootDir.isDirectory) {
            return ParseResult(GameEngine.UNITY, events, translations, values, listOf("Không tìm thấy thư mục Unity."))
        }

        val dataDirs = findUnityDataDirs(rootDir)
        val scanRoots = if (dataDirs.isNotEmpty()) dataDirs else listOf(rootDir)

        // 1. Parse Unity Mono Assembly-CSharp.dll (if present)
        val assemblyDll = scanRoots.firstNotNullOfOrNull { dir ->
            listOf(
                File(dir, "Managed/Assembly-CSharp.dll"),
                File(dir, "Assembly-CSharp.dll")
            ).firstOrNull { it.isFile }
        }
        if (assemblyDll != null) {
            val relDll = assemblyDll.relativeTo(rootDir).path.replace('\\', '/')
            val dllResult = UnityMonoDllInspector.inspect(projectId, assemblyDll, relDll)
            events += dllResult.events
            translations += dllResult.translations
        }

        // 2. Parse Unity IL2CPP global-metadata.dat (if present in PC folder)
        val metadataFile = scanRoots.firstNotNullOfOrNull { dir ->
            File(dir, "Managed/Metadata/global-metadata.dat").takeIf { it.isFile }
                ?: File(dir, "il2cpp_data/Metadata/global-metadata.dat").takeIf { it.isFile }
        }
        if (metadataFile != null) {
            events += UnityMetadataInspector.inspect(metadataFile).map {
                it.copy(id = "$projectId:${it.id}", projectId = projectId)
            }
        }

        // 3. Parse Unity SerializedFile `.assets` for TextAsset (ClassID 49) tables & dialogues
        val assetsFiles = scanRoots.flatMap { dir ->
            dir.listFiles { f ->
                f.isFile &&
                    f.extension.equals("assets", ignoreCase = true) &&
                    f.length() in 64L..(64L * 1024L * 1024L)
            }.orEmpty().toList()
        }.distinctBy { it.canonicalPath }.sortedBy { it.name }.take(24)

        var totalTextAssets = 0
        var totalI2Terms = 0
        for (assetsFile in assetsFiles) {
            val relAssets = assetsFile.relativeTo(rootDir).path.replace('\\', '/')
            val assetsBytes = runCatching { assetsFile.readBytes() }.getOrNull() ?: continue
            val extracted = UnitySerializedAssetsCodec.extractTextAssets(assetsBytes)
                .filterNot { isUnityInternalTextAssetNoise(it.name) }
            if (extracted.isNotEmpty()) {
                totalTextAssets += extracted.size
                val sampleNames = extracted.take(8).joinToString(", ") { it.name.ifBlank { "#${it.pathId}" } }
                events += EventNode(
                    id = "$projectId:uasset_summary:$relAssets",
                    projectId = projectId,
                    sourceFile = assetsFile.name,
                    mapOrSectionName = "Unity TextAssets",
                    eventId = 1,
                    eventName = "${extracted.size} TextAsset trong ${assetsFile.name}",
                    pageIndex = 0,
                    commandIndex = 1,
                    commandCode = 49,
                    commandType = EventCommandType.DATABASE_RECORD,
                    rawSummary = "Đã bóc ${extracted.size} TextAsset có thể sửa/dịch trực tiếp: $sampleNames"
                )
                for (asset in extracted) {
                    parseEmbeddedTextAsset(
                        projectId = projectId,
                        assetsFileName = assetsFile.name,
                        relAssetsPath = relAssets,
                        asset = asset,
                        translations = translations,
                        values = values
                    )
                }
            }
            val i2Sources = UnitySerializedAssetsCodec.extractI2LocalizationSources(assetsBytes)
            for (i2 in i2Sources) {
                totalI2Terms += appendI2SourceTranslations(
                    projectId = projectId,
                    displayContainer = assetsFile.name,
                    relContainerPath = relAssets,
                    unityFsNodeName = null,
                    i2 = i2,
                    events = events,
                    translations = translations
                )
            }
            appendMonoBehaviourTables(
                projectId = projectId,
                displayContainer = assetsFile.name,
                relContainerPath = relAssets,
                unityFsNodeName = null,
                assetsBytes = assetsBytes,
                events = events,
                values = values
            )
        }

        // 3b. Parse UnityFS AssetBundles (data.unity3d, *.unity3d, Addressables *.bundle)
        val bundleRoots = (scanRoots + listOf(File(rootDir, "aa"), File(rootDir, "StreamingAssets/aa")))
            .filter { it.isDirectory }
            .distinctBy { it.canonicalPath }
        val bundleFiles = bundleRoots.flatMap { dir ->
            dir.walkTopDown().maxDepth(4).filter { f ->
                f.isFile &&
                    (f.name.equals("data.unity3d", ignoreCase = true) ||
                        f.extension.equals("unity3d", ignoreCase = true) ||
                        f.extension.equals("bundle", ignoreCase = true)) &&
                    f.length() >= 64L
            }.toList()
        }.distinctBy { it.canonicalPath }.sortedBy { it.name }.take(16)

        var totalBundleTextAssets = 0
        for (bundleFile in bundleFiles) {
            val header = UnityFsBundleCodec.inspectBundle(bundleFile) ?: continue
            val relBundle = bundleFile.relativeTo(rootDir).path.replace('\\', '/')
            val serializedNodes = header.nodes.filter { node ->
                node.isSerializedFile &&
                    node.size in 64L..(32L * 1024L * 1024L) &&
                    !node.name.contains("unity_builtin_extra", ignoreCase = true) &&
                    !node.name.contains("unity default resources", ignoreCase = true)
            }
            var bundleExtracted = 0
            var bundleI2Count = 0
            val sampleAssetNames = mutableListOf<String>()
            for (node in serializedNodes) {
                val nodeBytes = UnityFsBundleCodec.readNodeBytes(bundleFile, header, node) ?: continue
                val extracted = UnitySerializedAssetsCodec.extractTextAssets(nodeBytes)
                    .filterNot { isUnityInternalTextAssetNoise(it.name) }
                if (extracted.isNotEmpty()) {
                    bundleExtracted += extracted.size
                    totalBundleTextAssets += extracted.size
                    for (asset in extracted) {
                        if (sampleAssetNames.size < 8) {
                            sampleAssetNames += "${node.name}/${asset.name.ifBlank { "#${asset.pathId}" }}"
                        }
                        parseEmbeddedTextAsset(
                            projectId = projectId,
                            assetsFileName = "${bundleFile.name}/${node.name}",
                            relAssetsPath = relBundle,
                            asset = asset,
                            translations = translations,
                            values = values,
                            unityFsNodeName = node.name
                        )
                    }
                }
                val i2Sources = UnitySerializedAssetsCodec.extractI2LocalizationSources(nodeBytes)
                for (i2 in i2Sources) {
                    val added = appendI2SourceTranslations(
                        projectId = projectId,
                        displayContainer = "${bundleFile.name}/${node.name}",
                        relContainerPath = relBundle,
                        unityFsNodeName = node.name,
                        i2 = i2,
                        events = events,
                        translations = translations
                    )
                    bundleI2Count += added
                    totalI2Terms += added
                }
                appendMonoBehaviourTables(
                    projectId = projectId,
                    displayContainer = "${bundleFile.name}/${node.name}",
                    relContainerPath = relBundle,
                    unityFsNodeName = node.name,
                    assetsBytes = nodeBytes,
                    events = events,
                    values = values
                )
            }
            val nodeNamesPreview = serializedNodes.take(6).joinToString(", ") { it.name }
            events += EventNode(
                id = "$projectId:unityfs_summary:$relBundle",
                projectId = projectId,
                sourceFile = bundleFile.name,
                mapOrSectionName = "UnityFS Bundle",
                eventId = 1,
                eventName = "${bundleFile.name} (Unity ${header.unityRevision})",
                pageIndex = 0,
                commandIndex = 1,
                commandCode = 49,
                commandType = EventCommandType.DATABASE_RECORD,
                rawSummary = buildString {
                    append("UnityFS v${header.version} • ${header.nodes.size} node (${serializedNodes.size} SerializedFile: $nodeNamesPreview)")
                    if (bundleI2Count > 0) {
                        append(" • Đã bóc $bundleI2Count dòng dịch I2Languages")
                    }
                    if (bundleExtracted > 0) {
                        append(" • Đã bóc $bundleExtracted TextAsset: ${sampleAssetNames.joinToString(", ")}")
                    } else if (bundleI2Count == 0) {
                        append(" • Không có TextAsset văn bản (dữ liệu nằm trong MonoBehaviour/IL2CPP).")
                    }
                }
            )
        }
        totalTextAssets += totalBundleTextAssets

        // 4. Parse StreamingAssets/ & loose config files
        val streamingDirs = scanRoots.map { File(it, "StreamingAssets") }.filter { it.isDirectory }
        val existingTransIds = translations.mapTo(HashSet()) { it.id }
        val existingValIds = values.mapTo(HashSet()) { it.id }
        for (sDir in streamingDirs) {
            val sPrefix = sDir.relativeTo(rootDir).path.replace('\\', '/')
            val res = genericParser.parse(projectId, sDir)
            for (t in res.translations) {
                val prefixedPath = "$sPrefix/${t.jsonOrBinaryPath}"
                val id = "$projectId:$prefixedPath"
                if (existingTransIds.add(id)) {
                    translations += t.copy(id = id, jsonOrBinaryPath = prefixedPath)
                }
            }
            for (v in res.values) {
                val prefixedPath = "$sPrefix/${v.pathKey}"
                val id = "$projectId:$prefixedPath"
                if (existingValIds.add(id)) {
                    val smartCat = GameplaySmartCategorizer.categorize(v.displayName, prefixedPath, v.category)
                    values += v.copy(id = id, pathKey = prefixedPath, category = smartCat)
                }
            }
        }

        // Summary event for PC Unity workspaces
        val archLabel = when {
            assemblyDll != null -> "Unity Mono (.NET Assembly-CSharp.dll)"
            metadataFile != null -> "Unity IL2CPP (Native C++)"
            else -> "Unity Engine"
        }
        events.add(
            0,
            EventNode(
                id = "$projectId:unity_overview",
                projectId = projectId,
                sourceFile = "Unity Inspector",
                mapOrSectionName = "Cấu trúc Unity",
                eventId = 1,
                eventName = archLabel,
                pageIndex = 0,
                commandIndex = 1,
                commandCode = 0,
                commandType = EventCommandType.OTHER,
                rawSummary = "Phát hiện $archLabel • ${assetsFiles.size} file .assets, ${bundleFiles.size} gói UnityFS ($totalTextAssets TextAsset, $totalI2Terms dòng I2Languages) • ${values.size} biến Mod • ${translations.size} dòng dịch."
            )
        )

        return ParseResult(
            engine = GameEngine.UNITY,
            events = events,
            translations = translations,
            values = values,
            warnings = warnings
        )
    }

    private fun appendMonoBehaviourTables(
        projectId: String,
        displayContainer: String,
        relContainerPath: String,
        unityFsNodeName: String?,
        assetsBytes: ByteArray,
        events: MutableList<EventNode>,
        values: MutableList<GameValueRecord>
    ) {
        val tables = UnityMonoBehaviourCodec.extractTables(assetsBytes)
        if (tables.isEmpty()) return

        // Build lightweight lookup from I2Languages terms in the same .assets so ScriptableObject items
        // display their real in-game title (e.g., BS_101 -> "Rose Bath Salt" / Vietnamese translation).
        val i2ItemLookup = buildI2ItemNameLookup(assetsBytes)

        val containerPrefix = if (unityFsNodeName != null) {
            "$relContainerPath::unityfs@node=$unityFsNodeName|"
        } else {
            "$relContainerPath::"
        }
        var totalFields = 0
        for (table in tables) {
            val matchedInGameTitle = resolveInGameTitle(table.objectName, i2ItemLookup)
            val labeledObject = if (matchedInGameTitle != null) {
                "${table.objectName} [$matchedInGameTitle]"
            } else {
                table.objectName
            }
            for (field in table.fields) {
                val pathKey = "${containerPrefix}uasset_mb@pathId=${table.pathId}|off=${field.byteOffset}|type=${field.dataType.name}|field=${field.fieldPath}"
                val displayName = "$labeledObject • ${field.fieldPath}"
                val smartCat = GameplaySmartCategorizer.categorize(displayName, pathKey, "Unity MonoBehaviour")
                values += GameValueRecord(
                    id = "$projectId:$pathKey",
                    projectId = projectId,
                    sourceFile = displayContainer,
                    category = smartCat,
                    displayName = displayName,
                    pathKey = pathKey,
                    dataType = field.dataType,
                    originalValue = field.currentValue
                )
                totalFields++
            }
        }
        if (totalFields > 0) {
            val sampleNames = tables.take(6).joinToString(", ") { it.objectName }
            events += EventNode(
                id = "$projectId:uasset_mb_summary:$displayContainer",
                projectId = projectId,
                sourceFile = displayContainer,
                mapOrSectionName = "Unity Data-Tables",
                eventId = 2,
                eventName = "${tables.size} bảng MonoBehaviour ($totalFields biến)",
                pageIndex = 0,
                commandIndex = 2,
                commandCode = 114,
                commandType = EventCommandType.DATABASE_RECORD,
                rawSummary = "Đã trích $totalFields biến có thể chỉnh trực tiếp từ ${tables.size} ScriptableObject/MonoBehaviour: $sampleNames"
            )
        }
    }

    private fun buildI2ItemNameLookup(assetsBytes: ByteArray): Map<String, String> {
        val lookup = LinkedHashMap<String, String>()
        val i2Sources = UnitySerializedAssetsCodec.extractI2LocalizationSources(assetsBytes)
        for (src in i2Sources) {
            for (term in src.terms) {
                val rawVal = term.primaryText.trim()
                    .ifBlank { term.languages.firstOrNull { it.isNotBlank() }?.trim().orEmpty() }
                if (rawVal.length !in 2..48 || rawVal.contains('\n')) continue
                val key = term.termKey.trim()
                val leaf = key.substringAfterLast('/').lowercase()
                if (leaf.length >= 3 && !leaf.contains("desc") && !leaf.contains("explain") && !leaf.contains("info")) {
                    lookup.putIfAbsent(leaf, rawVal)
                }
                val normFull = key.lowercase().replace('/', '_')
                if (!normFull.contains("desc") && !normFull.contains("explain")) {
                    lookup.putIfAbsent(normFull, rawVal)
                }
            }
        }
        return lookup
    }

    private fun resolveInGameTitle(objectName: String, lookup: Map<String, String>): String? {
        if (lookup.isEmpty()) return null
        val lower = objectName.lowercase()
        lookup[lower]?.let { return it }
        // Try trailing code patterns like "bs_101", "item_900", "200", "hamburg"
        val parts = lower.split('_').filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val lastTwo = "${parts[parts.size - 2]}_${parts.last()}"
            lookup[lastTwo]?.let { return it }
            val firstTwo = "${parts[0]}_${parts[1]}"
            lookup[firstTwo]?.let { return it }
        }
        // Check keys that end with "_<id>" or match lastTwo cleanly
        for ((k, v) in lookup) {
            if (parts.size >= 2) {
                val code = "${parts[parts.size - 2]}_${parts.last()}"
                if (k == code || k.endsWith("_$code") || k.startsWith("${code}_name")) return v
            }
        }
        return null
    }

    private fun findUnityDataDirs(rootDir: File): List<File> {
        val dirs = mutableListOf<File>()
        val binData = File(rootDir, "bin/Data")
        if (binData.isDirectory) dirs += binData
        if (File(rootDir, "globalgamemanagers").isFile ||
            File(rootDir, "data.unity3d").isFile ||
            File(rootDir, "resources.assets").isFile ||
            File(rootDir, "Managed/Assembly-CSharp.dll").isFile
        ) {
            dirs += rootDir
        }
        rootDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name.endsWith("_Data", ignoreCase = true)) {
                dirs += child
            }
        }
        return dirs.distinctBy { it.canonicalPath }
    }

    private fun isUnityInternalTextAssetNoise(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.startsWith("linebreaking ") ||
            n == "performancetestruninfo" ||
            n == "performancetestrunsettings"
    }

    private fun appendI2SourceTranslations(
        projectId: String,
        displayContainer: String,
        relContainerPath: String,
        unityFsNodeName: String?,
        i2: UnityI2Source,
        events: MutableList<EventNode>,
        translations: MutableList<TranslationEntry>
    ): Int {
        val prefix = if (unityFsNodeName != null) {
            "$relContainerPath::unityfs@node=$unityFsNodeName|uasset_i2@pathId=${i2.pathId}"
        } else {
            "$relContainerPath::uasset_i2@pathId=${i2.pathId}"
        }
        var added = 0
        for (term in i2.terms) {
            val path = "$prefix|termIdx=${term.termIndex}|langIdx=${term.primaryLangIndex}"
            translations += TranslationEntry(
                id = "$projectId:$path",
                projectId = projectId,
                sourceFile = "$displayContainer/${i2.assetName}",
                jsonOrBinaryPath = path,
                speaker = term.termKey.take(64),
                originalText = term.primaryText
            )
            added++
        }
        if (added > 0) {
            events += EventNode(
                id = "$projectId:i2loc:$prefix",
                projectId = projectId,
                sourceFile = "$displayContainer/${i2.assetName}",
                mapOrSectionName = "Unity I2 Localization",
                eventId = 1,
                eventName = "${i2.assetName} ($added dòng thoại/UI)",
                pageIndex = 0,
                commandIndex = 1,
                commandCode = 114,
                commandType = EventCommandType.SHOW_TEXT,
                rawSummary = "Đã bóc $added chuỗi hội thoại & giao diện từ I2 Localization (${i2.assetName}). Có thể dịch trực tiếp bằng DeepSeek rồi xuất APK tiếng Việt!"
            )
        }
        return added
    }

    private fun parseEmbeddedTextAsset(
        projectId: String,
        assetsFileName: String,
        relAssetsPath: String,
        asset: UnityTextAsset,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>,
        unityFsNodeName: String? = null
    ) {
        val text = asset.textContent.trim()
        if (text.isEmpty()) return
        val label = asset.name.ifBlank { "TextAsset_${asset.pathId}" }
        val basePrefix = if (unityFsNodeName != null) {
            "$relAssetsPath::unityfs@node=$unityFsNodeName|uasset_text@pathId=${asset.pathId}|name=$label|"
        } else {
            "$relAssetsPath::uasset_text@pathId=${asset.pathId}|name=$label|"
        }

        when {
            text.startsWith("{") || text.startsWith("[") -> {
                val rootEl = runCatching { json.parseToJsonElement(text) }.getOrNull()
                if (rootEl != null) {
                    walkEmbeddedJson(
                        projectId = projectId,
                        assetsFileName = assetsFileName,
                        assetName = label,
                        basePrefix = basePrefix,
                        el = rootEl,
                        jsonPath = "",
                        keyHint = label,
                        translations = translations,
                        values = values
                    )
                    return
                }
            }
        }

        // Line-based key=value or CSV or plain dialogue inside TextAsset
        val lines = asset.textContent.lines()
        val kvRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_.-]{1,48})\s*=\s*(-?\d+(?:\.\d+)?|true|false)\s*$""", RegexOption.IGNORE_CASE)
        lines.forEachIndexed { idx, rawLine ->
            val lineNum = idx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) return@forEachIndexed
            val kv = kvRegex.find(trimmed)
            if (kv != null) {
                val key = kv.groupValues[1]
                val rawVal = kv.groupValues[2]
                val path = "${basePrefix}line=$lineNum:key=$key"
                val (dt, norm) = when {
                    rawVal.equals("true", true) || rawVal.equals("false", true) -> ValueDataType.BOOLEAN to rawVal.lowercase()
                    rawVal.toIntOrNull() != null -> ValueDataType.INT to rawVal
                    else -> ValueDataType.DOUBLE to rawVal
                }
                val display = "$label.$key"
                values += GameValueRecord(
                    id = "$projectId:$path",
                    projectId = projectId,
                    category = GameplaySmartCategorizer.categorize(display, path, "Unity TextAsset"),
                    sourceFile = "$assetsFileName/$label",
                    pathKey = path,
                    displayName = display,
                    dataType = dt,
                    originalValue = norm
                )
            } else if (trimmed.length in 2..400 && trimmed.any { it.isLetter() } &&
                (trimmed.contains(' ') || trimmed.any { it.code > 127 }) &&
                !trimmed.startsWith("<") && !trimmed.contains("://")
            ) {
                val path = "${basePrefix}line=$lineNum"
                translations += TranslationEntry(
                    id = "$projectId:$path",
                    projectId = projectId,
                    sourceFile = "$assetsFileName/$label",
                    jsonOrBinaryPath = path,
                    speaker = label,
                    originalText = trimmed
                )
            }
        }
    }

    private fun walkEmbeddedJson(
        projectId: String,
        assetsFileName: String,
        assetName: String,
        basePrefix: String,
        el: JsonElement,
        jsonPath: String,
        keyHint: String,
        translations: MutableList<TranslationEntry>,
        values: MutableList<GameValueRecord>
    ) {
        when (el) {
            is JsonObject -> {
                for ((k, v) in el) {
                    val next = if (jsonPath.isEmpty()) k else "$jsonPath.$k"
                    walkEmbeddedJson(projectId, assetsFileName, assetName, basePrefix, v, next, k, translations, values)
                }
            }
            is JsonArray -> {
                el.forEachIndexed { idx, item ->
                    walkEmbeddedJson(projectId, assetsFileName, assetName, basePrefix, item, "$jsonPath[$idx]", "$keyHint[$idx]", translations, values)
                }
            }
            is JsonPrimitive -> {
                if (el is JsonNull) return
                val fullPath = "${basePrefix}json=$jsonPath"
                if (el.isString) {
                    val txt = el.contentOrNull.orEmpty()
                    if (txt.isNotBlank() && txt.any { it.isLetter() } &&
                        !txt.startsWith("http") && !txt.startsWith("Assets/") &&
                        (txt.contains(' ') || txt.any { it.code > 127 } || keyHint.lowercase() in setOf("name", "title", "desc", "description", "text", "dialogue", "message"))
                    ) {
                        translations += TranslationEntry(
                            id = "$projectId:$fullPath",
                            projectId = projectId,
                            sourceFile = "$assetsFileName/$assetName",
                            jsonOrBinaryPath = fullPath,
                            speaker = "$assetName.$keyHint",
                            originalText = txt
                        )
                    }
                } else {
                    val boolVal = el.booleanOrNull
                    val intVal = el.intOrNull
                    val dblVal = el.doubleOrNull
                    val (dt, raw) = when {
                        boolVal != null -> ValueDataType.BOOLEAN to boolVal.toString()
                        intVal != null -> ValueDataType.INT to intVal.toString()
                        dblVal != null -> ValueDataType.DOUBLE to dblVal.toString()
                        else -> return
                    }
                    val display = "$assetName.$keyHint"
                    values += GameValueRecord(
                        id = "$projectId:$fullPath",
                        projectId = projectId,
                        category = GameplaySmartCategorizer.categorize(display, fullPath, "Unity TextAsset"),
                        sourceFile = "$assetsFileName/$assetName",
                        pathKey = fullPath,
                        displayName = display,
                        dataType = dt,
                        originalValue = raw
                    )
                }
            }
        }
    }
}

data class UnityTextAsset(
    val pathId: Long,
    val name: String,
    val textContent: String
)

data class UnitySerializedObjectSlice(
    val pathId: Long,
    val classId: Int,
    val bytes: ByteArray,
    val order: ByteOrder
)

/**
 * Pure-Kotlin reader & non-destructive binary patcher for Unity `SerializedFile` (`.assets`)
 * targeting `TextAsset` (`classId == 49`, Unity format 17..22+ / Unity 2017–Unity 6).
 */
object UnitySerializedAssetsCodec {

    private const val CLASS_ID_TEXT_ASSET = 49
    private const val CLASS_ID_MONO_BEHAVIOUR = 114

    private data class ParsedObjectEntry(
        val pathId: Long,
        val byteStart: Long,
        val byteSize: Int,
        val classId: Int,
        val byteStartMetaOffset: Int,
        val byteSizeMetaOffset: Int
    )

    private data class ParsedAssetsHeader(
        val version: Int,
        val dataOffset: Long,
        val isBigEndianMeta: Boolean,
        val objects: List<ParsedObjectEntry>
    )

    fun extractTextAssets(assetsFile: File): List<UnityTextAsset> {
        val bytes = runCatching { assetsFile.readBytes() }.getOrNull() ?: return emptyList()
        return extractTextAssets(bytes)
    }

    fun extractTextAssets(bytes: ByteArray): List<UnityTextAsset> {
        val parsed = parseHeaderAndObjects(bytes) ?: return emptyList()
        val objOrder = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val buf = ByteBuffer.wrap(bytes).order(objOrder)
        val result = mutableListOf<UnityTextAsset>()

        for (obj in parsed.objects) {
            if (obj.classId != CLASS_ID_TEXT_ASSET) continue
            val absStart = (parsed.dataOffset + obj.byteStart).toInt()
            val absEnd = absStart + obj.byteSize
            if (absStart < 0 || absEnd > bytes.size || obj.byteSize < 8) continue

            val (name, scriptBytes) = decodeTextAssetPayload(bytes, buf, absStart, absEnd) ?: continue
            if (scriptBytes.isEmpty() || scriptBytes.size > 2 * 1024 * 1024) continue
            if (!looksLikeUtf8Text(scriptBytes)) continue
            result += UnityTextAsset(
                pathId = obj.pathId,
                name = name,
                textContent = String(scriptBytes, Charsets.UTF_8)
            )
        }
        return result
    }

    fun extractI2LocalizationSources(bytes: ByteArray): List<UnityI2Source> {
        val parsed = parseHeaderAndObjects(bytes) ?: return emptyList()
        val objOrder = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val result = mutableListOf<UnityI2Source>()

        for (obj in parsed.objects) {
            if (obj.classId != CLASS_ID_MONO_BEHAVIOUR) continue
            val absStart = (parsed.dataOffset + obj.byteStart).toInt()
            val absEnd = absStart + obj.byteSize
            if (absStart < 0 || absEnd > bytes.size || obj.byteSize < 64) continue

            // Quick header name sniff before copying whole MonoBehaviour payload
            val nameLen = ByteBuffer.wrap(bytes, absStart + 28, 4).order(objOrder).int
            if (nameLen !in 4..128 || absStart + 32 + nameLen > absEnd) continue
            val mName = String(bytes, absStart + 32, nameLen, Charsets.UTF_8)
            if (!mName.contains("I2Languages", ignoreCase = true) &&
                !mName.contains("LanguageSource", ignoreCase = true)
            ) {
                continue
            }
            val payload = bytes.copyOfRange(absStart, absEnd)
            UnityI2LocalizationCodec.extractI2Source(obj.pathId, payload, objOrder)?.let { result += it }
        }
        return result
    }

    fun extractRawObjectBytes(bytes: ByteArray, pathId: Long): Pair<ByteArray, ByteOrder>? {
        val parsed = parseHeaderAndObjects(bytes) ?: return null
        val objOrder = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val obj = parsed.objects.firstOrNull { it.pathId == pathId } ?: return null
        val absStart = (parsed.dataOffset + obj.byteStart).toInt()
        val absEnd = absStart + obj.byteSize
        if (absStart < 0 || absEnd > bytes.size) return null
        return bytes.copyOfRange(absStart, absEnd) to objOrder
    }

    fun listObjectsWithBytes(bytes: ByteArray): List<UnitySerializedObjectSlice> {
        val parsed = parseHeaderAndObjects(bytes) ?: return emptyList()
        val objOrder = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val result = ArrayList<UnitySerializedObjectSlice>(parsed.objects.size.coerceAtMost(512))
        for (obj in parsed.objects) {
            if (obj.classId != CLASS_ID_MONO_BEHAVIOUR && obj.classId != 128) continue
            val absStart = (parsed.dataOffset + obj.byteStart).toInt()
            val absEnd = absStart + obj.byteSize
            if (absStart < 0 || absEnd > bytes.size || obj.byteSize <= 0) continue
            result += UnitySerializedObjectSlice(
                pathId = obj.pathId,
                classId = obj.classId,
                bytes = bytes.copyOfRange(absStart, absEnd),
                order = objOrder
            )
        }
        return result
    }

    /**
     * Rebuilds the `.assets` data section replacing arbitrary object payloads (TextAsset, MonoBehaviour, etc.)
     * specified in [patchedObjectsByPathId], updating `byteStart` / `byteSize` / `fileSize` with 8-byte alignment.
     */
    fun patchRawObjects(
        originalBytes: ByteArray,
        patchedObjectsByPathId: Map<Long, ByteArray>
    ): ByteArray {
        if (patchedObjectsByPathId.isEmpty()) return originalBytes
        val parsed = parseHeaderAndObjects(originalBytes) ?: return originalBytes
        val metaOrder = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN

        val dataOffsetInt = parsed.dataOffset.toInt()
        if (dataOffsetInt <= 0 || dataOffsetInt > originalBytes.size) return originalBytes

        val headerAndMeta = originalBytes.copyOfRange(0, dataOffsetInt)
        val metaBuf = ByteBuffer.wrap(headerAndMeta).order(metaOrder)
        val newData = ByteArrayOutputStream(originalBytes.size - dataOffsetInt + 8192)

        for (obj in parsed.objects) {
            val alignPad = (8 - (newData.size() % 8)) % 8
            repeat(alignPad) { newData.write(0) }

            val newRelStart = newData.size().toLong()
            val absStart = (parsed.dataOffset + obj.byteStart).toInt()
            val absEnd = absStart + obj.byteSize
            if (absStart < 0 || absEnd > originalBytes.size) return originalBytes

            val newPayload = patchedObjectsByPathId[obj.pathId] ?: originalBytes.copyOfRange(absStart, absEnd)
            newData.write(newPayload)

            if (parsed.version >= 22) {
                metaBuf.putLong(obj.byteStartMetaOffset, newRelStart)
            } else {
                metaBuf.putInt(obj.byteStartMetaOffset, newRelStart.toInt())
            }
            metaBuf.putInt(obj.byteSizeMetaOffset, newPayload.size)
        }

        val dataBytes = newData.toByteArray()
        val totalFileSize = headerAndMeta.size.toLong() + dataBytes.size.toLong()
        val headerBe = ByteBuffer.wrap(headerAndMeta).order(ByteOrder.BIG_ENDIAN)
        if (parsed.version >= 22) {
            headerBe.putLong(24, totalFileSize)
        } else {
            headerBe.putInt(4, totalFileSize.toInt())
        }

        val finalBytes = ByteArray(headerAndMeta.size + dataBytes.size)
        System.arraycopy(headerAndMeta, 0, finalBytes, 0, headerAndMeta.size)
        System.arraycopy(dataBytes, 0, finalBytes, headerAndMeta.size, dataBytes.size)
        return finalBytes
    }

    /**
     * Rebuilds the `.assets` data section replacing ONLY `TextAsset` payloads specified in
     * [patchedScriptsByPathId], updating each object's `byteStart` / `byteSize` in metadata
     * and the total `fileSize` in the header while keeping every other object untouched.
     */
    fun patchTextAssets(
        originalBytes: ByteArray,
        patchedScriptsByPathId: Map<Long, String>
    ): ByteArray {
        if (patchedScriptsByPathId.isEmpty()) return originalBytes
        val parsed = parseHeaderAndObjects(originalBytes) ?: return originalBytes
        val metaOrder = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val srcBuf = ByteBuffer.wrap(originalBytes).order(metaOrder)

        val rawReplacements = LinkedHashMap<Long, ByteArray>()
        for (obj in parsed.objects) {
            if (obj.classId == CLASS_ID_TEXT_ASSET && patchedScriptsByPathId.containsKey(obj.pathId)) {
                val absStart = (parsed.dataOffset + obj.byteStart).toInt()
                val absEnd = absStart + obj.byteSize
                if (absStart < 0 || absEnd > originalBytes.size) return originalBytes
                val (origName, _) = decodeTextAssetPayload(originalBytes, srcBuf, absStart, absEnd) ?: return originalBytes
                rawReplacements[obj.pathId] = encodeTextAssetPayload(
                    origName,
                    patchedScriptsByPathId.getValue(obj.pathId).toByteArray(Charsets.UTF_8),
                    metaOrder
                )
            }
        }
        return patchRawObjects(originalBytes, rawReplacements)
    }

    private fun decodeTextAssetPayload(
        bytes: ByteArray,
        buf: ByteBuffer,
        start: Int,
        end: Int
    ): Pair<String, ByteArray>? {
        var pos = start
        if (pos + 4 > end) return null
        val nameLen = buf.getInt(pos)
        pos += 4
        if (nameLen < 0 || nameLen > 1024 || pos + nameLen > end) return null
        val name = String(bytes, pos, nameLen, Charsets.UTF_8)
        pos += align4(nameLen)

        if (pos + 4 > end) return null
        val scriptLen = buf.getInt(pos)
        pos += 4
        if (scriptLen < 0 || pos + scriptLen > end) return null
        val scriptBytes = bytes.copyOfRange(pos, pos + scriptLen)
        return name to scriptBytes
    }

    private fun encodeTextAssetPayload(name: String, scriptBytes: ByteArray, order: ByteOrder): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(8 + align4(nameBytes.size) + align4(scriptBytes.size))
        fun writeI32(v: Int) {
            out.write(ByteBuffer.allocate(4).order(order).putInt(v).array())
        }
        writeI32(nameBytes.size)
        out.write(nameBytes)
        repeat(align4(nameBytes.size) - nameBytes.size) { out.write(0) }
        writeI32(scriptBytes.size)
        out.write(scriptBytes)
        repeat(align4(scriptBytes.size) - scriptBytes.size) { out.write(0) }
        return out.toByteArray()
    }

    private fun align4(n: Int): Int = (n + 3) and 3.inv()

    private fun parseHeaderAndObjects(bytes: ByteArray): ParsedAssetsHeader? {
        if (bytes.size < 48) return null
        val be = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val version = be.getInt(8)
        if (version !in 17..25) return null

        val fileSize: Long
        val dataOffset: Long
        val endianByte = bytes[16].toInt() and 0xFF
        if (endianByte != 0 && endianByte != 1) return null
        val isBigEndianMeta = endianByte == 1

        var pos: Int
        if (version >= 22) {
            fileSize = be.getLong(24)
            dataOffset = be.getLong(32)
            pos = 48
        } else {
            fileSize = be.getInt(4).toLong() and 0xFFFFFFFFL
            dataOffset = be.getInt(12).toLong() and 0xFFFFFFFFL
            pos = 20
        }
        if (fileSize <= 0 || fileSize > bytes.size.toLong() + 16 || dataOffset <= pos || dataOffset >= bytes.size) {
            return null
        }

        val buf = ByteBuffer.wrap(bytes).order(if (isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)

        // Read null-terminated unityVersion string
        val verEnd = (pos until minOf(bytes.size, pos + 64)).firstOrNull { bytes[it] == 0.toByte() } ?: return null
        pos = verEnd + 1
        if (pos + 9 > bytes.size) return null
        pos += 4 // targetPlatform
        val enableTypeTree = bytes[pos++].toInt() != 0
        val typeCount = buf.getInt(pos)
        pos += 4
        if (typeCount < 0 || typeCount > 50_000) return null

        val typeClassIds = IntArray(typeCount)
        for (i in 0 until typeCount) {
            if (pos + 7 > bytes.size) return null
            val classId = buf.getInt(pos)
            pos += 4
            pos += 1 // isStrippedType
            val scriptTypeIndex = buf.getShort(pos).toInt()
            pos += 2
            if (classId == CLASS_ID_MONO_BEHAVIOUR || scriptTypeIndex >= 0) {
                pos += 16 // scriptId
            }
            pos += 16 // oldTypeHash
            if (pos > bytes.size) return null
            if (enableTypeTree) {
                if (pos + 8 > bytes.size) return null
                val nodeCount = buf.getInt(pos)
                val strBufSize = buf.getInt(pos + 4)
                pos += 8
                val nodeByteSize = if (version >= 19) 32 else 24
                if (nodeCount < 0 || strBufSize < 0) return null
                pos += nodeCount * nodeByteSize + strBufSize
                if (version >= 21) {
                    if (pos + 4 > bytes.size) return null
                    val depCount = buf.getInt(pos)
                    pos += 4 + depCount * 4
                }
            }
            if (pos > bytes.size) return null
            typeClassIds[i] = classId
        }

        if (pos + 4 > bytes.size) return null
        val objectCount = buf.getInt(pos)
        pos += 4
        if (objectCount < 0 || objectCount > 250_000) return null

        val objects = ArrayList<ParsedObjectEntry>(objectCount.coerceAtMost(4096))
        for (i in 0 until objectCount) {
            // Align to 4 bytes before each ObjectInfo
            pos = align4(pos)
            val entryLen = if (version >= 22) 24 else 20
            if (pos + entryLen > bytes.size) return null
            val pathId = buf.getLong(pos)
            pos += 8
            val byteStartMetaOffset = pos
            val byteStart: Long = if (version >= 22) {
                val v = buf.getLong(pos)
                pos += 8
                v
            } else {
                val v = buf.getInt(pos).toLong() and 0xFFFFFFFFL
                pos += 4
                v
            }
            val byteSizeMetaOffset = pos
            val byteSize = buf.getInt(pos)
            pos += 4
            val typeId = buf.getInt(pos)
            pos += 4
            val classId = typeClassIds.getOrNull(typeId) ?: -1
            objects += ParsedObjectEntry(
                pathId = pathId,
                byteStart = byteStart,
                byteSize = byteSize,
                classId = classId,
                byteStartMetaOffset = byteStartMetaOffset,
                byteSizeMetaOffset = byteSizeMetaOffset
            )
        }
        return ParsedAssetsHeader(version, dataOffset, isBigEndianMeta, objects)
    }

    private fun looksLikeUtf8Text(data: ByteArray): Boolean {
        val sampleLen = minOf(data.size, 512)
        var nonText = 0
        for (i in 0 until sampleLen) {
            val b = data[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F)) nonText++
        }
        return nonText <= sampleLen / 20
    }
}

/**
 * Pure-Kotlin ECMA-335 `.NET PE/CLI` metadata reader for Unity Mono `Assembly-CSharp.dll`.
 * Extracts gameplay symbols from `#Strings` and translatable UTF-16LE user strings from `#US`.
 */
object UnityMonoDllInspector {

    data class MonoInspectResult(
        val events: List<EventNode>,
        val translations: List<TranslationEntry>
    )

    private val statKeywords = setOf("hp", "mp", "atk", "attack", "def", "damage", "dmg", "exp", "level", "stamina", "gauge", "affection", "pleasure", "speed")
    private val economyKeywords = setOf("gold", "coin", "money", "yen", "okane", "shojikin", "cash", "price", "cost", "shop", "reward", "item", "wallet", "credit", "point")
    private val eventKeywords = setOf("switch", "flag", "event", "quest", "unlock", "unlocked", "gallery", "ending", "story", "scene", "achieve", "dialogue")
    private val actorKeywords = setOf("player", "hero", "save", "savedata", "character", "inventory", "gamestate", "manager")
    private val cleanIdentRegex = Regex("""^[A-Za-z_][A-Za-z0-9_]{2,64}$""")
    private val camelRegex = Regex("""(?<=[a-z])(?=[A-Z])""")

    fun inspect(projectId: String, dllFile: File, relDllPath: String): MonoInspectResult {
        if (!dllFile.isFile || dllFile.length() < 256 || dllFile.length() > 48L * 1024 * 1024) {
            return MonoInspectResult(emptyList(), emptyList())
        }
        val bytes = runCatching { dllFile.readBytes() }.getOrNull() ?: return MonoInspectResult(emptyList(), emptyList())
        if (bytes.size < 256 || bytes[0] != 'M'.code.toByte() || bytes[1] != 'Z'.code.toByte()) {
            return MonoInspectResult(emptyList(), emptyList())
        }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val peOff = buf.getInt(0x3C)
        if (peOff < 0 || peOff + 24 > bytes.size) return MonoInspectResult(emptyList(), emptyList())
        if (bytes[peOff] != 'P'.code.toByte() || bytes[peOff + 1] != 'E'.code.toByte() ||
            bytes[peOff + 2] != 0.toByte() || bytes[peOff + 3] != 0.toByte()
        ) return MonoInspectResult(emptyList(), emptyList())

        val numSections = buf.getShort(peOff + 6).toInt() and 0xFFFF
        val optSize = buf.getShort(peOff + 20).toInt() and 0xFFFF
        val optStart = peOff + 24
        if (optStart + optSize > bytes.size) return MonoInspectResult(emptyList(), emptyList())

        val peMagic = buf.getShort(optStart).toInt() and 0xFFFF
        val clrDirOff = when (peMagic) {
            0x010B -> optStart + 208 // PE32
            0x020B -> optStart + 224 // PE32+
            else -> return MonoInspectResult(emptyList(), emptyList())
        }
        if (clrDirOff + 8 > bytes.size) return MonoInspectResult(emptyList(), emptyList())
        val clrRva = buf.getInt(clrDirOff)
        if (clrRva <= 0) return MonoInspectResult(emptyList(), emptyList())

        data class PeSection(val va: Int, val vs: Int, val rawPtr: Int, val rawSize: Int)
        val sections = ArrayList<PeSection>(numSections)
        var secOff = optStart + optSize
        for (i in 0 until numSections) {
            if (secOff + 40 > bytes.size) break
            sections += PeSection(
                va = buf.getInt(secOff + 12),
                vs = buf.getInt(secOff + 8),
                rawPtr = buf.getInt(secOff + 20),
                rawSize = buf.getInt(secOff + 16)
            )
            secOff += 40
        }

        fun rvaToOff(rva: Int): Int? {
            for (s in sections) {
                val span = maxOf(s.vs, s.rawSize)
                if (rva >= s.va && rva < s.va + span) {
                    val off = s.rawPtr + (rva - s.va)
                    return if (off in 0 until bytes.size) off else null
                }
            }
            return null
        }

        val clrOff = rvaToOff(clrRva) ?: return MonoInspectResult(emptyList(), emptyList())
        if (clrOff + 16 > bytes.size) return MonoInspectResult(emptyList(), emptyList())
        val metaRva = buf.getInt(clrOff + 8)
        val metaOff = rvaToOff(metaRva) ?: return MonoInspectResult(emptyList(), emptyList())
        if (metaOff + 20 > bytes.size || buf.getInt(metaOff) != 0x424A5342) { // "BSJB"
            return MonoInspectResult(emptyList(), emptyList())
        }

        val verLen = buf.getInt(metaOff + 12)
        val afterVer = metaOff + 16 + ((verLen + 3) and 3.inv())
        if (afterVer + 4 > bytes.size) return MonoInspectResult(emptyList(), emptyList())
        val streamCount = buf.getShort(afterVer + 2).toInt() and 0xFFFF
        var stPos = afterVer + 4

        var usStart = -1
        var usSize = 0
        var strStart = -1
        var strSize = 0

        for (i in 0 until streamCount) {
            if (stPos + 8 > bytes.size) break
            val relOff = buf.getInt(stPos)
            val sz = buf.getInt(stPos + 4)
            stPos += 8
            val nameStart = stPos
            while (stPos < bytes.size && bytes[stPos] != 0.toByte()) stPos++
            val name = String(bytes, nameStart, stPos - nameStart, Charsets.US_ASCII)
            stPos++ // NUL
            stPos = (stPos + 3) and 3.inv()
            val abs = metaOff + relOff
            if (abs >= 0 && abs + sz <= bytes.size) {
                when (name) {
                    "#US" -> { usStart = abs; usSize = sz }
                    "#Strings" -> { strStart = abs; strSize = sz }
                }
            }
        }

        val events = mutableListOf<EventNode>()
        val translations = mutableListOf<TranslationEntry>()

        // Extract gameplay symbols from #Strings
        if (strStart >= 0 && strSize > 0) {
            val buckets = linkedMapOf(
                "Tiền & Vật phẩm" to LinkedHashSet<String>(),
                "Chỉ số & Chiến đấu" to LinkedHashSet<String>(),
                "Event / Quest / Switch" to LinkedHashSet<String>(),
                "Nhân vật & Save" to LinkedHashSet<String>()
            )
            var p = strStart
            val end = strStart + strSize
            while (p < end) {
                var z = p
                while (z < end && bytes[z] != 0.toByte()) z++
                val len = z - p
                if (len in 3..64) {
                    val sym = String(bytes, p, len, Charsets.UTF_8)
                    if (cleanIdentRegex.matches(sym)) {
                        val tokens = sym.replace(camelRegex, " ").lowercase().split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }
                        val bucket = when {
                            tokens.any { it in economyKeywords } -> "Tiền & Vật phẩm"
                            tokens.any { it in statKeywords } -> "Chỉ số & Chiến đấu"
                            tokens.any { it in eventKeywords } -> "Event / Quest / Switch"
                            tokens.any { it in actorKeywords } -> "Nhân vật & Save"
                            else -> null
                        }
                        if (bucket != null) {
                            val set = buckets.getValue(bucket)
                            if (set.size < 20) set.add(sym)
                        }
                    }
                }
                p = z + 1
            }
            var idx = 1
            for ((group, syms) in buckets) {
                if (syms.isEmpty()) continue
                events += EventNode(
                    id = "$projectId:mono_dll_$idx",
                    projectId = projectId,
                    sourceFile = dllFile.name,
                    mapOrSectionName = "Unity Mono DLL",
                    eventId = idx,
                    eventName = group,
                    pageIndex = 0,
                    commandIndex = idx,
                    commandCode = 0,
                    commandType = EventCommandType.SCRIPT_CALL,
                    rawSummary = syms.joinToString(", ")
                )
                idx++
            }
        }

        // Extract UTF-16LE user strings from #US heap (for translation & XUnity export)
        if (usStart >= 0 && usSize > 1) {
            var p = usStart + 1 // byte 0 is always 0x00 empty string
            val end = usStart + usSize
            var collected = 0
            while (p < end && collected < 2000) {
                val entryOffset = p - usStart
                val b0 = bytes[p++].toInt() and 0xFF
                val blobLen = when {
                    (b0 and 0x80) == 0 -> b0
                    (b0 and 0xC0) == 0x80 && p < end -> ((b0 and 0x3F) shl 8) or (bytes[p++].toInt() and 0xFF)
                    (b0 and 0xE0) == 0xC0 && p + 2 < end -> {
                        val b1 = bytes[p++].toInt() and 0xFF
                        val b2 = bytes[p++].toInt() and 0xFF
                        val b3 = bytes[p++].toInt() and 0xFF
                        ((b0 and 0x1F) shl 24) or (b1 shl 16) or (b2 shl 8) or b3
                    }
                    else -> break
                }
                if (blobLen <= 0 || p + blobLen > end) break
                val utf16Bytes = (blobLen - 1).coerceAtLeast(0)
                if (utf16Bytes >= 4 && utf16Bytes % 2 == 0 && utf16Bytes <= 1024) {
                    val str = String(bytes, p, utf16Bytes, Charsets.UTF_16LE).trim()
                    if (isReadableUserString(str)) {
                        val path = "$relDllPath::mono_us@$entryOffset"
                        translations += TranslationEntry(
                            id = "$projectId:$path",
                            projectId = projectId,
                            sourceFile = dllFile.name,
                            jsonOrBinaryPath = path,
                            speaker = "Unity Mono #US",
                            originalText = str
                        )
                        collected++
                    }
                }
                p += blobLen
            }
        }

        return MonoInspectResult(events, translations)
    }

    private fun isReadableUserString(s: String): Boolean {
        if (s.length < 2 || !s.any { it.isLetter() }) return false
        if (s.startsWith("http://") || s.startsWith("https://") || s.startsWith("Assets/") || s.startsWith("Resources/")) return false
        if (s.contains("\\u0000") || s.any { it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' }) return false
        return s.contains(' ') || s.any { it.code > 127 }
    }
}
