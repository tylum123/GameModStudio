package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.parser.ControlCodeProtector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class AiProviderType(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    DEEPSEEK(
        displayName = "DeepSeek V4 (Khuyên dùng CJK)",
        defaultBaseUrl = "https://api.deepseek.com",
        defaultModel = "deepseek-v4-flash"
    ),
    GEMINI(
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        defaultModel = "gemini-2.5-flash"
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenRouter / Groq / Ollama Local",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "deepseek/deepseek-chat:free"
    );

    companion object {
        fun resolveAnthropicMessagesUrl(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return when {
                clean.endsWith("/v1/messages", ignoreCase = true) -> clean
                clean.endsWith("/v1", ignoreCase = true) -> "$clean/messages"
                else -> "$clean/v1/messages"
            }
        }

        fun fromStored(name: String?): AiProviderType =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DEEPSEEK
    }
}

data class AiTranslationConfig(
    val provider: AiProviderType = AiProviderType.DEEPSEEK,
    val apiKey: String = "",
    val baseUrl: String = AiProviderType.DEEPSEEK.defaultBaseUrl,
    val model: String = AiProviderType.DEEPSEEK.defaultModel,
    val targetLanguage: String = "Vietnamese",
    val batchSize: Int = 30,
    val concurrency: Int = 3,
    val skipTechnicalStrings: Boolean = true,
    val cjkOnly: Boolean = true,
    val disableThinking: Boolean = true,
    val anthropicProtocol: Boolean = false
)

data class HttpJsonResponse(
    val statusCode: Int,
    val body: String
)

interface OpenAiHttpTransport {
    suspend fun postJson(url: String, headers: Map<String, String>, bodyJson: String): HttpJsonResponse
    suspend fun get(url: String, headers: Map<String, String>): HttpJsonResponse
}

class HttpUrlConnectionOpenAiTransport(
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 90_000
) : OpenAiHttpTransport {

    override suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        bodyJson: String
    ): HttpJsonResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpJsonResponse(code, body)
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun get(url: String, headers: Map<String, String>): HttpJsonResponse =
        withContext(Dispatchers.IO) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = 30_000
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpJsonResponse(code, body)
            } finally {
                conn.disconnect()
            }
        }
}

data class DeepSeekBalanceInfo(
    val isAvailable: Boolean,
    val currency: String,
    val totalBalance: String,
    val grantedBalance: String,
    val toppedUpBalance: String
)

/**
 * Production DeepSeek V4 & OpenAI-compatible batch translation engine.
 *
 * Optimizations:
 * - Fixed `system` prompt + Glossary prefix for DeepSeek automatic Prompt Cache Hit (~95% cheaper input)
 * - Disables V4 `thinking` tokens on official DeepSeek host (`thinking: {type: "disabled"}`) for fast, cheap output
 * - Enforces JSON Object output (`response_format: {type: "json_object"}`)
 * - Sliding read-only context window across chunks for consistent Vietnamese pronouns & tone
 * - Automatic retry with exponential backoff on HTTP 429 / 5xx / transient network errors
 * - Strict `ControlCodeProtector` preservation check (falls back to original text if placeholders are corrupted)
 */
