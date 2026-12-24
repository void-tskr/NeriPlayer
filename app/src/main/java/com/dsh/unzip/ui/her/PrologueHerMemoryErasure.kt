package com.dsh.unzip.ui.her

import android.content.Context
import com.google.gson.GsonBuilder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Multi-file erasure compensation. Authoritative State is committed first; every
 * operation here is idempotent and only touches the erased Scope (plus whole-State
 * backup files, which are rewritten to retain all other Scopes).
 */
internal object PrologueHerMemoryErasure {
    fun cleanVectorCache(cache: HerVectorCache, tombstone: HerMemoryErasureTombstone): HerVectorCache {
        val memoryIds = (tombstone.removedMemoryIds + tombstone.memoryId).toSet()
        val eventIds = tombstone.removedEventIds.toSet()
        return cache.copy(entries = cache.entries.filterNot { entry ->
            (entry.targetType == "memory" && entry.id in memoryIds) ||
                (entry.targetType == "event" && entry.id in eventIds)
        })
    }

    /** Rebuild only the erased Scope graph from authoritative State; other Scopes untouched. */
    fun cleanGraphBundle(
        bundle: HerMemoryGraphBundle,
        state: HerState,
        tombstone: HerMemoryErasureTombstone,
        now: Long = System.currentTimeMillis()
    ): HerMemoryGraphBundle {
        val rebuilt = PrologueHerMemoryGraph.build(state, tombstone.scopeId, now)
        return bundle.copy(
            graphs = bundle.graphs.filterNot { it.scopeId == tombstone.scopeId } + rebuilt
        )
    }

    /**
     * Rewrites an old backup State using the original content-free tombstone's full
     * deletion scope. Unlike eraseMemoryFromState this must still clean source
     * messages, revisions, evidence and derived records when the target Memory row
     * itself is absent from the backup. Only the tombstone Scope is touched; IDs
     * and stable relations are used, never content or text similarity.
     */
    fun cleanBackupState(
        state: HerState,
        tombstone: HerMemoryErasureTombstone,
        now: Long = System.currentTimeMillis()
    ): HerState {
        val scopeId = tombstone.scopeId.trim()
        if (scopeId.isBlank()) return state
        fun inScope(recordScope: String): Boolean =
            recordScope.isBlank() || recordScope == scopeId
        val removedMemoryIds = (tombstone.removedMemoryIds + tombstone.memoryId)
            .filter { it.isNotBlank() }.toSet()
        val removedEventIds = tombstone.removedEventIds.filter { it.isNotBlank() }.toSet()
        val removedProposalIds = tombstone.removedProposalIds.filter { it.isNotBlank() }.toSet()
        val removedDiaryIds = tombstone.removedDiaryIds.filter { it.isNotBlank() }.toSet()
        val removedReflectionIds = tombstone.removedReflectionIds.filter { it.isNotBlank() }.toSet()
        val removedSelfVersionIds = tombstone.removedSelfVersionIds.filter { it.isNotBlank() }.toSet()
        val sourceMessageIdsSet = tombstone.sourceMessageIds.filter { it.isNotBlank() }.toSet()
        val clearedMessageIds = state.messages.filter {
            it.scopeId == scopeId && it.id in sourceMessageIdsSet
        }.mapTo(HashSet()) { it.id }
        fun referencesSource(sourceMessageId: String?, sourceMessageIds: List<String>,
                             sources: List<HerSourceMessageRef>): Boolean =
            (sourceMessageId != null && sourceMessageId in sourceMessageIdsSet) ||
                sourceMessageIds.any { it in sourceMessageIdsSet } ||
                sources.any { it.messageId in sourceMessageIdsSet }

        val cleaned = state.copy(
            memories = state.memories.filterNot {
                inScope(it.scopeId) && (it.id in removedMemoryIds || (it.proposalId?.let { p -> p in removedProposalIds } == true))
            },
            memoryRevisions = state.memoryRevisions.filterNot { rev ->
                inScope(rev.scopeId) && (
                    rev.memoryId in removedMemoryIds ||
                        rev.proposalId?.let { p -> p in removedProposalIds } == true ||
                        referencesSource(rev.sourceMessageId, rev.sourceMessageIds, rev.sources)
                    )
            },
            memoryProposals = state.memoryProposals.filterNot {
                inScope(it.scopeId) && (
                    it.id in removedProposalIds ||
                        it.evidenceMemoryIds.any { id -> id in removedMemoryIds } ||
                        referencesSource(it.sourceMessageId, it.sourceMessageIds, it.sources)
                    )
            },
            memoryEvidences = state.memoryEvidences.filterNot { ev ->
                inScope(ev.scopeId) && (
                    ev.memoryIds.any { it in removedMemoryIds } ||
                        ev.eventIds.any { it in removedEventIds } ||
                        ev.sourceId in sourceMessageIdsSet
                    )
            },
            events = state.events.filterNot {
                inScope(it.scopeId) && (
                    it.id in removedEventIds ||
                        it.proposalId?.let { p -> p in removedProposalIds } == true ||
                        referencesSource(it.sourceMessageId, it.sourceMessageIds, it.sources)
                    )
            },
            eventRevisions = state.eventRevisions.filterNot { rev ->
                inScope(rev.scopeId) && (
                    rev.eventId in removedEventIds ||
                        referencesSource(null, rev.sourceMessageIds, rev.sources)
                    )
            },
            diaries = state.diaries.filterNot { diary ->
                inScope(diary.scopeId) && (
                    diary.id in removedDiaryIds ||
                        referencesSource(null, diary.sourceMessageIds, diary.sources)
                    )
            },
            reflections = state.reflections.filterNot { reflection ->
                inScope(reflection.scopeId) && (
                    reflection.id in removedReflectionIds ||
                        reflection.sourceMemoryIds.any { it in removedMemoryIds } ||
                        reflection.sourceEventIds.any { it in removedEventIds }
                    )
            },
            selfVersions = state.selfVersions.filterNot { self ->
                inScope(self.scopeId) && (
                    self.id in removedSelfVersionIds ||
                        self.sourceMemoryIds.any { it in removedMemoryIds } ||
                        self.sourceEventIds.any { it in removedEventIds } ||
                        self.sourceDiaryId?.let { d -> d in removedDiaryIds } == true ||
                        self.sourceMessageIds.any { it in sourceMessageIdsSet }
                    )
            },
            messages = state.messages.map {
                if (it.scopeId == scopeId && it.id in clearedMessageIds) {
                    it.copy(content = "[已删除]", provenanceStatus = HER_PROVENANCE_QUARANTINED)
                } else it
            },
            memoryErasureTombstones = (
                state.memoryErasureTombstones.filterNot {
                    it.id == tombstone.id || (it.scopeId == scopeId && it.memoryId == tombstone.memoryId)
                } + tombstone
                ).takeLast(200)
        )
        val motivationCleaned = PrologueHerMotivationEngine.eraseReferences(
            state = cleaned,
            scopeId = scopeId,
            sourceIds = sourceMessageIdsSet,
            removedMemoryIds = removedMemoryIds,
            removedEventIds = removedEventIds,
            now = now
        )
        return PrologueHerCognition.eraseReferences(motivationCleaned, tombstone)
    }

