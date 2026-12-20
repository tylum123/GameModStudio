package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.GameEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RpgMakerParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesMzEventsMultiLineTextChoicesAndDatabaseValues() = runTest {
        val root = tempFolder.newFolder("mz_sample")
        val dataDir = File(root, "data").apply { mkdirs() }
        File(root, "js").apply { mkdirs() }
        File(root, "js/rmmz_core.js").writeText("// RMMZ")

        File(dataDir, "System.json").writeText(
            """
            {
              "gameTitle": "Aethelgard MZ",
              "currencyUnit": "G",
              "switches": ["", "BossDefeated", ""],
              "variables": ["", "MonsterCount", ""],
              "terms": {
                "basic": ["Level", "HP"],
                "commands": ["Fight", "Escape"],
                "params": ["Max HP"],
                "messages": { "victory": "%1 was victorious!" }
              }
            }
            """.trimIndent()
        )
        File(dataDir, "MapInfos.json").writeText("""[null, {"id":1, "name":"Town Square", "parentId":0}]""")
        File(dataDir, "Map001.json").writeText(
            """
            {
              "displayName": "Town of Dawn",
              "events": [
                null,
                {
                  "id": 1,
                  "name": "GuildMaster",
                  "pages": [
                    {
                      "list": [
                        {"code": 101, "indent": 0, "parameters": ["Actor1", 0, 0, 2, "Aria"]},
                        {"code": 401, "indent": 0, "parameters": ["\\C[1]\\N[1]\\C[0], welcome!"]},
                        {"code": 401, "indent": 0, "parameters": ["Defeat \\V[1] monsters."]},
                        {"code": 102, "indent": 0, "parameters": [["Accept Quest", "Maybe later"], 1, 0, 2, 0]},
                        {"code": 122, "indent": 0, "parameters": [1, 1, 0, 0, 15]},
                        {"code": 121, "indent": 0, "parameters": [1, 1, 0]},
                        {"code": 125, "indent": 0, "parameters": [0, 0, 500]},
                        {"code": 0, "indent": 0, "parameters": []}
                      ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        File(dataDir, "Items.json").writeText(
            """
            [
              null,
              {"id": 1, "name": "Healing Potion", "description": "Restores 100 HP.", "price": 250}
            ]
            """.trimIndent()
        )
        File(dataDir, "Enemies.json").writeText(
            """
            [
              null,
              {
                "id": 1,
                "name": "Slime",
                "exp": 12,
                "gold": 25,
                "params": [80, 0, 15, 8, 5, 5, 10, 10],
                "dropItems": [{"kind": 1, "dataId": 1, "denominator": 4}]
              }
            ]
            """.trimIndent()
        )

        val result = RpgMakerParser().parse("p1", root)

        assertEquals(GameEngine.RPG_MAKER_MZ, result.engine)
        assertTrue(result.warnings.isEmpty())

        // Consecutive 401 lines merged into one translation entry with speaker Aria
        val dialogue = result.translations.first { it.jsonOrBinaryPath.contains("list[1..2]") }
        assertEquals("Aria", dialogue.speaker)
        assertEquals("\\C[1]\\N[1]\\C[0], welcome!\nDefeat \\V[1] monsters.", dialogue.originalText)

        // Choices extracted individually
        val choices = result.translations.filter { it.jsonOrBinaryPath.contains(".choices[") }
        assertEquals(listOf("Accept Quest", "Maybe later"), choices.map { it.originalText })

        // Event nodes include ShowText, Choices, Variable, Switch, Gold
        assertTrue(result.events.any { it.commandType == EventCommandType.SHOW_TEXT && it.commandCode == 401 })
        assertTrue(result.events.any { it.commandType == EventCommandType.CONTROL_VARIABLE })
        assertTrue(result.events.any { it.commandType == EventCommandType.CONTROL_SWITCH })
        assertTrue(result.events.any { it.commandType == EventCommandType.CHANGE_GOLD })

        // Values include item price, enemy params, drop rate, and event variable/gold
        val priceVal = result.values.first { it.pathKey == "Items.json::[1].price" }
        assertEquals("250", priceVal.originalValue)
        val eventVar = result.values.first { it.pathKey == "Map001.json::events[1].pages[0].list[4].params[4]" }
        assertEquals("15", eventVar.originalValue)
        val dropVal = result.values.first { it.pathKey == "Enemies.json::[1].dropItems[0].denominator" }
        assertEquals("4", dropVal.originalValue)
    }

    @Test
    fun parsesMvWwwDirectoryStructure() = runTest {
        val root = tempFolder.newFolder("mv_sample")
        val dataDir = File(root, "www/data").apply { mkdirs() }
        File(dataDir, "System.json").writeText("""{"gameTitle": "Legacy MV"}""")
        File(dataDir, "CommonEvents.json").writeText(
            """
            [
              null,
              {"id": 1, "name": "Intro", "list": [{"code": 401, "indent": 0, "parameters": ["Hello MV!"]}, {"code": 0, "indent": 0, "parameters": []}]}
            ]
            """.trimIndent()
        )

        val result = RpgMakerParser().parse("p_mv", root)
        assertEquals(GameEngine.RPG_MAKER_MV, result.engine)
        assertTrue(result.translations.any { it.originalText == "Hello MV!" })
        assertTrue(result.translations.any { it.originalText == "Legacy MV" })
    }
}
