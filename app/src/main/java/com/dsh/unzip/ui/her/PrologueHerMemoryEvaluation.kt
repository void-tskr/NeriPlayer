package com.dsh.unzip.ui.her

internal enum class HerMemoryEvalEngine { LEGACY_1_5, GOVERNED_1_6 }

internal data class HerMemoryEvalCase(
    val id: String,
    val query: String,
    /** Expected long-term Memory IDs only (candidate definition: top-5 Memory results). */
    val expectedMemoryIds: Set<String> = emptySet(),
    /** Expected Event IDs only (candidate definition: top-3 Event results). */
    val expectedEventIds: Set<String> = emptySet(),
    val expectedOccurredAt: Long? = null,
    val expectedTemporalMemoryId: String? = null,
    /** Conflict case: expected winner(s) must appear without disputed/conflicting leakage. */
    val isConflictCase: Boolean = false
)

internal data class HerMemoryEvalReport(
    val engine: HerMemoryEvalEngine,
    val caseCount: Int,
    /** Memory-only Recall@5 over cases with non-empty expectedMemoryIds. */
    @Deprecated("Use memoryRecallAt5") val recallAt5: Double,
    /** Memory-only Precision@5 over cases with non-empty expectedMemoryIds. */
    @Deprecated("Use memoryPrecisionAt5") val precisionAt5: Double,
    /** Fact hit rate over only memory-answerable cases (no-answer cases excluded). */
    val factHitRate: Double,
    val temporalAccuracy: Double,
    val duplicateRate: Double,
    val errorRecallRate: Double,
    val averageResultCount: Double,
    val averageLatencyMicros: Double,
    val memoryRecallAt5: Double = 0.0,
    val eventRecallAt3: Double = 0.0,
    val memoryPrecisionAt5: Double = 0.0,
    val eventPrecisionAt3: Double = 0.0,
    val answerableCaseCount: Int = 0,
    val noAnswerCaseCount: Int = 0,
    val correctRecallCaseCount: Int = 0,
    val errorRecallCaseCount: Int = 0,
    val noAnswerCorrectRate: Double = 0.0,
    val conflictCaseCount: Int = 0,
    val conflictAccuracy: Double = 0.0,
    val factCaseCount: Int = 0
)

/**
 * Fixed-corpus evaluation harness. LEGACY_1_5 reproduces the old unthresholded
 * recall scoring for baseline comparison; GOVERNED_1_6 uses the production engine.
 * Candidate definitions are never mixed: Memory is evaluated over top-5 Memory
 * results, Event over top-3 Event results; no-answer cases use expected sets empty
 * and are reported separately instead of being counted as fact hits.
 */
internal object PrologueHerMemoryEvaluation {
    private fun legacyRecall(
        state: HerState,
        access: HerAccessContext,
        query: String,
        now: Long
    ): HerRecall {
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return HerRecall()
        val cache = PrologueHerStores.vectorCacheOrEmpty()
        val model = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val queryVector: List<Float>? = null
        val vectorOk = queryVector != null && queryVector.isNotEmpty() &&
            cache.embeddingModel == model
        val memories = state.readableMemories(access)
            .filter { it.content.isNotBlank() && it.supersededBy.isNullOrBlank() && it.revokedAt == null }
            .map { memory ->
                val keyword = PrologueHerRetrieval.keywordScore(query, memory.content)
                val ageDays = ((now - (memory.occurredAt ?: memory.updatedAt)) / 86_400_000.0).coerceAtLeast(0.0)
                val recency = 1.0 / (1.0 + ageDays / 30.0)
                memory to (keyword * 1.5f + memory.importance * 0.12f +
                    (if (memory.userConfirmed) 0.4f else 0f) + memory.confidence * 0.2f + recency * 0.15f).toFloat()
            }
            .sortedByDescending { it.second }.map { it.first }.take(6)
        val events = state.readableEvents(access)
            .filter { it.summary.isNotBlank() }
            .map { event ->
                val keyword = PrologueHerRetrieval.keywordScore(query, event.summary)
                val eventAt = event.occurredAt ?: event.extractedAt ?: event.updatedAt
                val ageDays = ((now - eventAt) / 86_400_000.0).coerceAtLeast(0.0)
                val recency = 1.0 / (1.0 + ageDays / 30.0)
                event to (keyword * 1.4f + event.importance * 0.12f + recency * 0.25f).toFloat()
            }
            .sortedByDescending { it.second }.map { it.first }.take(3)
        return HerRecall(memories, events)
    }

