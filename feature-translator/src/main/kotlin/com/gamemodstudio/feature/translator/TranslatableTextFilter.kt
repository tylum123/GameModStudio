package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.parser.ControlCodeProtector

data class TranslationFilterOptions(
    val skipTechnicalStrings: Boolean = true,
    val cjkOnly: Boolean = true
)

enum class SkipReason {
    BLANK_OR_SYMBOLS,
    CONTROL_CODES_ONLY,
    ASSET_PATH_OR_FILENAME,
    URL_OR_COLOR_OR_UUID,
    SYSTEM_IDENTIFIER_OR_CODE,
    NON_CJK_TEXT
}

data class FilterDecision(
    val shouldTranslate: Boolean,
    val skipReason: SkipReason? = null
)

data class AutoTranslatePreflightReport(
    val totalUntranslated: Int,
    val eligibleCount: Int,
    val skippedTechnicalCount: Int,
    val skippedNonCjkCount: Int,
    val uniqueStringsToSend: Int,
    val duplicateStringsSaved: Int,
    val estimatedInputTokens: Int,
    val estimatedOutputTokens: Int,
    val estimatedOffPeakUsd: Double,
    val estimatedPeakUsd: Double
)

/**
 * Prevents system variables, asset paths, script calls, and non-CJK technical keys
 * from being sent to AI translation APIs — protecting game stability and saving API cost.
 */
object TranslatableTextFilter {

    private val placeholderRegex = Regex("""\[\[CTRL_\d+\]\]""")
    private val assetExtensionRegex = Regex(
        """^.+\.(png|jpe?g|webp|gif|bmp|ogg|wav|mp3|m4a|mp4|webm|json|js|ts|lua|xml|csv|ini|cfg|ya?ml|ttf|otf|woff2?|dat|mps|wolf|rpyc?|rpgsave|rmmzsave|assets|unity3d|so|dex|dll|exe|txt|html?|css|svg|fnt|atlas|skel)$""",
        RegexOption.IGNORE_CASE
    )
    private val asciiPathRegex = Regex("""^[A-Za-z0-9_.-]+(?:[/\\][A-Za-z0-9_.-]+)+$""")
    private val urlRegex = Regex("""^(?:https?://|www\.|mailto:).+$""", RegexOption.IGNORE_CASE)
    private val hexColorRegex = Regex("""^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$""")
    private val uuidRegex = Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""")
    private val separatorBannerRegex = Regex("""^[\s=\-*_~#+<>|]{2,}.*?[\s=\-*_~#+<>|]{2,}$""")
    private val systemIdentifierRegex = Regex("""^(?:\${'$'}?[A-Za-z_][A-Za-z0-9]*(?:[_.:-][A-Za-z0-9]+)+|(?:EV|Map|Actor|Switch|Var|Item|Skill|Weapon|Armor|Enemy|State)\d+)$""")
    private val camelCaseIdentifierRegex = Regex("""^[a-z][a-z0-9]*[A-Z][A-Za-z0-9]*$""")
    private val codeSnippetRegex = Regex(
        """(?:\${'$'}game[A-Za-z]+|^\s*(?:this\.|if\s*\(|for\s*\(|while\s*\(|function\b|return\b|const\b|let\b|var\b|import\b|export\b)|===|!==|=>|\)\s*;)"""
    )

    // DeepSeek-V4-Flash pricing per 1M tokens (USD)
    private const val OFF_PEAK_INPUT_PER_M = 0.15
    private const val OFF_PEAK_OUTPUT_PER_M = 0.60
    private const val PEAK_INPUT_PER_M = 0.30
    private const val PEAK_OUTPUT_PER_M = 1.20

    fun containsCjk(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            val isHiragana = code in 0x3040..0x309F
            val isKatakana = code in 0x30A0..0x30FF || code in 0xFF65..0xFF9F
            val isHan = code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
            val isHangul = code in 0xAC00..0xD7AF || code in 0x1100..0x11FF || code in 0x3130..0x318F
            if (isHiragana || isKatakana || isHan || isHangul) return true
        }
        return false
    }

    fun evaluate(rawText: String, options: TranslationFilterOptions = TranslationFilterOptions()): FilterDecision {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || !trimmed.any { it.isLetter() }) {
            return FilterDecision(false, SkipReason.BLANK_OR_SYMBOLS)
        }

