package com.dsh.unzip.ui.her

import kotlin.math.max

internal data class HerRecall(
    val memories: List<HerMemory> = emptyList(),
    val events: List<HerEvent> = emptyList()
)

internal data class HerSelectedSamples(
    val samples: List<HerDialogueSample> = emptyList()
)

/**
 * 记忆 + 事件共同参与候选检索；向量可用时优先向量，否则关键词降级。
 */
internal object PrologueHerRetrieval {
    internal fun keywordScore(query: String, text: String): Float {
        if (query.isBlank() || text.isBlank()) return 0f
        val normalizedQuery = query.filterNot { it.isWhitespace() }
        val normalizedText = text.filterNot { it.isWhitespace() }
        if (normalizedQuery.isEmpty()) return 0f
        var overlap = 0
        if (normalizedQuery.length >= 2) {
            for (i in 0 until normalizedQuery.length - 1) {
                val pair = normalizedQuery.substring(i, i + 2)
                if (normalizedText.contains(pair)) overlap++
            }
        }
        val direct = if (normalizedText.contains(normalizedQuery) || normalizedQuery.contains(normalizedText)) 2 else 0
        // 英文/数字按词命中再补一点分。
        val words = normalizedQuery.split(Regex("[^a-zA-Z0-9\\u4e00-\\u9fff]+"))
            .filter { it.length >= 2 }
        val wordHits = words.count { normalizedText.contains(it, ignoreCase = true) }
        return overlap * 0.08f + direct * 0.5f + wordHits * 0.25f
    }

