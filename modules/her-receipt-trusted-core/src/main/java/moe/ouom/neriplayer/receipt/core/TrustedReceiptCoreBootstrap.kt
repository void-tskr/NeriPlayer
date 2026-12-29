package moe.ouom.neriplayer.receipt.core

import android.content.Context
import com.dsh.unzip.ui.her.HerState
import moe.ouom.neriplayer.receipt.HerAccessHandle
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import moe.ouom.neriplayer.receipt.HerReceiptCommand
import moe.ouom.neriplayer.receipt.HerReceiptCommandResult
import moe.ouom.neriplayer.receipt.HerReceiptRuntimeApi
import moe.ouom.neriplayer.receipt.UpdateHerPersona
import moe.ouom.neriplayer.receipt.UpdateHerSettings
import moe.ouom.neriplayer.receipt.RevokeHerBinding
import moe.ouom.neriplayer.receipt.SetHerBehaviorEnabled
import moe.ouom.neriplayer.receipt.SetHerMessageDraft
import moe.ouom.neriplayer.receipt.AddHerMemory
import moe.ouom.neriplayer.receipt.UpdateHerMemory
import moe.ouom.neriplayer.receipt.ConfirmHerMemory
import moe.ouom.neriplayer.receipt.RevokeHerMemory
import moe.ouom.neriplayer.receipt.EraseHerMemory
import moe.ouom.neriplayer.receipt.UpsertHerDiary
import moe.ouom.neriplayer.receipt.RecordHerSelfVersion
import moe.ouom.neriplayer.receipt.RecordHerReflection
import moe.ouom.neriplayer.receipt.SetHerOutreachOptOut
import moe.ouom.neriplayer.receipt.CreateHerQqPairingSession
import moe.ouom.neriplayer.receipt.RedeemHerQqPairing
import moe.ouom.neriplayer.receipt.ConfirmHerQqPendingBinding
import moe.ouom.neriplayer.receipt.core.internal.state.HerStateRecoveryResult
import moe.ouom.neriplayer.receipt.core.internal.state.HerStateAuthorityResult
import moe.ouom.neriplayer.receipt.core.internal.state.TrustedStateAuthority
import moe.ouom.neriplayer.receipt.core.internal.state.TrustedStatePersistence
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.SecureRandom

/** Opaque handle value; only this core registry can create/validate a valid instance. */
internal class TrustedAccessHandle internal constructor(
    val role: HerAccessRole,
    val scopeId: String,
    val permissions: Set<String>,
    val epoch: Long,
    val issuedAt: Long,
    val expiresAt: Long
) : HerAccessHandle {
    private val token: Long = SecureRandom().nextLong()
    override fun toString(): String = "HerAccessHandle(opaque)"
}

internal class TrustedAccessRegistry(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = 5 * 60 * 1000L
) {
    private val handles = HashMap<HerAccessHandle, TrustedAccessHandle>()
    private var epoch: Long = 1L

    @Synchronized
    fun acquire(request: HerAccessRequest): HerAccessHandle? {
        if (request.scopeId.isBlank()) return null
        val allowed = when (request.role) {
            HerAccessRole.BUSINESS -> BUSINESS_PERMISSIONS
            HerAccessRole.OWNER -> OWNER_PERMISSIONS
            HerAccessRole.SYSTEM -> OWNER_PERMISSIONS
        }
        if (!allowed.containsAll(request.permissions)) return null
        val now = clock()
        val handle = TrustedAccessHandle(
            role = request.role,
            scopeId = request.scopeId,
            permissions = request.permissions.toSet(),
            epoch = epoch,
            issuedAt = now,
            expiresAt = now + ttlMs
        )
        handles[handle] = handle
        pruneLocked(now)
        return handle
    }

    @Synchronized
    fun isValid(handle: HerAccessHandle?): Boolean {
        if (handle == null) return false
        val record = handles[handle] ?: return false
        if (record.epoch != epoch) return false
        if (clock() > record.expiresAt) return false
        return true
    }

    @Synchronized
    fun scopeIdOf(handle: HerAccessHandle?): String? {
        if (!isValid(handle)) return null
        return handles[handle]?.scopeId
    }

    @Synchronized
    fun authorize(handle: HerAccessHandle?, permission: String): Boolean {
        if (!isValid(handle)) return false
        val record = handles[handle] ?: return false
        return permission in record.permissions
    }

    @Synchronized
    fun invalidateAll() {
        handles.clear()
        epoch += 1L
    }

    @Synchronized
    fun currentEpoch(): Long = epoch

    private fun pruneLocked(now: Long) {
        val dead = handles.values.filter { it.epoch != epoch || now > it.expiresAt }.map { it as HerAccessHandle }
        dead.forEach { handles.remove(it) }
    }

    private companion object {
        val BUSINESS_PERMISSIONS = setOf("state.read", "state.write", "dispatch.request", "unknown.review")
        val OWNER_PERMISSIONS = BUSINESS_PERMISSIONS + setOf("access.owner", "restore.request", "audit.read", "state.admin")
    }
}