    suspend fun cleanup(
        context: Context,
        tombstone: HerMemoryErasureTombstone,
        committedState: HerState,
        now: Long = System.currentTimeMillis()
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Vector sidecar: remove only entries belonging to erased memories/events.
            val diskVectors = PrologueHerStore.loadVectors(context)
            val cleanedDisk = cleanVectorCache(diskVectors, tombstone)
            if (cleanedDisk != diskVectors && !PrologueHerStore.saveVectors(context, cleanedDisk)) {
                error("failed to save cleaned vectors")
            }
            PrologueHerStores.vectorCache = cleanVectorCache(PrologueHerStores.vectorCache, tombstone)

            // 2. Graph sidecar and cache: rebuild the target Scope from current State.
            val graphStore = PrologueHerRuntime.memoryGraphStore(context)
            val targetGraph = PrologueHerMemoryGraph.build(committedState, tombstone.scopeId, now)
            graphStore.saveGraph(targetGraph).getOrThrow()
            PrologueHerStores.memoryGraphs = PrologueHerStores.memoryGraphs - tombstone.scopeId +
                (tombstone.scopeId to targetGraph)

            // 3. TTL recall runtime, L0 reflex and diagnostic trace references.
            PrologueHerRecallRuntime.clearScope(tombstone.scopeId)
            PrologueHerMemoryReflex.clearScope(tombstone.scopeId)
            PrologueHerMemoryTrace.eraseReferences(tombstone)
            PrologueHerDebugStore.eraseReferences(context, tombstone).getOrThrow()

            // 4. Encrypted backups are rewritten, never globally deleted, so other
            //    Scopes remain restorable and erased content cannot be resurrected.
            val backupDir = File(File(context.filesDir, "her"), "backup")
            rewriteBackupDirectory(backupDir, tombstone, now).getOrThrow()
        }
    }

    private val backupGson = GsonBuilder().disableHtmlEscaping().create()

    internal suspend fun rewriteBackupDirectory(
        backupDir: File,
        tombstone: HerMemoryErasureTombstone,
        now: Long = System.currentTimeMillis()
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!backupDir.isDirectory) return@runCatching
            val files = backupDir.listFiles()?.filter { it.isFile && it.name.endsWith(".enc") }.orEmpty()
            for (file in files) {
                val original = file.readBytes()
                val state = PrologueHerMigration.parseStateRaw(
                    PrologueHerCrypto.decryptText(original)
                )
                val cleaned = cleanBackupState(state, tombstone, now)
                val rewritten = PrologueHerCrypto.encryptText(backupGson.toJson(cleaned))
                PrologueHerAtomicFile.writeBlocking(file, rewritten)
            }
        }
    }
}
