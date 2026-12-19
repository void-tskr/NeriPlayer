package com.dsh.unzip.ui.her

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal interface HerStateStorage {
    suspend fun load(): HerStateReadResult
    suspend fun save(state: HerState): Result<Unit>
    suspend fun backup(prefix: String): Result<Unit>
}

internal sealed interface HerStateCommitResult {
    data class Committed(
        val state: HerState,
        val revision: Long
    ) : HerStateCommitResult

    data class Conflict(val currentRevision: Long) : HerStateCommitResult
    data class BackupFailed(val cause: Throwable) : HerStateCommitResult
    data class PersistFailed(val cause: Throwable) : HerStateCommitResult
    data class Unavailable(val readResult: HerStateReadResult) : HerStateCommitResult
    data class TransformFailed(val cause: Throwable) : HerStateCommitResult
    data class PermissionDenied(val reason: String) : HerStateCommitResult
    data class AccessStale(val reason: String, val currentStatus: String? = null) : HerStateCommitResult
}

/**
 * Sole in-process owner of HerState. Controller and Service commit through this object;
 * the store mutex only protects individual file operations, this mutex protects state
 * snapshots and commit ordering.
 */
internal class PrologueHerStateCoordinator(
    private val storage: HerStateStorage
) {
    private val mutex = Mutex()
    @Volatile private var state: HerState? = null
    @Volatile private var loadResult: HerStateReadResult? = null
    @Volatile private var loaded = false

    suspend fun load(): HerStateReadResult = mutex.withLock {
        loadLocked()
    }

    suspend fun snapshot(): HerStateReadResult = mutex.withLock {
        val result = loadLocked()
        if (result is HerStateReadResult.NotFound) {
            HerStateReadResult.Success(state ?: HerState())
        } else {
            result
        }
    }

    suspend fun update(
        reason: String = "update",
        expectedRevision: Long? = null,
        transform: (HerState) -> HerState
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        val transformed = try {
            transform(current)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error)
        }
        val next = transformed.copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    suspend fun updateWithAccess(
        access: HerAccessContext,
        expectedRevision: Long? = null,
        reason: String,
        transform: (HerState, HerAccessContext) -> HerState
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        when (val validation = validateAccessInState(current, access)) {
            HerAccessValidation.Valid -> Unit
            is HerAccessValidation.Invalid -> {
                return@withLock if (validation.reason.startsWith("stale:")) {
                    HerStateCommitResult.AccessStale(validation.reason, validation.currentStatus)
                } else {
                    HerStateCommitResult.PermissionDenied(validation.reason)
                }
            }
        }
        val targetScopeId = access.scopeId
        if (targetScopeId == null ||
            access.grants.none {
                it.scopeId == targetScopeId && HER_SCOPE_CAPABILITY_WRITE in it.capabilities
            }
        ) {
            return@withLock HerStateCommitResult.PermissionDenied("target scope has no write grant")
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        val transformed = try {
            transform(current, access)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error)
        }
        val next = transformed.copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    suspend fun replace(
        reason: String,
        newState: HerState,
        expectedRevision: Long? = null,
        backupPrefix: String? = "import"
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        if (backupPrefix != null) {
            val backedUp = withContext(NonCancellable) { storage.backup(backupPrefix) }
            if (backedUp.isFailure) {
                return@withLock HerStateCommitResult.BackupFailed(
                    backedUp.exceptionOrNull() ?: IllegalStateException("backup failed")
                )
            }
        }
        val nextEpoch = maxOf(
            newState.identity.globalEpoch,
            current.identity.globalEpoch + 1L
        )
        val next = newState.copy(
            stateRevision = current.stateRevision + 1,
            identity = newState.identity.copy(globalEpoch = nextEpoch)
        )
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state replace failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    fun currentRevision(): Long? = state?.stateRevision

    private suspend fun loadLocked(): HerStateReadResult {
        if (loaded) return loadResult ?: HerStateReadResult.NotFound
        val result = storage.load()
        loadResult = result
        state = when (result) {
            is HerStateReadResult.Success -> result.state
            HerStateReadResult.NotFound -> PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
            is HerStateReadResult.DecryptionFailed,
            is HerStateReadResult.JsonParseFailed,
            is HerStateReadResult.Corrupted,
            is HerStateReadResult.UnsupportedVersion,
            is HerStateReadResult.MigrationFailed -> null
        }
        loaded = true
        return result
    }
}

internal class PrologueHerStoreStateStorage(
    private val context: Context
) : HerStateStorage {
    override suspend fun load(): HerStateReadResult =
        PrologueHerStore.loadState(context)

    override suspend fun save(state: HerState): Result<Unit> =
        PrologueHerStore.saveState(context, state)

    override suspend fun backup(prefix: String): Result<Unit> =
        PrologueHerStore.backupState(context, prefix).map { Unit }
}

internal object PrologueHerRuntime {
    @Volatile private var coordinator: PrologueHerStateCoordinator? = null

    fun coordinator(context: Context): PrologueHerStateCoordinator {
        coordinator?.let { return it }
        val appContext = context.applicationContext ?: context
        return synchronized(this) {
            coordinator ?: PrologueHerStateCoordinator(
                PrologueHerStoreStateStorage(appContext)
            ).also { coordinator = it }
        }
    }
}
