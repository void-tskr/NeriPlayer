package com.dsh.unzip.ui.her

/**
 * Rule-based consolidator. It only produces HerMemoryProposal candidates; the
 * Coordinator remains the sole authority that accepts/rejects them.
 */
internal object PrologueHerMemoryConsolidator {
    internal data class ConsolidationResult(
        val proposals: List<HerMemoryProposal>,
        val duplicateGroups: Int = 0,
        val conflictGroups: Int = 0,
        val observations: Int = 0,
        val expiryProposals: Int = 0
    )

    private const val MAX_PROPOSALS_PER_RUN = 100

    private fun tokens(text: String): Set<String> {
        val normalized = normalizeMemoryContentForHash(text).filterNot { it.isWhitespace() }
        if (normalized.isEmpty()) return emptySet()
        val out = HashSet<String>()
        if (normalized.length == 1) out += normalized
        for (i in 0 until normalized.length - 1) out += normalized.substring(i, i + 2)
        return out
    }

    private fun similarity(a: String, b: String): Double {
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val common = ta.count { it in tb }
        return common.toDouble() / (ta.size + tb.size - common).coerceAtLeast(1)
    }

    private fun hasNegation(text: String): Boolean {
        val normalized = normalizeMemoryContentForHash(text)
        return listOf("不", "没", "未", "不是", "不再", "从不", "never", "not ").any {
            normalized.contains(it)
        }
    }

    private fun independentKey(memory: HerMemory): String =
        memory.proposalId?.takeIf { it.isNotBlank() }
            ?: memory.sourceMessageIds.sorted().joinToString(",").takeIf { it.isNotBlank() }
            ?: "memory:${memory.id}"

