package com.gamemodstudio.feature.exporter

import com.gamemodstudio.core.model.TranslationEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Exports and imports MTool-compatible `ManualTransFile.json` flat dictionaries:
 * `{ "<original_text>": "<translated_text>" }` (UTF-8 without BOM).
 */
object MToolManualTransExporter {

    private val prettyJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildTranslationMap(
        entries: List<TranslationEntry>,
        includeUntranslated: Boolean = false
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (entry in entries) {
            val translated = entry.translatedText?.takeIf { it.isNotBlank() }
            if (translated != null) {
                map[entry.originalText] = translated
            } else if (includeUntranslated && !map.containsKey(entry.originalText)) {
                map[entry.originalText] = entry.originalText
            }
        }
        return map
    }

    fun exportManualTransJson(
        entries: List<TranslationEntry>,
        outputFile: File,
        includeUntranslated: Boolean = false
    ): Int {
        val map = buildTranslationMap(entries, includeUntranslated)
        val jsonObj = JsonObject(map.mapValues { JsonPrimitive(it.value) })
        outputFile.parentFile?.mkdirs()
        outputFile.writeText(prettyJson.encodeToString(jsonObj), Charsets.UTF_8)
        return map.size
    }

    fun importManualTransJson(inputFile: File): Map<String, String> {
        val raw = inputFile.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        val obj = prettyJson.parseToJsonElement(raw).jsonObject
        val result = LinkedHashMap<String, String>(obj.size)
        for ((orig, valueEl) in obj) {
            val trans = (valueEl as? JsonPrimitive)?.contentOrNull
            if (!trans.isNullOrBlank() && trans != orig) {
                result[orig] = trans
            }
        }
        return result
    }
}
