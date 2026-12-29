package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_BINDING_REVOKED
import com.dsh.unzip.ui.her.HerBehaviorMigrationState
import com.dsh.unzip.ui.her.HerBindingAudit
import com.dsh.unzip.ui.her.HerPersona
import com.dsh.unzip.ui.her.HerSettings
import com.dsh.unzip.ui.her.HerState
import moe.ouom.neriplayer.receipt.HerAccessHandle
import moe.ouom.neriplayer.receipt.core.TrustedAccessRegistry
import moe.ouom.neriplayer.receipt.core.internal.store.HerCommitAck
import moe.ouom.neriplayer.receipt.core.internal.store.HerCommitState
import moe.ouom.neriplayer.receipt.core.internal.store.HerTrustedStateStore
import java.util.UUID

internal sealed interface HerStateAuthorityResult {
    data class Committed(val state: HerState, val revision: Long, val txId: String) : HerStateAuthorityResult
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

    private suspend fun commit(
        handle: HerAccessHandle,
        expectedRevision: Long?,
        requiredPermission: String,
        transform: (HerState) -> HerState
    ): HerStateAuthorityResult {
        if (!access.authorize(handle, requiredPermission)) {
            return HerStateAuthorityResult.Denied("access_or_permission_rejected")
        }
        val current = state
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return HerStateAuthorityResult.Conflict(current.stateRevision)
        }
        val nextRaw = transform(current)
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
    }
}
