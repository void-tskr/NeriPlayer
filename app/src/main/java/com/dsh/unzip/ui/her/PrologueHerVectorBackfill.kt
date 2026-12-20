package com.dsh.unzip.ui.her

internal object PrologueHerVectorBackfill {
    private data class Missing(val type: String, val id: String, val hash: String, val text: String)

    suspend fun build(
        state: HerState,
        current: HerVectorCache,
        model: String,
        embedBatch: suspend (List<String>) -> List<List<Float>>?
    ): Result<HerVectorCache> = runCatching {
        val policy = PrologueHerSamplePolicy()
        val eligibleSamples = state.dialogueSamples.filter {
            policy.isEligibleForVectorBuild(state, it)
        }
        val eligibleSampleIds = eligibleSamples.mapTo(HashSet()) { it.id }
        val baseEntries = current.entries.filter {
            it.cacheVersion == HER_VECTOR_CACHE_VERSION &&
                it.vector.isNotEmpty() &&
                it.targetType in setOf("memory", "event", "sample") &&
                (it.targetType != "sample" || it.id in eligibleSampleIds)
        }.toMutableList()
        val missing = ArrayList<Missing>()
        state.memories.filter { it.content.isNotBlank() && it.supersededBy.isNullOrBlank() && it.revokedAt == null }
            .forEach { memory ->
                val hash = PrologueHerVector.memoryHash(memory)
                if (PrologueHerVector.vectorFor(current, "memory", memory.id, hash) == null) {
                    missing += Missing("memory", memory.id, hash, memory.content)
                }
            }
        state.events.filter { it.summary.isNotBlank() }.forEach { event ->
            val hash = PrologueHerVector.eventHash(event)
            if (PrologueHerVector.vectorFor(current, "event", event.id, hash) == null) {
                missing += Missing("event", event.id, hash, event.summary)
            }
        }
        eligibleSamples.forEach { sample ->
            val hash = PrologueHerVector.sampleHash(sample)
            if (PrologueHerVector.vectorFor(current, "sample", sample.id, hash, hash) == null) {
                missing += Missing("sample", sample.id, hash, sample.userText + "\n" + sample.herText)
            }
        }
        if (missing.isEmpty()) {
            return@runCatching current.copy(entries = baseEntries)
        }
        var expectedDimension = 0
        missing.chunked(32).forEach { batch ->
            val vectors = embedBatch(batch.map { it.text }) ?: error("embedding failed")
            if (vectors.size != batch.size) error("embedding result count mismatch")
            val dimension = vectors.firstOrNull()?.size ?: 0
            if (dimension <= 0 || vectors.any { it.size != dimension }) error("embedding dimension mismatch")
            if (expectedDimension == 0) expectedDimension = dimension
            if (dimension != expectedDimension) error("embedding dimension changed between batches")
            batch.forEachIndexed { index, item ->
                baseEntries.removeAll { it.targetType == item.type && it.id == item.id }
                val sample = if (item.type == "sample") {
                    state.dialogueSamples.firstOrNull { it.id == item.id }
                } else null
                baseEntries += HerVectorEntry(
                    id = item.id,
                    targetType = item.type,
                    contentHash = item.hash,
                    generatedAt = System.currentTimeMillis(),
                    cacheVersion = HER_VECTOR_CACHE_VERSION,
                    vector = vectors[index],
                    scopeId = sample?.scopeId.orEmpty(),
                    characterInstanceId = if (item.type == "sample") state.characterInstanceId else "",
                    policyHash = if (item.type == "sample") item.hash else ""
                )
            }
        }
        current.copy(entries = baseEntries)
    }
}

/**
 * Rebuilds into an independent candidate cache. The current in-memory cache is
 * never touched until the complete candidate has been validated and persisted.
 */
internal object PrologueHerVectorSwitcher {
    suspend fun rebuild(
        state: HerState,
        model: String,
        embedBatch: suspend (List<String>) -> List<List<Float>>?,
        persist: suspend (HerVectorCache) -> Boolean,
        commit: (HerVectorCache) -> Unit
    ): Result<HerVectorCache> = runCatching {
        val candidate = PrologueHerVectorBackfill.build(
            state = state,
            current = HerVectorCache(embeddingModel = model),
            model = model,
            embedBatch = embedBatch
        ).getOrThrow()
        val validated = PrologueHerVector.validate(candidate, model)
        check(validated.entries.isNotEmpty()) { "no vectors generated" }
        check(validated.entries.size == candidate.entries.size) { "candidate contains invalid entries" }
        check(validated.dimension > 0) { "invalid candidate dimension" }
        check(validated.entries.all { it.vector.size == validated.dimension }) {
            "candidate vector dimension mismatch"
        }
        check(persist(validated)) { "vector cache save failed" }
        commit(validated)
        validated
    }
}
