package com.dsh.unzip.ui.her

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val HER_MEMORY_TRACE_MAX_RECORDS = 500
internal const val HER_MEMORY_TRACE_MAX_FIELD = 120

/**
 * Structured, content-free memory diagnostics. Never store raw private memory,
 * openids, API keys or QQ secrets here. Diagnostic views must still filter by access.
 */
internal data class HerMemoryTraceEvent(
    val id: String = newHerId("mtrace"),
    val event: String = "",
    val scopeId: String = "",
    /** Sleep phase label (PLAN/ELIGIBILITY/...) when this event is a sleep phase record. */
    val phase: String = "",
    val taskId: String? = null,
    val proposalId: String? = null,
    val memoryId: String? = null,
    val traceId: String? = null,
    val inputRevision: Long = 0L,
    val reasonCode: String = "",
    val sourceCount: Int = 0,
    val resultCount: Int = 0,
    val durationMs: Long = 0L,
    val model: String = "",
    val errorClass: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

internal object PrologueHerMemoryTrace {
    private val mutex = Mutex()
    private val records = ArrayDeque<HerMemoryTraceEvent>()

    internal fun clean(value: String?): String =
        value.orEmpty().take(HER_MEMORY_TRACE_MAX_FIELD).replace(Regex("[\\r\\n\\t]"), " ")

    suspend fun record(event: HerMemoryTraceEvent) {
        val safe = event.copy(
            event = clean(event.event),
            scopeId = clean(event.scopeId),
            phase = clean(event.phase),
            taskId = event.taskId?.let(::clean),
            proposalId = event.proposalId?.let(::clean),
            memoryId = event.memoryId?.let(::clean),
            traceId = event.traceId?.let(::clean),
            reasonCode = clean(event.reasonCode),
            model = clean(event.model),
            errorClass = clean(event.errorClass)
        )
        mutex.withLock {
            records.addLast(safe)
            while (records.size > HER_MEMORY_TRACE_MAX_RECORDS) records.removeFirst()
        }
    }

    suspend fun snapshot(access: HerAccessContext? = null): List<HerMemoryTraceEvent> = mutex.withLock {
        if (access == null) return@withLock records.toList()
        val allowed = access.grants.filter {
            HER_SCOPE_CAPABILITY_READ in it.capabilities
        }.map { it.scopeId }.toSet()
        records.filter { record ->
            record.scopeId.isNotBlank() && record.scopeId in allowed && access.canReadScope(record.scopeId)
        }.toList()
    }

    suspend fun eraseReferences(tombstone: HerMemoryErasureTombstone) {
        val proposals = tombstone.removedProposalIds.toSet()
        val memories = (tombstone.removedMemoryIds + tombstone.memoryId).toSet()
        mutex.withLock {
            records.removeAll { record ->
                (record.scopeId == tombstone.scopeId &&
                    (record.memoryId in memories || record.proposalId in proposals)) ||
                    record.memoryId in memories
            }
        }
    }

    suspend fun clear() = mutex.withLock { records.clear() }
}
