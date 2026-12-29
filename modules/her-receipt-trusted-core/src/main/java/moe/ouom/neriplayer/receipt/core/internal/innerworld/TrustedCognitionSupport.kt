package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

internal fun HerState.markUnavailableCognitionSources(scopeId: String? = null): HerState {
    val messageIds = messages.mapTo(HashSet()) { it.id }
    val evidenceIdsByScope = memoryEvidences.groupBy({ it.scopeId }, { it.sourceId })
    val memoryIds = memories.mapTo(HashSet()) { it.id }
    val eventIds = events.mapTo(HashSet()) { it.id }
    fun inScope(recordScopeId: String): Boolean =
        scopeId == null || recordScopeId == scopeId

    fun unavailable(current: String, requiredIds: List<String>, available: Set<String>): String {
        if (requiredIds.isEmpty()) return current
        if (current == HER_PROVENANCE_QUARANTINED) return current
        return if (requiredIds.any { it !in available }) HER_PROVENANCE_UNAVAILABLE else current
    }

    fun availableForScope(recordScope: String): Set<String> =
        if (scopeId == null) messageIds + memoryEvidences.map { it.sourceId }
        else messageIds + evidenceIdsByScope[recordScope].orEmpty()
    val nextMemories = memories.map { memory ->
        if (!inScope(memory.scopeId)) return@map memory
        val required = (memory.sourceMessageIds + listOfNotNull(memory.sourceMessageId)).distinct()
        val next = unavailable(memory.provenanceStatus, required, availableForScope(memory.scopeId))
        if (next == memory.provenanceStatus) memory else memory.copy(provenanceStatus = next)
    }
    val nextEvents = events.map { event ->
        if (!inScope(event.scopeId)) return@map event
        val required = (event.sourceMessageIds + listOfNotNull(event.sourceMessageId)).distinct()
        val next = unavailable(event.provenanceStatus, required, availableForScope(event.scopeId))
        if (next == event.provenanceStatus) event else event.copy(provenanceStatus = next)
    }
    val nextDiaries = diaries.map { diary ->
        if (!inScope(diary.scopeId)) return@map diary
        val next = unavailable(diary.provenanceStatus, diary.sourceMessageIds, messageIds)
        if (next == diary.provenanceStatus) diary else diary.copy(provenanceStatus = next)
    }
    val nextSelfVersions = selfVersions.map { self ->
        if (!inScope(self.scopeId)) return@map self
        val missingDiary = self.sourceDiaryId?.let { diaryId ->
            diaries.none { it.id == diaryId && it.scopeId == self.scopeId }
        } == true
        val missing = self.sourceMemoryIds.any { it !in memoryIds } ||
            self.sourceEventIds.any { it !in eventIds } ||
            self.sourceMessageIds.any { it !in messageIds } ||
            missingDiary
        val next = if (missing && self.provenanceStatus != HER_PROVENANCE_QUARANTINED) {
            HER_PROVENANCE_UNAVAILABLE
        } else self.provenanceStatus
        if (next == self.provenanceStatus) self else self.copy(provenanceStatus = next)
    }
    val nextReflections = reflections.map { reflection ->
        if (!inScope(reflection.scopeId)) return@map reflection
        val missing = reflection.sourceMemoryIds.any { it !in memoryIds } ||
            reflection.sourceEventIds.any { it !in eventIds }
        val next = if (missing && reflection.provenanceStatus != HER_PROVENANCE_QUARANTINED) {
            HER_PROVENANCE_UNAVAILABLE
        } else reflection.provenanceStatus
        if (next == reflection.provenanceStatus) reflection else reflection.copy(provenanceStatus = next)
    }
    val nextRevisions = memoryRevisions.map { revision ->
        if (!inScope(revision.scopeId)) return@map revision
        val required = (revision.sourceMessageIds + listOfNotNull(revision.sourceMessageId)).distinct()
        val next = unavailable(revision.provenanceStatus, required, availableForScope(revision.scopeId))
        if (next == revision.provenanceStatus) revision else revision.copy(provenanceStatus = next)
    }
    if (nextMemories == memories && nextEvents == events && nextDiaries == diaries &&
        nextSelfVersions == selfVersions && nextReflections == reflections &&
        nextRevisions == memoryRevisions
    ) return this
    return copy(
        memories = nextMemories,
        events = nextEvents,
        diaries = nextDiaries,
        selfVersions = nextSelfVersions,
        reflections = nextReflections,
        memoryRevisions = nextRevisions
    )
}
