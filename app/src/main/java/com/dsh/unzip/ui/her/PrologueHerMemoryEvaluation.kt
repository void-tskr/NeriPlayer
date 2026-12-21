package com.dsh.unzip.ui.her

internal enum class HerMemoryEvalEngine { LEGACY_1_5, GOVERNED_1_6 }

internal data class HerMemoryEvalCase(
    val id: String,
    val query: String,
    val expectedMemoryIds: Set<String> = emptySet(),
    val expectedEventIds: Set<String> = emptySet(),
    val expectedOccurredAt: Long? = null,
    val expectedTemporalMemoryId: String? = null
)

internal data class HerMemoryEvalReport(
    val engine: HerMemoryEvalEngine,
    val caseCount: Int,
    val recallAt5: Double,
    val precisionAt5: Double,
    val factHitRate: Double,
    val temporalAccuracy: Double,
    val duplicateRate: Double,
    val errorRecallRate: Double,
    val averageResultCount: Double,
    val averageLatencyMicros: Double
)

/**
 * Fixed-corpus evaluation harness. LEGACY_1_5 reproduces the old unthresholded
 * recall scoring for baseline comparison; GOVERNED_1_6 uses the production engine.
 */
internal object PrologueHerMemoryEvaluation {
    private fun legacyRecall(
        state: HerState,
        access: HerAccessContext,
        query: String,
        now: Long
    ): HerRecall {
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
        var recallSum = 0.0
        var precisionSum = 0.0
        var factHits = 0
        var temporalCases = 0
        var temporalHits = 0
        var duplicates = 0
        var totalResults = 0
        var errors = 0
        var latency = 0L
        for (case in cases) {
            val started = System.nanoTime()
            val result = when (engine) {
                HerMemoryEvalEngine.LEGACY_1_5 -> legacyRecall(state, access, case.query, now)
                HerMemoryEvalEngine.GOVERNED_1_6 -> PrologueHerRetrieval.recall(state, access, case.query, null, now)
            }
            latency += (System.nanoTime() - started) / 1_000L
            val top = result.memories.take(5)
            val expected = case.expectedMemoryIds + case.expectedEventIds
            val returned = top.map { it.id } + result.events.take(3).map { it.id }
            totalResults += returned.size
            val hits = returned.count { it in expected }
            if (expected.isNotEmpty()) {
                recallSum += hits.toDouble() / expected.size
                precisionSum += hits.toDouble() / returned.size.coerceAtLeast(1)
            }
            if (case.expectedMemoryIds.any { it in returned } || case.expectedMemoryIds.isEmpty()) factHits++
            if (case.expectedTemporalMemoryId != null) {
                temporalCases++
                val target = result.memories.firstOrNull { it.id == case.expectedTemporalMemoryId }
                if (target != null && target.occurredAt == case.expectedOccurredAt) temporalHits++
            }
            duplicates += returned.groupingBy { it }.eachCount().values.count { it > 1 }
            errors += if (expected.isEmpty()) returned.size else returned.count { it !in expected }
        }
        return HerMemoryEvalReport(
            engine = engine,
            caseCount = cases.size,
            recallAt5 = recallSum / cases.count { it.expectedMemoryIds.isNotEmpty() || it.expectedEventIds.isNotEmpty() }.coerceAtLeast(1),
            precisionAt5 = precisionSum / cases.count { it.expectedMemoryIds.isNotEmpty() || it.expectedEventIds.isNotEmpty() }.coerceAtLeast(1),
            factHitRate = factHits.toDouble() / cases.size,
            temporalAccuracy = if (temporalCases == 0) 1.0 else temporalHits.toDouble() / temporalCases,
            duplicateRate = duplicates.toDouble() / totalResults.coerceAtLeast(1),
            errorRecallRate = errors.toDouble() / totalResults.coerceAtLeast(1),
            averageResultCount = totalResults.toDouble() / cases.size,
            averageLatencyMicros = latency.toDouble() / cases.size
        )
    }
}