internal class TrustedReceiptCoreRuntimeApi internal constructor(
    private val access: TrustedAccessRegistry,
    private val authorityFactory: (suspend () -> TrustedStateAuthority?)? = null
) : HerReceiptRuntimeApi {
    private val authorityMutex = Mutex()
    private var authority: TrustedStateAuthority? = null
    private var authorityResolved = false

    override fun acquireAccess(request: HerAccessRequest): HerAccessHandle? = access.acquire(request)
    override fun isAccessValid(handle: HerAccessHandle): Boolean = access.isValid(handle)
    override fun invalidateAllAccess() = access.invalidateAll()

    override suspend fun execute(handle: HerAccessHandle, command: HerReceiptCommand): HerReceiptCommandResult {
        if (!access.isValid(handle)) return HerReceiptCommandResult(false, error = "access_invalid")
        val authority = ensureAuthority() ?: return HerReceiptCommandResult(false, error = "state_unavailable")
        val result = when (command) {
            is UpdateHerSettings -> authority.updateSettings(handle, command.settings, command.expectedRevision)
            is UpdateHerPersona -> authority.updatePersona(handle, command.persona, command.expectedRevision)
            is RevokeHerBinding -> authority.revokeBinding(handle, command.bindingId, command.reason, command.expectedRevision)
            is SetHerBehaviorEnabled -> authority.setBehaviorEnabled(handle, command.enabled, command.expectedRevision)
            is SetHerMessageDraft -> authority.setMessageDraft(handle, command.messageId, command.content, command.expectedRevision)
            is AddHerMemory -> authority.addMemory(handle, command.content, command.kind, command.importance, command.confirmed, command.expectedRevision)
            is UpdateHerMemory -> authority.updateMemory(handle, command.id, command.content, command.kind, command.importance, command.confirmed, command.expectedRevision)
            is ConfirmHerMemory -> authority.confirmMemory(handle, command.id, command.confirmed, command.expectedRevision)
            is RevokeHerMemory -> authority.revokeMemory(handle, command.id, command.reason, command.expectedRevision)
            is EraseHerMemory -> authority.eraseMemory(handle, command.memoryId, command.reason, command.now, command.expectedRevision)
            is UpsertHerDiary -> authority.upsertDiary(handle, command.day, command.content, command.sourceMessageIds, command.expectedRevision)
            is RecordHerSelfVersion -> authority.recordSelfVersion(
                handle, command.content, command.note, command.sourceMemoryIds, command.sourceEventIds,
                command.sourceDiaryId, command.sourceMessageIds, command.expectedRevision
            )
            is RecordHerReflection -> authority.recordReflection(
                handle, command.periodStart, command.periodEnd, command.content,
                command.sourceMemoryIds, command.sourceEventIds, command.expectedRevision
            )
            is SetHerOutreachOptOut -> authority.setOutreachOptOut(handle, command.scopeId, command.optOut, command.expectedRevision)
            is CreateHerQqPairingSession -> authority.createQqPairingSession(handle, command.now, command.expectedRevision)
            is RedeemHerQqPairing -> authority.redeemQqPairing(handle, command.rawContent, command.externalAccountId, command.expectedRevision)
            is ConfirmHerQqPendingBinding -> authority.confirmQqPendingBinding(handle, command.bindingId, command.expectedRevision)
            else -> return HerReceiptCommandResult(false, error = "unsupported_command")
        }
        return when (result) {
            is HerStateAuthorityResult.Committed ->
                HerReceiptCommandResult(true, result.revision, payload = result.payload)
            is HerStateAuthorityResult.Conflict ->
                HerReceiptCommandResult(false, error = "revision_conflict")
            is HerStateAuthorityResult.Denied ->
                HerReceiptCommandResult(false, error = "permission_denied:${result.reason}")
            is HerStateAuthorityResult.NotCommitted ->
                HerReceiptCommandResult(false, error = "not_committed:${result.reason}")
            is HerStateAuthorityResult.Indeterminate ->
                HerReceiptCommandResult(false, error = "indeterminate:${result.reason}")
        }
    }

    override suspend fun snapshot(handle: HerAccessHandle): HerState? {
        if (!access.authorize(handle, "state.read")) return null
        val authority = ensureAuthority() ?: return null
        return authority.snapshot()
    }

    private suspend fun ensureAuthority(): TrustedStateAuthority? = authorityMutex.withLock {
        if (authorityResolved) return@withLock authority
        authorityResolved = true
        val factory = authorityFactory ?: return@withLock null
        val candidate = factory() ?: return@withLock null
        when (candidate.loadAndReconcile()) {
            is HerStateRecoveryResult.Loaded -> {
                authority = candidate
                candidate
            }
            is HerStateRecoveryResult.DecodeFailed,
            is HerStateRecoveryResult.Indeterminate -> null
        }
    }
}

public final class TrustedReceiptCoreBootstrap private constructor() {
    public companion object {
        @JvmStatic
        public fun create(context: Context): HerReceiptRuntimeApi {
            val appContext = context.applicationContext ?: context
            return Holder.instance(appContext)
        }
    }

    private object Holder {
        @Volatile
        private var instance: HerReceiptRuntimeApi? = null

        fun instance(context: Context): HerReceiptRuntimeApi {
            val current = instance
            if (current != null) return current
            return synchronized(this) {
                val existing = instance
                if (existing != null) {
                    existing
                } else {
                    val registry = TrustedAccessRegistry()
                    val herDir = File(context.filesDir, "her")
                    val persistence = TrustedStatePersistence(
                        File(herDir, "state.enc"),
                        File(herDir, "state_commit.journal")
                    )
                    val created = TrustedReceiptCoreRuntimeApi(registry) {
                        persistence.createAuthority(registry)
                    }
                    instance = created
                    created
                }
            }
        }
    }
}
