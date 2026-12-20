package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.TranslationEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatableTextFilterTest {

    @Test
    fun blocksSystemVariablesAssetPathsCodeAndControlCodeOnlyStrings() {
        val opts = TranslationFilterOptions(skipTechnicalStrings = true, cjkOnly = false)

        val shouldSkip = listOf(
            "player_hp_max",
            "STATE_IDLE",
            "isQuestUnlocked",
            "audio/bgm/battle_01.ogg",
            "Picture/chara01.png",
            "Map001.json",
            "https://example.com/patch",
            "#FF00AA",
            "550e8400-e29b-41d4-a716-446655440000",
            "\$gameVariables.setValue(1, 99)",
            """\C[1]\V[5]\C[0]""",
            "%1",
            "--- Weapons ---",
            "com.gamemodstudio.app"
        )

        for (raw in shouldSkip) {
            val decision = TranslatableTextFilter.evaluate(raw, opts)
            assertFalse("Expected technical string to be skipped: $raw", decision.shouldTranslate)
        }

        val shouldKeep = listOf(
            "Hello traveler, welcome to Aethelgard!",
            "Attack",
            """\C[1]\N[1]\C[0]、この遺跡の奥には\V[12]体の魔物がいるわ！""",
            "剑气纵横三万里",
            "안녕하세요, 용사님!"
        )
        for (raw in shouldKeep) {
            val decision = TranslatableTextFilter.evaluate(raw, opts)
            assertTrue("Expected real dialogue to be kept: $raw", decision.shouldTranslate)
        }
    }

    @Test
    fun cjkOnlyModeKeepsJapaneseChineseKoreanAndSkipsAsciiVariablesOrEnglish() {
        val opts = TranslationFilterOptions(skipTechnicalStrings = true, cjkOnly = true)

        assertTrue(TranslatableTextFilter.evaluate("こんにちは、勇者様！", opts).shouldTranslate)
        assertTrue(TranslatableTextFilter.evaluate("欢迎来到新手村", opts).shouldTranslate)
        assertTrue(TranslatableTextFilter.evaluate("마을로 돌아가시겠습니까?", opts).shouldTranslate)
        assertTrue(TranslatableTextFilter.evaluate("""\C[1]HP\C[0]が\V[2]回復した！""", opts).shouldTranslate)

        val asciiDecision = TranslatableTextFilter.evaluate("Enter Ruins", opts)
        assertFalse(asciiDecision.shouldTranslate)
        assertEquals(SkipReason.NON_CJK_TEXT, asciiDecision.skipReason)

        val varDecision = TranslatableTextFilter.evaluate("EV001", opts)
        assertFalse(varDecision.shouldTranslate)
    }

    @Test
    fun preflightReportCountsDuplicatesSkippedVariablesAndEstimatesCost() {
        val entries = listOf(
            entry("1", "こんにちは、勇者様！", "Aria"),
            entry("2", "こんにちは、勇者様！", "Aria"), // duplicate
            entry("3", "魔物が現れた！", "System"),
            entry("4", "bgm_town.ogg", "Audio"), // technical
            entry("5", "Start Game", "UI") // non-CJK
        )

        val report = TranslatableTextFilter.analyze(
            entries = entries,
            options = TranslationFilterOptions(skipTechnicalStrings = true, cjkOnly = true)
        )

        assertEquals(5, report.totalUntranslated)
        assertEquals(3, report.eligibleCount)
        assertEquals(1, report.skippedTechnicalCount)
        assertEquals(1, report.skippedNonCjkCount)
        assertEquals(2, report.uniqueStringsToSend)
        assertEquals(1, report.duplicateStringsSaved)
        assertTrue(report.estimatedInputTokens > 0)
        assertTrue(report.estimatedOutputTokens > 0)
        assertTrue(report.estimatedOffPeakUsd > 0.0)
        assertTrue(report.estimatedPeakUsd > report.estimatedOffPeakUsd)
    }

    private fun entry(id: String, text: String, speaker: String? = null) = TranslationEntry(
        id = id,
        projectId = "p1",
        sourceFile = "Map001.json",
        jsonOrBinaryPath = "Map001.json::[$id]",
        speaker = speaker,
        originalText = text
    )
}
