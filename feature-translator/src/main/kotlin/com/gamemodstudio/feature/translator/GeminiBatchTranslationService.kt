package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.parser.ControlCodeProtector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URL

interface GeminiHttpTransport {
    suspend fun postJson(url: String, bodyJson: String): String
}

class HttpUrlConnectionGeminiTransport(
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 45_000
) : GeminiHttpTransport {
    override suspend fun postJson(url: String, bodyJson: String): String = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        try {
            conn.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("Gemini API HTTP $code: $body")
            }
            body
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Translates dialogue & UI strings in batches using the Gemini REST API,
 * protecting all engine control codes via [ControlCodeProtector] and enforcing
 * game-specific [GlossaryTerm] consistency.
 */
class GeminiBatchTranslationService(
    private val apiKeyProvider: () -> String,
    private val model: String = "gemini-2.5-flash",
    private val batchSize: Int = 25,
    private val transport: GeminiHttpTransport = HttpUrlConnectionGeminiTransport(),
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) : BatchTranslationService {

    override suspend fun translateBatch(
        entries: List<TranslationEntry>,
        targetLanguage: String,
        glossary: List<GlossaryTerm>
    ): Map<String, String> {
        val apiKey = apiKeyProvider().trim()
        require(apiKey.isNotEmpty()) { "Vui lòng nhập Gemini API Key trong Cài đặt AI." }
        if (entries.isEmpty()) return emptyMap()

        val results = LinkedHashMap<String, String>(entries.size)
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

        for (chunk in entries.chunked(batchSize.coerceAtLeast(1))) {
            val protectedById = LinkedHashMap<String, Pair<TranslationEntry, ControlCodeProtector.ProtectedPayload>>(chunk.size)
            val promptItems = chunk.map { entry ->
                val masked = ControlCodeProtector.mask(entry.originalText)
                protectedById[entry.id] = entry to masked
                JsonObject(
                    buildMap {
                        put("id", JsonPrimitive(entry.id))
                        entry.speaker?.let { put("speaker", JsonPrimitive(it)) }
                        put("text", JsonPrimitive(masked.maskedText))
                    }
                )
            }

            val glossaryBlock = if (glossary.isEmpty()) {
                "None"
            } else {
                glossary.joinToString("\n") { "- ${it.sourceTerm} => ${it.targetTerm}" }
            }

            val promptText = buildString {
                append("You are a professional game localization translator translating into $targetLanguage.\n")
                append("Rules:\n")
                append("1. Translate natural game dialogue accurately for the given speaker.\n")
                append("2. Preserve ALL placeholders like [[CTRL_0]], [[CTRL_1]] verbatim in exact spelling and order.\n")
                append("3. Follow this Glossary strictly:\n")
                append(glossaryBlock).append('\n')
                append("4. Return ONLY a valid JSON array of objects: [{\"id\":\"...\",\"text\":\"...\"}] with no markdown fences.\n")
                append("Input JSON:\n")
                append(JsonArray(promptItems).toString())
            }

            val requestBody = JsonObject(
                mapOf(
                    "contents" to JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "role" to JsonPrimitive("user"),
                                    "parts" to JsonArray(listOf(JsonObject(mapOf("text" to JsonPrimitive(promptText)))))
                                )
                            )
                        )
                    ),
                    "generationConfig" to JsonObject(
                        mapOf(
                            "temperature" to JsonPrimitive(0.2),
                            "responseMimeType" to JsonPrimitive("application/json")
                        )
                    )
                )
            ).toString()

            val responseJson = transport.postJson(endpoint, requestBody)
            val rawModelText = extractModelText(responseJson) ?: continue
            val cleanedArrayText = stripCodeFences(rawModelText)
            val translatedArray = runCatching { json.parseToJsonElement(cleanedArrayText).jsonArray }.getOrNull()
                ?: continue

            for (itemEl in translatedArray) {
                val obj = itemEl as? JsonObject ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                val rawTranslated = (obj["text"] as? JsonPrimitive)?.contentOrNull ?: continue
                val (origEntry, payload) = protectedById[id] ?: continue
                val restored = ControlCodeProtector.unmask(rawTranslated, payload.placeholders)
                val missing = ControlCodeProtector.validatePreservation(origEntry.originalText, restored)
                results[id] = if (missing.isEmpty()) {
                    restored
                } else {
                    // Append any dropped trailing codes or reject corrupt replacement safely
                    if (missing.size == payload.placeholders.size) {
                        origEntry.originalText
                    } else {
                        restored + " " + missing.joinToString("")
                    }
                }
            }
        }

        return results
    }

    private fun extractModelText(responseJson: String): String? {
        val root = runCatching { json.parseToJsonElement(responseJson).jsonObject }.getOrNull() ?: return null
        val candidates = root["candidates"] as? JsonArray ?: return null
        val first = candidates.firstOrNull() as? JsonObject ?: return null
        val content = first["content"] as? JsonObject ?: return null
        val parts = content["parts"] as? JsonArray ?: return null
        val firstPart = parts.firstOrNull() as? JsonObject ?: return null
        return (firstPart["text"] as? JsonPrimitive)?.contentOrNull
    }

    private fun stripCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        return trimmed
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }
}