    suspend fun evaluate(
        state: HerState,
        access: HerAccessContext,
        cases: List<HerMemoryEvalCase>,
        engine: HerMemoryEvalEngine,
        now: Long = System.currentTimeMillis()
    ): HerMemoryEvalReport {
        if (cases.isEmpty()) {
            return HerMemoryEvalReport(engine, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        var memoryRecallSum = 0.0
        var memoryPrecisionSum = 0.0
        var memoryCases = 0
        var eventRecallSum = 0.0
        var eventPrecisionSum = 0.0
        var eventCases = 0
        var factHits = 0
        var temporalCases = 0
        var temporalHits = 0
        var duplicates = 0
        var totalResults = 0
        var errors = 0
        var latency = 0L
        var answerableCases = 0
        var noAnswerCases = 0
        var noAnswerCorrect = 0
        var correctRecallCases = 0
        var errorRecallCases = 0
        var conflictCases = 0
        var conflictHits = 0
        for (case in cases) {
            val started = System.nanoTime()
            val result = when (engine) {
                HerMemoryEvalEngine.LEGACY_1_5 -> legacyRecall(state, access, case.query, now)
                HerMemoryEvalEngine.GOVERNED_1_6 -> PrologueHerRetrieval.recall(state, access, case.query, null, now)
            }
            latency += (System.nanoTime() - started) / 1_000L
            val memoryResults = result.memories.take(5)
            val eventResults = result.events.take(3)
            val memoryIds = memoryResults.map { it.id }
            val eventIds = eventResults.map { it.id }
            val returned = memoryIds + eventIds
            val expected = case.expectedMemoryIds + case.expectedEventIds
            val falseReturns = returned.filter { it !in expected }
            totalResults += returned.size
            errors += falseReturns.size
            duplicates += returned.groupingBy { it }.eachCount().values.count { it > 1 }

            val hasExpected = expected.isNotEmpty()
            if (case.expectedMemoryIds.isNotEmpty()) {
                memoryCases++
                val memoryHits = memoryIds.count { it in case.expectedMemoryIds }
                memoryRecallSum += memoryHits.toDouble() / case.expectedMemoryIds.size
                memoryPrecisionSum += memoryHits.toDouble() / memoryIds.size.coerceAtLeast(1)
                if (memoryHits > 0) factHits++
            }
            if (case.expectedEventIds.isNotEmpty()) {
                eventCases++
                val eventHits = eventIds.count { it in case.expectedEventIds }
                eventRecallSum += eventHits.toDouble() / case.expectedEventIds.size
                eventPrecisionSum += eventHits.toDouble() / eventIds.size.coerceAtLeast(1)
            }
            if (hasExpected) {
                answerableCases++
                val expectedHits = returned.count { it in expected }
                if (expectedHits > 0 && falseReturns.isEmpty()) correctRecallCases++
                if (falseReturns.isNotEmpty()) errorRecallCases++
            } else {
                noAnswerCases++
                if (returned.isEmpty()) noAnswerCorrect++
                if (returned.isNotEmpty()) errorRecallCases++
            }
            if (case.expectedTemporalMemoryId != null) {
                temporalCases++
                val target = memoryResults.firstOrNull { it.id == case.expectedTemporalMemoryId }
                if (target != null && target.occurredAt == case.expectedOccurredAt) temporalHits++
            }
            if (case.isConflictCase) {
                conflictCases++
                if (case.expectedMemoryIds.isNotEmpty() &&
                    memoryIds.toSet() == case.expectedMemoryIds &&
                    eventIds.isEmpty()
                ) conflictHits++
            }
        }
        val memoryRecall = memoryRecallSum / memoryCases.coerceAtLeast(1)
        val memoryPrecision = memoryPrecisionSum / memoryCases.coerceAtLeast(1)
        val eventRecall = eventRecallSum / eventCases.coerceAtLeast(1)
        val eventPrecision = eventPrecisionSum / eventCases.coerceAtLeast(1)
        return HerMemoryEvalReport(
            engine = engine,
            caseCount = cases.size,
            recallAt5 = memoryRecall,
            precisionAt5 = memoryPrecision,
            factHitRate = factHits.toDouble() / memoryCases.coerceAtLeast(1),
            temporalAccuracy = if (temporalCases == 0) 1.0 else temporalHits.toDouble() / temporalCases,
            duplicateRate = duplicates.toDouble() / totalResults.coerceAtLeast(1),
            errorRecallRate = errors.toDouble() / totalResults.coerceAtLeast(1),
            averageResultCount = totalResults.toDouble() / cases.size,
            averageLatencyMicros = latency.toDouble() / cases.size,
            memoryRecallAt5 = memoryRecall,
            eventRecallAt3 = eventRecall,
            memoryPrecisionAt5 = memoryPrecision,
            eventPrecisionAt3 = eventPrecision,
            answerableCaseCount = answerableCases,
            noAnswerCaseCount = noAnswerCases,
            correctRecallCaseCount = correctRecallCases,
            errorRecallCaseCount = errorRecallCases,
            noAnswerCorrectRate = if (noAnswerCases == 0) 1.0 else noAnswerCorrect.toDouble() / noAnswerCases,
            conflictCaseCount = conflictCases,
            conflictAccuracy = if (conflictCases == 0) 1.0 else conflictHits.toDouble() / conflictCases,
            factCaseCount = memoryCases
        )
    }
}
