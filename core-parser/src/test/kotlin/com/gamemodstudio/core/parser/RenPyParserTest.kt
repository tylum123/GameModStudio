package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.ValueDataType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RenPyParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesLabelsDialogueChoicesAndVariablesFromRpyScript() = runTest {
        val root = tempFolder.newFolder("renpy_sample")
        val gameDir = File(root, "game").apply { mkdirs() }
        File(gameDir, "script.rpy").writeText(
            """
            default player_gold = 250
            define gallery_unlocked = False

            label start:
                scene bg_town
                e "Welcome to the guild, [player_name]!"
                "The air feels crisp and quiet."
                ${'$'} player_gold = 500
                menu:
                    "Enter the tavern":
                        e "Let's grab a drink."
                    "Leave town":
                        return
            """.trimIndent()
        )

        val result = RenPyParser().parse("p_rpy", root)

        assertEquals(GameEngine.RENPY, result.engine)
        assertTrue(result.translations.any { it.speaker == "e" && it.originalText.contains("Welcome to the guild") })
        assertTrue(result.translations.any { it.speaker == "Narration" && it.originalText.contains("crisp") })
        assertTrue(result.translations.any { it.speaker == "Menu Choice" && it.originalText == "Enter the tavern" })

        val goldVar = result.values.first { it.displayName.contains("player_gold") && it.originalValue == "250" }
        assertEquals(ValueDataType.INT, goldVar.dataType)
        val boolVar = result.values.first { it.displayName.contains("gallery_unlocked") }
        assertEquals(ValueDataType.BOOLEAN, boolVar.dataType)
        assertEquals("false", boolVar.originalValue)
    }
}
