package com.dsh.unzip.ui.her

internal object PrologueHerVectorBackfill {
    internal fun retainOnly(
        state: HerState,
        current: HerVectorCache,
        model: String = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
    ): HerVectorCache {
        val base = if (current.schemaVersion != HER_VECTOR_SCHEMA_VERSION || current.embeddingModel != model) {
            HerVectorCache(embeddingModel = model)
        } else current
        val memoryById = state.memories.associateBy { it.id }
        val eventById = state.events.associateBy { it.id }
        val policy = PrologueHerSamplePolicy()
        val samples = state.dialogueSamples.filter { policy.isEligibleForVectorBuild(state, it) }.associateBy { it.id }
        val entries = base.entries.filter { entry ->
            when (entry.targetType) {
                "memory" -> {
                    val memory = memoryById[entry.id] ?: return@filter false
                    memory.isRetrievableMemory() &&
                        entry.cacheVersion == HER_VECTOR_CACHE_VERSION &&
                        entry.contentHash == PrologueHerVector.memoryHash(memory) &&
                        entry.scopeId == memory.scopeId &&
                        entry.characterInstanceId == state.characterInstanceId
                }
                "event" -> {
                    val event = eventById[entry.id] ?: return@filter false
                    event.isRetrievableEvent() &&
                        entry.cacheVersion == HER_VECTOR_CACHE_VERSION &&
                        entry.contentHash == PrologueHerVector.eventHash(event) &&
                        entry.scopeId == event.scopeId &&
                        entry.characterInstanceId == state.characterInstanceId
                }
                "sample" -> {
                    val sample = samples[entry.id] ?: return@filter false
                    val hash = PrologueHerVector.sampleHash(sample)
                    entry.cacheVersion == HER_VECTOR_CACHE_VERSION &&
                        entry.contentHash == hash &&
                        entry.policyHash == hash &&
                        entry.scopeId == sample.scopeId &&
                        entry.characterInstanceId == sample.characterInstanceId
                }
                else -> false
            }
        }
        return if (entries == base.entries) base else base.copy(entries = entries)
    }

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
        val activeMemories = state.memories.filter {
            it.content.isNotBlank() && it.isRetrievableMemory()
        }
        val activeEvents = state.events.filter {
            it.summary.isNotBlank() && it.isRetrievableEvent()
        }
        val activeMemoryById = activeMemories.associateBy { it.id }
        val activeEventById = activeEvents.associateBy { it.id }
        val base = if (current.schemaVersion != HER_VECTOR_SCHEMA_VERSION || current.embeddingModel != model) {
            HerVectorCache(embeddingModel = model)
        } else current
        val baseEntries = base.entries.filter { entry ->
            entry.cacheVersion == HER_VECTOR_CACHE_VERSION &&
                entry.vector.isNotEmpty() &&
                entry.targetType in setOf("memory", "event", "sample") &&
                when (entry.targetType) {
                    "memory" -> {
                        val memory = activeMemoryById[entry.id]
                        memory != null && entry.scopeId == memory.scopeId &&
                            entry.characterInstanceId == state.characterInstanceId &&
                            entry.contentHash == PrologueHerVector.memoryHash(memory)
                    }
                    "event" -> {
                        val event = activeEventById[entry.id]
                        event != null && entry.scopeId == event.scopeId &&
                            entry.characterInstanceId == state.characterInstanceId &&
                            entry.contentHash == PrologueHerVector.eventHash(event)
                    }
                    else -> {
                        val sample = eligibleSamples.firstOrNull { it.id == entry.id }
                        sample != null && entry.scopeId == sample.scopeId &&
                            entry.characterInstanceId == sample.characterInstanceId
                    }
                }
        }.toMutableList()
        val missing = ArrayList<Missing>()
        activeMemories.forEach { memory ->
            val hash = PrologueHerVector.memoryHash(memory)
            if (PrologueHerVector.vectorFor(base, "memory", memory.id, hash) == null) {
                missing += Missing("memory", memory.id, hash, memory.content, memory.scopeId)
            }
        }
        activeEvents.forEach { event ->
            val hash = PrologueHerVector.eventHash(event)
            if (PrologueHerVector.vectorFor(base, "event", event.id, hash) == null) {
                missing += Missing("event", event.id, hash, event.summary, event.scopeId)
            }
        }
        eligibleSamples.forEach { sample ->
            val hash = PrologueHerVector.sampleHash(sample)
            if (PrologueHerVector.vectorFor(base, "sample", sample.id, hash, hash) == null) {
                missing += Missing("sample", sample.id, hash, sample.userText + "\n" + sample.herText, sample.scopeId)
            }
        }
        if (missing.isEmpty()) {
            return@runCatching base.copy(entries = baseEntries)
        }
        var expectedDimension = base.dimension
        missing.chunked(32).forEach { batch ->
            val vectors = embedBatch(batch.map { it.text }) ?: error("embedding failed")
            if (vectors.size != batch.size) error("embedding result count mismatch")
            val dimension = vectors.firstOrNull()?.size ?: 0
            if (dimension <= 0 || vectors.any { it.size != dimension }) error("embedding dimension mismatch")
            if (expectedDimension == 0) expectedDimension = dimension
            if (dimension != expectedDimension) error("embedding dimension changed between batches")
            batch.forEachIndexed { index, item ->
                baseEntries.removeAll { it.targetType == item.type && it.id == item.id }
                baseEntries += HerVectorEntry(
                    id = item.id,
                    targetType = item.type,
                    contentHash = item.hash,
                    generatedAt = System.currentTimeMillis(),
                    cacheVersion = HER_VECTOR_CACHE_VERSION,
                    vector = vectors[index],
                    scopeId = item.scopeId,
                    characterInstanceId = state.characterInstanceId,
                    policyHash = if (item.type == "sample") item.hash else ""
                )
            }
        }
        base.copy(embeddingModel = model, dimension = expectedDimension, entries = baseEntries)
    }
}

private data class Missing(
    val type: String,
    val id: String,
    val hash: String,
    val text: String,
    val scopeId: String
)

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
