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

    /** Rewrites an old backup State by applying the same deterministic erasure. */
    fun cleanBackupState(
        state: HerState,
        tombstone: HerMemoryErasureTombstone,
        now: Long = System.currentTimeMillis()
    ): HerState = eraseMemoryFromState(
        state, tombstone.scopeId, tombstone.memoryId, "backup_erasure", now
    )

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
