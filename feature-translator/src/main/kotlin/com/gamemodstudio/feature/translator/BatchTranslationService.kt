package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry

/**
 * Contract for batch AI/machine translation engines (e.g., Gemini API, DeepL, local LLM).
 * Implementations MUST mask control codes via ControlCodeProtector before sending batches.
 */
interface BatchTranslationService {
    suspend fun translateBatch(
        entries: List<TranslationEntry>,
        targetLanguage: String,
        glossary: List<GlossaryTerm>
    ): Map<String, String>

    suspend fun translateBatchWithContext(
        entries: List<TranslationEntry>,
        targetLanguage: String,
        glossary: List<GlossaryTerm>,
        previousContext: List<String> = emptyList()
    ): Map<String, String> = translateBatch(entries, targetLanguage, glossary)
}
