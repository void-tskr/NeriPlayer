package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_BINDING_REVOKED
import com.dsh.unzip.ui.her.HER_MEMORY_CONTENT_MAX
import com.dsh.unzip.ui.her.HER_MEMORY_LAYER_L1
import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_ACTIVE
import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_CANDIDATE
import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_EXPIRED
import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_REVOKED
import com.dsh.unzip.ui.her.HER_MEMORY_MAX_RECORDS
import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_ACTION_CONFIRM
import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_ACTION_CREATE
import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_ACTION_REVOKE
import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_ACTION_UPDATE
import com.dsh.unzip.ui.her.HER_MEMORY_SOURCE_USER_STATEMENT
import com.dsh.unzip.ui.her.HER_PROVENANCE_APPROXIMATE
import com.dsh.unzip.ui.her.HER_PROVENANCE_UNKNOWN
import com.dsh.unzip.ui.her.HER_SCOPE_TYPE_PRIVATE
import com.dsh.unzip.ui.her.HerBehaviorMigrationState
import com.dsh.unzip.ui.her.HerBindingAudit
import com.dsh.unzip.ui.her.HerDiary
import com.dsh.unzip.ui.her.HerMemory
import com.dsh.unzip.ui.her.HerPersona
import com.dsh.unzip.ui.her.HerSourceMessageRef
import com.dsh.unzip.ui.her.newHerId
import com.dsh.unzip.ui.her.HerReflection
import com.dsh.unzip.ui.her.HerSelfVersion
import moe.ouom.neriplayer.receipt.core.internal.innerworld.PrologueHerInnerWorld
import moe.ouom.neriplayer.receipt.core.internal.motivation.TrustedOutreachSupport
import moe.ouom.neriplayer.receipt.core.internal.pairing.HerPairingCreateOutcome
import moe.ouom.neriplayer.receipt.core.internal.pairing.HerPairingRedeemOutcome
import moe.ouom.neriplayer.receipt.core.internal.pairing.PrologueHerQqPairing
import com.dsh.unzip.ui.her.HerSettings
import com.dsh.unzip.ui.her.HerState
import com.dsh.unzip.ui.her.memoryContentHash
import com.dsh.unzip.ui.her.memoryNormalizedKey
import com.dsh.unzip.ui.her.normalizeMemoryKind
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.receipt.HerAccessHandle
import moe.ouom.neriplayer.receipt.core.TrustedAccessRegistry
import moe.ouom.neriplayer.receipt.core.internal.store.HerCommitAck
import moe.ouom.neriplayer.receipt.core.internal.store.HerCommitState
import moe.ouom.neriplayer.receipt.core.internal.store.HerTrustedStateStore
import java.util.UUID

internal sealed interface HerStateAuthorityResult {
    data class Committed(val state: HerState, val revision: Long, val txId: String, val payload: String? = null) : HerStateAuthorityResult
    data class Conflict(val currentRevision: Long) : HerStateAuthorityResult
    data class Denied(val reason: String) : HerStateAuthorityResult
    data class NotCommitted(val txId: String, val reason: String) : HerStateAuthorityResult
    data class Indeterminate(val txId: String, val reason: String) : HerStateAuthorityResult
}

internal sealed interface HerStateRecoveryResult {
    data class Loaded(val state: HerState, val ack: HerCommitAck) : HerStateRecoveryResult
    data class Indeterminate(val ack: HerCommitAck) : HerStateRecoveryResult
    data class DecodeFailed(val ack: HerCommitAck) : HerStateRecoveryResult
}

/**
 * Core-owned State authority primitive. It holds the authoritative in-memory
 * snapshot, enforces handle permission/CAS/ordinary diff guard, and only
 * publishes a new snapshot after HerTrustedStateStore proves COMMITTED.
 * Encoding/encryption is injected by the core storage composition; this class
 * never exposes raw State to app-api.
 */
