package com.gamemodstudio.feature.translator

import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.TranslationEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class AutoTranslateProgress(
    val totalEligible: Int,
    val translatedEntries: Int,
    val completedBatches: Int,
    val totalBatches: Int,
    val skippedTechnical: Int,
    val skippedNonCjk: Int,
    val failedBatches: Int,
    val currentFile: String
)

data class AutoTranslateSummary(
    val totalInputUntranslated: Int,
    val translatedEntries: Int,
    val skippedTechnical: Int,
    val skippedNonCjk: Int,
    val duplicatesReused: Int,
    val failedBatches: Int,
    val lastError: String? = null
)

/**
 * Full-game automatic translation orchestrator:
 * 1. Filters out system variables, asset paths, script code, and (optionally) non-CJK text.
 * 2. Deduplicates identical `(originalText, speaker)` pairs so repeated lines are only billed once.
 * 3. Groups chunks per `sourceFile` with sliding context for natural dialogue continuity.
 * 4. Runs bounded parallel batches on `Dispatchers.IO` and checkpoints every completed batch to DB.
 */
class AutoGameTranslationOrchestrator(
    private val translator: BatchTranslationService
) {

    private data class BatchTask(
        val sourceFile: String,
        val representatives: List<TranslationEntry>,
        val previousContext: List<String>
    )

    suspend fun translateAll(
        entries: List<TranslationEntry>,
        targetLanguage: String,
        glossary: List<GlossaryTerm>,
        filterOptions: TranslationFilterOptions = TranslationFilterOptions(),
        batchSize: Int = 30,
        concurrency: Int = 3,
        onBatchTranslated: suspend (Map<String, String>) -> Unit,
        onProgress: (AutoTranslateProgress) -> Unit = {}
    ): AutoTranslateSummary = withContext(Dispatchers.IO) {
        var skippedTech = 0
        var skippedNonCjk = 0
        val groupedByKey = LinkedHashMap<Pair<String, String>, MutableList<TranslationEntry>>()
        var totalEligible = 0

        for (entry in entries) {
            val decision = TranslatableTextFilter.evaluate(entry.originalText, filterOptions)
            if (!decision.shouldTranslate) {
                if (decision.skipReason == SkipReason.NON_CJK_TEXT) skippedNonCjk++ else skippedTech++
                continue
            }
            totalEligible++
            val key = entry.originalText to entry.speaker.orEmpty()
            groupedByKey.getOrPut(key) { mutableListOf() }.add(entry)
        }

        if (groupedByKey.isEmpty()) {
            return@withContext AutoTranslateSummary(
                totalInputUntranslated = entries.size,
                translatedEntries = 0,
                skippedTechnical = skippedTech,
                skippedNonCjk = skippedNonCjk,
                duplicatesReused = 0,
                failedBatches = 0
            )
        }

        val representatives = groupedByKey.values.map { it.first() }
        val duplicatesByRepId = groupedByKey.values.associate { group ->
            group.first().id to group.map { it.id }
        }
        val duplicatesReused = (totalEligible - representatives.size).coerceAtLeast(0)

        // Build per-file chunks so sliding context stays within the same map/script
        val safeBatchSize = batchSize.coerceIn(1, 80)
        val tasks = mutableListOf<BatchTask>()
        val byFile = representatives.groupBy { it.sourceFile }
        for ((sourceFile, fileEntries) in byFile) {
            var prevLines: List<String> = emptyList()
            for (chunk in fileEntries.chunked(safeBatchSize)) {
                tasks += BatchTask(
                    sourceFile = sourceFile,
                    representatives = chunk,
                    previousContext = prevLines
                )
                prevLines = chunk.takeLast(4).map { e ->
                    val sp = e.speaker?.takeIf { it.isNotBlank() }
                    if (sp != null) "$sp: ${e.originalText}" else e.originalText
                }
            }
        }

        val semaphore = Semaphore(concurrency.coerceIn(1, 5))
        val stateMutex = Mutex()
        var translatedCount = 0
        var completedBatches = 0
        var failedBatches = 0
        var lastError: String? = null

        onProgress(
            AutoTranslateProgress(
                totalEligible = totalEligible,
                translatedEntries = 0,
                completedBatches = 0,
                totalBatches = tasks.size,
                skippedTechnical = skippedTech,
                skippedNonCjk = skippedNonCjk,
                failedBatches = 0,
                currentFile = tasks.first().sourceFile
            )
        )

        coroutineScope {
            tasks.map { task ->
                async {
                    semaphore.withPermit {
                        ensureActive()
                        val batchResult = runCatching {
                            translator.translateBatchWithContext(
                                entries = task.representatives,
                                targetLanguage = targetLanguage,
                                glossary = glossary,
                                previousContext = task.previousContext
                            )
                        }

                        batchResult.onSuccess { repMap ->
                            val expanded = LinkedHashMap<String, String>()
                            for ((repId, translatedText) in repMap) {
                                val targetIds = duplicatesByRepId[repId] ?: listOf(repId)
                                for (targetId in targetIds) {
                                    expanded[targetId] = translatedText
                                }
                            }
                            stateMutex.withLock {
                                if (expanded.isNotEmpty()) {
                                    onBatchTranslated(expanded)
                                }
                                translatedCount += expanded.size
                                completedBatches++
                                onProgress(
                                    AutoTranslateProgress(
                                        totalEligible = totalEligible,
                                        translatedEntries = translatedCount,
                                        completedBatches = completedBatches,
                                        totalBatches = tasks.size,
                                        skippedTechnical = skippedTech,
                                        skippedNonCjk = skippedNonCjk,
                                        failedBatches = failedBatches,
                                        currentFile = task.sourceFile
                                    )
                                )
                            }
                        }.onFailure { err ->
                            if (err is kotlinx.coroutines.CancellationException) throw err
                            stateMutex.withLock {
                                failedBatches++
                                completedBatches++
                                lastError = err.message ?: err::class.java.simpleName
                                onProgress(
                                    AutoTranslateProgress(
                                        totalEligible = totalEligible,
                                        translatedEntries = translatedCount,
                                        completedBatches = completedBatches,
                                        totalBatches = tasks.size,
                                        skippedTechnical = skippedTech,
                                        skippedNonCjk = skippedNonCjk,
                                        failedBatches = failedBatches,
                                        currentFile = task.sourceFile
                                    )
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        }

        AutoTranslateSummary(
            totalInputUntranslated = entries.size,
            translatedEntries = translatedCount,
            skippedTechnical = skippedTech,
            skippedNonCjk = skippedNonCjk,
            duplicatesReused = duplicatesReused,
            failedBatches = failedBatches,
            lastError = lastError
        )
    }
}
