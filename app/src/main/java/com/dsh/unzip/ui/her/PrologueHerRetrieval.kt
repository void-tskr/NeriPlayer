package com.dsh.unzip.ui.her

import kotlin.math.max

internal data class HerRecall(
    val memories: List<HerMemory> = emptyList(),
    val events: List<HerEvent> = emptyList()
)

internal const val HER_RECALL_FILTER_SCOPE_MISMATCH = "scope_mismatch"
internal const val HER_RECALL_FILTER_BLANK = "blank_content"
internal const val HER_RECALL_FILTER_NOT_RETRIEVABLE = "not_retrievable"
internal const val HER_RECALL_FILTER_BELOW_RELEVANCE = "below_relevance"
internal const val HER_RECALL_FILTER_INHIBITED = "inhibited"
internal const val HER_RECALL_FILTER_DUPLICATE_CLAIM = "duplicate_claim"
internal const val HER_RECALL_FILTER_OVER_LIMIT = "over_limit"

internal data class HerRecallMemoryHit(
    val memoryId: String,
    val scopeId: String = "",
    val layer: String = HER_MEMORY_LAYER_L1,
    val importance: Int = 3,
    val confidence: Float = 0f,
    val score: Float = 0f
)

internal data class HerRecallEventHit(
    val eventId: String,
    val scopeId: String = "",
    val importance: Int = 3,
    val score: Float = 0f
)

internal data class HerRecallAudit(
    val retrievalExecuted: Boolean = false,
    val queryBlank: Boolean = false,
    val accessValid: Boolean = true,
    val authorizedScopes: Int = 0,
    val vectorUsed: Boolean = false,
    val keywordUsed: Boolean = false,
    val scannedMemories: Int = 0,
    val scannedEvents: Int = 0,
    val eligibleMemories: Int = 0,
    val eligibleEvents: Int = 0,
    val relevantMemories: Int = 0,
    val relevantEvents: Int = 0,
    val recalledMemories: Int = 0,
    val recalledEvents: Int = 0,
    val filterCounts: Map<String, Int> = emptyMap(),
    val memoryHits: List<HerRecallMemoryHit> = emptyList(),
    val eventHits: List<HerRecallEventHit> = emptyList()
)

internal data class HerRecallResult(
    val recall: HerRecall,
    val audit: HerRecallAudit = HerRecallAudit()
)

internal data class HerSelectedSamples(
    val samples: List<HerDialogueSample> = emptyList()
)

/**
 * 记忆 + 事件共同参与候选检索；向量可用时优先向量，否则关键词降级。
 */
internal const val HER_RECALL_MIN_KEYWORD_RELEVANCE = 0.20f
internal const val HER_RECALL_MIN_VECTOR_SIMILARITY = 0.55f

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

    internal suspend fun recallWithAudit(
        state: HerState,
        access: HerAccessContext,
        query: String,
        queryVector: List<Float>?,
        now: Long = System.currentTimeMillis()
    ): HerRecallResult = PrologueHerMemoryRecall.recallWithAudit(
        state = state,
        access = access,
        query = query,
        queryVector = queryVector,
        graphForScope = { scopeId -> PrologueHerMemoryGraphRuntime.graphForRecall(state, scopeId, now) },
        now = now
    )

    internal suspend fun recall(
        state: HerState,
        access: HerAccessContext,
        query: String,
        queryVector: List<Float>?,
        now: Long = System.currentTimeMillis()
    ): HerRecall = recallWithAudit(state, access, query, queryVector, now).recall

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
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return emptyList()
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

    /** Scope-keyed derived graph cache; never written to the authoritative State. */
    @Volatile
    internal var memoryGraphs: Map<String, HerScopeMemoryGraph> = emptyMap()

    internal fun vectorCacheOrEmpty(): HerVectorCache = vectorCache
}
