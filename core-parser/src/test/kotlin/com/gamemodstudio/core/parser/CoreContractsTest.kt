package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.GameEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreContractsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun detectsAllSupportedEnginesAccurately() {
        val detector = EngineDetector()

        val mvDir = tempFolder.newFolder("mv_game").apply {
            File(this, "www/data").mkdirs()
            File(this, "www/data/System.json").writeText("{}")
        }
        assertEquals(GameEngine.RPG_MAKER_MV, detector.detect(mvDir))

        val mzDir = tempFolder.newFolder("mz_game").apply {
            File(this, "data").mkdirs()
            File(this, "js").mkdirs()
            File(this, "data/System.json").writeText("{}")
            File(this, "js/rmmz_core.js").writeText("// mz")
        }
        assertEquals(GameEngine.RPG_MAKER_MZ, detector.detect(mzDir))

        val wolfDir = tempFolder.newFolder("wolf_game").apply {
            File(this, "Data.wolf").writeText("DX")
        }
        assertEquals(GameEngine.WOLF_RPG, detector.detect(wolfDir))

        val renpyDir = tempFolder.newFolder("renpy_game").apply {
            File(this, "game").mkdirs()
            File(this, "game/script.rpy").writeText("label start:\n    \"Hi\"")
        }
        assertEquals(GameEngine.RENPY, detector.detect(renpyDir))

        val apkDir = tempFolder.newFolder("apk_unpacked").apply {
            File(this, "AndroidManifest.xml").writeText("<manifest/>")
        }
        assertEquals(GameEngine.ANDROID_APK, detector.detect(apkDir))

        val genericDir = tempFolder.newFolder("generic_game").apply {
            File(this, "config.json").writeText("{\"hp\": 100}")
        }
        assertEquals(GameEngine.GENERIC_SCRIPT, detector.detect(genericDir))
    }

    @Test
    fun masksAndRestoresRpgMakerWolfAndPrintfControlCodes() {
        val original = """\C[1]\N[1]\C[0] has \V[12] HP, \cself[5] gold, %1${'$'}s and {0}!\n"""
        val masked = ControlCodeProtector.mask(original)

        assertTrue(masked.maskedText.contains("[[CTRL_0]]"))
        assertTrue(!masked.maskedText.contains("""\N[1]"""))
        assertTrue(!masked.maskedText.contains("""\cself[5]"""))

        val simulatedTranslation = masked.maskedText.replace("has", "có").replace("HP,", "máu,")
        val restored = ControlCodeProtector.unmask(simulatedTranslation, masked.placeholders)

        assertEquals("""\C[1]\N[1]\C[0] có \V[12] máu, \cself[5] gold, %1${'$'}s and {0}!\n""", restored)
        assertTrue(ControlCodeProtector.validatePreservation(original, restored).isEmpty())
    }

    @Test
    fun detectsMissingControlCodesInCorruptedTranslation() {
        val original = """\C[1]\N[1]\C[0] dealt \V[4] damage!"""
        val broken = """\C[1]Hero dealt damage!"""
        val missing = ControlCodeProtector.validatePreservation(original, broken)
        assertEquals(listOf("""\N[1]""", """\C[0]""", """\V[4]"""), missing)
    }

    @Test
    fun masksAndRestoresPositionalPercentNamedBracesAndInlineTags() {
        val original = """%1は<color=#ff0000>%2</color>のダメージを受けた！<br>残りHP: {player_hp} (100%)"""
        val masked = ControlCodeProtector.mask(original)

        assertTrue(!masked.maskedText.contains("%1"))
        assertTrue(!masked.maskedText.contains("%2"))
        assertTrue(!masked.maskedText.contains("<color=#ff0000>"))
        assertTrue(!masked.maskedText.contains("</color>"))
        assertTrue(!masked.maskedText.contains("<br>"))
        assertTrue(!masked.maskedText.contains("{player_hp}"))
        assertTrue(masked.maskedText.contains("(100%)"))

        val translated = masked.maskedText.replace("のダメージを受けた！", " sát thương!").replace("残りHP:", "HP còn:")
        val restored = ControlCodeProtector.unmask(translated, masked.placeholders)
        assertEquals(
            """%1は<color=#ff0000>%2</color> sát thương!<br>HP còn: {player_hp} (100%)""",
            restored
        )
        assertTrue(ControlCodeProtector.validatePreservation(original, restored).isEmpty())
    }
}
