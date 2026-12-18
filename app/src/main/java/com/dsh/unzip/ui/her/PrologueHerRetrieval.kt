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
        query: String,
        queryVector: List<Float>?,
        now: Long = System.currentTimeMillis()
    ): HerRecall {
        val cache = PrologueHerStores.vectorCacheOrEmpty()
        val model = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val vectorOk = queryVector != null && queryVector.isNotEmpty() &&
            cache.embeddingModel == model &&
            (cache.dimension == 0 || cache.dimension == queryVector.size)

        val memories = state.memories
            .asSequence()
            .filter { it.content.isNotBlank() && it.supersededBy.isNullOrBlank() }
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

        val events = state.events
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
                val ageDays = ((now - event.occurredAt) / 86_400_000.0).coerceAtLeast(0.0)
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

    /**
     * 只从 approved 样本中取：2–3 条普通 + 最多 1 条 starred。
     */
    internal fun selectSamples(
        state: HerState,
        query: String,
        decision: HerDecision,
        queryVector: List<Float>?
    ): List<HerDialogueSample> {
        val approved = state.dialogueSamples.filter {
            it.reviewStatus == "approved" &&
                it.userText.isNotBlank() &&
                it.herText.isNotBlank()
        }
        if (approved.isEmpty()) return emptyList()
        val cache = PrologueHerStores.vectorCacheOrEmpty()
        val model = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val vectorOk = queryVector != null && queryVector.isNotEmpty() &&
            cache.embeddingModel == model &&
            (cache.dimension == 0 || cache.dimension == queryVector.size)
        val decisionText = listOf(decision.scenario, decision.suggestedMood, decision.behavior, decision.posture)
            .joinToString(" ")
        fun score(sample: HerDialogueSample): Float {
            val text = sample.userText + " " + sample.herText
            val keyword = keywordScore(query, text) +
                keywordScore(decisionText, listOf(sample.scenario, sample.mood, sample.behavior).joinToString(" "))
            val vector = if (vectorOk) {
                PrologueHerVector.vectorFor(
                    cache, "sample", sample.id, PrologueHerVector.sampleHash(sample)
                )?.let { PrologueHerVector.cosine(queryVector!!, it) } ?: 0f
            } else 0f
            val semantic = if (vectorOk && vector != 0f) vector * 1.5f else 0f
            val lastUsedPenalty = sample.lastUsedAt?.let {
                val days = ((System.currentTimeMillis() - it) / 86_400_000.0).coerceAtLeast(0.0)
                (1.0 / (1.0 + days)).toFloat() * 0.15f
            } ?: 0f
            return keyword * 1.2f + semantic +
                if (sample.starred) 0.35f else 0f +
                sample.rarity * 0.05f + lastUsedPenalty
        }
        val sorted = approved.sortedByDescending { score(it) }
        val starred = sorted.filter { it.starred }.take(1)
        val normal = sorted.filterNot { it.starred }.take(3)
        val picked = ArrayList<HerDialogueSample>()
        picked += starred
        picked += normal
        // 普通样本不足时用其余样本补齐到最多 4 条。
        sorted.filterNot { it in picked }.forEach {
            if (picked.size < 4) picked += it
        }
        return picked.take(max(0, 4))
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