class DeepSeekBatchTranslationService(
    private val configProvider: () -> AiTranslationConfig,
    private val transport: OpenAiHttpTransport = HttpUrlConnectionOpenAiTransport(),
    private val maxRetries: Int = 3,
    private val retryDelayMs: Long = 1_500L,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) : BatchTranslationService {

    override suspend fun translateBatch(
        entries: List<TranslationEntry>,
        targetLanguage: String,
        glossary: List<GlossaryTerm>
    ): Map<String, String> = translateBatchWithContext(
        entries = entries,
        targetLanguage = targetLanguage,
        glossary = glossary,
        previousContext = emptyList()
    )

    override suspend fun translateBatchWithContext(
        entries: List<TranslationEntry>,
        targetLanguage: String,
        glossary: List<GlossaryTerm>,
        previousContext: List<String>
    ): Map<String, String> {
        if (entries.isEmpty()) return emptyMap()

        val config = configProvider()
        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim().ifBlank { config.provider.defaultBaseUrl }
        val isLocalHost = baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost") || baseUrl.contains("192.168.") || baseUrl.contains("10.0.")
        require(apiKey.isNotEmpty() || isLocalHost) {
            "Vui lòng nhập API Key trong Cài đặt AI (${config.provider.displayName})."
        }

        val model = config.model.trim().ifBlank { config.provider.defaultModel }
        val endpoint = if (config.anthropicProtocol) {
            resolveAnthropicMessagesUrl(baseUrl)
        } else {
            resolveChatCompletionsUrl(baseUrl)
        }
        val headers = if (config.anthropicProtocol) buildAnthropicHeaders(apiKey) else buildHeaders(apiKey)
        val systemPrompt = buildStableSystemPrompt(targetLanguage, glossary)
        val effectiveBatchSize = config.batchSize.coerceIn(1, 80)

        val results = LinkedHashMap<String, String>(entries.size)
        var rollingContext = previousContext.takeLast(4)

        for (chunk in entries.chunked(effectiveBatchSize)) {
            val protectedById = LinkedHashMap<String, Pair<TranslationEntry, ControlCodeProtector.ProtectedPayload>>(chunk.size)
            val itemsArray = chunk.map { entry ->
                val masked = ControlCodeProtector.mask(entry.originalText)
                protectedById[entry.id] = entry to masked
                JsonObject(
                    buildMap {
                        put("id", JsonPrimitive(entry.id))
                        entry.speaker?.takeIf { it.isNotBlank() }?.let { put("speaker", JsonPrimitive(it)) }
                        put("text", JsonPrimitive(masked.maskedText))
                    }
                )
            }

            val userPayload = JsonObject(
                buildMap {
                    if (rollingContext.isNotEmpty()) {
                        put("context", JsonArray(rollingContext.map { JsonPrimitive(it) }))
                    }
                    put("items", JsonArray(itemsArray))
                }
            ).toString()

            val requestBody = if (config.anthropicProtocol) {
                buildAnthropicRequestBody(model, systemPrompt, userPayload)
            } else {
                buildRequestBody(
                    baseUrl = baseUrl,
                    model = model,
                    disableThinking = config.disableThinking,
                    systemPrompt = systemPrompt,
                    userPayload = userPayload
                )
            }

            val response = postWithRetry(endpoint, headers, requestBody)
            val contentText = (
                if (config.anthropicProtocol) extractAnthropicContent(response.body)
                else extractAssistantContent(response.body)
                ) ?: continue
            val translatedPairs = parseTranslationsJson(contentText)

            for ((id, rawTranslated) in translatedPairs) {
                val (origEntry, payload) = protectedById[id] ?: continue
                val restored = ControlCodeProtector.unmask(rawTranslated, payload.placeholders)
                val missing = ControlCodeProtector.validatePreservation(origEntry.originalText, restored)
                if (missing.isEmpty() && restored.isNotBlank()) {
                    results[id] = restored
                }
                // Omit corrupted placeholder outputs instead of saving original text as MACHINE_TRANSLATED,
                // so the entry remains UNTRANSLATED and can be cleanly retried.
            }

            rollingContext = chunk.takeLast(4).map { e ->
                val sp = e.speaker?.takeIf { it.isNotBlank() }
                if (sp != null) "$sp: ${e.originalText}" else e.originalText
            }
        }

        return results
    }

    suspend fun checkBalance(): Result<DeepSeekBalanceInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val config = configProvider()
            val apiKey = config.apiKey.trim()
            require(apiKey.isNotEmpty()) { "Vui lòng nhập API Key trước khi kiểm tra." }
            val baseUrl = config.baseUrl.trim().ifBlank { AiProviderType.DEEPSEEK.defaultBaseUrl }
            val balanceUrl = resolveBalanceUrl(baseUrl)
            val resp = transport.get(balanceUrl, buildHeaders(apiKey))
            if (resp.statusCode !in 200..299) {
                error("HTTP ${resp.statusCode}: ${extractErrorMessage(resp.body)}")
            }
            val root = json.parseToJsonElement(resp.body).jsonObject
            val isAvailable = (root["is_available"] as? JsonPrimitive)?.booleanOrNull ?: true
            val firstInfo = root["balance_infos"]?.jsonArray?.firstOrNull()?.jsonObject
            DeepSeekBalanceInfo(
                isAvailable = isAvailable,
                currency = (firstInfo?.get("currency") as? JsonPrimitive)?.contentOrNull ?: "USD",
                totalBalance = (firstInfo?.get("total_balance") as? JsonPrimitive)?.contentOrNull ?: "0.00",
                grantedBalance = (firstInfo?.get("granted_balance") as? JsonPrimitive)?.contentOrNull ?: "0.00",
                toppedUpBalance = (firstInfo?.get("topped_up_balance") as? JsonPrimitive)?.contentOrNull ?: "0.00"
            )
        }
    }

    private suspend fun postWithRetry(
        url: String,
        headers: Map<String, String>,
        bodyJson: String
    ): HttpJsonResponse {
        var lastError: Throwable? = null
        val totalAttempts = maxRetries.coerceAtLeast(1)
        for (attempt in 1..totalAttempts) {
            try {
                val resp = transport.postJson(url, headers, bodyJson)
                if (resp.statusCode in 200..299) {
                    return resp
                }
                val retryable = resp.statusCode == 429 || resp.statusCode in 500..599
                val errMsg = "DeepSeek/AI API HTTP ${resp.statusCode}: ${extractErrorMessage(resp.body)}"
                if (!retryable || attempt == totalAttempts) {
                    error(errMsg)
                }
                lastError = IllegalStateException(errMsg)
            } catch (io: IOException) {
                if (attempt == totalAttempts) throw io
                lastError = io
            }
            if (retryDelayMs > 0L) {
                delay(retryDelayMs * attempt)
            }
        }
        throw lastError ?: IllegalStateException("Yêu cầu AI thất bại.")
    }

    private fun buildRequestBody(
        baseUrl: String,
        model: String,
        disableThinking: Boolean,
        systemPrompt: String,
        userPayload: String
    ): String {
        val isOfficialDeepSeek = baseUrl.contains("api.deepseek.com", ignoreCase = true)
        return JsonObject(
            buildMap {
                put("model", JsonPrimitive(model))
                put(
                    "messages",
                    JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "role" to JsonPrimitive("system"),
                                    "content" to JsonPrimitive(systemPrompt)
                                )
                            ),
                            JsonObject(
                                mapOf(
                                    "role" to JsonPrimitive("user"),
                                    "content" to JsonPrimitive(userPayload)
                                )
                            )
                        )
                    )
                )
                put("temperature", JsonPrimitive(0.25))
                put("response_format", JsonObject(mapOf("type" to JsonPrimitive("json_object"))))
                if (isOfficialDeepSeek) {
                    put(
                        "thinking",
                        JsonObject(mapOf("type" to JsonPrimitive(if (disableThinking) "disabled" else "enabled")))
                    )
                }
            }
        ).toString()
    }

    private fun buildStableSystemPrompt(targetLanguage: String, glossary: List<GlossaryTerm>): String {
        val glossaryBlock = if (glossary.isEmpty()) {
            "None"
        } else {
            glossary.sortedBy { it.sourceTerm }
                .joinToString("\n") { "- ${it.sourceTerm} => ${it.targetTerm}" }
        }
        return buildString {
            append("You are an expert English/Japanese/Chinese/Korean video game localization translator translating into $targetLanguage.\n")
            append("Strict rules:\n")
            append("1. Translate EVERY item naturally into $targetLanguage with accurate character tone, relationship pronouns, and game genre style (RPG/Visual Novel/Simulation).\n")
            append("2. Short UI labels & buttons (e.g. Option, Data, Information, Back, Quit, Shop, Go Shopping, Done, Status, Save, Load, Eat, Beg, Climax Gauge) MUST be translated naturally into $targetLanguage.\n")
            append("3. NEVER alter, drop, or translate any placeholder token like [[CTRL_0]], [[CTRL_1]], {0}, %s, \\n. Keep them verbatim.\n")
            append("4. ONLY keep pure code/asset identifiers with underscores or file extensions (e.g. Icon_Flag_usa, bgm_01.ogg) unchanged.\n")
            append("5. Use the optional 'context' array ONLY as read-only preceding dialogue for context; do NOT include context lines in your output.\n")
            append("6. Follow this Glossary strictly:\n")
            append(glossaryBlock).append('\n')
            append("7. Every single item 'id' in the input 'items' array MUST appear in your output 'translations' array. Do NOT skip any item.\n")
            append("8. Return ONLY valid JSON object: {\"translations\":[{\"id\":\"...\",\"text\":\"...\"}]}.")
        }
    }

    private fun buildHeaders(apiKey: String): Map<String, String> = buildMap {
        if (apiKey.isNotEmpty()) {
            put("Authorization", "Bearer $apiKey")
        }
    }

    private fun buildAnthropicHeaders(apiKey: String): Map<String, String> = buildMap {
        if (apiKey.isNotEmpty()) {
            put("x-api-key", apiKey)
            put("Authorization", "Bearer $apiKey")
        }
        put("anthropic-version", "2023-06-01")
    }

    private fun buildAnthropicRequestBody(model: String, systemPrompt: String, userPayload: String): String =
        JsonObject(
            mapOf(
                "model" to JsonPrimitive(model),
                "max_tokens" to JsonPrimitive(16000),
                "temperature" to JsonPrimitive(0.25),
                "system" to JsonPrimitive(systemPrompt),
                "messages" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "role" to JsonPrimitive("user"),
                                "content" to JsonPrimitive(userPayload)
                            )
                        )
                    )
                )
            )
        ).toString()

    private fun extractAnthropicContent(responseJson: String): String? {
        val root = runCatching { json.parseToJsonElement(responseJson).jsonObject }.getOrNull() ?: return null
        val blocks = root["content"] as? JsonArray ?: return null
        val text = blocks.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            if ((obj["type"] as? JsonPrimitive)?.contentOrNull != "text") return@mapNotNull null
            (obj["text"] as? JsonPrimitive)?.contentOrNull
        }.joinToString("")
        return text.ifBlank { null }
    }

    private fun extractAssistantContent(responseJson: String): String? {
        val root = runCatching { json.parseToJsonElement(responseJson).jsonObject }.getOrNull() ?: return null
        val choices = root["choices"] as? JsonArray ?: return null
        val first = choices.firstOrNull() as? JsonObject ?: return null
        val msg = first["message"] as? JsonObject ?: return null
        return (msg["content"] as? JsonPrimitive)?.contentOrNull
    }

    private fun parseTranslationsJson(raw: String): List<Pair<String, String>> {
        val cleaned = stripCodeFences(raw)
        val el = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() ?: return emptyList()
        val arr = when (el) {
            is JsonArray -> el
            is JsonObject -> (el["translations"] as? JsonArray) ?: (el["items"] as? JsonArray)
            else -> null
        } ?: return emptyList()

        val pairs = mutableListOf<Pair<String, String>>()
        for (item in arr) {
            val obj = item as? JsonObject ?: continue
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull ?: continue
            pairs += id to text
        }
        return pairs
    }

    private fun extractErrorMessage(body: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val errObj = root?.get("error") as? JsonObject
        val msg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
        return msg ?: body.take(240)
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

    companion object {
        fun resolveAnthropicMessagesUrl(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return when {
                clean.endsWith("/v1/messages", ignoreCase = true) -> clean
                clean.endsWith("/v1", ignoreCase = true) -> "$clean/messages"
                else -> "$clean/v1/messages"
            }
        }

        fun resolveChatCompletionsUrl(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return if (clean.endsWith("/chat/completions", ignoreCase = true)) {
                clean
            } else {
                "$clean/chat/completions"
            }
        }

        fun resolveBalanceUrl(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
                .removeSuffix("/chat/completions")
                .removeSuffix("/v1")
            return "$clean/user/balance"
        }
    }
}
