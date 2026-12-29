package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.*
import moe.ouom.neriplayer.receipt.core.internal.innerworld.PrologueHerCognition
import moe.ouom.neriplayer.receipt.core.internal.motivation.TrustedOutreachSupport

internal fun eraseMemoryFromState(
    state: HerState,
    scopeId: String,
    memoryId: String,
    reason: String,
    now: Long
): HerState {
    if (scopeId.isBlank() || memoryId.isBlank()) return state
    val target = state.memories.firstOrNull { it.id == memoryId && it.scopeId == scopeId }
        ?: return state
    val sourceIds = (target.sourceMessageIds + listOfNotNull(target.sourceMessageId) +
        target.sources.map { it.messageId })
        .filter { it.isNotBlank() }
        .filter { id ->
            // A source ID known only in another Scope cannot be used to propagate
            // erasure into this Scope; unresolved/trimmed IDs remain usable only via
            // same-Scope record relations checked in the closure below.
            val messageScopes = state.messages.filter { it.id == id }.map { it.scopeId }
            val evidenceScopes = state.memoryEvidences.filter { it.sourceId == id }.map { it.scopeId }
            (messageScopes.isEmpty() || scopeId in messageScopes) &&
                (evidenceScopes.isEmpty() || scopeId in evidenceScopes)
        }
        .toSet()
    // Erasure relations are derived ONLY from stable IDs and validated scope-local
    // source links. Never infer a relation from content substrings or approximate text:
    // unrelated records may legally contain identical short/common text.

    val removedMemoryIds = LinkedHashSet<String>()
    removedMemoryIds += target.id
    val relatedProposalIds = LinkedHashSet<String>()
    val relatedEventIds = LinkedHashSet<String>()
    val relatedEvidenceIds = LinkedHashSet<String>()
    val relatedDiaryIds = LinkedHashSet<String>()
    val relatedReflectionIds = LinkedHashSet<String>()
    val relatedSelfVersionIds = LinkedHashSet<String>()
    var changed = true
    var pass = 0
    while (changed && pass++ < 5) {
        changed = false
        // Memory rows derived from the erased memory or its proposal chain.
        for (memory in state.memories) {
            if (memory.scopeId != scopeId || memory.id in removedMemoryIds) continue
            val related = memory.proposalId in relatedProposalIds ||
                memory.supersededBy?.let { it in removedMemoryIds } == true ||
                memory.mergedFromIds.any { it in removedMemoryIds }
            if (related) {
                removedMemoryIds += memory.id
                changed = true
            }
        }
        for (proposal in state.memoryProposals) {
            if (proposal.scopeId != scopeId || proposal.id in relatedProposalIds) continue
            val targetRefRelated = when (proposal.targetType) {
                HER_MEMORY_TARGET_EVENT ->
                    proposal.targetMemoryId?.let { it in relatedEventIds } == true
                HER_MEMORY_TARGET_MEMORY ->
                    proposal.targetMemoryId?.let { it in removedMemoryIds } == true
                else -> false
            }
            val related = proposal.id == target.proposalId ||
                targetRefRelated ||
                proposal.evidenceMemoryIds.any { it in removedMemoryIds } ||
                proposal.conflictWithIds.any { it in removedMemoryIds } ||
                (proposal.sourceMessageIds + proposal.sources.map { it.messageId })
                    .any { it in sourceIds } ||
                proposal.sourceEventIds.any { it in relatedEventIds } ||
                (proposal.sourceMessageId != null && proposal.sourceMessageId in sourceIds)
            if (related) {
                relatedProposalIds += proposal.id
                changed = true
            }
        }
        for (event in state.events) {
            if (event.scopeId != scopeId || event.id in relatedEventIds) continue
            val related = event.proposalId in relatedProposalIds ||
                (event.sourceMessageIds + event.sources.map { it.messageId }).any { it in sourceIds } ||
                (event.sourceMessageId != null && event.sourceMessageId in sourceIds)
            if (related) {
                relatedEventIds += event.id
                changed = true
            }
        }
        for (evidence in state.memoryEvidences) {
            if (evidence.scopeId != scopeId || evidence.id in relatedEvidenceIds) continue
            val related = evidence.memoryIds.any { it in removedMemoryIds } ||
                evidence.eventIds.any { it in relatedEventIds } ||
                evidence.sourceId in sourceIds
            if (related) {
                relatedEvidenceIds += evidence.id
                changed = true
            }
        }
        for (diary in state.diaries) {
            if (diary.scopeId != scopeId || diary.id in relatedDiaryIds) continue
            val related = (diary.sourceMessageIds + diary.sources.map { it.messageId })
                .any { it in sourceIds }
            if (related) {
                relatedDiaryIds += diary.id
                changed = true
            }
        }
        for (reflection in state.reflections) {
            if (reflection.scopeId != scopeId || reflection.id in relatedReflectionIds) continue
            val related = reflection.sourceMemoryIds.any { it in removedMemoryIds } ||
                reflection.sourceEventIds.any { it in relatedEventIds }
            if (related) {
                relatedReflectionIds += reflection.id
                changed = true
            }
        }
        for (self in state.selfVersions) {
            if (self.scopeId != scopeId || self.id in relatedSelfVersionIds) continue
            val related = self.sourceMemoryIds.any { it in removedMemoryIds } ||
                self.sourceEventIds.any { it in relatedEventIds } ||
                self.sourceMessageIds.any { it in sourceIds } ||
                (self.sourceDiaryId != null && self.sourceDiaryId in relatedDiaryIds)
            if (related) {
                relatedSelfVersionIds += self.id
                changed = true
            }
        }
    }

    val tombstone = HerMemoryErasureTombstone(
        scopeId = scopeId,
        memoryId = memoryId,
        sourceMessageIds = sourceIds.toList().sorted(),
        removedMemoryIds = removedMemoryIds.toList().sorted(),
        removedEventIds = relatedEventIds.toList().sorted(),
        removedProposalIds = relatedProposalIds.toList().sorted(),
        removedDiaryIds = relatedDiaryIds.toList().sorted(),
        removedReflectionIds = relatedReflectionIds.toList().sorted(),
        removedSelfVersionIds = relatedSelfVersionIds.toList().sorted(),
        reason = reason.take(120),
        createdAt = now
    )
    // Only messages explicitly referenced by the erased memory's validated source IDs
    // are cleared; lookalike messages in the same Scope are never touched by text.
    val clearedMessageIds = state.messages.filter {
        it.scopeId == scopeId && it.id in sourceIds
    }.mapTo(HashSet()) { it.id }
    return state.copy(
        memories = state.memories.filterNot { it.id in removedMemoryIds },
        memoryRevisions = state.memoryRevisions.filterNot {
            it.memoryId in removedMemoryIds || it.proposalId in relatedProposalIds
        },
        memoryProposals = state.memoryProposals.filterNot { it.id in relatedProposalIds },
        memoryEvidences = state.memoryEvidences.filterNot { it.id in relatedEvidenceIds },
        events = state.events.filterNot { it.id in relatedEventIds },
        eventRevisions = state.eventRevisions.filterNot { it.eventId in relatedEventIds },
        diaries = state.diaries.filterNot { it.id in relatedDiaryIds },
        reflections = state.reflections.filterNot { it.id in relatedReflectionIds },
        selfVersions = state.selfVersions.filterNot { it.id in relatedSelfVersionIds },
        messages = state.messages.map {
            if (it.id in clearedMessageIds) {
                it.copy(content = "[已删除]", provenanceStatus = HER_PROVENANCE_QUARANTINED)
            } else it
        },
        memoryErasureTombstones = (state.memoryErasureTombstones.filterNot {
            it.scopeId == scopeId && it.memoryId == memoryId
        } + tombstone).takeLast(200)
    ).let { erased ->
        TrustedOutreachSupport.eraseReferences(
            state = erased,
            scopeId = scopeId,
            sourceIds = sourceIds.toSet(),
            removedMemoryIds = removedMemoryIds,
            removedEventIds = relatedEventIds,
            now = now
        )
    }.let { erased -> PrologueHerCognition.eraseReferences(erased, tombstone) }
}
