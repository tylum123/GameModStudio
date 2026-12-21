package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepSeekBatchTranslationServiceTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun sendsDeepSeekV4PayloadWithPromptCacheSystemMessageThinkingDisabledAndProtectsCodes() = runTest {
        val capturedUrls = mutableListOf<String>()
        val capturedHeaders = mutableListOf<Map<String, String>>()
        val capturedBodies = mutableListOf<JsonObject>()

        val transport = object : OpenAiHttpTransport {
            override suspend fun postJson(
                url: String,
                headers: Map<String, String>,
                bodyJson: String
            ): HttpJsonResponse {
                capturedUrls += url
                capturedHeaders += headers
                val reqObj = json.parseToJsonElement(bodyJson).jsonObject
                capturedBodies += reqObj

                val userContent = reqObj["messages"]!!.jsonArray[1].jsonObject["content"]!!
                    .let { (it as JsonPrimitive).content }
                val userObj = json.parseToJsonElement(userContent).jsonObject
                val items = userObj["items"]!!.jsonArray

                val outItems = items.map { el ->
                    val o = el.jsonObject
                    val id = (o["id"] as JsonPrimitive).content
                    val masked = (o["text"] as JsonPrimitive).content
                    val translated = masked
                        .replace("勇者よ", "Hỡi dũng sĩ")
                        .replace("ダメージ", "sát thương")
                    JsonObject(mapOf("id" to JsonPrimitive(id), "text" to JsonPrimitive(translated)))
                }
                val contentJson = JsonObject(mapOf("translations" to JsonArray(outItems))).toString()
                val resp = """{"choices":[{"message":{"role":"assistant","content":${JsonPrimitive(contentJson)}}}]}"""
                return HttpJsonResponse(200, resp)
            }

            override suspend fun get(url: String, headers: Map<String, String>): HttpJsonResponse {
                return HttpJsonResponse(
                    200,
                    """{"is_available":true,"balance_infos":[{"currency":"USD","total_balance":"4.85","granted_balance":"0.00","topped_up_balance":"4.85"}]}"""
                )
            }
        }

        val service = DeepSeekBatchTranslationService(
            configProvider = {
                AiTranslationConfig(
                    provider = AiProviderType.DEEPSEEK,
                    apiKey = "sk-test-key",
                    baseUrl = "https://api.deepseek.com",
                    model = "deepseek-v4-flash",
                    batchSize = 25,
                    disableThinking = true
                )
            },
            transport = transport,
            retryDelayMs = 0L
        )

        val entries = listOf(
            entry("e1", """\C[1]\N[1]\C[0]、勇者よ！%1のダメージ！""", "Aria")
        )
        val glossary = listOf(
            GlossaryTerm(id = "g1", projectId = "p1", sourceTerm = "勇者", targetTerm = "Dũng sĩ")
        )

        val result = service.translateBatchWithContext(
            entries = entries,
            targetLanguage = "Vietnamese",
            glossary = glossary,
            previousContext = listOf("Aria: さあ、出発しよう！")
        )

        assertEquals("https://api.deepseek.com/chat/completions", capturedUrls.single())
        assertEquals("Bearer sk-test-key", capturedHeaders.single()["Authorization"])

        val body = capturedBodies.single()
        assertEquals("deepseek-v4-flash", (body["model"] as JsonPrimitive).content)
        assertEquals("disabled", (body["thinking"]!!.jsonObject["type"] as JsonPrimitive).content)
        assertEquals("json_object", (body["response_format"]!!.jsonObject["type"] as JsonPrimitive).content)

        // Verify system message carries stable rules + glossary for DeepSeek Prompt Caching
        val systemMsg = body["messages"]!!.jsonArray[0].jsonObject
        assertEquals("system", (systemMsg["role"] as JsonPrimitive).content)
        assertTrue((systemMsg["content"] as JsonPrimitive).content.contains("勇者 => Dũng sĩ"))

        // Verify sliding context passed in user payload
        val userMsg = body["messages"]!!.jsonArray[1].jsonObject
        assertTrue((userMsg["content"] as JsonPrimitive).content.contains("出発しよう"))

        assertEquals("""\C[1]\N[1]\C[0]、Hỡi dũng sĩ！%1のsát thương！""", result["e1"])

        val balance = service.checkBalance().getOrThrow()
        assertTrue(balance.isAvailable)
        assertEquals("USD", balance.currency)
        assertEquals("4.85", balance.totalBalance)
    }

    @Test
    fun retriesOnRateLimit429AndRejectsCorruptedPlaceholderOutput() = runTest {
        var attempts = 0
        val transport = object : OpenAiHttpTransport {
            override suspend fun postJson(
                url: String,
                headers: Map<String, String>,
                bodyJson: String
            ): HttpJsonResponse {
                attempts++
                if (attempts == 1) {
                    return HttpJsonResponse(429, """{"error":{"message":"Rate limit"}}""")
                }
                // Intentionally drop placeholder [[CTRL_1]] on e_bad while keeping e_ok intact
                val contentJson = """{"translations":[{"id":"e_ok","text":"[[CTRL_0]] Xin chào"},{"id":"e_bad","text":"Mất biến rồi"}]}"""
                return HttpJsonResponse(
                    200,
                    """{"choices":[{"message":{"role":"assistant","content":${JsonPrimitive(contentJson)}}}]}"""
                )
            }

            override suspend fun get(url: String, headers: Map<String, String>): HttpJsonResponse =
                HttpJsonResponse(200, "{}")
        }

        val service = DeepSeekBatchTranslationService(
            configProvider = {
                AiTranslationConfig(
                    provider = AiProviderType.DEEPSEEK,
                    apiKey = "sk-retry",
                    baseUrl = "https://api.deepseek.com",
                    model = "deepseek-v4-flash"
                )
            },
            transport = transport,
            retryDelayMs = 0L
        )

        val entries = listOf(
            entry("e_ok", """\C[1] Hello""", "Aria"),
            entry("e_bad", """\C[1] Hit for %1 damage""", "System")
        )
        val result = service.translateBatch(entries, "Vietnamese", emptyList())

        assertEquals(2, attempts)
        assertEquals("""\C[1] Xin chào""", result["e_ok"])
        // Corrupted line must be omitted (staying UNTRANSLATED for retry) rather than falsely marked translated
        assertFalse("Corrupted placeholder line must not be persisted as translated", result.containsKey("e_bad"))
    }

    @Test
    fun autoOrchestratorRetriesDroppedOrUntranslatedEnglishEntriesInCleanupPass() = runTest {
        var callCount = 0
        val fakeTranslator = object : BatchTranslationService {
            override suspend fun translateBatch(
                entries: List<TranslationEntry>,
                targetLanguage: String,
                glossary: List<GlossaryTerm>
            ): Map<String, String> {
                callCount++
                return if (callCount == 1) {
                    // Simulate AI dropping "e2" and echoing "e3" back in English unchanged
                    mapOf(
                        "e1" to "Thông tin",
                        "e3" to "Go Shopping"
                    )
                } else {
                    // Cleanup pass recovers both missed/echoed entries
                    entries.associate { e ->
                        e.id to when (e.id) {
                            "e2" -> "Dữ liệu"
                            "e3" -> "Đi mua sắm"
                            else -> "VI:${e.originalText}"
                        }
                    }
                }
            }
        }

        val entries = listOf(
            entry("e1", "Information", "101_Option/Information"),
            entry("e2", "Data", "101_Option/OptionData"),
            entry("e3", "Go Shopping", "200_Game/Btn_Actions_Shop")
        )
        val persisted = LinkedHashMap<String, String>()
        val orchestrator = AutoGameTranslationOrchestrator(translator = fakeTranslator)

        val summary = orchestrator.translateAll(
            entries = entries,
            targetLanguage = "Vietnamese",
            glossary = emptyList(),
            filterOptions = TranslationFilterOptions(skipTechnicalStrings = true, cjkOnly = false),
            batchSize = 10,
            concurrency = 1,
            onBatchTranslated = { persisted.putAll(it) }
        )

        assertTrue("Expected a cleanup retry pass after missed/echoed lines", callCount >= 2)
        assertEquals(3, summary.translatedEntries)
        assertEquals("Thông tin", persisted["e1"])
        assertEquals("Dữ liệu", persisted["e2"])
        assertEquals("Đi mua sắm", persisted["e3"])
    }

    @Test
    fun autoOrchestratorFiltersSystemVariablesDeduplicatesAndCheckpointsEveryBatch() = runTest {
        val sentUniqueTexts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val fakeTranslator = object : BatchTranslationService {
            override suspend fun translateBatch(
                entries: List<TranslationEntry>,
                targetLanguage: String,
                glossary: List<GlossaryTerm>
            ): Map<String, String> {
                entries.forEach { sentUniqueTexts += it.originalText }
                return entries.associate { it.id to "VI:${it.originalText}" }
            }
        }

        val entries = listOf(
            entry("1", "こんにちは", "Aria", "Map001.json"),
            entry("2", "こんにちは", "Aria", "Map002.json"), // duplicate of #1
            entry("3", "魔物が現れた！", "System", "Map001.json"),
            entry("4", "player_hp_max", "System", "Config.json"), // technical variable -> skip
            entry("5", "bgm_town.ogg", "Audio", "System.json"), // asset path -> skip
            entry("6", "Start Game", "UI", "System.json") // non-CJK -> skip in cjkOnly mode
        )

        val persisted = LinkedHashMap<String, String>()
        val progressEvents = mutableListOf<AutoTranslateProgress>()

        val orchestrator = AutoGameTranslationOrchestrator(translator = fakeTranslator)
        val summary = orchestrator.translateAll(
            entries = entries,
            targetLanguage = "Vietnamese",
            glossary = emptyList(),
            filterOptions = TranslationFilterOptions(skipTechnicalStrings = true, cjkOnly = true),
            batchSize = 1,
            concurrency = 2,
            onBatchTranslated = { batchMap -> persisted.putAll(batchMap) },
            onProgress = { prog -> progressEvents += prog }
        )

        // Only 2 unique CJK strings sent to API (not 6!)
        assertEquals(2, sentUniqueTexts.size)
        assertFalse(sentUniqueTexts.contains("player_hp_max"))
        assertFalse(sentUniqueTexts.contains("bgm_town.ogg"))
        assertFalse(sentUniqueTexts.contains("Start Game"))

        // All 3 eligible entries (including duplicate #2) got translated and checkpointed!
        assertEquals(3, summary.translatedEntries)
        assertEquals(2, summary.skippedTechnical)
        assertEquals(1, summary.skippedNonCjk)
        assertEquals(1, summary.duplicatesReused)
        assertEquals("VI:こんにちは", persisted["1"])
        assertEquals("VI:こんにちは", persisted["2"])
        assertEquals("VI:魔物が現れた！", persisted["3"])
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(3, progressEvents.last().translatedEntries)
    }

    @Test
    fun sendsAnthropicMessagesRequestForGatewayProtocolAndParsesContentBlocks() = runTest {
        val capturedUrls = mutableListOf<String>()
        val capturedHeaders = mutableListOf<Map<String, String>>()
        val capturedBodies = mutableListOf<JsonObject>()

        val transport = object : OpenAiHttpTransport {
            override suspend fun postJson(
                url: String,
                headers: Map<String, String>,
                bodyJson: String
            ): HttpJsonResponse {
                capturedUrls += url
                capturedHeaders += headers
                capturedBodies += json.parseToJsonElement(bodyJson).jsonObject
                val contentJson = """{"translations":[{"id":"e1","text":"[[CTRL_0]] Xin chào"}]}"""
                return HttpJsonResponse(
                    200,
                    """{"type":"message","role":"assistant","content":[{"type":"text","text":${JsonPrimitive(contentJson)}}]}"""
                )
            }

            override suspend fun get(url: String, headers: Map<String, String>): HttpJsonResponse =
                HttpJsonResponse(200, "{}")
        }

        val service = DeepSeekBatchTranslationService(
            configProvider = {
                AiTranslationConfig(
                    provider = AiProviderType.DEEPSEEK,
                    apiKey = "sk-gateway-key",
                    baseUrl = "https://1gw.gwai.cloud/v1",
                    model = "deepseek-v4.1-flash-1017",
                    anthropicProtocol = true
                )
            },
            transport = transport,
            retryDelayMs = 0L
        )

        val glossary = listOf(
            GlossaryTerm(id = "g1", projectId = "p1", sourceTerm = "勇者", targetTerm = "Dũng sĩ")
        )
        val result = service.translateBatch(
            listOf(entry("e1", """\C[1] こんにちは""", "Aria")),
            "Vietnamese",
            glossary
        )

        assertEquals("https://1gw.gwai.cloud/v1/messages", capturedUrls.single())
        val headers = capturedHeaders.single()
        assertEquals("sk-gateway-key", headers["x-api-key"])
        assertEquals("Bearer sk-gateway-key", headers["Authorization"])
        assertEquals("2023-06-01", headers["anthropic-version"])

        val body = capturedBodies.single()
        assertEquals("deepseek-v4.1-flash-1017", (body["model"] as JsonPrimitive).content)
        assertTrue((body["system"] as JsonPrimitive).content.contains("勇者 => Dũng sĩ"))
        assertEquals("user", (body["messages"]!!.jsonArray[0].jsonObject["role"] as JsonPrimitive).content)
        assertTrue(body.containsKey("max_tokens"))
        assertFalse(body.containsKey("response_format"))
        assertFalse(body.containsKey("thinking"))

        assertEquals("""\C[1] Xin chào""", result["e1"])
        assertEquals(
            "https://1gw.gwai.cloud/v1/messages",
            DeepSeekBatchTranslationService.resolveAnthropicMessagesUrl("https://1gw.gwai.cloud")
        )
    }

    private fun entry(
        id: String,
        text: String,
        speaker: String? = null,
        sourceFile: String = "Map001.json"
    ) = TranslationEntry(
        id = id,
        projectId = "p1",
        sourceFile = sourceFile,
        jsonOrBinaryPath = "$sourceFile::[$id]",
        speaker = speaker,
        originalText = text
    )
}