internal class TrustedStateAuthority(
    initialState: HerState,
    private val store: HerTrustedStateStore,
    private val access: TrustedAccessRegistry,
    private val encode: (HerState) -> ByteArray,
    private val decode: (ByteArray) -> HerState? = { null },
    private val txIdGenerator: () -> String = { "tx-" + UUID.randomUUID() },
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private var state: HerState = initialState
    private val initial: HerState = initialState
    private val mutex = Mutex()
    private class Rejection(val reason: String) : RuntimeException(reason)

    /**
     * Startup recovery: reconcile StateStore journal/readback first; only a
     * non-indeterminate durable decode may become the authoritative snapshot.
     * Missing State bytes preserve the initial empty snapshot; decode failure is
     * fail-closed INDETERMINATE and never publishes partial/garbage State.
     */
    suspend fun loadAndReconcile(): HerStateRecoveryResult {
        val ack = store.recover()
        if (ack.state == HerCommitState.INDETERMINATE) return HerStateRecoveryResult.Indeterminate(ack)
        val bytes = store.readStateBytes()
        if (bytes == null) {
            state = initial
            return HerStateRecoveryResult.Loaded(initial, ack)
        }
        val decoded = decode(bytes) ?: return HerStateRecoveryResult.DecodeFailed(ack)
        state = decoded
        return HerStateRecoveryResult.Loaded(decoded, ack)
    }

    fun snapshot(): HerState = state

    suspend fun updateSettings(
        handle: HerAccessHandle,
        settings: HerSettings,
        expectedRevision: Long?
    ): HerStateAuthorityResult = commit(handle, expectedRevision, "state.admin") { current ->
        current.copy(settings = settings)
    }

    suspend fun updatePersona(
        handle: HerAccessHandle,
        persona: HerPersona,
        expectedRevision: Long?
    ): HerStateAuthorityResult = commit(handle, expectedRevision, "state.admin") { current ->
        current.copy(persona = persona)
    }

    suspend fun revokeBinding(
        handle: HerAccessHandle,
        bindingId: String,
        reason: String,
        expectedRevision: Long?
    ): HerStateAuthorityResult = commit(handle, expectedRevision, "state.admin") { current ->
        val binding = current.identity.bindings.firstOrNull { it.id == bindingId }
            ?: return@commit current
        if (binding.bindingStatus == HER_BINDING_REVOKED) return@commit current
        val now = clock()
        current.copy(
            identity = current.identity.copy(
                bindings = current.identity.bindings.map {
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
                bindingAudit = current.identity.bindingAudit + HerBindingAudit(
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

    suspend fun setBehaviorEnabled(
        handle: HerAccessHandle,
        enabled: Boolean,
        expectedRevision: Long?
    ): HerStateAuthorityResult = commit(handle, expectedRevision, "state.admin") { current ->
        current.copy(
            settings = current.settings.copy(behaviorEnabled = enabled),
            behavior = current.behavior.copy(
                migrationState = if (enabled) HerBehaviorMigrationState.CONFIRMED
                else HerBehaviorMigrationState.DECLINED
            )
        )
    }

    suspend fun setMessageDraft(
        handle: HerAccessHandle,
        messageId: String,
        content: String,
        expectedRevision: Long?
    ): HerStateAuthorityResult = commit(handle, expectedRevision, "state.write") { current ->
        if (current.messages.none { it.id == messageId }) return@commit current
        current.copy(
            messages = current.messages.map {
                if (it.id == messageId) it.copy(content = content) else it
            }
        )
    }

    suspend fun addMemory(
        handle: HerAccessHandle,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val text = content.trim()
            if (text.isBlank()) throw Rejection("memory_content_blank")
            if (current.memories.size >= HER_MEMORY_MAX_RECORDS) throw Rejection("memory_capacity_exceeded")
            val normalizedKind = normalizeMemoryKind(kind)
            val memory = HerMemory(
                kind = normalizedKind,
                content = text.take(HER_MEMORY_CONTENT_MAX),
                importance = importance.coerceIn(1, 5),
                scopeId = scopeId,
                provenanceStatus = HER_PROVENANCE_UNKNOWN,
                userConfirmed = confirmed,
                createdAt = clock(),
                updatedAt = clock(),
                layer = HER_MEMORY_LAYER_L1,
                lifecycle = if (confirmed) HER_MEMORY_LIFECYCLE_ACTIVE else HER_MEMORY_LIFECYCLE_CANDIDATE,
                sourceNature = HER_MEMORY_SOURCE_USER_STATEMENT,
                layerOrigin = "manual",
                lifecycleChangedAt = clock(),
                contentHash = memoryContentHash(text.take(HER_MEMORY_CONTENT_MAX), scopeId, HER_MEMORY_LAYER_L1),
                normalizedKey = memoryNormalizedKey(text.take(HER_MEMORY_CONTENT_MAX), scopeId, HER_MEMORY_LAYER_L1, normalizedKind)
            )
            val (revisions, audits) = appendMemoryRevision(
                current.memoryRevisions,
                current.memoryRevisionTrimAudits,
                memory.toTrustedRevision(HER_MEMORY_REVISION_ACTION_CREATE, clock(), "user add"),
                clock()
            )
            current.copy(
                memories = current.memories + memory,
                memoryRevisions = revisions,
                memoryRevisionTrimAudits = audits
            )
        }
    }

    suspend fun updateMemory(
        handle: HerAccessHandle,
        id: String,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val old = current.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
                ?: throw Rejection("memory_not_found")
            if (old.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED || old.lifecycle == HER_MEMORY_LIFECYCLE_EXPIRED) {
                throw Rejection("memory_revoked_or_expired")
            }
            val text = content.trim()
            if (text.isBlank()) throw Rejection("memory_content_blank")
            val newKind = normalizeMemoryKind(kind)
            val newImportance = importance.coerceIn(1, 5)
            val contentChanged = text != old.content || newKind != old.kind || newImportance != old.importance
            if (!contentChanged && old.userConfirmed == confirmed) return@commit current
            val updated = old.copy(
                content = text.take(HER_MEMORY_CONTENT_MAX),
                kind = newKind,
                importance = newImportance,
                userConfirmed = confirmed,
                provenanceStatus = if (contentChanged) {
                    if (old.sourceMessageIds.isNotEmpty()) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN
                } else old.provenanceStatus,
                updatedAt = clock(),
                lifecycle = if (!contentChanged && old.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE && confirmed) {
                    HER_MEMORY_LIFECYCLE_ACTIVE
                } else old.lifecycle,
                lifecycleChangedAt = if (!contentChanged && old.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE && confirmed) {
                    clock()
                } else old.lifecycleChangedAt,
                contentHash = memoryContentHash(text.take(HER_MEMORY_CONTENT_MAX), scopeId, old.layer),
                normalizedKey = memoryNormalizedKey(text.take(HER_MEMORY_CONTENT_MAX), scopeId, old.layer, newKind),
                memoryVersion = old.memoryVersion + 1
            )
            val action = if (contentChanged) HER_MEMORY_REVISION_ACTION_UPDATE else HER_MEMORY_REVISION_ACTION_CONFIRM
            val (revisions, audits) = appendMemoryRevision(
                current.memoryRevisions,
                current.memoryRevisionTrimAudits,
                updated.toTrustedRevision(action, clock(), "user edit"),
                clock()
            )
            current.copy(
                memories = current.memories.map { if (it.id == id) updated else it },
                memoryRevisions = revisions,
                memoryRevisionTrimAudits = audits
            )
        }
    }

    suspend fun confirmMemory(
        handle: HerAccessHandle,
        id: String,
        confirmed: Boolean,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val old = current.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
                ?: throw Rejection("memory_not_found")
            if (old.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED || old.lifecycle == HER_MEMORY_LIFECYCLE_EXPIRED) {
                throw Rejection("memory_revoked_or_expired")
            }
            if (old.userConfirmed == confirmed) return@commit current
            val activate = confirmed && old.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE
            val updated = old.copy(
                userConfirmed = confirmed,
                lifecycle = if (activate) HER_MEMORY_LIFECYCLE_ACTIVE else old.lifecycle,
                lifecycleChangedAt = if (activate) clock() else old.lifecycleChangedAt,
                updatedAt = clock(),
                memoryVersion = old.memoryVersion + 1
            )
            val (revisions, audits) = appendMemoryRevision(
                current.memoryRevisions,
                current.memoryRevisionTrimAudits,
                updated.toTrustedRevision(HER_MEMORY_REVISION_ACTION_CONFIRM, clock(), "user confirm"),
                clock()
            )
            current.copy(
                memories = current.memories.map { if (it.id == id) updated else it },
                memoryRevisions = revisions,
                memoryRevisionTrimAudits = audits
            )
        }
    }

    suspend fun revokeMemory(
        handle: HerAccessHandle,
        id: String,
        reason: String,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val old = current.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
                ?: throw Rejection("memory_not_found")
            if (old.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED || old.revokedAt != null) return@commit current
            val updated = old.copy(
                revokedAt = clock(),
                lifecycle = HER_MEMORY_LIFECYCLE_REVOKED,
                lifecycleChangedAt = clock(),
                updatedAt = clock(),
                memoryVersion = old.memoryVersion + 1
            )
            val (revisions, audits) = appendMemoryRevision(
                current.memoryRevisions,
                current.memoryRevisionTrimAudits,
                updated.toTrustedRevision(HER_MEMORY_REVISION_ACTION_REVOKE, clock(), reason),
                clock()
            )
            current.copy(
                memories = current.memories.map { if (it.id == id) updated else it },
                memoryRevisions = revisions,
                memoryRevisionTrimAudits = audits
            )
        }
    }

    private fun isPrivateScope(state: HerState, scopeId: String): Boolean =
        state.identity.scopes.any {
            it.id == scopeId && it.type == HER_SCOPE_TYPE_PRIVATE &&
                it.characterInstanceId == state.characterInstanceId &&
                it.ownerUserId == state.identity.ownerUserId
        }

    suspend fun upsertDiary(
        handle: HerAccessHandle,
        day: String,
        content: String,
        sourceMessageIds: List<String>,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val text = content.trim()
            if (text.isBlank()) throw Rejection("diary_content_blank")
            val resolved = TrustedExtractionSources.resolve(
                sourceMessageIds,
                current.messages.filter { it.scopeId == scopeId }
            )
            val existing = current.diaries.firstOrNull { it.date == day && it.scopeId == scopeId }
            val oldDetails = existing?.sources.orEmpty().ifEmpty {
                existing?.sourceMessageIds.orEmpty().map {
                    HerSourceMessageRef(
                        messageId = it,
                        channelId = existing?.sourceChannelId.orEmpty(),
                        conversationId = existing?.sourceConversationId.orEmpty()
                    )
                }
            }
            val mergedSources = (oldDetails + resolved.sources).distinctBy { it.messageId }
            val mergedIds = (existing?.sourceMessageIds.orEmpty() + resolved.messageIds).distinct()
            val channelIds = mergedSources.map { it.channelId }.filter { it.isNotBlank() }.distinct()
            val conversationIds = mergedSources.map { it.conversationId }.filter { it.isNotBlank() }.distinct()
            val channelId = when {
                channelIds.size == 1 -> channelIds.single()
                channelIds.isEmpty() -> existing?.sourceChannelId.orEmpty()
                else -> ""
            }
            val conversationId = when {
                conversationIds.size == 1 -> conversationIds.single()
                conversationIds.isEmpty() -> existing?.sourceConversationId.orEmpty()
                else -> ""
            }
            val now = clock()
            val diary = HerDiary(
                id = existing?.id ?: newHerId("diary"),
                date = day,
                content = text,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                scopeId = scopeId,
                sourceMessageIds = mergedIds,
                sources = mergedSources,
                sourceChannelId = channelId,
                sourceConversationId = conversationId,
                provenanceStatus = if (mergedIds.isNotEmpty()) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN
            )
            current.copy(
                diaries = (current.diaries.filterNot { it.date == day && it.scopeId == scopeId } + diary)
                    .sortedByDescending { it.date }
            )
        }
    }

    suspend fun recordSelfVersion(
        handle: HerAccessHandle,
        content: String,
        note: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        sourceDiaryId: String?,
        sourceMessageIds: List<String>,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val text = content.trim()
            if (text.isBlank()) throw Rejection("self_content_blank")
            val validMemories = sourceMemoryIds.filter { id ->
                current.memories.any {
                    it.id == id && it.scopeId == scopeId && it.revokedAt == null && it.supersededBy.isNullOrBlank()
                }
            }.distinct()
            val validEvents = sourceEventIds.filter { id ->
                current.events.any { it.id == id && it.scopeId == scopeId }
            }.distinct()
            val validMessages = TrustedExtractionSources.resolve(
                sourceMessageIds,
                current.messages.filter { it.scopeId == scopeId }
            ).messageIds
            val validDiaryId = sourceDiaryId?.takeIf { id ->
                current.diaries.any { it.id == id && it.scopeId == scopeId }
            }
            val hasEvidence = validMemories.isNotEmpty() || validEvents.isNotEmpty() ||
                validMessages.isNotEmpty() || validDiaryId != null
            val selfVersion = HerSelfVersion(
                content = text,
                note = note.trim(),
                createdAt = clock(),
                scopeId = scopeId,
                sourceMemoryIds = validMemories,
                sourceEventIds = validEvents,
                sourceDiaryId = validDiaryId,
                sourceMessageIds = validMessages,
                provenanceStatus = if (hasEvidence) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN
            )
            current.copy(selfVersions = current.selfVersions + selfVersion)
        }
    }

    suspend fun recordReflection(
        handle: HerAccessHandle,
        periodStart: Long,
        periodEnd: Long,
        content: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            val text = content.trim()
            if (text.isBlank()) throw Rejection("reflection_content_blank")
            val validMemories = current.memories.filter {
                it.id in sourceMemoryIds && it.scopeId == scopeId &&
                    it.revokedAt == null && it.supersededBy.isNullOrBlank()
            }
            val validEvents = current.events.filter {
                it.id in sourceEventIds && it.scopeId == scopeId
            }
            if (validMemories.isEmpty() && validEvents.isEmpty()) return@commit current
            val channelIds = (
                validMemories.flatMap { memory ->
                    listOf(memory.sourceChannelId) + memory.sources.map { it.channelId }
                } + validEvents.flatMap { event ->
                    listOf(event.sourceChannelId) + event.sources.map { it.channelId }
                }
            ).filter { it.isNotBlank() }.distinct()
            val reflection = HerReflection(
                periodStart = periodStart,
                periodEnd = periodEnd,
                content = text,
                sourceMemoryIds = validMemories.map { it.id },
                sourceEventIds = validEvents.map { it.id },
                createdAt = clock(),
                scopeId = scopeId,
                sourceChannelIds = channelIds,
                provenanceStatus = HER_PROVENANCE_APPROXIMATE
            )
            val withReflection = current.copy(reflections = (current.reflections + reflection).takeLast(30))
            PrologueHerInnerWorld.reflect(
                withReflection, scopeId, text, validMemories.map { it.id }, validEvents.map { it.id },
                clock(), reflection.id
            ).first
        }
    }

    suspend fun setOutreachOptOut(
        handle: HerAccessHandle,
        scopeId: String,
        optOut: Boolean,
        expectedRevision: Long?
    ): HerStateAuthorityResult = commit(handle, expectedRevision, "state.admin") { current ->
        if (!isPrivateScope(current, scopeId)) return@commit current
        val ownerId = current.identity.scopes.firstOrNull { it.id == scopeId }?.ownerUserId
        TrustedOutreachSupport.setOutreachOptOut(
            state = current,
            scopeId = scopeId,
            optOut = optOut,
            source = "owner_command",
            reason = if (optOut) "outreach_refused" else "outreach_restored",
            actor = "local_owner:" + (ownerId ?: ""),
            now = clock()
        )
    }

    suspend fun eraseMemory(
        handle: HerAccessHandle,
        memoryId: String,
        reason: String,
        now: Long?,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        val scopeId = access.scopeIdOf(handle) ?: return HerStateAuthorityResult.Denied("missing_scope")
        return commit(handle, expectedRevision, "state.write") { current ->
            if (!isPrivateScope(current, scopeId)) throw Rejection("private_scope_required")
            eraseMemoryFromState(current, scopeId, memoryId, reason, now ?: clock())
        }
    }

    suspend fun createQqPairingSession(
        handle: HerAccessHandle,
        now: Long?,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        var payload: String? = null
        val result = commit(handle, expectedRevision, "state.admin") { current ->
            val localChannelId = current.identity.channels.firstOrNull {
                it.characterInstanceId == current.characterInstanceId && it.channelType == com.dsh.unzip.ui.her.HER_CHANNEL_LOCAL
            }?.id
            val (next, outcome) = PrologueHerQqPairing.createSession(current, localChannelId, now ?: clock())
            when (outcome) {
                is HerPairingCreateOutcome.Created -> {
                    payload = outcome.command
                    next
                }
                is HerPairingCreateOutcome.Rejected -> throw Rejection(outcome.reason)
            }
        }
        return if (result is HerStateAuthorityResult.Committed) result.copy(payload = payload) else result
    }

    suspend fun redeemQqPairing(
        handle: HerAccessHandle,
        rawContent: String,
        externalAccountId: String,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        var payload: String? = null
        val result = commit(handle, expectedRevision, "state.admin") { current ->
            val localChannelId = current.identity.channels.firstOrNull {
                it.characterInstanceId == current.characterInstanceId && it.channelType == com.dsh.unzip.ui.her.HER_CHANNEL_LOCAL
            }?.id
            val (next, outcome) = PrologueHerQqPairing.redeem(
                current, localChannelId, rawContent, externalAccountId, clock()
            )
            when (outcome) {
                is HerPairingRedeemOutcome.PendingActivation -> {
                    payload = outcome.bindingId
                    next
                }
                is HerPairingRedeemOutcome.Rejected -> throw Rejection(outcome.reason)
            }
        }
        return if (result is HerStateAuthorityResult.Committed) result.copy(payload = payload) else result
    }

    suspend fun confirmQqPendingBinding(
        handle: HerAccessHandle,
        bindingId: String,
        expectedRevision: Long?
    ): HerStateAuthorityResult {
        return commit(handle, expectedRevision, "state.admin") { current ->
            val localChannelId = current.identity.channels.firstOrNull {
                it.characterInstanceId == current.characterInstanceId && it.channelType == com.dsh.unzip.ui.her.HER_CHANNEL_LOCAL
            }?.id
            val (next, error) = PrologueHerQqPairing.confirm(current, localChannelId, bindingId, clock())
            if (error != null) throw Rejection(error)
            if (next == current) throw Rejection("binding_not_pending_activation")
            next
        }
    }

    private suspend fun commit(
        handle: HerAccessHandle,
        expectedRevision: Long?,
        requiredPermission: String,
        transform: (HerState) -> HerState
    ): HerStateAuthorityResult {
        mutex.lock()
        try {
            if (!access.authorize(handle, requiredPermission)) {
                return HerStateAuthorityResult.Denied("access_or_permission_rejected")
            }
            val current = state
            if (expectedRevision != null && expectedRevision != current.stateRevision) {
                return HerStateAuthorityResult.Conflict(current.stateRevision)
            }
            val nextRaw = try {
                transform(current)
            } catch (rejected: Rejection) {
                return HerStateAuthorityResult.Denied(rejected.reason)
            }
            when (val check = HerProtectedStateGuard.check(current, nextRaw, HerStateMutationAuthority.ORDINARY)) {
                is HerProtectedStateCheck.Denied -> return HerStateAuthorityResult.Denied(check.reason)
                HerProtectedStateCheck.Allowed -> Unit
            }
            val next = nextRaw.copy(stateRevision = current.stateRevision + 1L)
            val txId = txIdGenerator()
            val ack = store.commit(txId, current.stateRevision, encode(next))
            return when (ack.state) {
                HerCommitState.COMMITTED -> {
                    state = next
                    HerStateAuthorityResult.Committed(next, next.stateRevision, ack.txId)
                }
                HerCommitState.NOT_COMMITTED ->
                    HerStateAuthorityResult.NotCommitted(ack.txId, ack.reason)
                HerCommitState.INDETERMINATE ->
                    HerStateAuthorityResult.Indeterminate(ack.txId, ack.reason)
            }
        } finally {
            mutex.unlock()
        }
    }
}
