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

    private suspend fun updateInternal(
        access: HerAccessContext,
        reason: String = "management",
        expectedRevision: Long? = null,
        requiredAdminCapabilities: Set<String> = emptySet(),
        transform: (HerState) -> HerState
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        managementAccessFailure(current, access, requiredAdminCapabilities)?.let { return@withLock it }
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

    suspend fun updateSettings(
        access: HerAccessContext,
        reason: String,
        expectedRevision: Long? = null,
        transform: (HerSettings) -> HerSettings
    ): HerStateCommitResult = updateInternal(access, reason, expectedRevision) { state ->
        state.copy(settings = transform(state.settings))
    }

    suspend fun updatePersona(
        access: HerAccessContext,
        reason: String,
        expectedRevision: Long? = null,
        transform: (HerPersona) -> HerPersona
    ): HerStateCommitResult = updateInternal(access, reason, expectedRevision) { state ->
        state.copy(persona = transform(state.persona))
    }

    suspend fun revokeBinding(
        access: HerAccessContext,
        bindingId: String,
        reason: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult = updateInternal(access, "binding.revoke", expectedRevision) { state ->
        val binding = state.identity.bindings.firstOrNull { it.id == bindingId }
            ?: return@updateInternal state
        if (binding.bindingStatus == HER_BINDING_REVOKED) return@updateInternal state
        val now = System.currentTimeMillis()
        state.copy(
            identity = state.identity.copy(
                bindings = state.identity.bindings.map {
                    if (it.id == bindingId) {
                        it.copy(
                            bindingStatus = HER_BINDING_REVOKED,
                            permissionVersion = it.permissionVersion + 1L,
                            revokedAt = now,
                            revokeReason = reason,
                            updatedAt = now
                        )
                    } else it
                },
                bindingAudit = state.identity.bindingAudit + HerBindingAudit(
                    bindingId = bindingId,
                    event = "REVOKED",
                    actor = "local_owner",
                    oldStatus = binding.bindingStatus,
                    newStatus = HER_BINDING_REVOKED,
                    reason = reason,
                    createdAt = now
                )
            )
        )
    }

    suspend fun updateCharacterSamples(
        access: HerAccessContext,
        characterInstanceId: String,
        reason: String,
        expectedRevision: Long? = null,
        transform: (List<HerDialogueSample>) -> List<HerDialogueSample>
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        return updateInternal(access, reason, expectedRevision) { state ->
            check(state.characterInstanceId == characterInstanceId) { "character instance mismatch" }
            val requested = transform(state.dialogueSamples)
            check(requested.all {
                it.characterInstanceId == null || it.characterInstanceId == characterInstanceId
            }) { "sample character instance mismatch" }
            val transformed = requested.map {
                it.copy(characterInstanceId = characterInstanceId)
            }
            val error = validateCharacterSamples(transformed, state, characterInstanceId)
            check(error == null) { error ?: "invalid character samples" }
            state.copy(dialogueSamples = transformed)
        }
    }

    private fun validateCharacterSamples(
        samples: List<HerDialogueSample>,
        state: HerState,
        characterInstanceId: String
    ): String? {
        val allowedClasses = setOf(
            HER_SAMPLE_CLASS_CHARACTER,
            HER_SAMPLE_CLASS_PRIVATE,
            HER_SAMPLE_CLASS_GROUP,
            HER_SAMPLE_CLASS_UNKNOWN
        )
        val allowedReview = setOf("candidate", "approved", "rejected")
        val allowedProvenance = setOf(
            HER_PROVENANCE_VERIFIED,
            HER_PROVENANCE_APPROXIMATE,
            HER_PROVENANCE_UNKNOWN,
            HER_PROVENANCE_LEGACY_QQ_UNVERIFIED
        )
        val scopes = state.identity.scopes.associateBy { it.id }
        for (sample in samples) {
            if (sample.characterInstanceId != characterInstanceId) return "sample character instance mismatch"
            if (sample.sampleClass !in allowedClasses) return "invalid sample class"
            if (sample.reviewStatus !in allowedReview) return "invalid sample review status"
            if (sample.provenanceStatus !in allowedProvenance) return "invalid sample provenance status"
            if (sample.provenanceStatus == HER_PROVENANCE_QUARANTINED) return "quarantined sample provenance"
            if (sample.reviewStatus == "approved" &&
                sample.provenanceStatus !in setOf(HER_PROVENANCE_VERIFIED, HER_PROVENANCE_APPROXIMATE)
            ) return "unverified sample cannot be approved"
            val scope = sample.scopeId.takeIf { it.isNotBlank() }?.let { scopes[it] }
            when (sample.sampleClass) {
                HER_SAMPLE_CLASS_UNKNOWN -> {
                    if (sample.scopeId.isNotBlank()) return "unknown sample must not have a scope"
                    if (sample.provenanceStatus != HER_PROVENANCE_UNKNOWN) return "unknown sample provenance must be unknown"
                    if (sample.reviewStatus == "approved") return "unknown sample cannot be approved"
                }
                HER_SAMPLE_CLASS_CHARACTER -> {
                    if (sample.reviewStatus == "approved" &&
                        sample.provenanceStatus != HER_PROVENANCE_VERIFIED
                    ) return "unverified character sample cannot be approved"
                    if (sample.scopeId.isNotBlank() &&
                        (scope == null || scope.type != HER_SCOPE_TYPE_CHARACTER ||
                            scope.characterInstanceId != characterInstanceId)
                    ) return "character sample scope invalid"
                }
                HER_SAMPLE_CLASS_PRIVATE -> {
                    if (sample.scopeId.isBlank()) return "private sample requires scope"
                    if (scope == null || scope.type != HER_SCOPE_TYPE_PRIVATE ||
                        scope.characterInstanceId != characterInstanceId ||
                        scope.ownerUserId != state.identity.ownerUserId
                    ) return "private sample scope invalid"
                    if (sample.reviewStatus == "approved" &&
                        sample.provenanceStatus == HER_PROVENANCE_LEGACY_QQ_UNVERIFIED
                    ) return "legacy qq sample cannot be approved"
                }
                HER_SAMPLE_CLASS_GROUP -> {
                    if (sample.scopeId.isBlank()) return "group sample requires scope"
                    if (scope == null || scope.type != HER_SCOPE_TYPE_GROUP ||
                        scope.characterInstanceId != characterInstanceId ||
                        scope.externalGroupId.isNullOrBlank()
                    ) return "group sample scope invalid"
                }
            }
        }
        return null
    }

    suspend fun updateQuarantine(
        access: HerAccessContext,
        reason: String,
        expectedRevision: Long? = null,
        requiredCapability: String,
        transform: (HerState) -> HerState
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = reason,
        expectedRevision = expectedRevision,
        requiredAdminCapabilities = setOf(requiredCapability),
        transform = transform
    )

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
        val channel = current.identity.channels.firstOrNull { it.id == access.channelId }
            ?: return@withLock HerStateCommitResult.AccessStale("channel no longer exists")
        val authorized = when (val resolution = resolveScopeInState(
            current,
            access.characterInstanceId,
            channel.channelType,
            channel.externalAccountId
        )) {
            is HerScopeResolution.Granted -> resolution.access
            else -> return@withLock HerStateCommitResult.AccessStale("access no longer resolves")
        }
        val targetScopeId = authorized.scopeId
        if (targetScopeId == null ||
            authorized.grants.none {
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
        val normalized = fillNewRecordScopes(transformed, current, authorized)
        validateOrdinaryScopeWrite(
            current = current,
            transformed = normalized,
            authorizedScopeId = targetScopeId,
            channelType = channel.channelType
        )?.let { reason ->
            return@withLock HerStateCommitResult.PermissionDenied(reason)
        }
        val next = normalized.copy(stateRevision = current.stateRevision + 1)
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
        access: HerAccessContext,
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
        managementAccessFailure(current, access)?.let { return@withLock it }
        if (newState.characterInstanceId != current.characterInstanceId) {
            return@withLock HerStateCommitResult.PermissionDenied("replace character instance mismatch")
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
            HerStateReadResult.NotFound -> PrologueHerStateFactory.newLocalState()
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

private fun managementAccessFailure(
    current: HerState,
    access: HerAccessContext,
    requiredAdminCapabilities: Set<String> = emptySet()
): HerStateCommitResult? {
    return when (val validation = validateAccessInState(current, access)) {
        HerAccessValidation.Valid -> {
            if (!access.canManageOwner()) {
                HerStateCommitResult.PermissionDenied("owner/admin management capability required")
            } else if (requiredAdminCapabilities.any { it !in access.adminCapabilities }) {
                HerStateCommitResult.PermissionDenied("required owner/admin capability missing")
            } else null
        }
        is HerAccessValidation.Invalid -> {
            if (validation.reason.startsWith("stale:")) {
                HerStateCommitResult.AccessStale(validation.reason, validation.currentStatus)
            } else {
                HerStateCommitResult.PermissionDenied(validation.reason)
            }
        }
    }
}

private fun fillNewRecordScopes(
    transformed: HerState,
    current: HerState,
    access: HerAccessContext
): HerState {
    val scopeId = access.scopeId ?: return transformed
    val oldMessageIds = current.messages.mapTo(HashSet()) { it.id }
    val oldMemoryIds = current.memories.mapTo(HashSet()) { it.id }
    val oldEventIds = current.events.mapTo(HashSet()) { it.id }
    val oldDiaryIds = current.diaries.mapTo(HashSet()) { it.id }
    val oldReflectionIds = current.reflections.mapTo(HashSet()) { it.id }
    val oldSelfIds = current.selfVersions.mapTo(HashSet()) { it.id }
    val oldSampleIds = current.dialogueSamples.mapTo(HashSet()) { it.id }
    val oldEvalIds = current.evaluationSamples.mapTo(HashSet()) { it.id }

    return transformed.copy(
        messages = transformed.messages.map {
            if (it.id !in oldMessageIds && it.scopeId.isBlank()) {
                it.copy(
                    scopeId = scopeId,
                    channelId = it.channelId.ifBlank { access.channelId },
                    conversationId = it.conversationId.ifBlank {
                        access.conversationId ?: access.channelId
                    }
                )
            } else it
        },
        memories = transformed.memories.map {
            if (it.id !in oldMemoryIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        events = transformed.events.map {
            if (it.id !in oldEventIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        diaries = transformed.diaries.map {
            if (it.id !in oldDiaryIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        reflections = transformed.reflections.map {
            if (it.id !in oldReflectionIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        selfVersions = transformed.selfVersions.map {
            if (it.id !in oldSelfIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        dialogueSamples = transformed.dialogueSamples.map {
            if (it.id !in oldSampleIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        evaluationSamples = transformed.evaluationSamples.map {
            if (it.id !in oldEvalIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        }
    )
}

private fun validateOrdinaryScopeWrite(
    current: HerState,
    transformed: HerState,
    authorizedScopeId: String,
    channelType: String
): String? {
    if (transformed.identity != current.identity) return "identity/binding/epoch fields are management-only"
    if (transformed.characterInstanceId != current.characterInstanceId) return "character instance is management-only"
    if (transformed.schemaVersion != current.schemaVersion) return "schema version is management-only"
    if (transformed.legacyMigrationVersion != current.legacyMigrationVersion) return "legacy migration version is management-only"
    if (transformed.lastMigrationId != current.lastMigrationId) return "last migration id is management-only"
    if (transformed.migrationAudits != current.migrationAudits) return "migration audits are management-only"
    if (transformed.quarantine != current.quarantine) return "quarantine is management-only"
    if (transformed.dialogueSamples != current.dialogueSamples) {
        return "dialogue samples require the owner character sample management API"
    }
    if (transformed.stateRevision != current.stateRevision) return "stateRevision is management-only"
    if (transformed.persona != current.persona) return "persona is management-only"
    if (transformed.settings != current.settings) return "settings are management-only"
    if (transformed.examples != current.examples) return "legacy examples are management-only"
    if (transformed.dynamicState != current.dynamicState && channelType == HER_CHANNEL_QQ_GROUP) {
        return "group scope cannot modify global dynamic/private relationship state"
    }
    val errors = listOf(
        validateScopedList("messages", current.messages, transformed.messages, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memories", current.memories, transformed.memories, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("events", current.events, transformed.events, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("diaries", current.diaries, transformed.diaries, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("reflections", current.reflections, transformed.reflections, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("selfVersions", current.selfVersions, transformed.selfVersions, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("dialogueSamples", current.dialogueSamples, transformed.dialogueSamples, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("evaluationSamples", current.evaluationSamples, transformed.evaluationSamples, { it.id }, { it.scopeId }, authorizedScopeId)
    )
    return errors.firstOrNull { it != null }
}

private fun <T> validateScopedList(
    name: String,
    before: List<T>,
    after: List<T>,
    idOf: (T) -> String,
    scopeOf: (T) -> String,
    authorizedScopeId: String
): String? {
    val beforeById = before.associateBy(idOf)
    if (beforeById.size != before.size) return "$name contains duplicate ids"
    val afterById = after.associateBy(idOf)
    if (afterById.size != after.size) return "$name contains duplicate ids"
    for ((id, old) in beforeById) {
        val new = afterById[id]
        if (new == null) {
            if (scopeOf(old) != authorizedScopeId) {
                return "$name cannot delete a record outside authorized scope"
            }
        } else if (new != old) {
            if (scopeOf(old) != authorizedScopeId || scopeOf(new) != authorizedScopeId) {
                return "$name cannot modify a record outside authorized scope"
            }
        }
    }
    for ((id, new) in afterById) {
        if (id !in beforeById && scopeOf(new) != authorizedScopeId) {
            return "$name cannot add a record outside authorized scope"
        }
    }
    return null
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
