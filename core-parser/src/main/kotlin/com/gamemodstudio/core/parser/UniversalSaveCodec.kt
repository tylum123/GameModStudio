package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.ValueDataType
import kotlinx.serialization.encodeToString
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLDecoder
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.InflaterInputStream

/**
 * Multi-engine Universal Save File Editor supporting:
 * - RPG Maker MV (`.rpgsave`) & MZ (`.rmmzsave`) via [RpgMakerSaveCodec]
 * - Unity `PlayerPrefs` XML (`*.xml` with `<map>`) including URL-encoded keys & nested JSON values
 * - Unity JSON & Easy Save 3 (`.es3`, `.json`, `.sav`, `.dat`)
 * - Base64-wrapped JSON saves (common in Unity & Godot indie games)
 * - Godot `ConfigFile` / INI saves (`.cfg`, `.ini`, `.sav`)
 */
object UniversalSaveCodec {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = true }
    private val compactJson = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = false }

    enum class UniversalFormat(val label: String) {
        RPG_MAKER_MV("RPG Maker MV (.rpgsave)"),
        RPG_MAKER_MZ("RPG Maker MZ (.rmmzsave)"),
        UNITY_PLAYERPREFS_XML("Unity PlayerPrefs XML"),
        UNITY_OR_GENERIC_JSON("Unity / Easy Save 3 / JSON"),
        BASE64_JSON("Base64 JSON Save (Unity/Godot)"),
        GZIP_JSON("GZip JSON Save (Unity/Godot/Indie)"),
        ZLIB_JSON("Zlib JSON Save (Unity/Indie)"),
        BASE64_GZIP_JSON("Base64+GZip JSON Save (Unity/Godot)"),
        GODOT_CFG_INI("Godot / INI Config Save"),
        SQLITE_TABLE("SQLite Save Database (.db/.sqlite)")
    }

    data class SaveField(
        val key: String,
        val displayLabel: String,
        val dataType: ValueDataType,
        val currentValue: String,
        val isHighPriority: Boolean = false
    )

    data class DecodedUniversalSave(
        val format: UniversalFormat,
        val rawText: String,
        val fields: List<SaveField>,
        val rpgSave: RpgMakerSaveCodec.DecodedSave? = null,
        val hasIntegrityChecksum: Boolean = false,
        val integrityFields: List<String> = emptyList(),
        val safetyWarning: String? = null
    )

    private val priorityHints = listOf(
        "money", "gold", "coin", "cash", "yen", "okane", "shojikin", "point", "pt",
        "credit", "wallet", "gem", "diamond", "price", "reward", "hp", "mp", "atk",
        "exp", "level", "affection", "love", "pleasure", "gauge", "stamina", "unlock", "day"
    )

    private val integrityKeyTokens = listOf(
        "checksum", "crc32", "crc", "md5", "sha1", "sha256", "sha512",
        "hmac", "signature", "digest", "integrity", "tamper", "savehash", "datahash", "filehash", "hash"
    )

    private val xmlIntRegex = Regex("""<int\s+name="([^"]+)"\s+value="(-?\d+)"\s*/>""")
    private val xmlLongRegex = Regex("""<long\s+name="([^"]+)"\s+value="(-?\d+)"\s*/>""")
    private val xmlFloatRegex = Regex("""<float\s+name="([^"]+)"\s+value="(-?\d+(?:\.\d+)?)"\s*/>""")
    private val xmlBoolRegex = Regex("""<boolean\s+name="([^"]+)"\s+value="(true|false)"\s*/>""", RegexOption.IGNORE_CASE)
    private val xmlStringRegex = Regex("""<string\s+name="([^"]+)">([\s\S]*?)</string>""")
    private val cfgKvRegex = Regex("""^\s*([A-Za-z0-9_./-]+)\s*=\s*(-?\d+(?:\.\d+)?|true|false)\s*$""", RegexOption.IGNORE_CASE)

    fun decodeFile(saveFile: File): DecodedUniversalSave {
        val rawBytes = saveFile.readBytes()
        val ext = saveFile.extension.lowercase()
        val utf8Text = runCatching { rawBytes.toString(Charsets.UTF_8) }.getOrDefault("")
        val trimmed = utf8Text.trim()

        // 1. Unity PlayerPrefs XML (<map>...)
        if (trimmed.startsWith("<") && trimmed.contains("<map")) {
            return attachIntegrityInfo(decodePlayerPrefsXml(utf8Text))
        }

        // 2. RPG Maker MV/MZ explicit extensions or RPG Maker JSON structure
        if (ext == "rpgsave" || ext == "rmmzsave") {
            val rpg = RpgMakerSaveCodec.decodeFile(saveFile)
            val fmt = when (rpg.format) {
                RpgMakerSaveCodec.SaveFormat.MV_LZSTRING_BASE64 -> UniversalFormat.RPG_MAKER_MV
                RpgMakerSaveCodec.SaveFormat.MZ_ZLIB -> UniversalFormat.RPG_MAKER_MZ
                RpgMakerSaveCodec.SaveFormat.PLAIN_JSON -> UniversalFormat.UNITY_OR_GENERIC_JSON
            }
            return attachIntegrityInfo(
                DecodedUniversalSave(
                    format = fmt,
                    rawText = rpg.jsonText,
                    fields = extractJsonFields(rpg.jsonText),
                    rpgSave = rpg
                )
            )
        }

        // 3. Plain JSON (Unity JSON, Easy Save 3 .es3, Godot JSON, or RPG Maker JSON)
        val looksLikeJson = (trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]") && !trimmed.contains("\n") ||
                (trimmed.startsWith("[") && trimmed.endsWith("]") && runCatching { json.parseToJsonElement(trimmed) }.isSuccess))
        if (looksLikeJson) {
            val rpgIfMatching = runCatching {
                val el = json.parseToJsonElement(trimmed) as? JsonObject
                if (el != null && el.containsKey("party") && el.containsKey("switches") && el.containsKey("variables")) {
                    RpgMakerSaveCodec.decodeFile(saveFile)
                } else null
            }.getOrNull()
            return attachIntegrityInfo(
                DecodedUniversalSave(
                    format = UniversalFormat.UNITY_OR_GENERIC_JSON,
                    rawText = trimmed,
                    fields = extractJsonFields(trimmed),
                    rpgSave = rpgIfMatching
                )
            )
        }

        // 4. Binary GZip-compressed JSON (0x1F 0x8B)
        val gzipJson = tryDecodeGzipJson(rawBytes)
        if (gzipJson != null) {
            return attachIntegrityInfo(
                DecodedUniversalSave(
                    format = UniversalFormat.GZIP_JSON,
                    rawText = gzipJson,
                    fields = extractJsonFields(gzipJson)
                )
            )
        }

        // 4b. Binary Zlib-compressed JSON (0x78 ...)
        val zlibJson = tryDecodeZlibJson(rawBytes)
        if (zlibJson != null) {
            return attachIntegrityInfo(
                DecodedUniversalSave(
                    format = UniversalFormat.ZLIB_JSON,
                    rawText = zlibJson,
                    fields = extractJsonFields(zlibJson)
                )
            )
        }

        // 4c. Base64-wrapped GZip JSON ("H4sI...")
        val b64GzipJson = tryDecodeBase64GzipJson(trimmed)
        if (b64GzipJson != null) {
            return attachIntegrityInfo(
                DecodedUniversalSave(
                    format = UniversalFormat.BASE64_GZIP_JSON,
                    rawText = b64GzipJson,
                    fields = extractJsonFields(b64GzipJson)
                )
            )
        }

        // 4d. Base64-encoded JSON save (Unity / Godot)
        val base64Decoded = tryDecodeBase64Json(trimmed)
        if (base64Decoded != null) {
            return attachIntegrityInfo(
                DecodedUniversalSave(
                    format = UniversalFormat.BASE64_JSON,
                    rawText = base64Decoded,
                    fields = extractJsonFields(base64Decoded)
                )
            )
        }

        // 5. Godot ConfigFile / INI save
        if (trimmed.contains("=") && trimmed.lines().any { cfgKvRegex.matches(it) }) {
            return attachIntegrityInfo(decodeCfgIni(utf8Text))
        }

        // 5b. Detect known encrypted / proprietary binary saves BEFORE attempting RPG Maker fallback
        diagnoseUnsupportedBinarySave(saveFile.name, rawBytes)?.let { diagnostic ->
            throw IllegalArgumentException(diagnostic)
        }

        // 6. Fallback: try RPG Maker LZ-String / Zlib codec (only if input is valid printable/zlib payload)
        val rpgFallback = runCatching { RpgMakerSaveCodec.decodeFile(saveFile) }.getOrNull()
            ?: throw IllegalArgumentException(
                "File Save '${saveFile.name}' đang ở định dạng nhị phân hoặc mã hóa riêng (không phải JSON/XML/INI/RPG Maker chuẩn). " +
                    "Không nên sửa trực tiếp để tránh hỏng Save — hãy dùng biến tĩnh trong tab Event & Mod hoặc Menu [MOD] nổi khi chạy game."
            )
        val fmt = if (rpgFallback.format == RpgMakerSaveCodec.SaveFormat.MZ_ZLIB) {
            UniversalFormat.RPG_MAKER_MZ
        } else {
            UniversalFormat.RPG_MAKER_MV
        }
        return attachIntegrityInfo(
            DecodedUniversalSave(
                format = fmt,
                rawText = rpgFallback.jsonText,
                fields = extractJsonFields(rpgFallback.jsonText),
                rpgSave = rpgFallback
            )
        )
    }

    fun applyEditsAndEncode(
        decoded: DecodedUniversalSave,
        updatedFields: Map<String, String>,
        newRpgGold: Int? = null,
        updatedRpgSwitches: Map<Int, Boolean> = emptyMap(),
        updatedRpgVariables: Map<Int, String> = emptyMap()
    ): ByteArray {
        // Delegate pure RPG Maker MV/MZ edits when no generic field overrides or when RPG fields given
        if (decoded.rpgSave != null &&
            (decoded.format == UniversalFormat.RPG_MAKER_MV || decoded.format == UniversalFormat.RPG_MAKER_MZ) &&
            updatedFields.isEmpty()
        ) {
            return RpgMakerSaveCodec.applyEditsAndEncode(
                originalJsonText = decoded.rpgSave.jsonText,
                format = decoded.rpgSave.format,
                newGold = newRpgGold,
                updatedSwitches = updatedRpgSwitches,
                updatedVariables = updatedRpgVariables
            )
        }

        return when (decoded.format) {
            UniversalFormat.UNITY_PLAYERPREFS_XML -> encodePlayerPrefsXml(decoded.rawText, updatedFields).toByteArray(Charsets.UTF_8)
            UniversalFormat.UNITY_OR_GENERIC_JSON -> applyJsonUpdates(decoded.rawText, updatedFields).toByteArray(Charsets.UTF_8)
            UniversalFormat.BASE64_JSON -> {
                val updatedJson = applyJsonUpdates(decoded.rawText, updatedFields)
                Base64.getEncoder().encodeToString(updatedJson.toByteArray(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
            }
            UniversalFormat.GZIP_JSON -> {
                val updatedJson = applyJsonUpdates(decoded.rawText, updatedFields)
                gzipCompress(updatedJson.toByteArray(Charsets.UTF_8))
            }
            UniversalFormat.ZLIB_JSON -> {
                val updatedJson = applyJsonUpdates(decoded.rawText, updatedFields)
                zlibCompress(updatedJson.toByteArray(Charsets.UTF_8))
            }
            UniversalFormat.BASE64_GZIP_JSON -> {
                val updatedJson = applyJsonUpdates(decoded.rawText, updatedFields)
                val gz = gzipCompress(updatedJson.toByteArray(Charsets.UTF_8))
                Base64.getEncoder().encodeToString(gz).toByteArray(Charsets.UTF_8)
            }
            UniversalFormat.GODOT_CFG_INI -> encodeCfgIni(decoded.rawText, updatedFields).toByteArray(Charsets.UTF_8)
            UniversalFormat.SQLITE_TABLE -> decoded.rawText.toByteArray(Charsets.UTF_8)
            UniversalFormat.RPG_MAKER_MV, UniversalFormat.RPG_MAKER_MZ -> {
                val patchedJson = if (updatedFields.isNotEmpty()) applyJsonUpdates(decoded.rawText, updatedFields) else decoded.rawText
                val rpgFmt = decoded.rpgSave?.format ?: RpgMakerSaveCodec.SaveFormat.MV_LZSTRING_BASE64
                RpgMakerSaveCodec.applyEditsAndEncode(
                    originalJsonText = patchedJson,
                    format = rpgFmt,
                    newGold = newRpgGold,
                    updatedSwitches = updatedRpgSwitches,
                    updatedVariables = updatedRpgVariables
                )
            }
        }
    }

    private fun decodePlayerPrefsXml(xml: String): DecodedUniversalSave {
        val fields = mutableListOf<SaveField>()
        for (m in xmlIntRegex.findAll(xml)) {
            val rawKey = m.groupValues[1]
            val label = decodeUrlKey(rawKey)
            fields += SaveField("xml_int:$rawKey", label, ValueDataType.INT, m.groupValues[2], isPriority(label))
        }
        for (m in xmlLongRegex.findAll(xml)) {
            val rawKey = m.groupValues[1]
            val label = decodeUrlKey(rawKey)
            fields += SaveField("xml_long:$rawKey", label, ValueDataType.INT, m.groupValues[2], isPriority(label))
        }
        for (m in xmlFloatRegex.findAll(xml)) {
            val rawKey = m.groupValues[1]
            val label = decodeUrlKey(rawKey)
            fields += SaveField("xml_float:$rawKey", label, ValueDataType.DOUBLE, m.groupValues[2], isPriority(label))
        }
        for (m in xmlBoolRegex.findAll(xml)) {
            val rawKey = m.groupValues[1]
            val label = decodeUrlKey(rawKey)
            fields += SaveField("xml_bool:$rawKey", label, ValueDataType.BOOLEAN, m.groupValues[2].lowercase(), isPriority(label))
        }
        for (m in xmlStringRegex.findAll(xml)) {
            val rawKey = m.groupValues[1]
            val rawBody = unescapeXml(m.groupValues[2]).trim()
            val decodedBody = decodeUrlKey(rawBody).trim()
            val jsonCandidate = if (rawBody.startsWith("{")) rawBody else if (decodedBody.startsWith("{")) decodedBody else null
            if (jsonCandidate != null) {
                val urlEncoded = !rawBody.startsWith("{")
                val nested = extractJsonFields(jsonCandidate)
                val keyPrefix = if (urlEncoded) "xml_str_ujson:$rawKey::" else "xml_str_json:$rawKey::"
                val keyLabel = decodeUrlKey(rawKey)
                for (nf in nested) {
                    fields += nf.copy(
                        key = "$keyPrefix${nf.key}",
                        displayLabel = "$keyLabel.${nf.displayLabel}"
                    )
                }
            }
        }
        return DecodedUniversalSave(
            format = UniversalFormat.UNITY_PLAYERPREFS_XML,
            rawText = xml,
            fields = sortFields(fields)
        )
    }

    private fun encodePlayerPrefsXml(originalXml: String, updates: Map<String, String>): String {
        var xml = originalXml
        val nestedJsonGroups = LinkedHashMap<String, MutableMap<String, String>>()

        for ((key, newVal) in updates) {
            when {
                key.startsWith("xml_int:") -> {
                    val name = key.removePrefix("xml_int:")
                    val rx = Regex("""(<int\s+name="${Regex.escape(name)}"\s+value=")(-?\d+)("\s*/>)""")
                    rx.find(xml)?.let { m -> xml = xml.replaceRange(m.range, "${m.groupValues[1]}$newVal${m.groupValues[3]}") }
                }
                key.startsWith("xml_long:") -> {
                    val name = key.removePrefix("xml_long:")
                    val rx = Regex("""(<long\s+name="${Regex.escape(name)}"\s+value=")(-?\d+)("\s*/>)""")
                    rx.find(xml)?.let { m -> xml = xml.replaceRange(m.range, "${m.groupValues[1]}$newVal${m.groupValues[3]}") }
                }
                key.startsWith("xml_float:") -> {
                    val name = key.removePrefix("xml_float:")
                    val rx = Regex("""(<float\s+name="${Regex.escape(name)}"\s+value=")(-?\d+(?:\.\d+)?)("\s*/>)""")
                    rx.find(xml)?.let { m -> xml = xml.replaceRange(m.range, "${m.groupValues[1]}$newVal${m.groupValues[3]}") }
                }
                key.startsWith("xml_bool:") -> {
                    val name = key.removePrefix("xml_bool:")
                    val rx = Regex("""(<boolean\s+name="${Regex.escape(name)}"\s+value=")(true|false)("\s*/>)""", RegexOption.IGNORE_CASE)
                    rx.find(xml)?.let { m -> xml = xml.replaceRange(m.range, "${m.groupValues[1]}${newVal.lowercase()}${m.groupValues[3]}") }
                }
                key.startsWith("xml_str_json:") || key.startsWith("xml_str_ujson:") -> {
                    val tagAndName = key.substringBefore("::")
                    val innerPath = key.substringAfter("::")
                    nestedJsonGroups.getOrPut(tagAndName) { LinkedHashMap() }[innerPath] = newVal
                }
            }
        }

        for ((tagAndName, innerEdits) in nestedJsonGroups) {
            val isUrlEncoded = tagAndName.startsWith("xml_str_ujson:")
            val rawName = tagAndName.substringAfter(":")
            val rx = Regex("""(<string\s+name="${Regex.escape(rawName)}">)([\s\S]*?)(</string>)""")
            val match = rx.find(xml) ?: continue
            val rawBody = unescapeXml(match.groupValues[2]).trim()
            val decodedJson = if (isUrlEncoded) decodeUrlKey(rawBody) else rawBody
            val patchedCompact = applyJsonUpdates(decodedJson, innerEdits, compact = true)
            val reEncoded = if (isUrlEncoded) {
                java.net.URLEncoder.encode(patchedCompact, "UTF-8").replace("+", "%20")
            } else {
                escapeXml(patchedCompact)
            }
            xml = xml.replaceRange(match.range, "${match.groupValues[1]}$reEncoded${match.groupValues[3]}")
        }

        return xml
    }

    private fun decodeCfgIni(text: String): DecodedUniversalSave {
        val fields = mutableListOf<SaveField>()
        var section = ""
        text.lines().forEachIndexed { idx, rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.substring(1, trimmed.length - 1).trim()
                return@forEachIndexed
            }
            val m = cfgKvRegex.find(trimmed) ?: return@forEachIndexed
            val k = m.groupValues[1]
            val v = m.groupValues[2]
            val (dt, norm) = when {
                v.equals("true", true) || v.equals("false", true) -> ValueDataType.BOOLEAN to v.lowercase()
                v.toIntOrNull() != null -> ValueDataType.INT to v
                else -> ValueDataType.DOUBLE to v
            }
            val label = if (section.isEmpty()) k else "$section.$k"
            fields += SaveField("cfg_line=${idx + 1}:$k", label, dt, norm, isPriority(label))
        }
        return DecodedUniversalSave(
            format = UniversalFormat.GODOT_CFG_INI,
            rawText = text,
            fields = sortFields(fields)
        )
    }

    private fun encodeCfgIni(original: String, updates: Map<String, String>): String {
        val lines = original.lines().toMutableList()
        for ((key, newVal) in updates) {
            if (!key.startsWith("cfg_line=")) continue
            val lineNum = key.substringAfter("cfg_line=").substringBefore(":").toIntOrNull() ?: continue
            val k = key.substringAfter(":")
            val idx = lineNum - 1
            if (idx !in lines.indices) continue
            val rx = Regex("""(^\s*${Regex.escape(k)}\s*=\s*)(-?\d+(?:\.\d+)?|true|false)(.*)$""", RegexOption.IGNORE_CASE)
            val m = rx.find(lines[idx]) ?: continue
            lines[idx] = "${m.groupValues[1]}$newVal${m.groupValues[3]}"
        }
        return lines.joinToString("\n")
    }

    private fun extractJsonFields(jsonText: String): List<SaveField> {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull() ?: return emptyList()
        val fields = mutableListOf<SaveField>()

        fun walk(el: JsonElement, path: String, label: String, depth: Int) {
            if (depth > 8 || fields.size >= 300) return
            when (el) {
                is JsonObject -> {
                    // Easy Save 3 wrapper detection: { "__type": "int", "value": 500 }
                    if (el.containsKey("__type") && el.containsKey("value") && el["value"] is JsonPrimitive) {
                        val prim = el["value"] as JsonPrimitive
                        addPrimitiveField(prim, "$path.value", label, fields)
                        return
                    }
                    for ((k, v) in el) {
                        if (k == "__type") continue
                        val nextPath = if (path.isEmpty()) k else "$path.$k"
                        val nextLabel = if (label.isEmpty()) k else "$label.$k"
                        walk(v, nextPath, nextLabel, depth + 1)
                    }
                }
                is JsonArray -> {
                    el.forEachIndexed { idx, item ->
                        if (idx < 40) {
                            walk(item, "$path[$idx]", "$label[$idx]", depth + 1)
                        }
                    }
                }
                is JsonPrimitive -> addPrimitiveField(el, path, label, fields)
            }
        }

        walk(root, "", "", 0)
        return sortFields(fields)
    }

    private fun addPrimitiveField(
        prim: JsonPrimitive,
        path: String,
        label: String,
        out: MutableList<SaveField>
    ) {
        if (prim is JsonNull || prim.isString || path.isEmpty()) return
        val boolVal = prim.booleanOrNull
        val intVal = prim.intOrNull
        val dblVal = prim.doubleOrNull
        val (dt, raw) = when {
            boolVal != null -> ValueDataType.BOOLEAN to boolVal.toString()
            intVal != null -> ValueDataType.INT to intVal.toString()
            dblVal != null -> ValueDataType.DOUBLE to dblVal.toString()
            else -> return
        }
        out += SaveField(
            key = path,
            displayLabel = label,
            dataType = dt,
            currentValue = raw,
            isHighPriority = isPriority(label)
        )
    }

    private fun applyJsonUpdates(
        originalJson: String,
        updates: Map<String, String>,
        compact: Boolean = false
    ): String {
        var root = runCatching { json.parseToJsonElement(originalJson) }.getOrNull() ?: return originalJson
        for ((path, rawVal) in updates) {
            val replacement = rawVal.toIntOrNull()?.let { JsonPrimitive(it) }
                ?: rawVal.toDoubleOrNull()?.let { JsonPrimitive(it) }
                ?: rawVal.lowercase().let {
                    if (it == "true" || it == "false") JsonPrimitive(it.toBoolean()) else JsonPrimitive(rawVal)
                }
            root = mutateJsonPath(root, path, replacement)
        }
        return if (compact) compactJson.encodeToString(root) else json.encodeToString(root)
    }

    private fun mutateJsonPath(root: JsonElement, path: String, replacement: JsonElement): JsonElement {
        val tokenRegex = Regex("""([^.\[\]]+)|\[(\d+)\]""")
        val tokens = tokenRegex.findAll(path).map { m ->
            if (m.groupValues[1].isNotEmpty()) m.groupValues[1] to -1
            else "" to m.groupValues[2].toInt()
        }.toList()
        if (tokens.isEmpty()) return root

        fun recurse(node: JsonElement, idx: Int): JsonElement {
            if (idx >= tokens.size) return replacement
            val (key, arrIdx) = tokens[idx]
            return if (arrIdx >= 0) {
                val arr = (node as? JsonArray)?.toMutableList() ?: return node
                if (arrIdx !in arr.indices) return node
                arr[arrIdx] = recurse(arr[arrIdx], idx + 1)
                JsonArray(arr)
            } else {
                val obj = (node as? JsonObject)?.toMutableMap() ?: return node
                val existing = obj[key] ?: return node
                obj[key] = recurse(existing, idx + 1)
                JsonObject(obj)
            }
        }
        return recurse(root, 0)
    }

    private fun tryDecodeBase64Json(trimmed: String): String? {
        if (trimmed.length < 12 || trimmed.contains(' ') || trimmed.contains('\n')) return null
        val decoded = runCatching {
            String(Base64.getDecoder().decode(trimmed), Charsets.UTF_8).trim()
        }.getOrNull() ?: return null
        return if (decoded.startsWith("{") && decoded.endsWith("}")) decoded else null
    }

    private fun tryDecodeGzipJson(rawBytes: ByteArray): String? {
        if (rawBytes.size < 18 || rawBytes[0] != 0x1F.toByte() || rawBytes[1] != 0x8B.toByte()) return null
        val text = runCatching {
            GZIPInputStream(ByteArrayInputStream(rawBytes)).use { it.readBytes().toString(Charsets.UTF_8).trim() }
        }.getOrNull() ?: return null
        return if ((text.startsWith("{") && text.endsWith("}")) || (text.startsWith("[") && text.endsWith("]"))) text else null
    }

    private fun tryDecodeZlibJson(rawBytes: ByteArray): String? {
        if (rawBytes.size < 8 || rawBytes[0] != 0x78.toByte()) return null
        val b1 = rawBytes[1].toInt() and 0xFF
        if (b1 != 0x01 && b1 != 0x5E && b1 != 0x9C && b1 != 0xDA) return null
        val text = runCatching {
            InflaterInputStream(ByteArrayInputStream(rawBytes)).use { it.readBytes().toString(Charsets.UTF_8).trim() }
        }.getOrNull() ?: return null
        return if ((text.startsWith("{") && text.endsWith("}")) || (text.startsWith("[") && text.endsWith("]"))) text else null
    }

    private fun tryDecodeBase64GzipJson(trimmed: String): String? {
        if (trimmed.length < 20 || trimmed.contains(' ') || trimmed.contains('\n')) return null
        val raw = runCatching { Base64.getDecoder().decode(trimmed) }.getOrNull() ?: return null
        return tryDecodeGzipJson(raw)
    }

    private fun gzipCompress(data: ByteArray): ByteArray =
        ByteArrayOutputStream().also { baos ->
            GZIPOutputStream(baos).use { it.write(data) }
        }.toByteArray()

    private fun zlibCompress(data: ByteArray): ByteArray =
        ByteArrayOutputStream().also { baos ->
            DeflaterOutputStream(baos).use { it.write(data) }
        }.toByteArray()

    private fun isPriority(label: String): Boolean {
        val low = label.lowercase()
        return priorityHints.any { low.contains(it) }
    }

    private fun sortFields(fields: List<SaveField>): List<SaveField> =
        fields.sortedWith(compareByDescending<SaveField> { it.isHighPriority }.thenBy { it.displayLabel })

    private fun decodeUrlKey(raw: String): String =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    private fun unescapeXml(raw: String): String =
        raw.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun attachIntegrityInfo(decoded: DecodedUniversalSave): DecodedUniversalSave {
        val found = LinkedHashSet<String>()
        when (decoded.format) {
            UniversalFormat.UNITY_PLAYERPREFS_XML -> {
                val attrNameRx = Regex("""name="([^"]+)"""")
                for (m in attrNameRx.findAll(decoded.rawText)) {
                    val key = decodeUrlKey(m.groupValues[1])
                    if (isIntegrityKey(key)) found += key
                }
            }
            UniversalFormat.GODOT_CFG_INI -> {
                for (line in decoded.rawText.lines()) {
                    val k = line.substringBefore('=', "").trim()
                    if (k.isNotEmpty() && isIntegrityKey(k)) found += k
                }
            }
            else -> {
                val root = runCatching { json.parseToJsonElement(decoded.rawText) }.getOrNull()
                if (root != null) {
                    collectIntegrityJsonKeys(root, "", found, 0)
                }
            }
        }
        if (found.isEmpty()) return decoded
        val list = found.take(6).toList()
        return decoded.copy(
            hasIntegrityChecksum = true,
            integrityFields = list,
            safetyWarning = "Phát hiện trường kiểm tra toàn vẹn/chống sửa (${list.joinToString(", ")}). " +
                "Nếu game xác thực mã băm khi tải, sửa file Save này có thể khiến game báo hỏng Save — app sẽ tự sao lưu bản gốc vào Save Vault trước khi ghi."
        )
    }

    private fun collectIntegrityJsonKeys(el: JsonElement, prefix: String, out: MutableSet<String>, depth: Int) {
        if (depth > 8 || out.size >= 8) return
        when (el) {
            is JsonObject -> {
                for ((k, v) in el) {
                    val full = if (prefix.isEmpty()) k else "$prefix.$k"
                    if (isIntegrityKey(k)) out += full
                    collectIntegrityJsonKeys(v, full, out, depth + 1)
                }
            }
            is JsonArray -> {
                el.take(12).forEachIndexed { idx, item ->
                    collectIntegrityJsonKeys(item, "$prefix[$idx]", out, depth + 1)
                }
            }
            else -> Unit
        }
    }

    private fun isIntegrityKey(rawKey: String): Boolean {
        val norm = rawKey.lowercase().replace(Regex("""[^a-z0-9]"""), "")
        return integrityKeyTokens.any { token ->
            norm == token || norm.endsWith(token) || norm.startsWith(token)
        }
    }

    private fun diagnoseUnsupportedBinarySave(fileName: String, rawBytes: ByteArray): String? {
        if (rawBytes.isEmpty()) return "File Save '$fileName' rỗng (0 byte)."
        // Ren'Py Python pickle (0x80 0x02..0x05) or ZIP-wrapped Ren'Py .save ('PK\x03\x04')
        if (rawBytes.size >= 3 && rawBytes[0] == 0x80.toByte() && rawBytes[1].toInt() in 2..5) {
            return "File '$fileName' là Save nhị phân Python Pickle (Ren'Py) — không thể sửa trực tiếp bằng trình sửa JSON. Hãy bật Menu [MOD] nổi hoặc chỉnh script .rpy trong tab Event & Mod."
        }
        if (rawBytes.size >= 4 && rawBytes[0] == 'P'.code.toByte() && rawBytes[1] == 'K'.code.toByte() && rawBytes[2] == 3.toByte() && rawBytes[3] == 4.toByte()) {
            return "File '$fileName' là gói Save nén ZIP/Ren'Py nhị phân — không sửa trực tiếp được, hãy dùng Menu [MOD] nổi hoặc sửa biến trong tab Event & Mod."
        }
        // Unity .NET BinaryFormatter (00 01 00 00 00 FF FF FF FF)
        if (rawBytes.size >= 9 &&
            rawBytes[0] == 0.toByte() && rawBytes[1] == 1.toByte() && rawBytes[2] == 0.toByte() &&
            rawBytes[3] == 0.toByte() && rawBytes[4] == 0.toByte()
        ) {
            return "File '$fileName' là Save nhị phân Unity BinaryFormatter — sửa sai 1 byte sẽ hỏng Save. Hãy dùng tab Event & Mod để chỉnh chỉ số an toàn trong game."
        }
        // Godot binary Resource / Variant ('RSRC' / 'GDST' / 'GDSC')
        if (rawBytes.size >= 4) {
            val head4 = String(rawBytes, 0, 4, Charsets.ISO_8859_1)
            if (head4 == "RSRC" || head4 == "GDSC" || head4 == "GDST") {
                return "File '$fileName' là Save nhị phân Godot ($head4) — không ở dạng text .cfg/JSON. Hãy bật Menu [MOD] nổi khi xuất APK Godot."
            }
        }
        // High ratio of non-printable control/binary bytes (excluding standard Zlib 0x78 header) -> WOLF RPG .sav / AES / XOR encrypted save
        val isZlib = rawBytes.size >= 2 && rawBytes[0] == 0x78.toByte() &&
            ((rawBytes[1].toInt() and 0xFF) in setOf(0x01, 0x5E, 0x9C, 0xDA))
        if (!isZlib) {
            val sampleLen = minOf(rawBytes.size, 256)
            var nonPrintable = 0
            for (i in 0 until sampleLen) {
                val b = rawBytes[i].toInt() and 0xFF
                if (b < 0x09 || (b in 0x0E..0x1F) || b == 0x7F || b >= 0x80) {
                    nonPrintable++
                }
            }
            if (nonPrintable * 100 / sampleLen >= 20) {
                val wolfHint = if (fileName.endsWith(".sav", ignoreCase = true)) {
                    " (đặc trưng của WOLF RPG .sav hoặc file Save mã hóa XOR/AES)"
                } else {
                    " (file Save nhị phân hoặc mã hóa XOR/AES)"
                }
                return "File '$fileName' là Save nhị phân đã mã hóa$wolfHint — không thể sửa trực tiếp an toàn. Hãy chỉnh biến tĩnh trong tab Event & Mod hoặc dùng Menu [MOD] nổi khi chạy game."
            }
        }
        return null
    }

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
