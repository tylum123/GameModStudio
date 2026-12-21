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
        val translatedRepIds = HashSet<String>(representatives.size)
        val repById = representatives.associateBy { it.id }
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

        suspend fun runBatchTasks(
            batchTasks: List<BatchTask>,
            sem: Semaphore,
            rejectUntranslatedEnglishEcho: Boolean,
            totalBatchesDisplay: Int
        ) {
            coroutineScope {
                batchTasks.map { task ->
                    async {
                        sem.withPermit {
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
                                val acceptedRepIds = mutableListOf<String>()
                                for ((repId, translatedText) in repMap) {
                                    if (translatedText.isBlank()) continue
                                    val origEntry = repById[repId]
                                    if (rejectUntranslatedEnglishEcho &&
                                        origEntry != null &&
                                        isLikelyUntranslatedEnglishEcho(origEntry, translatedText, targetLanguage)
                                    ) {
                                        continue
                                    }
                                    acceptedRepIds += repId
                                    val targetIds = duplicatesByRepId[repId] ?: listOf(repId)
                                    for (targetId in targetIds) {
                                        expanded[targetId] = translatedText
                                    }
                                }
                                stateMutex.withLock {
                                    val newlyAccepted = acceptedRepIds.filter { translatedRepIds.add(it) }
                                    val newExpanded = if (newlyAccepted.size == acceptedRepIds.size) {
                                        expanded
                                    } else {
                                        val keepIds = newlyAccepted.flatMap { duplicatesByRepId[it] ?: listOf(it) }.toSet()
                                        expanded.filterKeys { it in keepIds }
                                    }
                                    if (newExpanded.isNotEmpty()) {
                                        onBatchTranslated(newExpanded)
                                    }
                                    translatedCount += newExpanded.size
                                    completedBatches++
                                    onProgress(
                                        AutoTranslateProgress(
                                            totalEligible = totalEligible,
                                            translatedEntries = translatedCount,
                                            completedBatches = completedBatches.coerceAtMost(totalBatchesDisplay),
                                            totalBatches = totalBatchesDisplay,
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
                                            completedBatches = completedBatches.coerceAtMost(totalBatchesDisplay),
                                            totalBatches = totalBatchesDisplay,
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
        }

        // Pass 1: Parallel full-game translation
        runBatchTasks(
            batchTasks = tasks,
            sem = semaphore,
            rejectUntranslatedEnglishEcho = true,
            totalBatchesDisplay = tasks.size
        )

        // Pass 2: Automatic cleanup retry pass for any dropped IDs, failed batches, or echoed English UI lines
        val missedReps = representatives.filter { it.id !in translatedRepIds }
        if (missedReps.isNotEmpty()) {
            val retryBatchSize = minOf(safeBatchSize, 12)
            val retryTasks = missedReps.groupBy { it.sourceFile }.flatMap { (sf, list) ->
                list.chunked(retryBatchSize).map { chunk ->
                    BatchTask(sourceFile = sf, representatives = chunk, previousContext = emptyList())
                }
            }
            val retrySem = Semaphore(minOf(concurrency.coerceIn(1, 5), 2))
            val combinedTotal = tasks.size + retryTasks.size
            // Reset failedBatches counter if cleanup succeeds cleanly
            val failedBeforeRetry = failedBatches
            failedBatches = 0
            runBatchTasks(
                batchTasks = retryTasks,
                sem = retrySem,
                rejectUntranslatedEnglishEcho = false,
                totalBatchesDisplay = combinedTotal
            )
            if (missedReps.all { it.id in translatedRepIds }) {
                failedBatches = 0
                lastError = null
            } else if (failedBatches == 0 && failedBeforeRetry > 0) {
                failedBatches = failedBeforeRetry
            }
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

    private fun isLikelyUntranslatedEnglishEcho(
        entry: TranslationEntry,
        translated: String,
        targetLanguage: String
    ): Boolean {
        val targetLower = targetLanguage.lowercase()
        if (!targetLower.contains("viet") && !targetLower.contains("việt") && targetLower != "vi") {
            return false
        }
        val orig = entry.originalText.trim()
        val trans = translated.trim()
        if (!orig.equals(trans, ignoreCase = true)) return false
        val sp = entry.speaker.orEmpty().lowercase()
        if (sp.contains("charaname") || sp.contains("app_name") || sp.contains("nationflag")) return false
        val hasAsciiLetters = orig.any { it in 'A'..'Z' || it in 'a'..'z' }
        if (!hasAsciiLetters) return false
        // Multi-word English sentence echoed back identically OR known English UI label echoed back
        val hasSpace = orig.contains(' ')
        if (hasSpace && orig.length >= 6) return true
        return orig.lowercase() in commonEnglishUiLabels
    }

    private companion object {
        val commonEnglishUiLabels = setOf(
            "option", "options", "data", "information", "back", "quit", "exit", "shop", "store",
            "done", "status", "save", "load", "menu", "start", "continue", "gallery", "settings",
            "config", "yes", "no", "cancel", "confirm", "close", "open", "buy", "sell", "eat",
            "beg", "sleep", "bath", "work", "play", "next", "skip", "auto", "help", "title"
        )
    }
}
