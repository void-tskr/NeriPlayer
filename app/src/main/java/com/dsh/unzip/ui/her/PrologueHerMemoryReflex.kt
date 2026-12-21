package com.dsh.unzip.ui.her

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class HerReflexEntry(
    val scopeId: String,
    val content: String,
    val at: Long
)

/**
 * L0 Reflex: bounded, TTL-limited, process-local working context. It is never
 * persisted as authoritative HerMemory and never participates in long-term recall.
 */
internal object PrologueHerMemoryReflex {
    internal const val MAX_ENTRIES_PER_SCOPE = 16
    internal const val TTL_MS = 30 * 60_000L
    private val mutex = Mutex()
    private val byScope = HashMap<String, ArrayDeque<HerReflexEntry>>()

    suspend fun remember(scopeId: String, content: String, now: Long = System.currentTimeMillis()) {
        if (scopeId.isBlank() || content.isBlank()) return
        mutex.withLock {
            val queue = byScope.getOrPut(scopeId) { ArrayDeque() }
            queue.addLast(HerReflexEntry(scopeId, content.take(HER_MEMORY_CONTENT_MAX), now))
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

    suspend fun clearScope(scopeId: String) = mutex.withLock { byScope.remove(scopeId) }
    suspend fun clear() = mutex.withLock { byScope.clear() }
}