    internal suspend fun recall(
        state: HerState,
        access: HerAccessContext,
        query: String,
        queryVector: List<Float>?,
        now: Long = System.currentTimeMillis()
    ): HerRecall {
        val cache = PrologueHerStores.vectorCacheOrEmpty()
        val model = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val vectorOk = queryVector != null && queryVector.isNotEmpty() &&
            cache.embeddingModel == model &&
            (cache.dimension == 0 || cache.dimension == queryVector.size)

        val memories = state.readableMemories(access)
            .asSequence()
            .filter { it.content.isNotBlank() && it.supersededBy.isNullOrBlank() && it.revokedAt == null }
            .mapNotNull { memory ->
                val keyword = keywordScore(query, memory.content)
                val vector = if (vectorOk) {
                    PrologueHerVector.vectorFor(
                        cache, "memory", memory.id, PrologueHerVector.memoryHash(memory)
                    )?.let { PrologueHerVector.cosine(queryVector!!, it) } ?: 0f
                } else 0f
                val semantic = if (vectorOk && vector != 0f) vector * 1.6f else 0f
                val ageDays = ((now - (memory.occurredAt ?: memory.updatedAt)) / 86_400_000.0)
                    .coerceAtLeast(0.0)
                val recency = 1.0 / (1.0 + ageDays / 30.0)
                val score = keyword * 1.5f + semantic +
                    memory.importance * 0.12f +
                    (if (memory.userConfirmed) 0.4f else 0f) +
                    memory.confidence * 0.2f +
                    recency * 0.15f
                if (score <= 0f) null else memory to score.toFloat()
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(6)
            .toList()

        val events = state.readableEvents(access)
            .asSequence()
            .filter { it.summary.isNotBlank() }
            .mapNotNull { event ->
                val keyword = keywordScore(query, event.summary)
                val vector = if (vectorOk) {
                    PrologueHerVector.vectorFor(
                        cache, "event", event.id, PrologueHerVector.eventHash(event)
                    )?.let { PrologueHerVector.cosine(queryVector!!, it) } ?: 0f
                } else 0f
                val semantic = if (vectorOk && vector != 0f) vector * 1.6f else 0f
                val eventAt = event.occurredAt ?: event.extractedAt ?: event.updatedAt
                val ageDays = ((now - eventAt) / 86_400_000.0).coerceAtLeast(0.0)
                val recency = 1.0 / (1.0 + ageDays / 30.0)
                val score = keyword * 1.4f + semantic + event.importance * 0.12f + recency * 0.25f
                if (score <= 0f) null else event to score.toFloat()
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(3)
            .toList()

        return HerRecall(memories = memories, events = events)
    }

    internal data class HerSampleSelection(
        val injected: List<HerDialogueSample> = emptyList(),
        val candidates: List<HerDebugSampleCandidate> = emptyList(),
        val fixedRequested: List<String> = emptyList(),
        val fixedMissing: List<String> = emptyList()
    )

    private data class ScoredSample(
        val sample: HerDialogueSample,
        val keyword: Float,
        val vectorSimilarity: Float?,
        val score: Float
    )

    private data class SampleScoringContext(
        val cache: HerVectorCache,
        val vectorOk: Boolean,
        val queryVector: List<Float>?
    )

    private fun scoringContext(
        state: HerState,
        queryVector: List<Float>?
    ): SampleScoringContext {
        val cache = PrologueHerStores.vectorCacheOrEmpty()
        val model = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val vectorOk = queryVector != null && queryVector.isNotEmpty() &&
            cache.embeddingModel == model &&
            (cache.dimension == 0 || cache.dimension == queryVector.size)
        return SampleScoringContext(cache, vectorOk, queryVector)
    }

    /**
     * 与正式检索使用同一评分公式；这里额外返回关键词分和向量相似度，供调试查看。
     */
    private fun scoreSamples(
        state: HerState,
        samples: List<HerDialogueSample>,
        query: String,
        decision: HerDecision,
        queryVector: List<Float>?
    ): List<ScoredSample> {
        val context = scoringContext(state, queryVector)
        val decisionText = listOf(
            decision.scenario,
            decision.suggestedMood,
            decision.behavior,
            decision.posture
        ).joinToString(" ")
        return samples.mapNotNull { sample ->
            if (sample.userText.isBlank() || sample.herText.isBlank()) return@mapNotNull null
            val text = sample.userText + " " + sample.herText
            val keyword = keywordScore(query, text) +
                keywordScore(
                    decisionText,
                    listOf(sample.scenario, sample.mood, sample.behavior).joinToString(" ")
                )
            val vector = if (context.vectorOk && context.queryVector != null) {
                PrologueHerVector.vectorFor(
                    context.cache,
                    "sample",
                    sample.id,
                    PrologueHerVector.sampleHash(sample),
                    PrologueHerVector.sampleHash(sample)
                )?.let { PrologueHerVector.cosine(context.queryVector, it) }
            } else {
                null
            }
            val semantic = if (context.vectorOk && vector != null && vector != 0f) vector * 1.5f else 0f
            val lastUsedPenalty = sample.lastUsedAt?.let {
                val days = ((System.currentTimeMillis() - it) / 86_400_000.0).coerceAtLeast(0.0)
                (1.0 / (1.0 + days)).toFloat() * 0.15f
            } ?: 0f
            val score = keyword * 1.2f + semantic +
                if (sample.starred) 0.35f else 0f +
                sample.rarity * 0.05f + lastUsedPenalty
            ScoredSample(sample, keyword, vector, score)
        }
    }

    /**
     * 只从 approved 样本中取：2–3 条普通 + 最多 1 条 starred。
     * 生产路径使用本函数，评分与选择顺序保持原样。
     */
    internal fun selectSamples(
        state: HerState,
        access: HerAccessContext,
        query: String,
        decision: HerDecision,
        queryVector: List<Float>?
    ): List<HerDialogueSample> {
        val policy = PrologueHerSamplePolicy()
        val approved = state.dialogueSamples.filter {
            policy.isEligibleForInjection(state, access, it)
        }
        if (approved.isEmpty()) return emptyList()
        val sorted = scoreSamples(state, approved, query, decision, queryVector)
            .sortedByDescending { it.score }
        val starred = sorted.filter { it.sample.starred }.take(1)
        val normal = sorted.filterNot { it.sample.starred }.take(3)
        val picked = ArrayList<HerDialogueSample>()
        picked += starred.map { it.sample }
        picked += normal.map { it.sample }
        // 普通样本不足时用其余样本补齐到最多 4 条。
        sorted.filterNot { scored -> scored.sample in picked }.forEach {
            if (picked.size < 4) picked += it.sample
        }
        return picked.take(4)
    }

    /** 调试用：所有样本（含候选/已拒绝）的排名、相似度与审核状态。 */
    internal fun sampleCandidates(
        state: HerState,
        access: HerAccessContext,
        query: String,
        decision: HerDecision,
        queryVector: List<Float>?
    ): List<HerDebugSampleCandidate> {
        val samples = state.dialogueSamples.filter {
            access.canReadScope(it.scopeId) &&
                it.userText.isNotBlank() && it.herText.isNotBlank()
        }
        return scoreSamples(state, samples, query, decision, queryVector)
            .sortedByDescending { it.score }
            .mapIndexed { index, scored ->
                HerDebugSampleCandidate(
                    rank = index + 1,
                    sampleId = scored.sample.id,
                    vectorSimilarity = scored.vectorSimilarity,
                    keywordScore = scored.keyword,
                    score = scored.score,
                    reviewStatus = scored.sample.reviewStatus,
                    starred = scored.sample.starred
                )
            }
    }

    /**
     * 根据调试配置选择真正注入的样本：
     * NORMAL = 正常检索；DISABLED = 不注入 JSONL 样本；FIXED = 按 ID 手动注入。
     * 调试关闭时与旧生产路径完全一致。
     */
    internal fun chooseSamples(
        state: HerState,
        access: HerAccessContext,
        query: String,
        decision: HerDecision,
        queryVector: List<Float>?,
        debug: HerDebugConfig
    ): HerSampleSelection {
        if (!debug.enabled) {
            return HerSampleSelection(
                injected = selectSamples(state, access, query, decision, queryVector)
            )
        }
        val candidates = sampleCandidates(state, access, query, decision, queryVector)
        return when (debug.mode.trim().uppercase()) {
            HER_DEBUG_MODE_DISABLED -> HerSampleSelection(
                injected = emptyList(),
                candidates = candidates
            )
            HER_DEBUG_MODE_FIXED -> {
                val requested = debug.fixedSampleIds
                    .split(',', '，', ' ', '\n')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                val policy = PrologueHerSamplePolicy()
                val eligible = state.dialogueSamples.filter {
                    policy.isEligibleForInjection(state, access, it)
                }.associateBy { it.id }
                val found = requested.mapNotNull { eligible[it] }.distinctBy { it.id }
                val missing = requested.filter { it !in eligible }
                HerSampleSelection(
                    injected = found,
                    candidates = candidates,
                    fixedRequested = requested,
                    fixedMissing = missing
                )
            }
            else -> HerSampleSelection(
                injected = selectSamples(state, access, query, decision, queryVector),
                candidates = candidates
            )
        }
    }
}

/**
 * 控制器/服务共享的向量缓存快照，避免每次检索都读盘。
 */
internal object PrologueHerStores {
    @Volatile
    internal var vectorCache: HerVectorCache = HerVectorCache()

    internal fun vectorCacheOrEmpty(): HerVectorCache = vectorCache
}