        val masked = ControlCodeProtector.mask(trimmed).maskedText
        val strippedOfControls = placeholderRegex.replace(masked, "").trim()
        if (strippedOfControls.isEmpty() || !strippedOfControls.any { it.isLetter() }) {
            return FilterDecision(false, SkipReason.CONTROL_CODES_ONLY)
        }

        if (options.skipTechnicalStrings) {
            if (urlRegex.matches(trimmed) || hexColorRegex.matches(trimmed) || uuidRegex.matches(trimmed)) {
                return FilterDecision(false, SkipReason.URL_OR_COLOR_OR_UUID)
            }
            if (assetExtensionRegex.matches(trimmed) || asciiPathRegex.matches(trimmed)) {
                return FilterDecision(false, SkipReason.ASSET_PATH_OR_FILENAME)
            }
            if (separatorBannerRegex.matches(trimmed)) {
                return FilterDecision(false, SkipReason.SYSTEM_IDENTIFIER_OR_CODE)
            }
            if (codeSnippetRegex.containsMatchIn(trimmed)) {
                return FilterDecision(false, SkipReason.SYSTEM_IDENTIFIER_OR_CODE)
            }
            if (!trimmed.contains(' ') && !trimmed.contains('\n')) {
                if (systemIdentifierRegex.matches(trimmed) || camelCaseIdentifierRegex.matches(trimmed)) {
                    return FilterDecision(false, SkipReason.SYSTEM_IDENTIFIER_OR_CODE)
                }
            }
        }

        if (options.cjkOnly && !containsCjk(strippedOfControls)) {
            return FilterDecision(false, SkipReason.NON_CJK_TEXT)
        }

        return FilterDecision(true, null)
    }

    fun analyze(
        entries: List<TranslationEntry>,
        options: TranslationFilterOptions = TranslationFilterOptions()
    ): AutoTranslatePreflightReport {
        var eligible = 0
        var skippedTech = 0
        var skippedNonCjk = 0
        val uniqueMap = LinkedHashMap<Pair<String, String>, TranslationEntry>()

        for (entry in entries) {
            val decision = evaluate(entry.originalText, options)
            if (!decision.shouldTranslate) {
                if (decision.skipReason == SkipReason.NON_CJK_TEXT) {
                    skippedNonCjk++
                } else {
                    skippedTech++
                }
                continue
            }
            eligible++
            val dedupKey = entry.originalText to entry.speaker.orEmpty()
            uniqueMap.putIfAbsent(dedupKey, entry)
        }

        val uniqueCount = uniqueMap.size
        val duplicatesSaved = (eligible - uniqueCount).coerceAtLeast(0)

        var inputTokens = 0
        var outputTokens = 0
        for (entry in uniqueMap.values) {
            val charLen = entry.originalText.length.coerceAtLeast(1)
            // CJK averages ~1.1 tokens/char + ~14 JSON wrapper tokens; Vietnamese output ~1.4x input text tokens
            val textTokens = (charLen * 1.15).toInt().coerceAtLeast(4)
            inputTokens += textTokens + 14
            outputTokens += (textTokens * 1.35).toInt() + 12
        }

        val offPeakUsd = (inputTokens / 1_000_000.0) * OFF_PEAK_INPUT_PER_M +
            (outputTokens / 1_000_000.0) * OFF_PEAK_OUTPUT_PER_M
        val peakUsd = (inputTokens / 1_000_000.0) * PEAK_INPUT_PER_M +
            (outputTokens / 1_000_000.0) * PEAK_OUTPUT_PER_M

        return AutoTranslatePreflightReport(
            totalUntranslated = entries.size,
            eligibleCount = eligible,
            skippedTechnicalCount = skippedTech,
            skippedNonCjkCount = skippedNonCjk,
            uniqueStringsToSend = uniqueCount,
            duplicateStringsSaved = duplicatesSaved,
            estimatedInputTokens = inputTokens,
            estimatedOutputTokens = outputTokens,
            estimatedOffPeakUsd = offPeakUsd,
            estimatedPeakUsd = peakUsd
        )
    }
}