    fun generate(
        state: HerState,
        scopeId: String,
        now: Long = System.currentTimeMillis()
    ): ConsolidationResult {
        if (scopeId.isBlank()) return ConsolidationResult(emptyList())
        val active = state.memories.filter {
            it.scopeId == scopeId && it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE &&
                it.revokedAt == null && it.supersededBy.isNullOrBlank()
        }.sortedBy { it.id }
        val proposals = ArrayList<HerMemoryProposal>()
        var duplicates = 0
        var conflicts = 0
        var observations = 0
        var expiries = 0

        // Exact normalized duplicates / semantic near-duplicates become MERGE proposals.
        val consumed = HashSet<String>()
        for (memory in active) {
            if (memory.id in consumed) continue
            val group = active.filter {
                it.id !in consumed && it.id != memory.id && (
                    (it.normalizedKey.isNotBlank() && it.normalizedKey == memory.normalizedKey) ||
                        similarity(it.content, memory.content) >= 0.72
                    )
            }
            if (group.size >= 1) {
                val ids = (listOf(memory) + group).map { it.id }
                consumed += ids
                duplicates++
                proposals += proposal(
                    scopeId = scopeId,
                    operation = HER_MEMORY_PROPOSAL_OP_MERGE,
                    layer = memory.layer,
                    kind = memory.kind,
                    content = memory.content,
                    sourceNature = memory.sourceNature,
                    targetMemoryId = memory.id,
                    conflictWithIds = group.map { it.id },
                    evidenceMemoryIds = ids,
                    source = mergeSources(listOf(memory) + group),
                    importance = maxOf(memory.importance, group.maxOf { it.importance }),
                    confidence = minOf(memory.confidence, group.minOf { it.confidence }),
                    baseMemoryVersion = memory.memoryVersion,
                    baseRevision = state.stateRevision,
                    now = now,
                    idempotencyKey = "merge:$scopeId:" + ids.sorted().joinToString(","),
                    createdBy = "consolidator",
                    evidenceSummary = "duplicate_or_near_duplicate=${ids.size}"
                )
            }
        }

        // Opposite statements with high lexical overlap become DISPUTE proposals.
        for (i in active.indices) {
            for (j in i + 1 until active.size) {
                val a = active[i]
                val b = active[j]
                if (a.id in consumed && b.id in consumed) continue
                if (hasNegation(a.content) == hasNegation(b.content)) continue
                if (similarity(a.content, b.content) < 0.35) continue
                conflicts++
                val key = listOf(a.id, b.id).sorted().joinToString(",")
                proposals += proposal(
                    scopeId = scopeId,
                    operation = HER_MEMORY_PROPOSAL_OP_DISPUTE,
                    layer = a.layer,
                    kind = a.kind,
                    content = a.content,
                    sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
                    targetMemoryId = a.id,
                    conflictWithIds = listOf(b.id),
                    evidenceMemoryIds = listOf(a.id, b.id),
                    source = mergeSources(listOf(a, b)),
                    importance = maxOf(a.importance, b.importance),
                    confidence = minOf(a.confidence, b.confidence),
                    baseMemoryVersion = a.memoryVersion,
                    baseRevision = state.stateRevision,
                    now = now,
                    idempotencyKey = "dispute:$scopeId:$key",
                    createdBy = "consolidator",
                    evidenceSummary = "contradictory_claims=$key"
                )
            }
        }

        // Repeated independent L1 experiences may become an L2 observation proposal.
        val l1 = active.filter { it.layer == HER_MEMORY_LAYER_L1 }
        val clustered = HashSet<String>()
        for (memory in l1) {
            if (memory.id in clustered) continue
            val group = l1.filter {
                it.id !in clustered && similarity(it.content, memory.content) >= 0.30
            }
            if (group.size < 2) continue
            val independent = group.map { independentKey(it) }.distinct()
            if (independent.size < 2) continue
            clustered += group.map { it.id }
            observations++
            val ids = group.map { it.id }.sorted()
            val summary = "观察到：以下经历反复出现（基于 ${group.size} 条独立证据）：" +
                group.sortedBy { it.id }.joinToString("；") { it.content.take(60) }
            proposals += proposal(
                scopeId = scopeId,
                operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                layer = HER_MEMORY_LAYER_L2,
                kind = "observation",
                content = summary.take(HER_MEMORY_CONTENT_MAX),
                sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
                targetMemoryId = null,
                conflictWithIds = emptyList(),
                evidenceMemoryIds = ids,
                source = mergeSources(group),
                importance = group.maxOf { it.importance },
                confidence = group.map { it.confidence }.average().toFloat().coerceIn(0f, 1f),
                baseMemoryVersion = null,
                baseRevision = state.stateRevision,
                now = now,
                idempotencyKey = "observe:$scopeId:" + ids.joinToString(","),
                createdBy = "consolidator",
                evidenceSummary = "independent_evidence=${independent.size};source_memories=$ids"
            )
        }

        // L2 with enough independent evidence may be proposed as L3 Canon (never auto).
        active.filter { it.layer == HER_MEMORY_LAYER_L2 && it.userConfirmed && it.confidence >= 0.7f }
            .forEach { memory ->
                val distinctSources = (memory.sourceMessageIds + listOfNotNull(memory.sourceMessageId))
                    .filter { it.isNotBlank() }.distinct()
                if (distinctSources.size >= 3) {
                    proposals += proposal(
                        scopeId = scopeId,
                        operation = HER_MEMORY_PROPOSAL_OP_TIER,
                        layer = HER_MEMORY_LAYER_L3,
                        kind = memory.kind,
                        content = memory.content,
                        sourceNature = memory.sourceNature,
                        targetMemoryId = memory.id,
                        conflictWithIds = emptyList(),
                        evidenceMemoryIds = listOf(memory.id),
                        source = mergeSources(listOf(memory)),
                        importance = memory.importance,
                        confidence = memory.confidence,
                        baseMemoryVersion = memory.memoryVersion,
                        baseRevision = state.stateRevision,
                        now = now,
                        idempotencyKey = "tier:$scopeId:${memory.id}:L3:${memory.memoryVersion}",
                        createdBy = "consolidator",
                        evidenceSummary = "distinct_source_messages=${distinctSources.size}"
                    )
                }
            }

        active.filter { val until = it.validUntil; until != null && until < now }.forEach { memory ->
            expiries++
            proposals += proposal(
                scopeId = scopeId,
                operation = HER_MEMORY_PROPOSAL_OP_EXPIRE,
                layer = memory.layer,
                kind = memory.kind,
                content = memory.content,
                sourceNature = memory.sourceNature,
                targetMemoryId = memory.id,
                conflictWithIds = emptyList(),
                evidenceMemoryIds = listOf(memory.id),
                source = mergeSources(listOf(memory)),
                importance = memory.importance,
                confidence = memory.confidence,
                baseMemoryVersion = memory.memoryVersion,
                baseRevision = state.stateRevision,
                now = now,
                idempotencyKey = "expire:$scopeId:${memory.id}:${memory.validUntil}",
                createdBy = "consolidator",
                evidenceSummary = "valid_until=${memory.validUntil}"
            )
        }
        return ConsolidationResult(
            proposals = proposals.take(MAX_PROPOSALS_PER_RUN),
            duplicateGroups = duplicates,
            conflictGroups = conflicts,
            observations = observations,
            expiryProposals = expiries
        )
    }

