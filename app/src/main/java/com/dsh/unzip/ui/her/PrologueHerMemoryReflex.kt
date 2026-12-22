package com.dsh.unzip.ui.her

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val HER_REFLEX_SOURCE_RECALL = "recall"
internal const val HER_REFLEX_SOURCE_EVENT_RECALL = "event_recall"
internal const val HER_REFLEX_SOURCE_CONTEXT = "context"
internal const val HER_REFLEX_SOURCE_SYSTEM = "system"

internal data class HerReflexEntry(
    val scopeId: String,
    val content: String,
    val at: Long,
    val id: String = newHerId("reflex"),
    val sourceType: String = HER_REFLEX_SOURCE_CONTEXT,
    val sourceId: String = "",
    val role: String = "",
    val channelId: String = "",
    val conversationId: String = "",
    val expiresAt: Long = at + PrologueHerMemoryReflex.TTL_MS
)

/**
 * L0 Reflex: bounded, TTL-limited, process-local working context. It is never
 * persisted as authoritative HerMemory and never participates in long-term recall.
 */
internal object PrologueHerMemoryReflex {
    internal const val MAX_ENTRIES_PER_SCOPE = 16
    internal const val TTL_MS = 30 * 60_000L
    internal const val RUNTIME_RULE_SUMMARY =
        "进程内短期缓冲：TTL 30 分钟过期，每 Scope 最多 16 条，不写入 State/导出/备份，ERASURE 清理"
    private val mutex = Mutex()
    private val byScope = HashMap<String, ArrayDeque<HerReflexEntry>>()

    suspend fun remember(
        scopeId: String,
        content: String,
        now: Long = System.currentTimeMillis(),
        sourceType: String = HER_REFLEX_SOURCE_CONTEXT,
        sourceId: String = "",
        role: String = "",
        channelId: String = "",
        conversationId: String = ""
    ) {
        if (scopeId.isBlank() || content.isBlank()) return
        val safe = HerMemoryReflexSafety.sanitize(content)
        if (safe.isBlank()) return
        mutex.withLock {
            val queue = byScope.getOrPut(scopeId) { ArrayDeque() }
            // Repeated recall of the same memory refreshes the transient entry instead
            // of duplicating it; message context entries remain distinct events.
            if (sourceType == HER_REFLEX_SOURCE_RECALL && sourceId.isNotBlank()) {
                queue.removeAll { it.sourceType == sourceType && it.sourceId == sourceId }
            } else if (sourceType == HER_REFLEX_SOURCE_EVENT_RECALL && sourceId.isNotBlank()) {
                queue.removeAll { it.sourceType == sourceType && it.sourceId == sourceId }
            }
            queue.addLast(
                HerReflexEntry(
                    scopeId = scopeId,
                    content = safe,
                    at = now,
                    sourceType = sourceType,
                    sourceId = sourceId.take(HER_MEMORY_TRACE_MAX_FIELD),
                    role = role.take(16),
                    channelId = channelId.take(HER_MEMORY_TRACE_MAX_FIELD),
                    conversationId = conversationId.take(HER_MEMORY_TRACE_MAX_FIELD)
                )
            )
            while (queue.size > MAX_ENTRIES_PER_SCOPE) queue.removeFirst()
            queue.removeAll { now - it.at > TTL_MS }
        }
    }

    suspend fun snapshot(scopeId: String, now: Long = System.currentTimeMillis()): List<HerReflexEntry> =
        mutex.withLock {
            val queue = byScope[scopeId] ?: return@withLock emptyList()
            queue.removeAll { now - it.at > TTL_MS }
            queue.toList()
        }

    /** Keeps only entries still valid for the live authoritative state. */
    suspend fun retain(scopeId: String, predicate: (HerReflexEntry) -> Boolean) {
        mutex.withLock {
            val queue = byScope[scopeId] ?: return@withLock
            val removed = queue.filterNot(predicate)
            if (removed.isNotEmpty()) queue.removeAll(removed.toSet())
            if (queue.isEmpty()) byScope.remove(scopeId)
        }
    }

    internal fun sanitizeForRuntime(content: String): String = HerMemoryReflexSafety.sanitize(content)

    suspend fun clearScope(scopeId: String) = mutex.withLock { byScope.remove(scopeId) }
    suspend fun clear() = mutex.withLock { byScope.clear() }
}

private object HerMemoryReflexSafety {
    private val secretLike = Regex(
        "(?i)(api[_-]?key|secret|authorization|bearer)\\s*[:=]"
    )

    fun sanitize(content: String): String {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return ""
        if (secretLike.containsMatchIn(trimmed)) return ""
        return trimmed.take(HER_MEMORY_CONTENT_MAX)
    }
}
