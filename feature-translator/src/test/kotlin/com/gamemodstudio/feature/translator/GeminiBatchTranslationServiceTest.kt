package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiBatchTranslationServiceTest {

    @Test
    fun batchesRequestsIncludesGlossaryAndPreservesControlCodes() = runTest {
        val capturedBodies = mutableListOf<String>()
        val fakeTransport = object : GeminiHttpTransport {
            override suspend fun postJson(url: String, bodyJson: String): String {
                capturedBodies += bodyJson
                val reqObj = Json.parseToJsonElement(bodyJson).jsonObject
                val prompt = reqObj["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!
                    .let { (it as JsonPrimitive).contentOrNull!! }
                val inputJsonStr = prompt.substringAfter("Input JSON:").trim()
                val inputArr = Json.parseToJsonElement(inputJsonStr).jsonArray
                val outItems = inputArr.map { el ->
                    val o = el.jsonObject
                    val id = (o["id"] as JsonPrimitive).content
                    val masked = (o["text"] as JsonPrimitive).content
                    val translated = masked.replace("Hello", "Xin chào").replace("Line", "Dòng")
                    JsonObject(mapOf("id" to JsonPrimitive(id), "text" to JsonPrimitive(translated)))
                }
                val wrappedText = JsonArray(outItems).toString()
                return """{"candidates":[{"content":{"parts":[{"text":${JsonPrimitive(wrappedText)}}]}}]}"""
            }
        }

        val entries = (1..30).map { i ->
            TranslationEntry(
                id = "e_$i",
                projectId = "p1",
                sourceFile = "Map001.json",
                jsonOrBinaryPath = "Map001.json::[$i]",
                speaker = "Aria",
                originalText = if (i == 1) """\C[1]\N[1]\C[0] Hello \V[5]!""" else "Line $i"
            )
        }
        val glossary = listOf(
            GlossaryTerm(id = "g1", projectId = "p1", sourceTerm = "Aethelgard", targetTerm = "Thành Aethelgard")
        )

        val service = GeminiBatchTranslationService(
            apiKeyProvider = { "test-api-key" },
            batchSize = 25,
            transport = fakeTransport
        )
        val result = service.translateBatch(entries, "Vietnamese", glossary)

        assertEquals(2, capturedBodies.size)
        assertTrue(capturedBodies.first().contains("Aethelgard => Thành Aethelgard"))
        assertEquals(30, result.size)
        assertEquals("""\C[1]\N[1]\C[0] Xin chào \V[5]!""", result["e_1"])
        assertEquals("Dòng 30", result["e_30"])
    }
}