    private fun mergeSources(memories: List<HerMemory>): HerExtractionSource {
        val ids = memories.flatMap { it.sourceMessageIds + listOfNotNull(it.sourceMessageId) }
            .filter { it.isNotBlank() }.distinct()
        val sources = memories.flatMap { it.sources }.distinctBy { it.messageId }
        val channelIds = sources.map { it.channelId }.filter { it.isNotBlank() }.distinct()
        val conversationIds = sources.map { it.conversationId }.filter { it.isNotBlank() }.distinct()
        return HerExtractionSource(
            messageIds = ids,
            primaryMessageId = ids.singleOrNull(),
            channelId = channelIds.singleOrNull().orEmpty(),
            conversationId = conversationIds.singleOrNull().orEmpty(),
            sources = sources
        )
    }

    private fun proposal(
        scopeId: String,
        operation: String,
        layer: String,
        kind: String,
        content: String,
        sourceNature: String,
        targetMemoryId: String?,
        conflictWithIds: List<String>,
        source: HerExtractionSource,
        evidenceMemoryIds: List<String> = emptyList(),
        importance: Int,
        confidence: Float,
        baseMemoryVersion: Int?,
        baseRevision: Long,
        now: Long,
        idempotencyKey: String,
        createdBy: String,
        evidenceSummary: String
    ): HerMemoryProposal = HerMemoryProposal(
        scopeId = scopeId,
        idempotencyKey = idempotencyKey,
        targetType = HER_MEMORY_TARGET_MEMORY,
        targetMemoryId = targetMemoryId,
        operation = operation,
        layer = layer.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 } ?: HER_MEMORY_LAYER_L1,
        kind = normalizeMemoryKind(kind),
        content = content.trim().take(HER_MEMORY_CONTENT_MAX),
        summary = content.take(80),
        sourceNature = sourceNature.takeIf { it in HER_MEMORY_SOURCE_NATURES }
            ?: HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
        sourceMessageId = source.primaryMessageId,
        sourceMessageIds = source.messageIds,
        sourceChannelId = source.channelId,
        sourceConversationId = source.conversationId,
        sources = source.sources,
        importance = importance.coerceIn(1, 5),
        confidence = confidence.coerceIn(0f, 1f),
        baseMemoryVersion = baseMemoryVersion,
        baseInputRevision = baseRevision,
        governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING,
        createdBy = createdBy,
        createdAt = now,
        contentHash = memoryContentHash(content, scopeId, layer),
        normalizedKey = memoryNormalizedKey(content, scopeId, layer, normalizeMemoryKind(kind)),
        conflictWithIds = conflictWithIds,
        evidenceMemoryIds = evidenceMemoryIds.distinct(),
        evidenceSummary = evidenceSummary,
        expiresAt = now + HER_MEMORY_PROPOSAL_TTL_MS
    )
}
