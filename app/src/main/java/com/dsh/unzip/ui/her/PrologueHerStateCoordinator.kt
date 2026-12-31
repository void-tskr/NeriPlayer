package com.dsh.unzip.ui.her

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

internal suspend fun invokeRuntimeSuspend(runtime: Any, methodName: String, vararg args: Any?): Any? =
    suspendCoroutineUninterceptedOrReturn { continuation ->
        val method = runtime.javaClass.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.size == args.size + 1
        } ?: return@suspendCoroutineUninterceptedOrReturn null
        method.invoke(runtime, *args, continuation)
    }

internal data class HerRestoreFenceMarker(
    val restoreId: String = "",
    val phase: String = "INTENT",
    val stateEpoch: Long = 0L,
    val startedAt: Long = 0L,
    val sourceDigest: String = ""
)

internal interface HerStateStorage {
    suspend fun load(): HerStateReadResult
    suspend fun save(state: HerState): Result<Unit>
    suspend fun backup(prefix: String): Result<Unit>
    /** Erasure requests remove historical encrypted backups as well. */
    suspend fun purgeBackups(): Result<Unit> = Result.success(Unit)

    /**
     * Idempotent derived-data cleanup after the authoritative State commit:
     * vectors, graphs, recall runtime, trace references and encrypted backups.
     * Implementations must preserve other Scopes and keep a retryable tombstone.
     */
    suspend fun eraseDerived(
        tombstone: HerMemoryErasureTombstone,
        committedState: HerState
    ): Result<Unit> = Result.success(Unit)

    /** Durable Restore admission/fence marker. Default in-memory storages may opt in. */
    suspend fun writeRestoreFence(marker: HerRestoreFenceMarker): Result<Unit> = Result.success(Unit)
    suspend fun readRestoreFence(): Result<HerRestoreFenceMarker?> = Result.success(null)
    suspend fun clearRestoreFence(): Result<Unit> = Result.success(Unit)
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
internal data class HerLocalDispatchRollbackToken(
    val intentId: String,
    val actionRevisionAfterBegin: Long,
    val beginDayKey: String,
    val previousAction: HerActionIntent?,
    val previousScope: HerBehaviorScopeState?,
    val previousRoleBudget: HerGlobalOutreachBudgetState?
)

internal data class HerLocalDispatchBeginResult(
    val gate: HerBehaviorDispatchGate,
    val rollbackToken: HerLocalDispatchRollbackToken?
)

internal sealed interface HerLocalCompensationResult {
    data class Applied(val state: HerState, val revision: Long) : HerLocalCompensationResult
    data class Stale(val reason: String) : HerLocalCompensationResult
    data class Failed(val result: HerStateCommitResult) : HerLocalCompensationResult
}

internal class PrologueHerStateCoordinator(
    private val storage: HerStateStorage,
    private val ticketStore: moe.ouom.neriplayer.receipt.HerDispatchTicketStore =
        moe.ouom.neriplayer.receipt.HerDispatchTicketStore()
) {
    private val mutex = Mutex()
    @Volatile internal var settlementOccupiedHook: (suspend () -> Unit)? = null
    @Volatile internal var settlementBeforeFinalCommitHook: (suspend () -> Unit)? = null
    @Volatile internal var restoreAdmissionHook: (suspend () -> Unit)? = null
    private val samplePolicy = PrologueHerSamplePolicy()
    private data class TicketPayload(
        val access: HerAccessContext,
        val kind: String
    )

    companion object {
        private val productionPort = object : moe.ouom.neriplayer.receipt.HerTicketRedeemPort {
            override suspend fun redeemDispatch(
                ticket: Any
            ): moe.ouom.neriplayer.receipt.HerDispatchBinding? {
                val typed = ticket as? moe.ouom.neriplayer.receipt.HerDispatchTicket ?: return null
                val owner = typed.issuer as? PrologueHerStateCoordinator ?: return null
                return owner.redeemPrivate(typed)
            }

            override suspend fun completeDispatch(
                ticket: Any,
                outcome: moe.ouom.neriplayer.receipt.HerReceiptOutcome,
                evidence: moe.ouom.neriplayer.receipt.HerReceiptEvidence?,
                externalMessageId: String?,
                error: String?,
                retryAfterMs: Long?
            ): Boolean {
                val typed = ticket as? moe.ouom.neriplayer.receipt.HerDispatchTicket ?: return false
                val owner = typed.issuer as? PrologueHerStateCoordinator ?: return false
                return owner.completePrivate(typed, outcome, evidence, externalMessageId, error, retryAfterMs)
            }
        }

        /**
         * Fixed production verifier/dispatcher. No ServiceLoader/public Factory:
         * the exact bootstrap class is reflection-loaded from the runtimeOnly trust
         * artifact. Restore rotates the runtime, replacing its in-memory key/epoch.
         */
        @Volatile private var productionRuntime: Any? = null
        @Volatile private var productionRuntimeInitialized: Boolean = false

        private fun createProductionRuntime(): Any? =
            runCatching {
                val bootstrapClass = listOf(
                    "moe", "ouom", "neriplayer", "receipt", "trust", "TrustedReceiptRuntimeBootstrap"
                ).joinToString(".")
                val bootstrap = Class.forName(bootstrapClass)
                val method = bootstrap.getMethod(
                    "create",
                    moe.ouom.neriplayer.receipt.HerTicketRedeemPort::class.java
                )
                method.invoke(null, productionPort)
            }.getOrNull()

        @Synchronized
        private fun rotateProductionRuntime() {
            // Explicit epoch rotation only (Restore); a failed creation stays Unavailable.
            productionRuntime = createProductionRuntime()
            productionRuntimeInitialized = true
        }

        internal fun rotateProductionRuntimeForTest() {
            rotateProductionRuntime()
        }

        private fun currentProductionRuntime(): Any? {
            productionRuntime?.let { return it }
            return synchronized(this) {
                productionRuntime?.let { return@synchronized it }
                if (!productionRuntimeInitialized) {
                    productionRuntime = createProductionRuntime()
                    productionRuntimeInitialized = true
                }
                // Sticky fail-closed: no per-request retry/reload/fallback after first failure.
                productionRuntime
            }
        }

        internal fun verifyProductionReceiptEvidence(
            evidence: moe.ouom.neriplayer.receipt.HerReceiptEvidence?,
            now: Long
        ): Boolean {
            val runtime = currentProductionRuntime() ?: return false
            return runCatching {
                val method = runtime.javaClass.methods.firstOrNull {
                    it.name == "verify" && it.parameterTypes.size == 2
                } ?: return@runCatching false
                method.invoke(runtime, evidence, now) as? Boolean ?: false
            }.getOrDefault(false)
        }

        internal suspend fun dispatchProductionQq(
            ticket: moe.ouom.neriplayer.receipt.HerDispatchTicket
        ): Boolean {
            val runtime = currentProductionRuntime() ?: return false
            return runCatching {
                invokeRuntimeSuspend(runtime, "dispatchQq", ticket) as? Boolean ?: false
            }.getOrDefault(false)
        }

        internal suspend fun dispatchProductionLocal(
            ticket: moe.ouom.neriplayer.receipt.HerDispatchTicket
        ): Boolean {
            val runtime = currentProductionRuntime() ?: return false
            return runCatching {
                invokeRuntimeSuspend(runtime, "dispatchLocal", ticket) as? Boolean ?: false
            }.getOrDefault(false)
        }
    }

    internal suspend fun authorizeLocalReceiptTicket(
        access: HerAccessContext,
        intentId: String,
        now: Long,
        hostContext: Context? = null
    ): moe.ouom.neriplayer.receipt.HerDispatchTicket? = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) return@withLock null
        ticketStore.cleanupExpired()
        val current = state ?: return@withLock null
        managementAccessFailure(current, access, setOf(HER_ADMIN_MANAGE))?.let { return@withLock null }
        val action = current.behavior.intents[intentId] ?: return@withLock null
        if (action.targetChannel != HER_CHANNEL_LOCAL || action.status != HER_ACTION_STATUS_PROCESSING) {
            return@withLock null
        }
        val localMessageId = action.delivery.localMessageId ?: return@withLock null
        if (ticketStore.hasOutstanding { it.actionIntentId == action.id && it.targetKind == "local" }) {
            return@withLock null
        }
        val binding = moe.ouom.neriplayer.receipt.HerDispatchBinding(
            actionIntentId = action.id,
            outboxId = action.delivery.outboxId,
            localMessageId = localMessageId,
            targetId = action.targetBindingId.ifBlank { "local-host" },
            scopeId = action.scopeId,
            dispatchRevision = action.revision,
            content = action.generatedContent,
            targetKind = "local",
            notificationTitle = "Prologue",
            notificationText = action.generatedContent,
            hostContext = hostContext
        )
        if (!validateBindingAgainstState(current, binding, "local")) return@withLock null
        if (!ticketStore.canIssue()) return@withLock null
        ticketStore.issue(binding, TicketPayload(access, "local"), issuer = this)
    }

    internal suspend fun authorizeQqReceiptTicket(
        access: HerAccessContext,
        outboxId: String,
        now: Long,
        appId: String,
        appSecret: String,
        apiBaseUrl: String,
        tokenSource: moe.ouom.neriplayer.receipt.HerQqTokenSource?
    ): moe.ouom.neriplayer.receipt.HerDispatchTicket? = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) return@withLock null
        ticketStore.cleanupExpired()
        val current = state ?: return@withLock null
        managementAccessFailure(current, access, setOf(HER_ADMIN_MANAGE))?.let { return@withLock null }
        val record = current.qqOutbox.firstOrNull { it.id == outboxId } ?: return@withLock null
        if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) return@withLock null
        if (ticketStore.hasOutstanding { it.outboxId == record.id }) return@withLock null
        val actionId = record.sourceActionIntentId
        val action = actionId?.let { current.behavior.intents[it] }
        if (action != null && action.status !in setOf(
                HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED, HER_ACTION_STATUS_PROCESSING
            )
        ) {
            return@withLock null
        }
        if (actionId != null && action == null) return@withLock null
        val binding = moe.ouom.neriplayer.receipt.HerDispatchBinding(
            actionIntentId = action?.id ?: "legacy:${record.id}",
            outboxId = record.id,
            localMessageId = record.localMessageId,
            targetId = record.targetId,
            scopeId = action?.scopeId.orEmpty(),
            dispatchRevision = action?.revision ?: record.attempts.toLong(),
            content = record.content,
            targetKind = if (record.targetKind == HER_QQ_KIND_GROUP) "group" else "private",
            replyToMsgId = record.replyToMsgId,
            messageSeq = record.messageSeq,
            appId = appId,
            appSecret = appSecret,
            apiBaseUrl = apiBaseUrl,
            tokenSource = tokenSource
        )
        if (!validateBindingAgainstState(current, binding, "qq")) return@withLock null
        if (!ticketStore.canIssue()) return@withLock null
        ticketStore.issue(binding, TicketPayload(access, "qq"), issuer = this)
    }

    internal suspend fun dispatchTrustedQq(
        ticket: moe.ouom.neriplayer.receipt.HerDispatchTicket
    ): Boolean {
        if (!restoreGateOpen || restoreMarkerPresent) return false
        return dispatchProductionQq(ticket)
    }

    internal suspend fun dispatchTrustedLocal(
        ticket: moe.ouom.neriplayer.receipt.HerDispatchTicket
    ): Boolean {
        if (!restoreGateOpen || restoreMarkerPresent) return false
        return dispatchProductionLocal(ticket)
    }

    /** High-level production dispatch: authorize, trust transport, fixed-port settlement. */
    internal suspend fun dispatchLocalNotification(
        access: HerAccessContext,
        intentId: String,
        now: Long,
        hostContext: Context?
    ): HerLocalDispatchResult {
        // A still-outstanding ticket for this action means a previous attempt may already
        // have reached the external host: never classify this as provably NotStarted.
        if (ticketStore.hasOutstanding { it.actionIntentId == intentId && it.targetKind == "local" }) {
            return HerLocalDispatchResult.Unknown("outstanding_local_ticket")
        }
        val ticket = authorizeLocalReceiptTicket(access, intentId, now, hostContext)
            ?: return HerLocalDispatchResult.NotStarted("ticket_authorization_failed")
        return if (dispatchTrustedLocal(ticket)) {
            HerLocalDispatchResult.Dispatched
        } else {
            // dispatchTrustedLocal=false is ambiguous: the trusted host may have been
            // invoked before settlement failed. Preserve UNKNOWN防重 semantics.
            HerLocalDispatchResult.Unknown("trusted_local_dispatch_not_confirmed")
        }
    }

    internal suspend fun dispatchQqOutbox(
        access: HerAccessContext,
        outboxId: String,
        now: Long,
        appId: String,
        appSecret: String,
        apiBaseUrl: String,
        tokenSource: moe.ouom.neriplayer.receipt.HerQqTokenSource?
    ): Boolean {
        val ticket = authorizeQqReceiptTicket(
            access, outboxId, now, appId, appSecret, apiBaseUrl, tokenSource
        ) ?: return false
        return dispatchTrustedQq(ticket)
    }

    private fun validateBindingAgainstState(
        current: HerState,
        binding: moe.ouom.neriplayer.receipt.HerDispatchBinding,
        kind: String
    ): Boolean {
        if (binding.targetId.isBlank()) return false
        if (kind == "local" && binding.scopeId.isBlank()) return false
        if (kind == "local") {
            val action = current.behavior.intents[binding.actionIntentId] ?: return false
            if (action.targetChannel != HER_CHANNEL_LOCAL) return false
            if (action.status != HER_ACTION_STATUS_PROCESSING) return false
            if (action.scopeId != binding.scopeId || action.revision != binding.dispatchRevision) return false
            if (action.generatedContent != binding.content) return false
            if (action.delivery.outboxId != binding.outboxId) return false
            if (action.delivery.localMessageId != binding.localMessageId) return false
            val expectedTarget = action.targetBindingId.ifBlank { "local-host" }
            if (expectedTarget != binding.targetId) return false
            val message = current.messages.firstOrNull { it.id == binding.localMessageId } ?: return false
            if (message.scopeId != binding.scopeId) return false
            if (message.sourceActionIntentId != null && message.sourceActionIntentId != action.id) return false
            return true
        }
        if (kind != "qq") return false
        val record = current.qqOutbox.firstOrNull { it.id == binding.outboxId } ?: return false
        if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) return false
        if (record.targetId != binding.targetId) return false
        if (record.localMessageId != binding.localMessageId) return false
        if (record.content != binding.content || binding.content.isBlank()) return false
        if ((if (record.targetKind == HER_QQ_KIND_GROUP) "group" else "private") != binding.targetKind) return false
        if (record.replyToMsgId != binding.replyToMsgId) return false
        if (record.messageSeq != binding.messageSeq) return false
        val actionId = record.sourceActionIntentId
        if (actionId == null) {
            if (binding.actionIntentId != "legacy:${record.id}") return false
            if (binding.scopeId.isNotBlank()) return false
            if (binding.dispatchRevision != record.attempts.toLong()) return false
            return true
        }
        if (binding.actionIntentId != actionId) return false
        val action = current.behavior.intents[actionId] ?: return false
        if (action.status !in setOf(
                HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED, HER_ACTION_STATUS_PROCESSING
            )
        ) return false
        if (action.scopeId != binding.scopeId || action.revision != binding.dispatchRevision) return false
        if (action.delivery.outboxId != record.id) return false
        if (action.delivery.localMessageId != record.localMessageId) return false
        val message = record.localMessageId?.let { id -> current.messages.firstOrNull { it.id == id } }
        if (record.localMessageId != null) {
            if (message == null) return false
            if (message.scopeId != binding.scopeId) return false
        }
        return true
    }

    private fun pruneIneligibleTickets(current: HerState) {
        ticketStore.revokePending { binding ->
            val kind = when (binding.targetKind) {
                "local" -> "local"
                "private", "group" -> "qq"
                else -> return@revokePending true
            }
            !validateBindingAgainstState(current, binding, kind)
        }
    }

    private suspend fun redeemPrivate(
        ticket: moe.ouom.neriplayer.receipt.HerDispatchTicket
    ): moe.ouom.neriplayer.receipt.HerDispatchBinding? = mutex.withLock {
        val current = state ?: return@withLock null
        val redeemed = ticketStore.redeem(ticket) { binding, raw ->
            val payload = raw as? TicketPayload ?: return@redeem false
            managementAccessFailure(current, payload.access, setOf(HER_ADMIN_MANAGE)) == null &&
                validateBindingAgainstState(current, binding, payload.kind)
        } ?: return@withLock null
        return@withLock redeemed.binding
    }

    private fun evidenceMatchesBinding(
        evidence: moe.ouom.neriplayer.receipt.HerReceiptEvidence,
        binding: moe.ouom.neriplayer.receipt.HerDispatchBinding,
        expectedAdapter: String,
        expectedSource: String,
        expectedSessionRef: String
    ): Boolean {
        if (evidence.receiptAdapterId != expectedAdapter) return false
        if (evidence.trustedSource != expectedSource) return false
        if (evidence.relatedActionIntentId != binding.actionIntentId) return false
        if (evidence.relatedTargetId != binding.targetId) return false
        if (evidence.relatedOutboxId != binding.outboxId) return false
        if (evidence.relatedLocalMessageId != binding.localMessageId) return false
        // Bind to the exact Ticket attempt. Old attempt evidence cannot settle a newer
        // attempt even for the same Action/Outbox/Scope (same-process R2-05 only).
        if (expectedSessionRef.isNotBlank()) {
            if (evidence.sessionRef != expectedSessionRef) return false
        } else if (evidence.sessionRef != "trusted:${binding.scopeId}:${binding.dispatchRevision}") {
            // Legacy/forged tickets without an attempt identity must not satisfy production.
            return false
        }
        return true
    }

    private fun settlementBindingValidAtCommit(
        current: HerState,
        binding: moe.ouom.neriplayer.receipt.HerDispatchBinding,
        kind: String
    ): Boolean {
        if (kind == "local") return validateBindingAgainstState(current, binding, "local")
        if (kind != "qq") return false
        val record = current.qqOutbox.firstOrNull { it.id == binding.outboxId } ?: return false
        if (record.targetId != binding.targetId) return false
        if (record.localMessageId != binding.localMessageId) return false
        val resourceKind = if (record.targetKind == HER_QQ_KIND_GROUP) "group" else "private"
        if (resourceKind != binding.targetKind) return false
        if (record.replyToMsgId != binding.replyToMsgId) return false
        if (record.messageSeq != binding.messageSeq) return false
        val actionId = record.sourceActionIntentId
        if (actionId == null) {
            return binding.actionIntentId == "legacy:${record.id}" &&
                binding.scopeId.isBlank() &&
                binding.dispatchRevision == record.attempts.toLong() &&
                record.status == HER_QQ_OUTBOX_STATUS_SENDING &&
                record.content == binding.content
        }
        if (binding.actionIntentId != actionId) return false
        val action = current.behavior.intents[actionId] ?: return false
        if (action.scopeId != binding.scopeId) return false
        if (action.delivery.outboxId != record.id) return false
        if (action.delivery.localMessageId != record.localMessageId) return false
        val message = record.localMessageId?.let { id ->
            current.messages.firstOrNull { it.id == id }
        } ?: return false
        if (message.scopeId != binding.scopeId) return false
        if (action.status == HER_ACTION_STATUS_UNKNOWN && record.status == HER_QQ_OUTBOX_STATUS_UNKNOWN) {
            // R2-05 same-process stale recovery may advance the action revision to UNKNOWN.
            // Identity fields above still bind the exact action/outbox/message/target/scope.
            return binding.dispatchRevision <= action.revision
        }
        if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) return false
        if (record.content != binding.content) return false
        if (action.status !in setOf(
                HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED, HER_ACTION_STATUS_PROCESSING
            )
        ) return false
        return action.revision == binding.dispatchRevision
    }

    private suspend fun completePrivate(
        ticket: moe.ouom.neriplayer.receipt.HerDispatchTicket,
        outcome: moe.ouom.neriplayer.receipt.HerReceiptOutcome,
        evidence: moe.ouom.neriplayer.receipt.HerReceiptEvidence?,
        externalMessageId: String?,
        error: String?,
        retryAfterMs: Long?
    ): Boolean {
        if (!restoreGateOpen || restoreMarkerPresent) return false
        val settlement = ticketStore.beginSettlement(ticket) ?: return false
        try {
            val redeemed = settlement.redeemed
            val payload = redeemed.payload as? TicketPayload ?: return false
            val binding = redeemed.binding
            val epoch = state?.identity?.globalEpoch ?: return false
            settlementOccupiedHook?.invoke()
            val allowedAtCommit: (HerState) -> Boolean = { current ->
                ticketStore.isSettlementActive(settlement) &&
                    current.identity.globalEpoch == epoch &&
                    (evidence == null || evidence.sessionRef == settlement.dispatchAttemptId) &&
                    settlementBindingValidAtCommit(current, binding, payload.kind)
            }
            suspend fun beforeFinalCommit() {
                settlementBeforeFinalCommitHook?.invoke()
            }
            val now = System.currentTimeMillis()
            if (payload.kind == "local") {
                if (outcome == moe.ouom.neriplayer.receipt.HerReceiptOutcome.REJECTED) {
                    beforeFinalCommit()
                    return completeLocalTrusted(
                        access = payload.access,
                        intentId = binding.actionIntentId,
                        accepted = false,
                        detail = "trusted_host_rejected",
                        now = now,
                        precondition = allowedAtCommit
                    ) is HerStateCommitResult.Committed
                }
                if (outcome != moe.ouom.neriplayer.receipt.HerReceiptOutcome.ACCEPTED) return false
                if (evidence == null) return false
                if (!verifyProductionReceiptEvidence(evidence, now)) return false
                if (!evidenceMatchesBinding(
                        evidence, binding, "local_host_adapter", "local_notification_host",
                        settlement.dispatchAttemptId
                    )
                ) return false
                if (evidence.externalMessageId != null) return false
                if (evidence.evidenceRef.isBlank()) return false
                if (settlement.dispatchAttemptId.isNotBlank() &&
                    evidence.evidenceRef != "local-host-submitted:${settlement.dispatchAttemptId}"
                ) return false
                beforeFinalCommit()
                return completeLocalTrustedAccepted(
                    access = payload.access,
                    intentId = binding.actionIntentId,
                    detail = "trusted_host_accepted",
                    now = now,
                    precondition = allowedAtCommit
                ) is HerStateCommitResult.Committed
            }
            if (payload.kind != "qq") return false
            val outboxId = binding.outboxId ?: return false
            when (outcome) {
                moe.ouom.neriplayer.receipt.HerReceiptOutcome.UNKNOWN -> {
                    if (evidence != null) return false
                    beforeFinalCommit()
                    return completeQqOutboxTrusted(
                        access = payload.access,
                        id = outboxId,
                        status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                        externalMessageId = null,
                        error = error ?: "trusted_transport_unknown",
                        precondition = allowedAtCommit
                    ) is HerStateCommitResult.Committed
                }
                moe.ouom.neriplayer.receipt.HerReceiptOutcome.RETRYABLE -> {
                    if (evidence != null) return false
                    beforeFinalCommit()
                    return completeQqOutboxTrusted(
                        access = payload.access,
                        id = outboxId,
                        status = HER_QQ_OUTBOX_STATUS_RETRYABLE,
                        externalMessageId = null,
                        error = error ?: "trusted_transport_retryable",
                        retryAfterMs = retryAfterMs,
                        precondition = allowedAtCommit
                    ) is HerStateCommitResult.Committed
                }
                moe.ouom.neriplayer.receipt.HerReceiptOutcome.FAILED -> {
                    if (evidence != null) return false
                    val current = snapshot().let { (it as? HerStateReadResult.Success)?.state }
                        ?: return false
                    val action = binding.actionIntentId.takeUnless { it.startsWith("legacy:") }
                        ?.let { current.behavior.intents[it] }
                    if (action?.status == HER_ACTION_STATUS_UNKNOWN) return false
                    beforeFinalCommit()
                    return completeQqOutboxTrusted(
                        access = payload.access,
                        id = outboxId,
                        status = HER_QQ_OUTBOX_STATUS_FAILED,
                        externalMessageId = null,
                        error = error ?: "trusted_transport_failed",
                        precondition = allowedAtCommit
                    ) is HerStateCommitResult.Committed
                }
                moe.ouom.neriplayer.receipt.HerReceiptOutcome.SENT -> {
                    if (evidence == null) return false
                    val id = externalMessageId?.takeIf { it.isNotBlank() } ?: return false
                    if (id != evidence.externalMessageId || id != evidence.evidenceRef) return false
                    if (!verifyProductionReceiptEvidence(evidence, now)) return false
                    if (!evidenceMatchesBinding(
                            evidence, binding, "qq_gateway_adapter", "qq_platform_receipt",
                            settlement.dispatchAttemptId
                        )
                    ) return false
                    val mapped = HerUnknownEvidence(
                        trustedSource = evidence.trustedSource,
                        externalMessageId = evidence.externalMessageId,
                        evidenceRef = evidence.evidenceRef,
                        observedAt = evidence.observedAt,
                        relatedActionIntentId = evidence.relatedActionIntentId,
                        relatedOutboxId = evidence.relatedOutboxId,
                        relatedLocalMessageId = evidence.relatedLocalMessageId,
                        relatedTargetId = evidence.relatedTargetId,
                        sessionRef = evidence.sessionRef,
                        receiptAdapterId = evidence.receiptAdapterId,
                        receiptHandle = evidence.receiptHandle
                    )
                    val current = snapshot().let { (it as? HerStateReadResult.Success)?.state }
                        ?: return false
                    val action = binding.actionIntentId.takeUnless { it.startsWith("legacy:") }
                        ?.let { current.behavior.intents[it] }
                    if (action?.status == HER_ACTION_STATUS_UNKNOWN) {
                        beforeFinalCommit()
                        return completeTrustedUnknownReview(
                            access = payload.access,
                            intentId = action.id,
                            outcome = HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED,
                            evidence = mapped,
                            now = now,
                            precondition = allowedAtCommit
                        ) is HerStateCommitResult.Committed
                    }
                    beforeFinalCommit()
                    return completeQqOutboxTrusted(
                        access = payload.access,
                        id = outboxId,
                        status = HER_QQ_OUTBOX_STATUS_SENT,
                        externalMessageId = id,
                        error = error,
                        precondition = allowedAtCommit
                    ) is HerStateCommitResult.Committed
                }
                else -> return false
            }
        } finally {
            ticketStore.finishSettlement(settlement)
        }
    }

    @Volatile private var state: HerState? = null
    @Volatile private var loadResult: HerStateReadResult? = null
    @Volatile private var loaded = false
    @Volatile private var restoreGateOpen: Boolean = true
    @Volatile private var restoreMarkerPresent: Boolean = false
    private val ownerUnknownAuthorizations = mutableMapOf<String, HerOwnerUnknownAuthorization>()

    suspend fun load(): HerStateReadResult = mutex.withLock {
        loadLocked()
    }

    /** Force a fresh read; used by the Owner after fixing a failed migration externally. */
    suspend fun reload(): HerStateReadResult = mutex.withLock {
        loaded = false
        loadResult = null
        state = null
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
        precondition: ((HerState) -> Boolean)? = null,
        transform: (HerState) -> HerState
    ): HerStateCommitResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) {
            return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed")
        }
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        if (precondition != null && !precondition(current)) {
            return@withLock HerStateCommitResult.PermissionDenied("settlement_stale")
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
        val next = PrologueHerMotivationNormalize.normalize(transformed)
            .copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        pruneIneligibleTickets(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }


    /**
     * Transaction variant that can persist a rejection audit while still returning
     * an explicit rejection result to the caller (not a synthetic success).
     */
    private suspend fun updateInternalDecision(
        access: HerAccessContext,
        reason: String,
        requiredAdminCapabilities: Set<String> = emptySet(),
        precondition: ((HerState) -> Boolean)? = null,
        transform: (HerState) -> Pair<HerState, HerStateCommitResult?>
    ): HerStateCommitResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) {
            return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed")
        }
        val read = loadLocked()
        val current = state
        if (current == null) return@withLock HerStateCommitResult.Unavailable(read)
        if (precondition != null && !precondition(current)) {
            return@withLock HerStateCommitResult.PermissionDenied("settlement_stale")
        }
        managementAccessFailure(current, access, requiredAdminCapabilities)?.let { return@withLock it }
        val (transformed, decision) = try {
            transform(current)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error)
        }
        if (decision != null && transformed == current) return@withLock decision
        val next = PrologueHerMotivationNormalize.normalize(transformed)
            .copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        decision ?: HerStateCommitResult.Committed(next, next.stateRevision)
    }

    private suspend fun <T> updateInternalWithResult(
        access: HerAccessContext,
        reason: String,
        requiredAdminCapabilities: Set<String> = emptySet(),
        transform: (HerState) -> Pair<HerState, T>
    ): Pair<HerStateCommitResult, T?> = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) {
            return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed") to null
        }
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read) to null
        }
        managementAccessFailure(current, access, requiredAdminCapabilities)?.let {
            return@withLock it to null
        }
        val (transformed, result) = try {
            transform(current)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error) to null
        }
        if (transformed == current) {
            return@withLock HerStateCommitResult.Committed(current, current.stateRevision) to result
        }
        val next = PrologueHerMotivationNormalize.normalize(transformed)
            .copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            ) to null
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision) to result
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

    private suspend fun <T> updatePairingInternal(
        access: HerAccessContext,
        reason: String,
        failure: (String) -> T,
        transform: (HerState) -> Pair<HerState, T>
    ): T = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) return@withLock failure("restore_fence_closed")
        val read = loadLocked()
        val current = state ?: return@withLock failure("state_unavailable")
        managementAccessFailure(current, access, setOf(HER_ADMIN_MANAGE))?.let { result ->
            return@withLock failure(
                when (result) {
                    is HerStateCommitResult.PermissionDenied -> result.reason
                    is HerStateCommitResult.AccessStale -> result.reason
                    else -> readFailureReason(result, read)
                }
            )
        }
        val pair = try {
            transform(current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return@withLock failure("transform_failed")
        }
        val transformed = pair.first
        val outcome = pair.second
        if (transformed == current) return@withLock outcome
        val next = PrologueHerMotivationNormalize.normalize(transformed)
            .copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) return@withLock failure("persist_failed")
        state = next
        loadResult = HerStateReadResult.Success(next)
        outcome
    }

    private fun readFailureReason(result: HerStateCommitResult, read: HerStateReadResult): String = when (result) {
        is HerStateCommitResult.PersistFailed -> "persist_failed"
        is HerStateCommitResult.Unavailable -> "state_unavailable:" + (read::class.simpleName ?: "read")
        else -> "failure"
    }

    /** Local owner creates a one-time QQ private pairing command; secret is returned once, never persisted. */
    suspend fun createQqPairingSession(
        access: HerAccessContext,
        now: Long = System.currentTimeMillis()
    ): HerPairingCreateOutcome = updatePairingInternal(
        access = access,
        reason = "qq.pairing.create",
        failure = { HerPairingCreateOutcome.Rejected(it) }
    ) { current ->
        PrologueHerQqPairing.createSession(current, access, now)
    }

    /** QQ service consumes a `PAIR <sessionToken> <secretCode>` command from an unverified private sender. */
    suspend fun redeemQqPairing(
        access: HerAccessContext,
        rawContent: String,
        externalAccountId: String,
        now: Long = System.currentTimeMillis()
    ): HerPairingRedeemOutcome = updatePairingInternal(
        access = access,
        reason = "qq.pairing.redeem",
        failure = { HerPairingRedeemOutcome.Rejected(it) }
    ) { current ->
        PrologueHerQqPairing.redeem(current, rawContent, externalAccountId, now)
    }

    /** Local owner confirms a pending QQ private binding after inspecting its masked channel identity. */
    suspend fun confirmQqPendingBinding(
        access: HerAccessContext,
        bindingId: String,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed")
        val read = loadLocked()
        val current = state ?: return@withLock HerStateCommitResult.Unavailable(read)
        managementAccessFailure(current, access, setOf(HER_ADMIN_MANAGE))?.let { return@withLock it }
        val (transformed, error) = PrologueHerQqPairing.confirm(current, access, bindingId, now)
        if (error != null) return@withLock HerStateCommitResult.PermissionDenied(error)
        if (transformed == current) {
            return@withLock HerStateCommitResult.PermissionDenied("binding_not_pending_activation")
        }
        val next = PrologueHerMotivationNormalize.normalize(transformed)
            .copy(stateRevision = current.stateRevision + 1)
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
            val previous = state.dialogueSamples.associateBy { it.id }
            val requested = transform(state.dialogueSamples)
            check(previous.keys.all { id -> requested.any { it.id == id } }) {
                "sample deletion requires deleteCharacterSample"
            }
            check(requested.all {
                it.characterInstanceId == null || it.characterInstanceId == characterInstanceId
            }) { "sample character instance mismatch" }
            var evidence = state.sampleEvidence
            val transformed = requested.map { next ->
                val old = previous[next.id]
                if (old == null) {
                    check(next.sampleClass == HER_SAMPLE_CLASS_UNKNOWN &&
                        next.privacyStatus == HER_PRIVACY_UNKNOWN &&
                        next.reviewStatus == HER_SAMPLE_REVIEW_CANDIDATE &&
                        next.provenanceStatus == HER_PROVENANCE_UNKNOWN &&
                        next.reviewedAt == null && next.reviewedBy == null && next.reviewBasis == null &&
                        next.provenanceEvidenceId == null && next.scopeId.isBlank()
                    ) {
                        "new samples with security classification must use createManualCharacterSample"
                    }
                    next.copy(
                        // Generic writes are never the local-manual creation path.
                        // A caller-supplied manual value is downgraded here.
                        source = if (next.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
                            HER_SAMPLE_SOURCE_GENERIC
                        } else {
                            next.source
                        },
                        characterInstanceId = characterInstanceId,
                        privacyStatus = HER_PRIVACY_UNKNOWN,
                        reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                        reviewedAt = null,
                        reviewedBy = null,
                        reviewBasis = null,
                        provenanceStatus = HER_PROVENANCE_UNKNOWN,
                        provenanceEvidenceId = null,
                        scopeId = ""
                    )
                } else {
                    check(next.characterInstanceId == null || next.characterInstanceId == characterInstanceId) {
                        "sample character instance mismatch"
                    }
                    check(next.characterInstanceId == old.characterInstanceId) { "sample character is management-only" }
                    check(next.source == old.source) { "sample source is management-only" }
                    check(next.sampleClass == old.sampleClass) { "sample class is management-only" }
                    check(next.privacyStatus == old.privacyStatus) { "sample privacy is management-only" }
                    check(next.scopeId == old.scopeId) { "sample scope is management-only" }
                    check(next.reviewStatus == old.reviewStatus &&
                        next.reviewedAt == old.reviewedAt &&
                        next.reviewedBy == old.reviewedBy &&
                        next.reviewBasis == old.reviewBasis
                    ) { "sample review requires reviewCharacterSample" }
                    check(next.provenanceStatus == old.provenanceStatus &&
                        next.provenanceEvidenceId == old.provenanceEvidenceId
                    ) { "sample provenance is system-owned" }
                    val contentChanged = next.userText != old.userText || next.herText != old.herText
                    if (contentChanged) {
                        evidence = evidence.map { item ->
                            if (item.evidenceId == old.provenanceEvidenceId &&
                                item.status == HER_EVIDENCE_STATUS_ACTIVE
                            ) {
                                item.copy(
                                    status = HER_EVIDENCE_STATUS_REVOKED,
                                    revokedAt = System.currentTimeMillis(),
                                    revokedBy = "system",
                                    revokeReason = "sample content changed"
                                ).copySigned(PrologueHerSampleEvidenceRuntime.signer)
                            } else item
                        }
                        next.copy(
                            sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                            privacyStatus = HER_PRIVACY_UNKNOWN,
                            scopeId = "",
                            reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                            reviewedAt = null,
                            reviewedBy = null,
                            reviewBasis = null,
                            provenanceStatus = HER_PROVENANCE_UNKNOWN,
                            provenanceEvidenceId = null
                        )
                    } else next
                }
            }
            val nextState = state.copy(
                dialogueSamples = transformed,
                sampleEvidence = evidence
            )
            val error = validateCharacterSamples(transformed, nextState, characterInstanceId)
            check(error == null) { error ?: "invalid character samples" }
            nextState
        }
    }

    suspend fun createManualCharacterSample(
        access: HerAccessContext,
        reason: String,
        sample: HerDialogueSample,
        expectedRevision: Long? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = reason,
        expectedRevision = expectedRevision,
        requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_CREATE)
    ) { state ->
        check(sample.id !in state.dialogueSamples.map { it.id }) { "sample id already exists" }
        check(sample.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
            "manual sample creation requires a local manual source"
        }
        check(sample.characterInstanceId == null || sample.characterInstanceId == state.characterInstanceId) {
            "sample character instance mismatch"
        }
        val base = sample.copy(
            source = HER_SAMPLE_SOURCE_LOCAL_MANUAL,
            characterInstanceId = state.characterInstanceId,
            reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
            reviewedAt = null,
            reviewedBy = null,
            reviewBasis = null,
            provenanceStatus = HER_PROVENANCE_UNKNOWN,
            provenanceEvidenceId = null
        )
        if (base.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) {
            check(base.scopeId.isBlank() && base.privacyStatus == HER_PRIVACY_UNKNOWN) {
                "unknown sample must not have scope or privacy"
            }
            check(validateCharacterSamples(listOf(base), state, state.characterInstanceId) == null)
            state.copy(dialogueSamples = state.dialogueSamples + base)
        } else {
            check(base.sampleClass in setOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE)) {
                "Stage 3B manual evidence supports only CHARACTER/PRIVATE"
            }
            val evidence = samplePolicy.createOwnerManualEvidence(state, base, System.currentTimeMillis())
            val withEvidence = base.copy(provenanceEvidenceId = evidence.evidenceId)
            val error = validateCharacterSamples(listOf(withEvidence), state.copy(sampleEvidence = state.sampleEvidence + evidence), state.characterInstanceId)
            check(error == null) { error ?: "invalid sample" }
            state.copy(
                dialogueSamples = state.dialogueSamples + withEvidence,
                sampleEvidence = state.sampleEvidence + evidence
            )
        }
    }

    suspend fun classifyCharacterSample(
        access: HerAccessContext,
        characterInstanceId: String,
        sampleId: String,
        sampleClass: String,
        privacyStatus: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        if (sampleClass !in setOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE)) {
            return HerStateCommitResult.PermissionDenied("unsupported manual sample classification")
        }
        return updateInternal(
            access = access,
            reason = "sample.classify",
            expectedRevision = expectedRevision,
            requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_CREATE)
        ) { state ->
            val current = state.dialogueSamples.firstOrNull { it.id == sampleId }
                ?: error("sample not found")
            check(current.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) {
                "only unknown samples can be classified"
            }
            check(current.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL || isImportedSampleSource(current.source)) {
                "only locally created manual or imported samples can be classified"
            }
            check(current.provenanceEvidenceId == null) {
                "unknown sample must not already have provenance"
            }
            val scope = when (sampleClass) {
                HER_SAMPLE_CLASS_CHARACTER -> state.identity.scopes.firstOrNull {
                    it.type == HER_SCOPE_TYPE_CHARACTER &&
                        it.characterInstanceId == state.characterInstanceId
                }
                HER_SAMPLE_CLASS_PRIVATE -> state.identity.scopes.firstOrNull {
                    it.type == HER_SCOPE_TYPE_PRIVATE &&
                        it.characterInstanceId == state.characterInstanceId &&
                        it.ownerUserId == state.identity.ownerUserId
                }
                else -> null
            } ?: error("classification scope unavailable")
            val base = current.copy(
                characterInstanceId = state.characterInstanceId,
                sampleClass = sampleClass,
                privacyStatus = privacyStatus,
                scopeId = scope.id,
                reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                reviewedAt = null,
                reviewedBy = null,
                reviewBasis = null,
                provenanceStatus = HER_PROVENANCE_UNKNOWN,
                provenanceEvidenceId = null
            )
            val evidence = if (current.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
                samplePolicy.createOwnerManualEvidence(state, base, System.currentTimeMillis())
            } else {
                samplePolicy.createOwnerImportedEvidence(state, base, System.currentTimeMillis())
            }
            val classified = base.copy(provenanceEvidenceId = evidence.evidenceId)
            val error = validateCharacterSamples(
                listOf(classified),
                state.copy(sampleEvidence = state.sampleEvidence + evidence),
                characterInstanceId
            )
            check(error == null) { error ?: "invalid classification" }
            state.copy(
                dialogueSamples = state.dialogueSamples.map { if (it.id == sampleId) classified else it },
                sampleEvidence = state.sampleEvidence + evidence
            )
        }
    }

    suspend fun acceptQqInbound(
        access: HerAccessContext,
        receipt: HerQqInboxReceipt,
        seq: Long?,
        session: HerQqGatewaySession? = null
    ): HerQqInboxAdmission {
        var accepted = false
        var duplicate = false
        val result = updateInternal(
            access = access,
            reason = "qq.inbound",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val existing = state.qqInbox.firstOrNull { it.eventId == receipt.eventId }
            val now = System.currentTimeMillis()
            var next = state
            if (existing == null) {
                val candidate = trimQqReliability(next, now)
                check(candidate.qqInbox.size < HER_QQ_INBOX_MAX_RECORDS) {
                    "QQ inbox capacity exceeded"
                }
                accepted = true
                val oversized = receipt.content.length > HER_QQ_INBOX_CONTENT_MAX_CHARS
                next = candidate.copy(
                    qqInbox = candidate.qqInbox + receipt.copy(
                        seq = seq,
                        status = if (oversized) HER_QQ_INBOX_STATUS_FAILED
                        else HER_QQ_INBOX_STATUS_RECEIVED,
                        content = if (oversized) "" else receipt.content,
                        images = if (oversized) emptyList() else receipt.images,
                        error = if (oversized) "inbound content exceeds ${HER_QQ_INBOX_CONTENT_MAX_CHARS} chars"
                        else receipt.error,
                        updatedAt = now
                    )
                )
            } else {
                duplicate = true
            }
            val currentSession = session ?: next.qqGatewaySession
            val updatedSession = when {
                session != null -> session.copy(updatedAt = now)
                seq != null && currentSession != null && currentSession.sessionId.isNotBlank() ->
                    currentSession.copy(
                        lastSeq = maxOf(currentSession.lastSeq ?: seq, seq),
                        updatedAt = now
                    )
                else -> currentSession
            }
            next = trimQqReliability(next.copy(qqGatewaySession = updatedSession), now)
            next
        }
        return HerQqInboxAdmission(
            committed = result is HerStateCommitResult.Committed,
            accepted = accepted && result is HerStateCommitResult.Committed,
            duplicate = duplicate && result is HerStateCommitResult.Committed,
            result = result
        )
    }

    suspend fun recordQqGatewaySession(
        access: HerAccessContext,
        session: HerQqGatewaySession?
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.gateway.session",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> state.copy(qqGatewaySession = session) }

    suspend fun recordQqGatewaySeq(
        access: HerAccessContext,
        seq: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.gateway.seq",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val current = state.qqGatewaySession ?: return@updateInternal state
        state.copy(
            qqGatewaySession = current.copy(
                lastSeq = maxOf(current.lastSeq ?: seq, seq),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun markQqInboxStatus(
        access: HerAccessContext,
        eventId: String,
        status: String,
        error: String? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.inbox.status",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val now = System.currentTimeMillis()
        val receipt = state.qqInbox.firstOrNull { it.eventId == eventId }
            ?: return@updateInternal state
        val next = receipt.copy(
            status = status,
            attempts = if (status == HER_QQ_INBOX_STATUS_PROCESSING) {
                receipt.attempts + 1
            } else receipt.attempts,
            updatedAt = now,
            error = error,
            content = if (status == HER_QQ_INBOX_STATUS_COMPLETED ||
                status == HER_QQ_INBOX_STATUS_FAILED
            ) "" else receipt.content,
            images = if (status == HER_QQ_INBOX_STATUS_COMPLETED ||
                status == HER_QQ_INBOX_STATUS_FAILED
            ) emptyList() else receipt.images
        )
        trimQqReliability(
            state.copy(
                qqInbox = state.qqInbox.map { if (it.eventId == eventId) next else it }
            ),
            now
        )
    }

    /**
     * Create/reuse an isolated group Scope/Channel/Binding for an accepted QQ group.
     * No whitelist and no private Scope data are involved; only local owner admin can
     * provision the group container. The group binding has no private user identity.
     */
    suspend fun ensureQqGroupIdentity(
        access: HerAccessContext,
        groupOpenId: String,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.group.identity",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val externalId = groupOpenId.trim()
        if (externalId.isBlank()) return@updateInternal state
        val characterId = state.characterInstanceId
        val identity = state.identity
        val channels = identity.channels.toMutableList()
        val existingChannel = channels.firstOrNull {
            it.characterInstanceId == characterId &&
                it.channelType == HER_CHANNEL_QQ_GROUP &&
                it.externalAccountId == externalId
        }
        val channel = existingChannel ?: HerChannel(
            characterInstanceId = characterId,
            channelType = HER_CHANNEL_QQ_GROUP,
            externalAccountId = externalId,
            externalDisplayName = null,
            lastSeenAt = now,
            createdAt = now,
            updatedAt = now
        ).also { channels += it }
        val scopes = identity.scopes.toMutableList()
        val matchingScopes = scopes.filter {
            it.characterInstanceId == characterId &&
                it.type == HER_SCOPE_TYPE_GROUP &&
                it.externalGroupId == externalId
        }
        if (matchingScopes.size > 1) return@updateInternal state
        val existingScope = matchingScopes.singleOrNull()
        val scope = if (existingScope != null) {
            if (existingScope.ownerUserId == null) existingScope else existingScope.copy(
                ownerUserId = null, updatedAt = now
            ).also { scopes[scopes.indexOf(existingScope)] = it }
        } else HerScope(
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = characterId,
            ownerUserId = null,
            externalGroupId = externalId,
            createdAt = now,
            updatedAt = now
        ).also { scopes += it }
        val bindings = identity.bindings.toMutableList()
        val channelBindings = bindings.filter { it.channelId == channel.id }
        val nonRevoked = channelBindings.filter { it.bindingStatus != HER_BINDING_REVOKED }
        if (nonRevoked.size > 1) return@updateInternal state
        // A previously revoked group binding is an owner security decision: never
        // resurrect it just because another inbound group event arrives.
        if (channelBindings.isNotEmpty() && nonRevoked.isEmpty()) return@updateInternal state
        val reusable = nonRevoked.singleOrNull()
        val activeBinding = if (reusable != null) {
            val updated = reusable.copy(
                characterInstanceId = characterId,
                scopeId = scope.id,
                userId = null,
                bindingStatus = HER_BINDING_ACTIVE,
                verificationMethod = "qq_group_received",
                verifiedAt = now,
                verifiedBy = "qq_group",
                permissionVersion = reusable.permissionVersion.coerceAtLeast(1L),
                updatedAt = now,
                revokedAt = null,
                revokeReason = null
            )
            bindings[bindings.indexOf(reusable)] = updated
            updated
        } else {
            HerChannelBinding(
                channelId = channel.id,
                characterInstanceId = characterId,
                scopeId = scope.id,
                userId = null,
                bindingStatus = HER_BINDING_ACTIVE,
                verificationMethod = "qq_group_received",
                verifiedAt = now,
                verifiedBy = "qq_group",
                permissionVersion = 1L,
                createdAt = now,
                updatedAt = now
            ).also { bindings += it }
        }
        val audits = identity.bindingAudit.toMutableList()
        if (reusable == null) {
            audits += HerBindingAudit(
                bindingId = activeBinding.id,
                event = "CREATED",
                actor = "qq_group",
                newStatus = HER_BINDING_ACTIVE,
                reason = "qq_group_received",
                createdAt = now
            )
        }
        state.copy(
            identity = identity.copy(
                channels = channels,
                scopes = scopes,
                bindings = bindings,
                bindingAudit = audits
            )
        )
    }

    suspend fun appendQqInboundUserMessage(
        access: HerAccessContext,
        eventId: String,
        message: HerChatMessage
    ): HerStateCommitResult = updateQqReliabilityWithAccess(
        access = access,
        reason = "qq.inbound.user"
    ) { state, _ ->
        val receipt = state.qqInbox.firstOrNull { it.eventId == eventId }
            ?: error("QQ inbound receipt missing")
        val existingMessage = message.externalMessageId?.let { external ->
            state.messages.firstOrNull {
                it.source == message.source &&
                    it.scopeId == message.scopeId &&
                    it.externalMessageId == external
            }
        }
        if (existingMessage != null) {
            val nextReceipt = receipt.copy(
                userMessageId = receipt.userMessageId ?: existingMessage.id,
                status = HER_QQ_INBOX_STATUS_PROCESSING,
                attempts = receipt.attempts + 1,
                updatedAt = System.currentTimeMillis()
            )
            return@updateQqReliabilityWithAccess state.copy(
                qqInbox = state.qqInbox.map {
                    if (it.eventId == eventId) nextReceipt else it
                }
            )
        }
        if (receipt.userMessageId != null) {
            return@updateQqReliabilityWithAccess state.copy(
                qqInbox = state.qqInbox.map {
                    if (it.eventId == eventId) receipt.copy(
                        attempts = receipt.attempts + 1,
                        status = HER_QQ_INBOX_STATUS_PROCESSING,
                        updatedAt = System.currentTimeMillis()
                    ) else it
                }
            )
        }
        val nextReceipt = receipt.copy(
            userMessageId = message.id,
            status = HER_QQ_INBOX_STATUS_PROCESSING,
            attempts = receipt.attempts + 1,
            updatedAt = System.currentTimeMillis(),
            error = null,
            content = receipt.content,
            images = receipt.images
        )
        state.withMessage(message).copy(
            qqInbox = state.qqInbox.map { if (it.eventId == eventId) nextReceipt else it }
        )
    }

    suspend fun appendQqPrivateReplyAndOutbox(
        access: HerAccessContext,
        eventId: String,
        reply: HerChatMessage,
        outbox: HerQqOutboxRecord,
        extraTransform: (HerState, HerAccessContext) -> HerState = { state, _ -> state }
    ): HerStateCommitResult = updateQqReliabilityWithAccess(
        access = access,
        reason = "qq.reply.outbox"
    ) { state, currentAccess ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        val baseState = extraTransform(state, currentAccess)
        val receipt = baseState.qqInbox.firstOrNull { it.eventId == eventId }
        val nextState = if (baseState.qqOutbox.any { it.idempotencyKey == outbox.idempotencyKey }) {
            baseState
        } else {
            check(baseState.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
                "QQ outbox capacity exceeded"
            }
            baseState.copy(qqOutbox = baseState.qqOutbox + outbox)
        }
        val completed = receipt?.copy(
            status = HER_QQ_INBOX_STATUS_COMPLETED,
            updatedAt = System.currentTimeMillis(),
            replyMessageId = reply.id,
            outboxId = outbox.id,
            error = null,
            content = "",
            images = emptyList()
        )
        nextState
            .let { base ->
                if (base.messages.any { it.id == reply.id }) base
                else base.withMessage(reply)
            }
            .let { base ->
                if (completed == null) base
                else base.copy(qqInbox = base.qqInbox.map {
                    if (it.eventId == eventId) completed else it
                })
            }
    }

    /**
     * Persist a complete QQ group turn under the group's own Scope: group-scoped
     * assistant message, group dynamic state/last-used updates, Outbox and completed
     * inbox receipt. Must be called with a valid group AccessContext.
     */
    suspend fun appendQqGroupTurnAndOutbox(
        access: HerAccessContext,
        eventId: String,
        reply: HerChatMessage,
        outbox: HerQqOutboxRecord,
        extraTransform: (HerState, HerAccessContext) -> HerState = { state, _ -> state }
    ): HerStateCommitResult = updateQqReliabilityWithAccess(
        access = access,
        reason = "qq.group.turn"
    ) { state, currentAccess ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        val boundOutbox = if (outbox.localMessageId.isNullOrBlank()) {
            outbox.copy(localMessageId = reply.id)
        } else outbox
        val baseState = extraTransform(state, currentAccess)
        val nextState = if (baseState.qqOutbox.any { it.idempotencyKey == boundOutbox.idempotencyKey }) {
            baseState
        } else {
            check(baseState.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
                "QQ outbox capacity exceeded"
            }
            baseState.copy(qqOutbox = baseState.qqOutbox + boundOutbox)
        }
        val receipt = nextState.qqInbox.firstOrNull { it.eventId == eventId }
        val completed = receipt?.copy(
            status = HER_QQ_INBOX_STATUS_COMPLETED,
            updatedAt = System.currentTimeMillis(),
            replyMessageId = reply.id,
            outboxId = boundOutbox.id,
            error = null,
            content = "",
            images = emptyList()
        )
        val withReply = if (nextState.messages.any { it.id == reply.id }) nextState
        else nextState.withMessage(reply)
        if (completed == null) withReply
        else withReply.copy(qqInbox = withReply.qqInbox.map {
            if (it.eventId == eventId) completed else it
        })
    }

    suspend fun appendQqGroupReplyAndOutbox(
        access: HerAccessContext,
        eventId: String,
        outbox: HerQqOutboxRecord
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.group.reply.outbox",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        val now = System.currentTimeMillis()
        val nextOutbox = if (state.qqOutbox.any { it.idempotencyKey == outbox.idempotencyKey }) {
            state.qqOutbox
        } else {
            check(state.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
                "QQ outbox capacity exceeded"
            }
            state.qqOutbox + outbox
        }
        val nextInbox = state.qqInbox.map { receipt ->
            if (receipt.eventId == eventId) {
                receipt.copy(
                    status = HER_QQ_INBOX_STATUS_COMPLETED,
                    updatedAt = now,
                    outboxId = outbox.id,
                    error = null,
                    content = "",
                    images = emptyList()
                )
            } else receipt
        }
        trimQqReliability(state.copy(qqOutbox = nextOutbox, qqInbox = nextInbox), now)
    }

    suspend fun appendQqProactiveMessageAndOutbox(
        access: HerAccessContext,
        message: HerChatMessage,
        outbox: HerQqOutboxRecord,
        extraTransform: (HerState, HerAccessContext) -> HerState = { state, _ -> state }
    ): HerStateCommitResult = updateQqReliabilityWithAccess(
        access = access,
        reason = "qq.proactive.outbox"
    ) { state, currentAccess ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        if (state.qqOutbox.any { it.idempotencyKey == outbox.idempotencyKey }) {
            return@updateQqReliabilityWithAccess state
        }
        val base = extraTransform(state, currentAccess)
        check(base.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
            "QQ outbox capacity exceeded"
        }
        val withOutbox = base.copy(qqOutbox = base.qqOutbox + outbox)
        if (withOutbox.messages.any { it.id == message.id }) withOutbox
        else withOutbox.withMessage(message)
    }

    suspend fun claimQqOutbox(
        access: HerAccessContext,
        id: String
    ): HerQqOutboxClaim {
        var claimed: HerQqOutboxRecord? = null
        val result = updateInternal(
            access = access,
            reason = "qq.outbox.claim",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val now = System.currentTimeMillis()
            val record = state.qqOutbox.firstOrNull { it.id == id }
            if (record == null ||
                record.status !in setOf(HER_QQ_OUTBOX_STATUS_PENDING, HER_QQ_OUTBOX_STATUS_RETRYABLE) ||
                (record.nextAttemptAt ?: 0L) > now ||
                (record.transportEligibleAt ?: 0L) > now
            ) {
                return@updateInternal state
            }
            if (record.attempts >= HER_QQ_OUTBOX_MAX_ATTEMPTS) {
                return@updateInternal state.copy(
                    qqOutbox = state.qqOutbox.map {
                        if (it.id == id) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_FAILED,
                            updatedAt = now,
                            error = "max delivery attempts reached",
                            content = ""
                        ) else it
                    }
                )
            }
            val next = record.copy(
                status = HER_QQ_OUTBOX_STATUS_SENDING,
                attempts = record.attempts + 1,
                lastAttemptAt = now,
                updatedAt = now,
                error = null
            )
            claimed = next
            trimQqReliability(
                state.copy(qqOutbox = state.qqOutbox.map { if (it.id == id) next else it }),
                now
            )
        }
        return HerQqOutboxClaim(
            committed = result is HerStateCommitResult.Committed,
            record = if (result is HerStateCommitResult.Committed) claimed else null,
            result = result
        )
    }

    /**
     * Public/legacy path may only record conservative non-success outcomes.
     * A trusted SENT can only be written by completePrivate after Ticket/Observation/
     * Evidence verification; business code calling this method with SENT is rejected.
     */
    suspend fun completeQqOutbox(
        access: HerAccessContext,
        id: String,
        status: String,
        externalMessageId: String? = null,
        error: String? = null,
        retryAfterMs: Long? = null
    ): HerStateCommitResult {
        if (status != HER_QQ_OUTBOX_STATUS_UNKNOWN) {
            return HerStateCommitResult.PermissionDenied("direct_non_unknown_completion_forbidden")
        }
        if (ticketStore.hasOutstanding { it.outboxId == id }) {
            // A trusted transport still owns this attempt; business cannot pre-empt it
            // with a conservative UNKNOWN write before the Ticket completes.
            return HerStateCommitResult.PermissionDenied("trusted_transport_active")
        }
        return completeQqOutboxInternal(
            access, id, HER_QQ_OUTBOX_STATUS_UNKNOWN, externalMessageId, error, retryAfterMs, allowTrustedSent = false
        )
    }

    private suspend fun completeQqOutboxTrusted(
        access: HerAccessContext,
        id: String,
        status: String,
        externalMessageId: String?,
        error: String?,
        retryAfterMs: Long? = null,
        precondition: ((HerState) -> Boolean)? = null
    ): HerStateCommitResult = completeQqOutboxInternal(
        access, id, status, externalMessageId, error, retryAfterMs, allowTrustedSent = true,
        precondition = precondition
    )

    private suspend fun completeQqOutboxInternal(
        access: HerAccessContext,
        id: String,
        status: String,
        externalMessageId: String? = null,
        error: String? = null,
        retryAfterMs: Long? = null,
        allowTrustedSent: Boolean,
        precondition: ((HerState) -> Boolean)? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.outbox.result",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE),
        precondition = precondition
    ) { state ->
        val now = System.currentTimeMillis()
        val record = state.qqOutbox.firstOrNull { it.id == id }
            ?: return@updateInternal state
        if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) return@updateInternal state
        if (status == HER_QQ_OUTBOX_STATUS_SENT && !allowTrustedSent) return@updateInternal state
        if (status !in setOf(
                HER_QQ_OUTBOX_STATUS_SENT,
                HER_QQ_OUTBOX_STATUS_RETRYABLE,
                HER_QQ_OUTBOX_STATUS_FAILED,
                HER_QQ_OUTBOX_STATUS_UNKNOWN
            )
        ) return@updateInternal state
        val next = record.copy(
            status = status,
            updatedAt = now,
            sentAt = if (status == HER_QQ_OUTBOX_STATUS_SENT) now else record.sentAt,
            externalMessageId = externalMessageId ?: record.externalMessageId,
            nextAttemptAt = if (status == HER_QQ_OUTBOX_STATUS_RETRYABLE) {
                now + (retryAfterMs ?: (5_000L * (record.attempts.coerceAtLeast(1))))
            } else null,
            error = error,
            content = if (status == HER_QQ_OUTBOX_STATUS_SENT ||
                status == HER_QQ_OUTBOX_STATUS_FAILED ||
                status == HER_QQ_OUTBOX_STATUS_UNKNOWN
            ) "" else record.content
        )
        var updated = state.copy(qqOutbox = state.qqOutbox.map { if (it.id == id) next else it })
        val actionId = record.sourceActionIntentId
        if (actionId != null) {
            updated = applyQqOutboxResultToAction(updated, actionId, status, externalMessageId, now)
        }
        trimQqReliability(updated, now)
    }

    /**
     * Runtime counterpart to the restart recovery. If a worker claimed SENDING
     * and the completion write never landed, keep it UNKNOWN after a bounded
     * period instead of retrying a maybe-sent message.
     */
    suspend fun recoverStaleQqSending(
        access: HerAccessContext,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.outbox.sending.recover",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val cutoff = now - HER_QQ_OUTBOX_SENDING_STALE_MS
        var next = state
        for (record in state.qqOutbox) {
            if (record.status != HER_QQ_OUTBOX_STATUS_SENDING ||
                (record.lastAttemptAt ?: record.updatedAt) > cutoff
            ) continue
            val actionId = record.sourceActionIntentId
            val action = actionId?.let { state.behavior.intents[it] }
            if (action != null && action.status in setOf(HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED) &&
                action.delivery.dispatchStartedAt == null
            ) {
                // A: no external-call permission was ever committed. Recover the pre-dispatch claim.
                next = next.copy(
                    qqOutbox = next.qqOutbox.map {
                        if (it.id == record.id) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_PENDING,
                            updatedAt = now,
                            nextAttemptAt = now,
                            transportEligibleAt = now,
                            error = "recovered pre-dispatch claim"
                        ) else it
                    },
                    messages = next.messages.map { message ->
                        if (message.id == action.delivery.localMessageId) message.copy(
                            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = "recovered_pre_dispatch"
                        ) else message
                    }
                )
            } else {
                var updated = next.copy(
                    qqOutbox = next.qqOutbox.map {
                        if (it.id == record.id) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                            updatedAt = now,
                            error = "delivery completion missing past timeout",
                            content = ""
                        ) else it
                    }
                )
                // Once outbox SENDING has crossed the dispatch boundary, any non-terminal
                // linked Action must be conservatively UNKNOWN; only the explicit A branch
                // (proof of no dispatch permission) may return to PENDING.
                val terminal = setOf(
                    HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
                    HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
                )
                if (action != null && action.status !in terminal) {
                    val unknownAction = if (action.status == HER_ACTION_STATUS_UNKNOWN) action else {
                        updated = PrologueHerMotivationEngine.enterUnknown(updated, action, now, "stale_sending_after_dispatch").first
                        updated.behavior.intents[action.id] ?: action
                    }
                    updated = PrologueHerMotivationEngine.updateMessageForAction(updated, unknownAction, now)
                }
                next = updated
            }
        }
        trimQqReliability(next, now)
    }

    suspend fun recoverQqReliability(
        access: HerAccessContext
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.reliability.recover",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val now = System.currentTimeMillis()
        val nextInbox = state.qqInbox.map { receipt ->
            if (receipt.status == HER_QQ_INBOX_STATUS_PROCESSING) {
                receipt.copy(
                    status = HER_QQ_INBOX_STATUS_RETRYABLE,
                    updatedAt = now,
                    error = "recovered after process restart"
                )
            } else receipt
        }
        var next = state.copy(qqInbox = nextInbox)
        for (record in state.qqOutbox) {
            if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) continue
            val actionId = record.sourceActionIntentId
            val action = actionId?.let { state.behavior.intents[it] }
            if (action != null && action.status in setOf(HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED) &&
                action.delivery.dispatchStartedAt == null
            ) {
                next = next.copy(
                    qqOutbox = next.qqOutbox.map {
                        if (it.id == record.id) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_PENDING,
                            updatedAt = now,
                            nextAttemptAt = now,
                            transportEligibleAt = now,
                            error = "recovered pre-dispatch claim"
                        ) else it
                    },
                    messages = next.messages.map { message ->
                        if (message.id == action.delivery.localMessageId) message.copy(
                            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = "recovered_pre_dispatch"
                        ) else message
                    }
                )
            } else {
                var updated = next.copy(
                    qqOutbox = next.qqOutbox.map {
                        if (it.id == record.id) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                            updatedAt = now,
                            error = "delivery outcome unknown after process restart",
                            content = ""
                        ) else it
                    }
                )
                val terminal = setOf(
                    HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
                    HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
                )
                if (action != null && action.status !in terminal) {
                    val unknownAction = if (action.status == HER_ACTION_STATUS_UNKNOWN) action else {
                        updated = PrologueHerMotivationEngine.enterUnknown(updated, action, now, "process_restart_after_dispatch").first
                        updated.behavior.intents[action.id] ?: action
                    }
                    updated = PrologueHerMotivationEngine.updateMessageForAction(updated, unknownAction, now)
                }
                next = updated
            }
        }
        trimQqReliability(next, now)
    }

    private fun applyQqOutboxResultToAction(
        state: HerState,
        actionId: String,
        outboxStatus: String,
        externalMessageId: String?,
        now: Long
    ): HerState {
        val action = state.behavior.intents[actionId] ?: return state
        if (PrologueHerStateTransitions.isTerminalAction(action.status)) return state
        val target = when (outboxStatus) {
            HER_QQ_OUTBOX_STATUS_SENT -> HER_ACTION_STATUS_COMPLETED to HER_DELIVERY_PLATFORM_ACCEPTED
            HER_QQ_OUTBOX_STATUS_RETRYABLE -> HER_ACTION_STATUS_QUEUED to HER_DELIVERY_QUEUED
            HER_QQ_OUTBOX_STATUS_FAILED -> HER_ACTION_STATUS_FAILED to HER_DELIVERY_FAILED
            HER_QQ_OUTBOX_STATUS_UNKNOWN -> HER_ACTION_STATUS_UNKNOWN to HER_DELIVERY_UNKNOWN
            else -> null
        } ?: return state
        if (!PrologueHerStateTransitions.canTransitionAction(action.status, target.first) ||
            !PrologueHerStateTransitions.canTransitionDelivery(action.deliveryState, target.second)
        ) return state
        var next = state
        when (outboxStatus) {
            HER_QQ_OUTBOX_STATUS_SENT -> {
                val outcomeState = if (action.erasureAt != null) HER_OUTCOME_NOT_APPLICABLE else HER_OUTCOME_PENDING
                val completed = action.copy(
                    status = HER_ACTION_STATUS_COMPLETED,
                    deliveryState = HER_DELIVERY_PLATFORM_ACCEPTED,
                    outcomeState = outcomeState,
                    outcome = HerActionOutcome(
                        state = outcomeState,
                        openedAt = if (outcomeState == HER_OUTCOME_PENDING) now else null,
                        replyDueAt = if (outcomeState == HER_OUTCOME_PENDING) now + 24L * 60L * 60L * 1000L else null,
                        settledAt = if (outcomeState == HER_OUTCOME_NOT_APPLICABLE) now else null,
                        reasonCode = "qq_platform_accepted"
                    ),
                    delivery = action.delivery.copy(externalMessageId = externalMessageId ?: action.delivery.externalMessageId),
                    errorCode = "",
                    updatedAt = now,
                    revision = action.revision + 1
                )
                next = next.copy(behavior = next.behavior.copy(intents = next.behavior.intents + (actionId to completed)))
                next = PrologueHerMotivationEngine.updateIntentionForAction(next, completed, HER_INTENTION_STATUS_COMPLETED, now, "qq_platform_accepted")
                next = PrologueHerMotivationEngine.updateMessageForAction(next, completed, now)
                next = clearActiveIntent(next, completed)
                next = addHistory(next, completed, now)
            }
            HER_QQ_OUTBOX_STATUS_RETRYABLE -> {
                val retry = action.copy(
                    status = HER_ACTION_STATUS_QUEUED,
                    deliveryState = HER_DELIVERY_QUEUED,
                    delivery = action.delivery.copy(transportEligibleAt = now + 5_000L),
                    errorCode = "qq_retryable",
                    updatedAt = now,
                    revision = action.revision + 1
                )
                next = next.copy(behavior = next.behavior.copy(intents = next.behavior.intents + (actionId to retry)))
                next = PrologueHerMotivationEngine.updateMessageForAction(next, retry, now)
            }
            HER_QQ_OUTBOX_STATUS_FAILED -> {
                val failed = action.copy(
                    status = HER_ACTION_STATUS_FAILED,
                    deliveryState = HER_DELIVERY_FAILED,
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "qq_failed"),
                    errorCode = "qq_failed",
                    updatedAt = now,
                    revision = action.revision + 1
                )
                next = next.copy(behavior = next.behavior.copy(intents = next.behavior.intents + (actionId to failed)))
                next = PrologueHerMotivationEngine.updateIntentionForAction(next, failed, HER_INTENTION_STATUS_ABANDONED, now, "qq_failed")
                next = PrologueHerMotivationEngine.updateMessageForAction(next, failed, now)
                next = clearActiveIntent(next, failed)
                next = addHistory(next, failed, now)
            }
            HER_QQ_OUTBOX_STATUS_UNKNOWN -> {
                val (entered, unknownAction) = PrologueHerMotivationEngine.enterUnknown(next, action, now, "qq_result_unknown")
                next = PrologueHerMotivationEngine.updateMessageForAction(entered, unknownAction, now)
            }
        }
        return next
    }

    suspend fun reviewCharacterSample(
        access: HerAccessContext,
        characterInstanceId: String,
        sampleId: String,
        decision: String,
        basis: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        if (decision !in setOf(HER_SAMPLE_REVIEW_CANDIDATE, HER_SAMPLE_REVIEW_APPROVED, HER_SAMPLE_REVIEW_REJECTED)) {
            return HerStateCommitResult.PermissionDenied("invalid review decision")
        }
        return updateInternal(
            access = access,
            reason = "sample.review",
            expectedRevision = expectedRevision,
            requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_REVIEW)
        ) { state ->
            val current = state.dialogueSamples.firstOrNull { it.id == sampleId }
                ?: error("sample not found")
            val now = System.currentTimeMillis()
            val reviewed = current.copy(
                reviewStatus = decision,
                reviewedAt = now,
                reviewedBy = "local_owner:${state.identity.ownerUserId}",
                reviewBasis = basis.trim()
            )
            val error = validateCharacterSamples(listOf(reviewed), state, characterInstanceId)
            check(error == null) { error ?: "invalid review" }
            state.copy(
                dialogueSamples = state.dialogueSamples.map { if (it.id == sampleId) reviewed else it }
            )
        }
    }

    suspend fun deleteCharacterSample(
        access: HerAccessContext,
        characterInstanceId: String,
        sampleId: String,
        reason: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        return updateInternal(
            access = access,
            reason = reason,
            expectedRevision = expectedRevision,
            requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_CREATE)
        ) { state ->
            val sample = state.dialogueSamples.firstOrNull { it.id == sampleId }
                ?: error("sample not found")
            val now = System.currentTimeMillis()
            val evidence = state.sampleEvidence.map { item ->
                if (item.evidenceId == sample.provenanceEvidenceId &&
                    item.status == HER_EVIDENCE_STATUS_ACTIVE
                ) {
                    item.copy(
                        status = HER_EVIDENCE_STATUS_REVOKED,
                        revokedAt = now,
                        revokedBy = "local_owner:${state.identity.ownerUserId}",
                        revokeReason = "sample deleted"
                    ).copySigned(PrologueHerSampleEvidenceRuntime.signer)
                } else item
            }
            state.copy(
                dialogueSamples = state.dialogueSamples.filterNot { it.id == sampleId },
                sampleEvidence = evidence
            )
        }
    }

    suspend fun recordSampleUsage(
        access: HerAccessContext,
        sampleId: String
    ): HerStateCommitResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed")
        val read = loadLocked()
        val current = state ?: return@withLock HerStateCommitResult.Unavailable(read)
        when (val validation = validateAccessInState(current, access)) {
            HerAccessValidation.Valid -> Unit
            is HerAccessValidation.Invalid -> return@withLock if (validation.reason.startsWith("stale:")) {
                HerStateCommitResult.AccessStale(validation.reason, validation.currentStatus)
            } else HerStateCommitResult.PermissionDenied(validation.reason)
        }
        val sample = current.dialogueSamples.firstOrNull { it.id == sampleId }
            ?: return@withLock HerStateCommitResult.PermissionDenied("sample not found")
        if (!samplePolicy.isEligibleForInjection(current, access, sample)) {
            return@withLock HerStateCommitResult.PermissionDenied("sample use not authorized")
        }
        val now = System.currentTimeMillis()
        val next = current.copy(
            dialogueSamples = current.dialogueSamples.map {
                if (it.id == sampleId) it.copy(lastUsedAt = now) else it
            },
            stateRevision = current.stateRevision + 1
        )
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

    private fun validateCharacterSamples(
        samples: List<HerDialogueSample>,
        state: HerState,
        characterInstanceId: String
    ): String? {
        if (samples.any { it.characterInstanceId != characterInstanceId }) {
            return "sample character instance mismatch"
        }
        return samples.firstNotNullOfOrNull { samplePolicy.validateForStorage(state, it) }
    }

    suspend fun addMemory(
        access: HerAccessContext,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.add",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "memory content is blank" }
        check(state.memories.size < HER_MEMORY_MAX_RECORDS) { "memory capacity exceeded" }
        val memory = HerMemory(
            kind = normalizeMemoryKind(kind),
            content = text.take(HER_MEMORY_CONTENT_MAX),
            importance = importance.coerceIn(1, 5),
            scopeId = scopeId,
            provenanceStatus = HER_PROVENANCE_UNKNOWN,
            userConfirmed = confirmed,
            createdAt = now,
            updatedAt = now,
            layer = HER_MEMORY_LAYER_L1,
            lifecycle = if (confirmed) HER_MEMORY_LIFECYCLE_ACTIVE else HER_MEMORY_LIFECYCLE_CANDIDATE,
            sourceNature = HER_MEMORY_SOURCE_USER_STATEMENT,
            layerOrigin = "manual",
            lifecycleChangedAt = now,
            contentHash = memoryContentHash(text.take(HER_MEMORY_CONTENT_MAX), scopeId, HER_MEMORY_LAYER_L1),
            normalizedKey = memoryNormalizedKey(text.take(HER_MEMORY_CONTENT_MAX), scopeId, HER_MEMORY_LAYER_L1, normalizeMemoryKind(kind))
        )
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, now, "user add"),
            now
        )
        state.copy(
            memories = state.memories + memory,
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun updateMemory(
        access: HerAccessContext,
        id: String,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.update",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val old = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
            ?: error("memory not found")
        check(old.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED && old.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED) { "memory is revoked or expired" }
        val text = content.trim()
        check(text.isNotBlank()) { "memory content is blank" }
        val newKind = normalizeMemoryKind(kind)
        val newImportance = importance.coerceIn(1, 5)
        val contentChanged = text != old.content || newKind != old.kind || newImportance != old.importance
        if (!contentChanged && old.userConfirmed == confirmed) return@updateMemoryGovernance state
        val updated = old.copy(
            content = text.take(HER_MEMORY_CONTENT_MAX),
            kind = newKind,
            importance = newImportance,
            userConfirmed = confirmed,
            provenanceStatus = if (contentChanged) {
                if (old.sourceMessageIds.isNotEmpty()) HER_PROVENANCE_APPROXIMATE
                else HER_PROVENANCE_UNKNOWN
            } else old.provenanceStatus,
            updatedAt = now,
            lifecycle = if (!contentChanged && old.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE && confirmed) HER_MEMORY_LIFECYCLE_ACTIVE else old.lifecycle,
            lifecycleChangedAt = if (!contentChanged && old.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE && confirmed) now else old.lifecycleChangedAt,
            contentHash = memoryContentHash(text.take(HER_MEMORY_CONTENT_MAX), scopeId, old.layer),
            normalizedKey = memoryNormalizedKey(text.take(HER_MEMORY_CONTENT_MAX), scopeId, old.layer, newKind),
            memoryVersion = old.memoryVersion + 1
        )
        val action = if (contentChanged) {
            HER_MEMORY_REVISION_ACTION_UPDATE
        } else HER_MEMORY_REVISION_ACTION_CONFIRM
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            updated.toMemoryRevision(action, now, "user edit"),
            now
        )
        state.copy(
            memories = state.memories.map { if (it.id == id) updated else it },
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun confirmMemory(
        access: HerAccessContext,
        id: String,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.confirm",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val old = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
            ?: error("memory not found")
        check(old.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED && old.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED) { "memory is revoked or expired" }
        if (old.userConfirmed == confirmed) return@updateMemoryGovernance state
        val activate = confirmed && old.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE
        val updated = old.copy(
            userConfirmed = confirmed,
            lifecycle = if (activate) HER_MEMORY_LIFECYCLE_ACTIVE else old.lifecycle,
            lifecycleChangedAt = if (activate) now else old.lifecycleChangedAt,
            updatedAt = now,
            memoryVersion = old.memoryVersion + 1
        )
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            updated.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CONFIRM, now, "user confirm"),
            now
        )
        state.copy(
            memories = state.memories.map { if (it.id == id) updated else it },
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun revokeMemory(
        access: HerAccessContext,
        id: String,
        reason: String,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.revoke",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val old = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
            ?: error("memory not found")
        if (old.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED || old.revokedAt != null) return@updateMemoryGovernance state
        val updated = old.copy(
            revokedAt = now,
            lifecycle = HER_MEMORY_LIFECYCLE_REVOKED,
            lifecycleChangedAt = now,
            updatedAt = now,
            memoryVersion = old.memoryVersion + 1
        )
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            updated.toMemoryRevision(HER_MEMORY_REVISION_ACTION_REVOKE, now, reason),
            now
        )
        state.copy(
            memories = state.memories.map { if (it.id == id) updated else it },
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun recordMemoryExtraction(
        access: HerAccessContext,
        memories: List<HerMemory>,
        events: List<HerEvent>,
        cursorAt: Long?,
        cursorMessageId: String? = null,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.extract"
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing memory scope")
        val scopeType = state.resolvedScope(scopeId)?.type
        check(scopeType == HER_SCOPE_TYPE_PRIVATE || scopeType == HER_SCOPE_TYPE_GROUP) {
            "memory extraction requires a private or group scope"
        }
        val isGroupScope = scopeType == HER_SCOPE_TYPE_GROUP
        val existingMemoryKeys = state.memories
            .filter { it.scopeId == scopeId }
            .flatMap { m -> listOf(m.content.trim(), memoryNormalizedKey(m.content, scopeId, m.layer, m.kind)) }
            .toHashSet()
        val existingEventKeys = state.events
            .filter { it.scopeId == scopeId }
            .map { memoryContentHash(it.summary, scopeId, HER_MEMORY_LAYER_L1) }
            .toHashSet()
        val pendingProposals = state.memoryProposals.count {
            it.scopeId == scopeId && it.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_PENDING
        }
        check(pendingProposals < HER_MEMORY_PROPOSAL_MAX_PER_SCOPE) { "proposal capacity exceeded" }
        var nextMemories = state.memories
        var nextEvents = state.events
        var nextRevisions = state.memoryRevisions
        var nextAudits = state.memoryRevisionTrimAudits
        var nextEventsRevisions = state.eventRevisions
        var nextProposals = state.memoryProposals
        var nextEvidence = state.memoryEvidences
        var memorySlots = (HER_MEMORY_MAX_RECORDS - state.memories.size).coerceAtLeast(0)
        var eventSlots = (HER_EVENT_MAX_RECORDS - state.events.size).coerceAtLeast(0)
        for (draft in memories) {
            if (memorySlots <= 0) break
            val content = draft.content.trim()
            if (content.isBlank()) continue
            // Model/extraction output can only enter as an L1 candidate; L2/L3
            // promotions require governed evidence validation through Proposal review.
            val layer = HER_MEMORY_LAYER_L1
            val key = memoryNormalizedKey(content, scopeId, layer, normalizeMemoryKind(draft.kind))
            if (content in existingMemoryKeys || key in existingMemoryKeys) continue
            val rawIds = (draft.sourceMessageIds + listOfNotNull(draft.sourceMessageId)).distinct()
            val source = state.resolveCommitSources(access, rawIds, scopeId)
            val memoryId = if (draft.id.isNotBlank() && state.memories.none { it.id == draft.id }) {
                draft.id
            } else newHerId("mem")
            val userEvidence = source.messageIds.any { id ->
                state.messages.any { it.id == id && it.scopeId == scopeId && it.role == "user" }
            }
            val memberEvidence = source.messageIds.any { id ->
                state.messages.any {
                    it.id == id && it.scopeId == scopeId &&
                        it.role == "user" && !it.senderId.isNullOrBlank()
                }
            }
            val nature = when {
                draft.sourceNature == HER_MEMORY_SOURCE_USER_STATEMENT && userEvidence && !isGroupScope ->
                    HER_MEMORY_SOURCE_USER_STATEMENT
                draft.sourceNature == HER_MEMORY_SOURCE_SOURCE_SUPPORTED && source.messageIds.isNotEmpty() ->
                    HER_MEMORY_SOURCE_SOURCE_SUPPORTED
                draft.sourceNature == HER_MEMORY_SOURCE_SYSTEM_OBSERVATION ->
                    HER_MEMORY_SOURCE_SYSTEM_OBSERVATION
                else -> HER_MEMORY_SOURCE_MODEL_INFERENCE
            }
            // Ordinary explicit user facts in a private Scope, and explicit member
            // statements in a group Scope with real member evidence, are usable without
            // manual confirmation. Model inference/ambiguous/high-importance stay candidates.
            val lifecycle = when {
                !isGroupScope && nature == HER_MEMORY_SOURCE_USER_STATEMENT &&
                    draft.importance < 5 && userEvidence -> HER_MEMORY_LIFECYCLE_ACTIVE
                isGroupScope && nature == HER_MEMORY_SOURCE_SOURCE_SUPPORTED &&
                    draft.importance < 5 && memberEvidence -> HER_MEMORY_LIFECYCLE_ACTIVE
                else -> HER_MEMORY_LIFECYCLE_CANDIDATE
            }
            val proposal = HerMemoryProposal(
                id = newHerId("prop"),
                scopeId = scopeId,
                targetType = HER_MEMORY_TARGET_MEMORY,
                operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                layer = layer,
                kind = normalizeMemoryKind(draft.kind),
                content = content.take(HER_MEMORY_CONTENT_MAX),
                sourceNature = nature,
                sourceMessageId = source.primaryMessageId,
                sourceMessageIds = source.messageIds,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sources = source.sources,
                occurredAt = draft.occurredAt,
                extractedAt = draft.extractedAt ?: now,
                importance = draft.importance.coerceIn(1, 5),
                confidence = draft.confidence.coerceIn(0f, 1f),
                baseInputRevision = state.stateRevision,
                governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
                createdBy = "model",
                createdAt = now,
                decidedAt = now,
                decidedBy = "automatic_candidate_admission",
                contentHash = memoryContentHash(content, scopeId, layer),
                normalizedKey = key,
                evidenceSummary = "sources=${source.messageIds.size}",
                expiresAt = now + HER_MEMORY_PROPOSAL_TTL_MS
            )
            val memory = draft.copy(
                id = memoryId,
                kind = normalizeMemoryKind(draft.kind),
                content = content.take(HER_MEMORY_CONTENT_MAX),
                importance = draft.importance.coerceIn(1, 5),
                sourceMessageId = source.primaryMessageId,
                occurredAt = draft.occurredAt,
                scopeId = scopeId,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sourceMessageIds = source.messageIds,
                sources = source.sources,
                extractedAt = draft.extractedAt ?: now,
                provenanceStatus = if (source.messageIds.isNotEmpty()) {
                    HER_PROVENANCE_APPROXIMATE
                } else HER_PROVENANCE_UNKNOWN,
                confidence = draft.confidence.coerceIn(0f, 1f),
                userConfirmed = false,
                supersededBy = null,
                revokedAt = null,
                createdAt = now,
                updatedAt = now,
                layer = layer,
                lifecycle = lifecycle,
                sourceNature = nature,
                layerOrigin = "extraction",
                lifecycleChangedAt = now,
                contentHash = proposal.contentHash,
                normalizedKey = key,
                proposalId = proposal.id,
                memoryVersion = 1
            )
            existingMemoryKeys += content
            existingMemoryKeys += key
            nextMemories = nextMemories + memory
            nextProposals = nextProposals + proposal
            nextEvidence = addMemoryEvidence(state, nextEvidence, source, role = "source", memoryIds = listOf(memory.id), now = now)
            val (revisions, audits) = appendMemoryRevision(
                nextRevisions,
                nextAudits,
                memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, now, "proposal ${proposal.id}: candidate admission").copy(
                    actor = "system",
                    stateRevision = state.stateRevision + 1,
                    proposalId = proposal.id
                ),
                now
            )
            nextRevisions = revisions
            nextAudits = audits
            memorySlots--
        }
        for (draft in events) {
            if (eventSlots <= 0) break
            val summary = draft.summary.trim()
            if (summary.isBlank()) continue
            val key = memoryContentHash(summary, scopeId, HER_MEMORY_LAYER_L1)
            if (key in existingEventKeys) continue
            val rawIds = (draft.sourceMessageIds + listOfNotNull(draft.sourceMessageId)).distinct()
            val source = state.resolveCommitSources(access, rawIds, scopeId)
            val eventId = if (draft.id.isNotBlank() && state.events.none { it.id == draft.id }) {
                draft.id
            } else newHerId("evt")
            val userEvidence = source.messageIds.any { id ->
                state.messages.any { it.id == id && it.scopeId == scopeId && it.role == "user" }
            }
            val memberEvidence = source.messageIds.any { id ->
                state.messages.any {
                    it.id == id && it.scopeId == scopeId &&
                        it.role == "user" && !it.senderId.isNullOrBlank()
                }
            }
            val nature = when {
                draft.sourceNature == HER_MEMORY_SOURCE_USER_STATEMENT && userEvidence && !isGroupScope ->
                    HER_MEMORY_SOURCE_USER_STATEMENT
                draft.sourceNature == HER_MEMORY_SOURCE_SOURCE_SUPPORTED && source.messageIds.isNotEmpty() ->
                    HER_MEMORY_SOURCE_SOURCE_SUPPORTED
                draft.sourceNature == HER_MEMORY_SOURCE_SYSTEM_OBSERVATION ->
                    HER_MEMORY_SOURCE_SYSTEM_OBSERVATION
                else -> HER_MEMORY_SOURCE_MODEL_INFERENCE
            }
            val lifecycle = when {
                !isGroupScope && nature == HER_MEMORY_SOURCE_USER_STATEMENT &&
                    draft.importance < 5 && userEvidence -> HER_MEMORY_LIFECYCLE_ACTIVE
                isGroupScope && nature == HER_MEMORY_SOURCE_SOURCE_SUPPORTED &&
                    draft.importance < 5 && memberEvidence -> HER_MEMORY_LIFECYCLE_ACTIVE
                else -> HER_MEMORY_LIFECYCLE_CANDIDATE
            }
            val proposal = HerMemoryProposal(
                id = newHerId("prop"),
                scopeId = scopeId,
                targetType = HER_MEMORY_TARGET_EVENT,
                operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                layer = HER_MEMORY_LAYER_L1,
                kind = "event",
                content = summary.take(HER_MEMORY_CONTENT_MAX),
                sourceNature = nature,
                sourceMessageId = source.primaryMessageId,
                sourceMessageIds = source.messageIds,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sources = source.sources,
                occurredAt = draft.occurredAt,
                extractedAt = draft.extractedAt ?: now,
                importance = draft.importance.coerceIn(1, 5),
                confidence = if (source.messageIds.isNotEmpty()) 0.8f else 0.5f,
                baseInputRevision = state.stateRevision,
                governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
                createdBy = "model",
                createdAt = now,
                decidedAt = now,
                decidedBy = "automatic_candidate_admission",
                contentHash = key,
                normalizedKey = key,
                evidenceSummary = "sources=${source.messageIds.size}",
                expiresAt = now + HER_MEMORY_PROPOSAL_TTL_MS
            )
            val event = draft.copy(
                id = eventId,
                occurredAt = draft.occurredAt,
                summary = summary.take(HER_MEMORY_CONTENT_MAX),
                importance = draft.importance.coerceIn(1, 5),
                sourceMessageId = source.primaryMessageId,
                scopeId = scopeId,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sourceMessageIds = source.messageIds,
                sources = source.sources,
                extractedAt = draft.extractedAt ?: now,
                provenanceStatus = if (source.messageIds.isNotEmpty()) {
                    HER_PROVENANCE_APPROXIMATE
                } else HER_PROVENANCE_UNKNOWN,
                createdAt = now,
                updatedAt = now,
                lifecycle = lifecycle,
                sourceNature = nature,
                userConfirmed = false,
                revokedAt = null,
                supersededBy = null,
                proposalId = proposal.id,
                contentHash = key,
                updatedByRevision = 1
            )
            existingEventKeys += key
            nextEvents = nextEvents + event
            nextProposals = nextProposals + proposal
            nextEventsRevisions = nextEventsRevisions + event.toEventRevision(
                HER_MEMORY_REVISION_ACTION_EVENT_CREATE, now, "proposal ${proposal.id}: candidate admission", state.stateRevision + 1
            )
            nextEvidence = addMemoryEvidence(state, nextEvidence, source, role = "source", eventIds = listOf(event.id), now = now)
            eventSlots--
        }
        val nextCursors = if (cursorAt != null) {
            val previous = state.memoryExtractionCursors.firstOrNull { it.scopeId == scopeId }
            if (previous.isBeforeExtractionPosition(cursorAt, cursorMessageId.orEmpty())) {
                state.memoryExtractionCursors.filterNot { it.scopeId == scopeId } +
                    HerMemoryExtractionCursor(
                        scopeId = scopeId,
                        lastExtractedMessageAt = cursorAt,
                        lastExtractedMessageId = cursorMessageId,
                        updatedAt = now
                    )
            } else state.memoryExtractionCursors
        } else state.memoryExtractionCursors
        state.copy(
            memories = nextMemories,
            events = nextEvents,
            memoryRevisions = nextRevisions,
            memoryRevisionTrimAudits = nextAudits,
            memoryProposals = nextProposals,
            memoryEvidences = nextEvidence,
            eventRevisions = nextEventsRevisions,
            memoryExtractionCursors = nextCursors
        )
    }

    suspend fun submitMemoryProposal(
        access: HerAccessContext,
        proposal: HerMemoryProposal,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.proposal.submit",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        check(proposal.scopeId == scopeId) { "proposal scope mismatch" }
        if (proposal.idempotencyKey.isNotBlank() &&
            state.memoryProposals.any { it.scopeId == scopeId && it.idempotencyKey == proposal.idempotencyKey }
        ) return@updateMemoryGovernance state
        check(state.memoryProposals.count { it.scopeId == scopeId } < HER_MEMORY_PROPOSAL_MAX_PER_SCOPE) {
            "proposal capacity exceeded"
        }
        val normalizedLayer = proposal.layer.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 }
            ?: HER_MEMORY_LAYER_L1
        val normalized = proposal.copy(
            scopeId = scopeId,
            layer = normalizedLayer,
            governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING,
            rejectionReason = "",
            decidedAt = null,
            decidedBy = "",
            contentHash = memoryContentHash(proposal.content, scopeId, normalizedLayer),
            normalizedKey = memoryNormalizedKey(proposal.content, scopeId, normalizedLayer, normalizeMemoryKind(proposal.kind)),
            evidenceMemoryIds = proposal.evidenceMemoryIds.filter { it.isNotBlank() }.distinct(),
            conflictWithIds = proposal.conflictWithIds.filter { it.isNotBlank() }.distinct(),
            sourceMessageIds = proposal.sourceMessageIds.filter { it.isNotBlank() }.distinct(),
            sourceEventIds = proposal.sourceEventIds.filter { it.isNotBlank() }.distinct(),
            expiresAt = proposal.expiresAt ?: (now + HER_MEMORY_PROPOSAL_TTL_MS),
            createdAt = now
        )
        state.copy(memoryProposals = state.memoryProposals + normalized)
    }

    suspend fun decideMemoryProposal(
        access: HerAccessContext,
        proposalId: String,
        accept: Boolean,
        reason: String = "",
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult {
        // An accepted ERASE proposal is itself removed as related sensitive data by
        // eraseMemoryFromState, so remember its identity for post-commit cleanup.
        val eraseIntent = (snapshot() as? HerStateReadResult.Success)?.state
            ?.memoryProposals?.firstOrNull { it.id == proposalId }
            ?.takeIf {
                accept && it.operation == HER_MEMORY_PROPOSAL_OP_ERASE &&
                    !it.targetMemoryId.isNullOrBlank()
            }
        val result = updateMemoryGovernance(
            access = access,
            reason = "memory.proposal.decide",
            requiredScopeType = HER_SCOPE_TYPE_PRIVATE
        ) { state, _ ->
            val scopeId = access.scopeId ?: error("missing private scope")
            val proposal = state.memoryProposals.firstOrNull { it.id == proposalId && it.scopeId == scopeId }
                ?: error("proposal not found")
            if (proposal.governanceStatus != HER_MEMORY_PROPOSAL_STATUS_PENDING) {
                // Repeated/duplicate decision is an idempotent no-op: no memory, event or
                // evidence may be modified again.
                return@updateMemoryGovernance state
            }
            val rejection = if (accept) {
                validateProposalForAcceptance(state, proposal, access, now)
            } else null
            if (!accept || rejection != null) {
                val rejected = proposal.copy(
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_REJECTED,
                    rejectionReason = rejection ?: reason.ifBlank { "user_rejected" },
                    decidedAt = now,
                    decidedBy = "user_or_governance"
                )
                return@updateMemoryGovernance state.copy(
                    memoryProposals = state.memoryProposals.map { if (it.id == proposalId) rejected else it }
                )
            }
            val decided = proposal.copy(
                governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
                rejectionReason = "",
                decidedAt = now,
                decidedBy = "user_or_governance"
            )
            val acceptedState = state.copy(
                memoryProposals = state.memoryProposals.map { if (it.id == proposalId) decided else it }
            )
            applyAcceptedProposal(acceptedState, decided, access, now)
        }
        if (result is HerStateCommitResult.Committed && eraseIntent != null) {
            val tombstone = result.state.memoryErasureTombstones.lastOrNull {
                it.scopeId == eraseIntent.scopeId && it.memoryId == eraseIntent.targetMemoryId
            }
            if (tombstone != null) {
                withContext(NonCancellable) { storage.eraseDerived(tombstone, result.state) }
            }
        }
        return result
    }

    suspend fun transitionMemoryLifecycle(
        access: HerAccessContext,
        memoryId: String,
        lifecycle: String,
        reason: String,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "memory.lifecycle",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ -> transitionMemoryLifecycleInState(state, access, memoryId, lifecycle, reason, now) }

    suspend fun confirmEvent(
        access: HerAccessContext,
        eventId: String,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "event.confirm",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val event = state.events.firstOrNull { it.id == eventId && it.scopeId == scopeId }
            ?: error("event not found")
        if (event.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED ||
            event.lifecycle == HER_MEMORY_LIFECYCLE_EXPIRED
        ) error("event is revoked or expired")
        val updated = event.copy(
            lifecycle = if (confirmed && event.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE) {
                HER_MEMORY_LIFECYCLE_ACTIVE
            } else event.lifecycle,
            userConfirmed = confirmed,
            updatedAt = now,
            updatedByRevision = event.updatedByRevision + 1
        )
        val revisions = (state.eventRevisions + updated.toEventRevision(
            HER_MEMORY_REVISION_ACTION_EVENT_UPDATE, now, "user confirmation", state.stateRevision + 1
        )).groupBy { it.eventId }.flatMap { (_, list) ->
            list.takeLast(HER_EVENT_REVISION_MAX_PER_EVENT)
        }.takeLast(2_000)
        state.copy(
            events = state.events.map { if (it.id == eventId) updated else it },
            eventRevisions = revisions
        )
    }

    suspend fun revokeEvent(
        access: HerAccessContext,
        eventId: String,
        reason: String,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateMemoryGovernance(
        access = access,
        reason = "event.revoke",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val event = state.events.firstOrNull { it.id == eventId && it.scopeId == scopeId }
            ?: error("event not found")
        if (event.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED) return@updateMemoryGovernance state
        val updated = event.copy(
            lifecycle = HER_MEMORY_LIFECYCLE_REVOKED,
            revokedAt = now,
            updatedAt = now,
            updatedByRevision = event.updatedByRevision + 1
        )
        state.copy(
            events = state.events.map { if (it.id == eventId) updated else it },
            eventRevisions = (state.eventRevisions + updated.toEventRevision(
                HER_MEMORY_REVISION_ACTION_EVENT_REVOKE, now, reason, state.stateRevision + 1
            )).takeLast(2_000).let { revisions ->
                // Keep per-event history bounded and the global list bounded.
                val kept = revisions.filter { it.eventId in state.events.map { e -> e.id }.toSet() }
                val perEvent = kept.groupBy { it.eventId }.flatMap { (_, list) ->
                    list.takeLast(HER_EVENT_REVISION_MAX_PER_EVENT)
                }
                perEvent.takeLast(2_000)
            }
        )
    }

    suspend fun eraseMemory(
        access: HerAccessContext,
        memoryId: String,
        reason: String = "user_erasure",
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult {
        val result = updateMemoryGovernance(
            access = access,
            reason = "memory.erase",
            requiredScopeType = HER_SCOPE_TYPE_PRIVATE
        ) { state, _ ->
            val scopeId = access.scopeId ?: error("missing private scope")
            eraseMemoryFromState(state, scopeId, memoryId, reason, now)
        }
        if (result is HerStateCommitResult.Committed) {
            val scopeId = access.scopeId.orEmpty()
            val tombstone = result.state.memoryErasureTombstones.lastOrNull {
                it.scopeId == scopeId && it.memoryId == memoryId
            }
            if (tombstone != null) {
                withContext(NonCancellable) {
                    storage.eraseDerived(tombstone, result.state)
                }
            }
        }
        return result
    }

    /**
     * Retry incomplete derived-data cleanup from content-free tombstones. Safe to call
     * on process start and repeatedly; State is already authoritative.
     */
    suspend fun reconcileErasures(): Result<Unit> {
        val snapshot = (snapshot() as? HerStateReadResult.Success)?.state ?: return Result.success(Unit)
        var firstFailure: Throwable? = null
        val latestByKey = snapshot.memoryErasureTombstones.groupBy { it.scopeId to it.memoryId }
            .mapNotNull { (_, list) -> list.maxByOrNull { it.createdAt } }
        for (tombstone in latestByKey) {
            val result = withContext(NonCancellable) {
                runCatching { storage.eraseDerived(tombstone, snapshot) }
            }
            if (result.isFailure && firstFailure == null) firstFailure = result.exceptionOrNull()
        }
        return firstFailure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    suspend fun upsertDiary(
        access: HerAccessContext,
        day: String,
        content: String,
        sourceMessageIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "diary.upsert",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "diary content is blank" }
        val resolved = state.resolveCommitSources(access, sourceMessageIds, scopeId)
        val existing = state.diaries.firstOrNull { it.date == day && it.scopeId == scopeId }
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
            provenanceStatus = if (mergedIds.isNotEmpty()) {
                HER_PROVENANCE_APPROXIMATE
            } else HER_PROVENANCE_UNKNOWN
        )
        state.copy(
            diaries = (state.diaries.filterNot { it.date == day && it.scopeId == scopeId } + diary)
                .sortedByDescending { it.date }
        )
    }

    suspend fun recordSelfVersion(
        access: HerAccessContext,
        content: String,
        note: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        sourceDiaryId: String?,
        sourceMessageIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "self.apply",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "self content is blank" }
        val validMemories = sourceMemoryIds.filter { id ->
            state.memories.any {
                it.id == id && it.scopeId == scopeId &&
                    it.revokedAt == null && it.supersededBy.isNullOrBlank()
            }
        }.distinct()
        val validEvents = sourceEventIds.filter { id ->
            state.events.any { it.id == id && it.scopeId == scopeId }
        }.distinct()
        val validMessages = state.resolveCommitSources(access, sourceMessageIds, scopeId).messageIds
        val validDiaryId = sourceDiaryId?.takeIf { id ->
            state.diaries.any { it.id == id && it.scopeId == scopeId }
        }
        val hasEvidence = validMemories.isNotEmpty() || validEvents.isNotEmpty() ||
            validMessages.isNotEmpty() || validDiaryId != null
        val selfVersion = HerSelfVersion(
            content = text,
            note = note.trim(),
            createdAt = now,
            scopeId = scopeId,
            sourceMemoryIds = validMemories,
            sourceEventIds = validEvents,
            sourceDiaryId = validDiaryId,
            sourceMessageIds = validMessages,
            provenanceStatus = if (hasEvidence) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN
        )
        state.copy(selfVersions = state.selfVersions + selfVersion)
    }

    suspend fun recordReflection(
        access: HerAccessContext,
        periodStart: Long,
        periodEnd: Long,
        content: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "reflection.write",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "reflection content is blank" }
        val validMemories = state.memories.filter {
            it.id in sourceMemoryIds && it.scopeId == scopeId &&
                it.revokedAt == null && it.supersededBy.isNullOrBlank()
        }
        val validEvents = state.events.filter {
            it.id in sourceEventIds && it.scopeId == scopeId
        }
        if (validMemories.isEmpty() && validEvents.isEmpty()) return@updateWithAccess state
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
            createdAt = now,
            scopeId = scopeId,
            sourceChannelIds = channelIds,
            provenanceStatus = HER_PROVENANCE_APPROXIMATE
        )
        val withReflection = state.copy(reflections = (state.reflections + reflection).takeLast(30))
        PrologueHerInnerWorld.reflect(
            withReflection, scopeId, text, validMemories.map { it.id }, validEvents.map { it.id },
            now, reflection.id
        ).first
    }

    /** 1.7.1 governed Inner World proposal: validate locally, apply, persist via Coordinator. */
    suspend fun submitInnerWorldProposal(
        access: HerAccessContext,
        proposal: HerInnerWorldProposal,
        now: Long = System.currentTimeMillis(),
        reason: String = "inner_world.proposal"
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = reason
    ) { state, currentAccess ->
        val scopeId = currentAccess.scopeId ?: error("missing scope")
        val result = PrologueHerInnerWorld.submitProposal(state, scopeId, proposal, now)
        check(result.error == null) { result.error ?: "inner world proposal rejected" }
        result.state
    }

    suspend fun updateInnerWorldObject(
        access: HerAccessContext,
        proposal: HerInnerWorldProposal,
        now: Long = System.currentTimeMillis(),
        reason: String = "inner_world.update"
    ): HerStateCommitResult = submitInnerWorldProposal(access, proposal, now, reason)

    /** Real-time Inner World advance; idempotent for equal/earlier timestamps. */
    suspend fun advanceInnerWorld(
        access: HerAccessContext,
        now: Long = System.currentTimeMillis(),
        asleep: Boolean = false,
        reason: String = "inner_world.advance"
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = reason
    ) { state, currentAccess ->
        PrologueHerInnerWorld.advance(
            state, currentAccess.scopeId.orEmpty(), now, asleep
        )
    }

    /** Reflection closed loop (also invoked by existing recordReflection). */
    suspend fun recordInnerWorldReflection(
        access: HerAccessContext,
        content: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        now: Long = System.currentTimeMillis(),
        reason: String = "inner_world.reflection"
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = reason
    ) { state, currentAccess ->
        val scopeId = currentAccess.scopeId ?: error("missing scope")
        val text = content.trim()
        check(text.isNotBlank()) { "reflection content is blank" }
        val validMemories = state.memories.filter {
            it.id in sourceMemoryIds && it.scopeId == scopeId && it.revokedAt == null &&
                it.supersededBy.isNullOrBlank() && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                it.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED
        }
        val validEvents = state.events.filter {
            it.id in sourceEventIds && it.scopeId == scopeId &&
                it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED
        }
        check(validMemories.isNotEmpty() || validEvents.isNotEmpty()) { "reflection needs same-scope evidence" }
        val channelIds = (
            validMemories.flatMap { m -> listOf(m.sourceChannelId) + m.sources.map { it.channelId } } +
                validEvents.flatMap { e -> listOf(e.sourceChannelId) + e.sources.map { it.channelId } }
            ).filter { it.isNotBlank() }.distinct()
        val reflection = HerReflection(
            periodStart = now - 86_400_000L, periodEnd = now, content = text,
            sourceMemoryIds = validMemories.map { it.id }, sourceEventIds = validEvents.map { it.id },
            createdAt = now, scopeId = scopeId, sourceChannelIds = channelIds,
            provenanceStatus = HER_PROVENANCE_APPROXIMATE
        )
        val withReflection = state.copy(reflections = (state.reflections + reflection).takeLast(30))
        PrologueHerInnerWorld.reflect(
            withReflection, scopeId, text, validMemories.map { it.id }, validEvents.map { it.id },
            now, reflection.id
        ).first
    }

    /** Scope-local Inner World ERASURE entry; retained for explicit/integration tests. */
    suspend fun eraseInnerWorldReferences(
        access: HerAccessContext,
        tombstone: HerMemoryErasureTombstone,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "inner_world.erase"
    ) { state, currentAccess ->
        if (currentAccess.scopeId != tombstone.scopeId || tombstone.scopeId.isBlank()) state
        else PrologueHerCognition.eraseReferences(state, tombstone.copy(createdAt = now))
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

    /** Controlled input-event transaction: one message applies cognitive affect at most once. */
    suspend fun applyCognitionInput(
        access: HerAccessContext,
        eventId: String,
        text: String,
        appraisal: HerCognitiveAppraisal? = null,
        recalledMemoryIds: List<String> = emptyList(),
        recalledEventIds: List<String> = emptyList(),
        sourceMessageId: String? = eventId,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "cognition.input"
    ) { state, currentAccess ->
        PrologueHerCognition.applyInputEvent(
            state = state,
            scopeId = currentAccess.scopeId.orEmpty(),
            eventId = eventId,
            text = text,
            appraisal = appraisal,
            recalledMemoryIds = recalledMemoryIds,
            recalledEventIds = recalledEventIds,
            now = now,
            sourceMessageId = sourceMessageId
        )
    }

    /** Sleep extension reuses the same Coordinator transaction and existing Scope access. */
    internal suspend fun applyCognitionSleep(
        access: HerAccessContext,
        scopeId: String,
        now: Long
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "sleep.cognition"
    ) { state, currentAccess ->
        if (currentAccess.scopeId != scopeId) state else PrologueHerCognition.sleepMaintenance(state, scopeId, now)
    }

    suspend fun updateWithAccess(
        access: HerAccessContext,
        expectedRevision: Long? = null,
        reason: String,
        requiredScopeType: String? = null,
        transform: (HerState, HerAccessContext) -> HerState
    ): HerStateCommitResult = updateWithAccessInternal(
        access = access,
        expectedRevision = expectedRevision,
        reason = reason,
        requiredScopeType = requiredScopeType,
        transform = transform,
        governance = false,
        allowQqReliability = false
    )

    /**
     * Governed memory/event/proposal mutations are emitted only by Coordinator
     * APIs. Ordinary scoped writes cannot modify governance fields.
     */
    private suspend fun updateMemoryGovernance(
        access: HerAccessContext,
        expectedRevision: Long? = null,
        reason: String,
        requiredScopeType: String? = null,
        transform: (HerState, HerAccessContext) -> HerState
    ): HerStateCommitResult = updateWithAccessInternal(
        access = access,
        expectedRevision = expectedRevision,
        reason = reason,
        requiredScopeType = requiredScopeType,
        transform = transform,
        governance = true,
        allowQqReliability = false
    )

    /** Controlled QQ reliability writes; never available through ordinary updateWithAccess. */
    private suspend fun updateQqReliabilityWithAccess(
        access: HerAccessContext,
        expectedRevision: Long? = null,
        reason: String,
        requiredScopeType: String? = null,
        transform: (HerState, HerAccessContext) -> HerState
    ): HerStateCommitResult = updateWithAccessInternal(
        access = access,
        expectedRevision = expectedRevision,
        reason = reason,
        requiredScopeType = requiredScopeType,
        transform = transform,
        governance = true,
        allowQqReliability = true
    )

    private suspend fun updateWithAccessInternal(
        access: HerAccessContext,
        expectedRevision: Long? = null,
        reason: String,
        requiredScopeType: String? = null,
        transform: (HerState, HerAccessContext) -> HerState,
        governance: Boolean,
        allowQqReliability: Boolean
    ): HerStateCommitResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) {
            return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed")
        }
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
        if (requiredScopeType != null) {
            val targetType = current.identity.scopes.firstOrNull { it.id == targetScopeId }?.type
            if (targetType != requiredScopeType) {
                return@withLock HerStateCommitResult.PermissionDenied(
                    "target scope must be $requiredScopeType"
                )
            }
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        val transformed = try {
            transform(current, access)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error)
        }
        val filled = fillNewRecordScopes(transformed, current, authorized)
        val normalized = PrologueHerMotivationNormalize.normalize(
            filled.markUnavailableCognitionSources(targetScopeId)
        )
        validateScopeWrite(
            current = current,
            transformed = normalized,
            authorizedScopeId = targetScopeId,
            channelType = channel.channelType,
            governance = governance,
            allowQqReliability = allowQqReliability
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


    // ---------------- 1.8 inner motivation / behavior (controlled owner APIs) ----------------
    internal suspend fun tickMotivation(
        access: HerAccessContext,
        now: Long,
        monoNow: Long? = null,
        bootId: String? = null,
        allowOutreach: Boolean = true
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "motivation.tick",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        var next = PrologueHerMotivationEngine.applySleepPolicy(state, now, monoNow = monoNow, bootId = bootId)
        next = PrologueHerMotivationEngine.advance(next, now, monoNow, bootId, allowOutreach).state
        next = PrologueHerMotivationEngine.checkUnknown(next, now).first
        next = PrologueHerMotivationEngine.recoverSleepMaintenanceRequests(next, now)
        val episodeId = next.characterBody.sleep.lastEpisodeId
        if (next.characterBody.sleep.mode == HerSleepMode.ASLEEP && !episodeId.isNullOrBlank()) {
            next = PrologueHerMotivationEngine.ensureSleepMaintenanceRequest(
                next, episodeId, access.scopeId.orEmpty(), now
            )
        }
        next
    }

    internal suspend fun recordMotivationExperience(
        access: HerAccessContext,
        scopeId: String,
        proposition: String,
        direction: HerDesireDirection,
        sourceType: String,
        sourceId: String,
        now: Long,
        weight: Float = 1f
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "motivation.experience",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        if (!state.isPrivateScope(scopeId)) return@updateInternal state
        PrologueHerMotivationEngine.recordDesireExperience(
            state = state,
            scopeId = scopeId,
            proposition = proposition,
            direction = direction,
            sourceType = sourceType,
            sourceId = sourceId,
            now = now,
            weight = weight
        ).first
    }

    internal suspend fun satisfyMotivationDesire(
        access: HerAccessContext,
        desireId: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "motivation.satisfy",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.satisfyDesire(state, desireId, now) }

    internal suspend fun letGoMotivationDesire(
        access: HerAccessContext,
        desireId: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "motivation.letgo",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.letGoDesire(state, desireId, now) }

    internal suspend fun relieveMotivationBoredom(
        access: HerAccessContext,
        scopeId: String,
        engagement: Double,
        relief: Double,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "motivation.boredom",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        if (!state.isPrivateScope(scopeId)) return@updateInternal state
        PrologueHerMotivationEngine.relieveBoredom(state, scopeId, engagement, relief, now)
    }

    internal suspend fun startCharacterSleep(
        access: HerAccessContext,
        now: Long,
        reason: String = "explicit"
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "sleep.start",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.startSleep(state, now, reason) }

    internal suspend fun wakeCharacter(
        access: HerAccessContext,
        now: Long,
        reason: String = "explicit"
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "sleep.wake",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.wake(state, now, reason) }

    internal suspend fun recoverLocalDispatches(
        access: HerAccessContext,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.local.recover",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.recoverLocalDispatches(state, now) }

    internal suspend fun setOutreachOptOut(
        access: HerAccessContext,
        scopeId: String,
        optOut: Boolean,
        source: String,
        reason: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = if (optOut) "behavior.outreach.refuse" else "behavior.outreach.restore",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        if (!state.isPrivateScope(scopeId)) {
            if (optOut) state else state
        } else {
            PrologueHerMotivationEngine.setOutreachOptOut(
                state = state,
                scopeId = scopeId,
                optOut = optOut,
                source = source,
                reason = reason,
                actor = "local_owner:${access.userId.orEmpty()}",
                now = now
            )
        }
    }

    internal suspend fun ensureSleepMaintenanceRequest(
        access: HerAccessContext,
        episodeId: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "sleep.maintenance.ensure",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        PrologueHerMotivationEngine.ensureSleepMaintenanceRequest(
            state, episodeId, access.scopeId.orEmpty(), now
        )
    }

    internal suspend fun markSleepMaintenanceRequested(
        access: HerAccessContext,
        episodeId: String,
        enqueued: Boolean,
        now: Long,
        error: String = ""
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "sleep.maintenance.requested",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        PrologueHerMotivationEngine.markSleepMaintenanceRequested(state, episodeId, enqueued, now, error)
    }

    internal suspend fun claimSleepMaintenance(
        access: HerAccessContext,
        episodeId: String,
        owner: String,
        now: Long
    ): HerStateCommitResult = updateInternalDecision(
        access = access,
        reason = "sleep.maintenance.claim",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val (next, claimed) = PrologueHerMotivationEngine.claimSleepMaintenance(state, episodeId, owner, now)
        if (claimed) next to null else state to HerStateCommitResult.PermissionDenied("sleep_maintenance_not_claimable")
    }

    internal suspend fun completeSleepMaintenance(
        access: HerAccessContext,
        requestId: String,
        episodeId: String,
        leaseOwner: String,
        leaseToken: String,
        claimRevision: Long,
        expectedRevision: Long,
        outcome: String,
        error: String,
        now: Long
    ): HerStateCommitResult = updateInternalDecision(
        access = access,
        reason = "sleep.maintenance.complete",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val (next, completed) = PrologueHerMotivationEngine.completeSleepMaintenance(
            state = state,
            requestId = requestId,
            episodeId = episodeId,
            leaseOwner = leaseOwner,
            leaseToken = leaseToken,
            claimRevision = claimRevision,
            expectedRevision = expectedRevision,
            outcome = outcome,
            error = error,
            now = now
        )
        if (completed) next to null else next to HerStateCommitResult.PermissionDenied("sleep_maintenance_completion_rejected")
    }

    internal suspend fun recoverSleepMaintenance(
        access: HerAccessContext,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "sleep.maintenance.recover",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.recoverSleepMaintenanceRequests(state, now) }

    internal suspend fun setBehaviorEnabled(
        access: HerAccessContext,
        enabled: Boolean,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.enabled",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val next = state.copy(
            settings = state.settings.copy(behaviorEnabled = enabled),
            behavior = state.behavior.copy(
                migrationState = if (enabled) HerBehaviorMigrationState.CONFIRMED
                else HerBehaviorMigrationState.DECLINED
            )
        )
        if (enabled) next else PrologueHerMotivationEngine.cancelUndispatchedOutreachActions(
            next,
            now = now,
            reason = "behavior_disabled"
        )
    }

    internal suspend fun confirmBehaviorMigration(
        access: HerAccessContext,
        confirmed: Boolean,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.migration.confirm",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val next = state.copy(
            settings = state.settings.copy(behaviorEnabled = confirmed),
            behavior = state.behavior.copy(
                migrationState = if (confirmed) HerBehaviorMigrationState.CONFIRMED
                else HerBehaviorMigrationState.DECLINED
            )
        )
        if (confirmed) next else PrologueHerMotivationEngine.cancelUndispatchedOutreachActions(
            next,
            now = now,
            reason = "behavior_disabled"
        )
    }

    /**
     * Minimal AI decision entry: creates the existing Outreach Action/Intention
     * shape only. Generation, budget checks, quiet/opt-out checks, submission and
     * Outbox delivery remain in the existing Coordinator/Runtime pipeline.
     */
    internal suspend fun createAiOutreachAction(
        access: HerAccessContext,
        scopeId: String,
        reason: String,
        delayMinutes: Int,
        content: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.ai.outreach.create",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        if (!state.isPrivateScope(scopeId)) return@updateInternal state
        if (!state.settings.behaviorEnabled ||
            state.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED
        ) return@updateInternal state
        val scopeState = state.behavior.scopes[scopeId] ?: HerBehaviorScopeState(scopeId = scopeId)
        if (scopeState.policyOutreachOptOut) return@updateInternal state
        // A stale activeIntentId pointing at a terminal/isolated-UNKNOWN/missing Action
        // must not block future outreach forever; only a still-blocking Action does.
        val activeId = scopeState.scheduler.activeIntentId
        val activeAction = activeId?.let { state.behavior.intents[it] }
        if (activeAction != null && (
                if (activeAction.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE) {
                    activeAction.blocksNewProactiveDecision()
                } else {
                    !PrologueHerStateTransitions.isTerminalAction(activeAction.status)
                }
            )
        ) {
            return@updateInternal state
        }
        if (state.behavior.intents.values.any {
                it.scopeId == scopeId && it.blocksNewProactiveDecision()
            }
        ) return@updateInternal state
        val target = PrologueHerMotivationEngine.resolveTarget(state, scopeId)
            ?: return@updateInternal state
        val delay = delayMinutes.coerceIn(0, 24 * 60)
        val dueAt = now + delay * 60_000L
        val expiresAt = dueAt + 24L * 60L * 60L * 1000L
        val summary = reason.trim().take(240).ifBlank { "想主动联系你" }
        val topic = normalizeTopicKey(summary)
        val desire = PrologueHerMotivationEngine.topDesire(state, scopeId)
        val intentionId = newHerId("intent")
        val actionId = newHerId("act")
        val intention = HerIntention(
            id = intentionId,
            scopeId = scopeId,
            summary = summary,
            normalizedTopicKey = topic,
            sourceDesireId = desire?.id,
            evidenceIds = desire?.evidence?.map { it.id }.orEmpty(),
            priority = 0.7f,
            motivationStrength = 0.7f,
            status = HER_INTENTION_STATUS_ACTION_PENDING,
            eligibleAfter = dueAt,
            expiresAt = expiresAt,
            linkedActionIntentId = actionId,
            createdAt = now,
            updatedAt = now,
            revision = 1L
        )
        val action = HerActionIntent(
            id = actionId,
            scopeId = scopeId,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SCHEDULED,
            deliveryState = HER_DELIVERY_NOT_SUBMITTED,
            outcomeState = HER_OUTCOME_NONE,
            sourceIntentionId = intentionId,
            sourceDesireId = desire?.id,
            evidenceIds = desire?.evidence?.map { it.id }.orEmpty(),
            targetKind = target.first,
            targetBindingId = target.second,
            targetChannel = target.third,
            summary = summary,
            topicKey = topic,
            generatedContent = content.trim().take(8_000),
            createdAt = now,
            updatedAt = now,
            dueAt = dueAt,
            expiresAt = expiresAt,
            idempotencyKey = "outreach:$intentionId",
            revision = 1L
        )
        state.copy(
            behavior = state.behavior.copy(
                scopes = state.behavior.scopes + (scopeId to scopeState.copy(
                    scheduler = scopeState.scheduler.copy(
                        activeIntentId = action.id,
                        revision = scopeState.scheduler.revision + 1
                    ),
                    revision = scopeState.revision + 1
                )),
                intents = state.behavior.intents + (action.id to action)
            ),
            motivation = state.motivation.copy(
                intentions = state.motivation.intentions + intention
            )
        )
    }

    internal suspend fun beginMotivationGeneration(
        access: HerAccessContext,
        intentId: String,
        expectedRevision: Long,
        now: Long
    ): HerMotivationGenerationStart {
        val (_, result) = updateInternalWithResult(
            access = access,
            reason = "behavior.generation.begin",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val action = state.behavior.intents[intentId]
                ?: return@updateInternalWithResult state to HerMotivationGenerationStart.Stale(intentId, "action_missing")
            if (action.status !in setOf(
                    HER_ACTION_STATUS_PROPOSED, HER_ACTION_STATUS_VALIDATED, HER_ACTION_STATUS_SCHEDULED
                )
            ) {
                return@updateInternalWithResult state to HerMotivationGenerationStart.Stale(intentId, "action_not_generatable")
            }
            if (action.revision != expectedRevision) {
                return@updateInternalWithResult state to HerMotivationGenerationStart.Stale(intentId, "action_revision_mismatch")
            }
            if (action.expiresAt > 0L && now >= action.expiresAt) {
                return@updateInternalWithResult expireAction(state, action, now, "expired_before_generation") to
                    HerMotivationGenerationStart.Stale(intentId, "expired_before_generation")
            }
            val blocker = outreachGenerationBlocker(state, action, now)
            if (blocker != null) {
                val gate = when (blocker) {
                    "quiet_window", "budget_or_cooldown" ->
                        HerMotivationGenerationStart.Deferred(intentId, blocker, now + 60_000L)
                    else -> HerMotivationGenerationStart.Denied(intentId, blocker)
                }
                return@updateInternalWithResult markActionError(state, action, blocker) to gate
            }
            val scope = state.behavior.scopes[action.scopeId]
                ?: return@updateInternalWithResult markActionError(state, action, "scope_unavailable") to
                    HerMotivationGenerationStart.Denied(intentId, "scope_unavailable")
            val day = localDayKey(now)
            val currentCount = if (scope.scheduler.generationDayKey == day) scope.scheduler.generationCountToday else 0
            if (currentCount >= state.settings.behaviorDailyGenerationLimit.coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT)) {
                return@updateInternalWithResult markActionError(state, action, "generation_quota_exhausted") to
                    HerMotivationGenerationStart.Deferred(intentId, "generation_quota_exhausted", now + 60_000L)
            }
            val generating = action.copy(
                status = HER_ACTION_STATUS_GENERATING,
                errorCode = "",
                updatedAt = now,
                revision = action.revision + 1
            )
            val next = state.copy(behavior = state.behavior.copy(
                intents = state.behavior.intents + (intentId to generating),
                scopes = state.behavior.scopes + (action.scopeId to scope.copy(
                    scheduler = scope.scheduler.copy(
                        generationDayKey = day,
                        generationCountToday = currentCount + 1,
                        lastGenerationAt = now,
                        revision = scope.scheduler.revision + 1
                    )
                ))
            ))
            next to HerMotivationGenerationStart.Started(intentId, generating.revision)
        }
        return result ?: HerMotivationGenerationStart.Failed(intentId, "transaction_failed")
    }

    internal suspend fun failMotivationGeneration(
        access: HerAccessContext,
        intentId: String,
        reason: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.generation.fail",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val action = state.behavior.intents[intentId] ?: return@updateInternal state
        if (action.status != HER_ACTION_STATUS_GENERATING) return@updateInternal state
        val next = action.copy(
            status = HER_ACTION_STATUS_SCHEDULED,
            errorCode = reason,
            updatedAt = now,
            revision = action.revision + 1
        )
        state.copy(behavior = state.behavior.copy(intents = state.behavior.intents + (intentId to next)))
    }

    internal suspend fun completeMotivationGeneration(
        access: HerAccessContext,
        intentId: String,
        generatedText: String,
        expectedRevision: Long,
        now: Long
    ): HerMotivationGenerationCompletion {
        val (_, result) = updateInternalWithResult(
            access = access,
            reason = "behavior.generation.complete",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val action = state.behavior.intents[intentId]
                ?: return@updateInternalWithResult state to HerMotivationGenerationCompletion.Stale(intentId, "action_missing")
            if (action.status != HER_ACTION_STATUS_GENERATING) {
                return@updateInternalWithResult state to HerMotivationGenerationCompletion.Stale(intentId, "action_not_generating")
            }
            if (action.revision != expectedRevision) {
                return@updateInternalWithResult state to HerMotivationGenerationCompletion.Stale(intentId, "action_revision_mismatch")
            }
            if (action.expiresAt > 0L && now >= action.expiresAt) {
                return@updateInternalWithResult expireAction(state, action, now, "expired_during_generation") to
                    HerMotivationGenerationCompletion.Stale(intentId, "expired_during_generation")
            }
            val blocker = outreachGenerationBlocker(state, action, now)
            val rejectReason = when {
                blocker != null -> blocker
                generatedText.isBlank() -> "empty_generated_content"
                else -> null
            }
            if (rejectReason != null) {
                val retry = action.copy(
                    status = HER_ACTION_STATUS_SCHEDULED,
                    generatedContent = "",
                    errorCode = rejectReason,
                    updatedAt = now,
                    revision = action.revision + 1
                )
                val next = state.copy(behavior = state.behavior.copy(
                    intents = state.behavior.intents + (intentId to retry)
                ))
                return@updateInternalWithResult next to
                    HerMotivationGenerationCompletion.Rejected(intentId, rejectReason)
            }
            val next = action.copy(
                status = HER_ACTION_STATUS_READY,
                generatedContent = generatedText.trim().take(8_000),
                generatedAt = now,
                errorCode = "",
                updatedAt = now,
                revision = action.revision + 1
            )
            val nextState = state.copy(behavior = state.behavior.copy(
                intents = state.behavior.intents + (intentId to next)
            ))
            nextState to HerMotivationGenerationCompletion.Completed(intentId, next.revision)
        }
        return result ?: HerMotivationGenerationCompletion.Failed(intentId, "transaction_failed")
    }

    internal suspend fun submitMotivationIntent(
        access: HerAccessContext,
        intentId: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.submit",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val action = state.behavior.intents[intentId] ?: return@updateInternal state
        if (action.status != HER_ACTION_STATUS_READY) return@updateInternal state
        if (!state.isPrivateScope(action.scopeId)) return@updateInternal markActionError(state, action, "scope_unavailable")
        if (action.generatedContent.isBlank()) return@updateInternal markActionError(state, action, "empty_generated_content")
        if (!PrologueHerStateTransitions.canTransitionAction(action.status, HER_ACTION_STATUS_SUBMITTED) ||
            !PrologueHerStateTransitions.canTransitionDelivery(action.deliveryState, HER_DELIVERY_QUEUED)
        ) return@updateInternal markActionError(state, action, "illegal_action_transition")
        if (action.expiresAt > 0L && now >= action.expiresAt) {
            return@updateInternal expireAction(state, action, now, "expired_before_submit")
        }
        if (!state.settings.behaviorEnabled ||
            state.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED
        ) return@updateInternal markActionError(state, action, "behavior_disabled")
        val scopePolicy = state.behavior.scopes[action.scopeId]
        if (scopePolicy?.policyOutreachOptOut == true) {
            return@updateInternal markActionError(state, action, "outreach_opt_out")
        }
        if (PrologueHerMotivationEngine.isQuietNow(now, state.settings.activeQuietStart, state.settings.activeQuietEnd)) {
            return@updateInternal markActionError(state, action, "quiet_window")
        }
        val target = resolveActionTarget(state, action) ?: return@updateInternal markActionError(state, action, "no_authorized_channel")
        if (target.second.channelType == HER_CHANNEL_QQ_PRIVATE &&
            (!state.settings.qq.enabled || !state.settings.qq.activeEnabled)
        ) return@updateInternal markActionError(state, action, "qq_channel_disabled")
        if (target.second.channelType == HER_CHANNEL_LOCAL && !state.settings.activeEnabled) {
            return@updateInternal markActionError(state, action, "local_channel_disabled")
        }
        if (!PrologueHerMotivationEngine.budgetAvailable(state, action.scopeId, action.targetChannel, now)) {
            return@updateInternal markActionError(state, action, "budget_or_cooldown")
        }
        val (reservedState, reservedAction) = PrologueHerMotivationEngine.reserveBudget(state, action, now)
        if (reservedAction == null) return@updateInternal markActionError(state, action, "budget_exhausted")
        val messageId = newHerId("msg")
        val outboxId = if (target.second.channelType == HER_CHANNEL_QQ_PRIVATE) newHerId("qqout") else null
        val message = HerChatMessage(
            id = messageId,
            role = "assistant",
            content = reservedAction.generatedContent,
            createdAt = now,
            source = if (target.second.channelType == HER_CHANNEL_QQ_PRIVATE) "qq" else "local",
            proactive = true,
            scopeId = reservedAction.scopeId,
            channelId = target.second.id,
            conversationId = target.second.externalAccountId,
            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
            sourceActionIntentId = reservedAction.id,
            outboxId = outboxId,
            deliveryUpdatedAt = now,
            deliveryDetailCode = "queued"
        )
        var next = reservedState.withMessage(message)
        val submitted = reservedAction.copy(
            status = HER_ACTION_STATUS_SUBMITTED,
            deliveryState = HER_DELIVERY_QUEUED,
            delivery = reservedAction.delivery.copy(
                outboxId = outboxId,
                localMessageId = messageId,
                transportEligibleAt = null
            ),
            targetBindingId = target.first.id,
            updatedAt = now,
            revision = reservedAction.revision + 1
        )
        next = next.copy(behavior = next.behavior.copy(
            intents = next.behavior.intents + (submitted.id to submitted)
        ))
        val scope = next.behavior.scopes[submitted.scopeId]
        if (scope != null && scope.scheduler.activeIntentId == null) {
            next = next.copy(behavior = next.behavior.copy(
                scopes = next.behavior.scopes + (submitted.scopeId to scope.copy(
                    scheduler = scope.scheduler.copy(activeIntentId = submitted.id, revision = scope.scheduler.revision + 1)
                ))
            ))
        }
        if (target.second.channelType == HER_CHANNEL_QQ_PRIVATE) {
            val outbox = HerQqOutboxRecord(
                id = outboxId ?: newHerId("qqout"),
                idempotencyKey = submitted.idempotencyKey.ifBlank { "action:${submitted.id}:qq" },
                targetKind = HER_QQ_KIND_PRIVATE,
                targetId = target.second.externalAccountId,
                content = submitted.generatedContent,
                localMessageId = messageId,
                sourceActionIntentId = submitted.id
            )
            next = trimQqReliability(next.copy(qqOutbox = next.qqOutbox + outbox), now)
        }
        next
    }

    internal suspend fun beginMotivationDispatch(
        access: HerAccessContext,
        outboxId: String,
        now: Long
    ): HerBehaviorDispatchGate {
        var started = false
        var notManaged = false
        var deferredReason = ""
        var deferredNext = now
        var deniedReason = ""
        val result = updateInternal(
            access = access,
            reason = "behavior.beginDispatch",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val outbox = state.qqOutbox.firstOrNull { it.id == outboxId }
            val actionId = outbox?.sourceActionIntentId
            if (actionId == null) {
                notManaged = true
                return@updateInternal state
            }
            val action = state.behavior.intents[actionId]
            if (action == null || action.status !in setOf(HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED)) {
                deniedReason = "action_not_dispatchable"
                return@updateInternal state
            }
            if (action.expiresAt > 0L && now >= action.expiresAt) {
                deniedReason = "expired"
                return@updateInternal expireAction(state, action, now, "expired_before_dispatch")
            }
            val target = resolveActionTarget(state, action)
            val retry = action.budgetReservation?.state == HER_BUDGET_CONFIRMED
            val selfCooldown = state.behavior.roleGlobalOutreachBudget.lastGlobalOutreachIntentId == action.id ||
                (if (action.targetChannel == HER_CHANNEL_QQ_PRIVATE) state.behavior.scopes[action.scopeId]?.scheduler?.qqPrivateBudget?.lastOutreachIntentId == action.id
                else state.behavior.scopes[action.scopeId]?.scheduler?.localNotificationBudget?.lastOutreachIntentId == action.id)
            val policyOk = state.settings.behaviorEnabled &&
                state.behavior.migrationState == HerBehaviorMigrationState.CONFIRMED &&
                state.behavior.scopes[action.scopeId]?.policyOutreachOptOut != true &&
                !PrologueHerMotivationEngine.isQuietNow(now, state.settings.activeQuietStart, state.settings.activeQuietEnd) &&
                target != null &&
                (target.second.channelType != HER_CHANNEL_QQ_PRIVATE || (state.settings.qq.enabled && state.settings.qq.activeEnabled)) &&
                (target.second.channelType != HER_CHANNEL_LOCAL || state.settings.activeEnabled)
            val roleCooldown = state.behavior.roleGlobalOutreachBudget.globalCooldownUntil ?: 0L
            val channelCooldown = (if (action.targetChannel == HER_CHANNEL_QQ_PRIVATE) state.behavior.scopes[action.scopeId]?.scheduler?.qqPrivateBudget?.cooldownUntil
                else state.behavior.scopes[action.scopeId]?.scheduler?.localNotificationBudget?.cooldownUntil) ?: 0L
            val budgetOk = if (retry) {
                selfCooldown || (now >= roleCooldown && now >= channelCooldown)
            } else PrologueHerMotivationEngine.budgetAvailable(state, action.scopeId, action.targetChannel, now)
            if (!policyOk || !budgetOk) {
                deferredReason = when {
                    !policyOk -> "policy_blocked"
                    else -> "budget_or_cooldown"
                }
                deferredNext = nextDispatchEvaluation(state, action, now, deferredReason)
                var blocked = state
                val (releasedState, releasedAction) = PrologueHerMotivationEngine.releaseReservation(
                    blocked, action, now, "temporary_block_$deferredReason"
                )
                blocked = releasedState
                val nextAction = releasedAction.copy(
                    status = HER_ACTION_STATUS_SUBMITTED,
                    deliveryState = HER_DELIVERY_QUEUED,
                    delivery = releasedAction.delivery.copy(transportEligibleAt = deferredNext),
                    errorCode = deferredReason,
                    updatedAt = now,
                    revision = releasedAction.revision + 1
                )
                blocked = blocked.copy(
                    qqOutbox = blocked.qqOutbox.map {
                        if (it.id == outboxId) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_PENDING,
                            updatedAt = now,
                            nextAttemptAt = deferredNext,
                            transportEligibleAt = deferredNext,
                            error = deferredReason
                        ) else it
                    },
                    messages = blocked.messages.map { message ->
                        if (message.id == releasedAction.delivery.localMessageId) message.copy(
                            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = deferredReason
                        ) else message
                    },
                    behavior = blocked.behavior.copy(
                        intents = blocked.behavior.intents + (nextAction.id to nextAction)
                    )
                )
                return@updateInternal blocked
            }
            val (confirmedState, confirmedAction) = PrologueHerMotivationEngine.confirmBudget(state, action, now)
            if (confirmedAction == null) {
                deferredReason = "budget_exhausted"
                deferredNext = nextDispatchEvaluation(state, action, now, deferredReason)
                var blocked = state
                val (releasedState, releasedAction) = PrologueHerMotivationEngine.releaseReservation(
                    blocked, action, now, "temporary_block_budget"
                )
                blocked = releasedState
                val nextAction = releasedAction.copy(
                    status = HER_ACTION_STATUS_SUBMITTED,
                    deliveryState = HER_DELIVERY_QUEUED,
                    delivery = releasedAction.delivery.copy(transportEligibleAt = deferredNext),
                    errorCode = deferredReason,
                    updatedAt = now,
                    revision = releasedAction.revision + 1
                )
                return@updateInternal blocked.copy(
                    qqOutbox = blocked.qqOutbox.map {
                        if (it.id == outboxId) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_PENDING,
                            updatedAt = now,
                            nextAttemptAt = deferredNext,
                            transportEligibleAt = deferredNext,
                            error = deferredReason
                        ) else it
                    },
                    messages = blocked.messages.map { message ->
                        if (message.id == releasedAction.delivery.localMessageId) message.copy(
                            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = deferredReason
                        ) else message
                    },
                    behavior = blocked.behavior.copy(
                        intents = blocked.behavior.intents + (nextAction.id to nextAction)
                    )
                )
            }
            val (dispatchedState, dispatchedAction) = PrologueHerMotivationEngine.recordActualDispatch(
                confirmedState, confirmedAction, now
            )
            started = true
            dispatchedState.copy(
                qqOutbox = dispatchedState.qqOutbox.map {
                    if (it.id == outboxId) it.copy(
                        status = HER_QQ_OUTBOX_STATUS_SENDING,
                        dispatchStartedAt = now,
                        transportEligibleAt = null,
                        updatedAt = now,
                        error = null
                    ) else it
                },
                messages = dispatchedState.messages.map { message ->
                    if (message.id == dispatchedAction.delivery.localMessageId) message.copy(
                        deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
                        deliveryUpdatedAt = now,
                        deliveryDetailCode = "dispatch_started"
                    ) else message
                },
                behavior = dispatchedState.behavior.copy(
                    intents = dispatchedState.behavior.intents + (dispatchedAction.id to dispatchedAction)
                )
            )
        }
        return when {
            notManaged -> HerBehaviorDispatchGate.NotManaged
            started -> HerBehaviorDispatchGate.Started
            deferredReason.isNotBlank() -> HerBehaviorDispatchGate.Deferred(result, deferredNext)
            else -> HerBehaviorDispatchGate.Denied(result, deniedReason.ifBlank { "dispatch_denied" })
        }
    }

    internal suspend fun beginLocalMotivationDispatch(
        access: HerAccessContext,
        intentId: String,
        now: Long
    ): HerBehaviorDispatchGate = beginLocalMotivationDispatchTracked(access, intentId, now).gate

    internal suspend fun beginLocalMotivationDispatchTracked(
        access: HerAccessContext,
        intentId: String,
        now: Long
    ): HerLocalDispatchBeginResult {
        var started = false
        var deferredReason = ""
        var deferredNext = now
        var deniedReason = ""
        var previousAction: HerActionIntent? = null
        var previousScope: HerBehaviorScopeState? = null
        var previousRoleBudget: HerGlobalOutreachBudgetState? = null
        val result = updateInternal(
            access = access,
            reason = "behavior.local.beginDispatch",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val action = state.behavior.intents[intentId]
            if (action == null || action.targetChannel != HER_CHANNEL_LOCAL ||
                action.status !in setOf(HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED)
            ) {
                deniedReason = "action_not_dispatchable"
                return@updateInternal state
            }
            if (action.expiresAt > 0L && now >= action.expiresAt) {
                deniedReason = "expired"
                return@updateInternal expireAction(state, action, now, "expired_before_dispatch")
            }
            val retry = action.budgetReservation?.state == HER_BUDGET_CONFIRMED
            val policyOk = state.settings.behaviorEnabled &&
                state.behavior.migrationState == HerBehaviorMigrationState.CONFIRMED &&
                state.settings.activeEnabled &&
                state.behavior.scopes[action.scopeId]?.policyOutreachOptOut != true &&
                !PrologueHerMotivationEngine.isQuietNow(now, state.settings.activeQuietStart, state.settings.activeQuietEnd)
            val selfCooldown = state.behavior.roleGlobalOutreachBudget.lastGlobalOutreachIntentId == action.id ||
                (if (action.targetChannel == HER_CHANNEL_QQ_PRIVATE) state.behavior.scopes[action.scopeId]?.scheduler?.qqPrivateBudget?.lastOutreachIntentId == action.id
                else state.behavior.scopes[action.scopeId]?.scheduler?.localNotificationBudget?.lastOutreachIntentId == action.id)
            val roleCooldown = state.behavior.roleGlobalOutreachBudget.globalCooldownUntil ?: 0L
            val channelCooldown = (if (action.targetChannel == HER_CHANNEL_QQ_PRIVATE) state.behavior.scopes[action.scopeId]?.scheduler?.qqPrivateBudget?.cooldownUntil
                else state.behavior.scopes[action.scopeId]?.scheduler?.localNotificationBudget?.cooldownUntil) ?: 0L
            val budgetOk = if (retry) {
                selfCooldown || (now >= roleCooldown && now >= channelCooldown)
            } else PrologueHerMotivationEngine.budgetAvailable(state, action.scopeId, action.targetChannel, now)
            if (!policyOk || !budgetOk) {
                deferredReason = if (!policyOk) "policy_blocked" else "budget_or_cooldown"
                deferredNext = nextDispatchEvaluation(state, action, now, deferredReason)
                val (releasedState, releasedAction) = PrologueHerMotivationEngine.releaseReservation(
                    state, action, now, "temporary_block_$deferredReason"
                )
                val nextAction = releasedAction.copy(
                    status = HER_ACTION_STATUS_SUBMITTED,
                    deliveryState = HER_DELIVERY_QUEUED,
                    delivery = releasedAction.delivery.copy(transportEligibleAt = deferredNext),
                    errorCode = deferredReason,
                    updatedAt = now,
                    revision = releasedAction.revision + 1
                )
                return@updateInternal releasedState.copy(
                    messages = releasedState.messages.map { message ->
                        if (message.id == releasedAction.delivery.localMessageId) message.copy(
                            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = deferredReason
                        ) else message
                    },
                    behavior = releasedState.behavior.copy(
                        intents = releasedState.behavior.intents + (nextAction.id to nextAction)
                    )
                )
            }
            previousAction = action
            previousScope = state.behavior.scopes[action.scopeId]
            previousRoleBudget = state.behavior.roleGlobalOutreachBudget
            val (confirmedState, confirmedAction) = PrologueHerMotivationEngine.confirmBudget(state, action, now)
            if (confirmedAction == null) {
                deferredReason = "budget_exhausted"
                deferredNext = nextDispatchEvaluation(state, action, now, deferredReason)
                return@updateInternal state
            }
            val (dispatchedState, dispatchedAction) = PrologueHerMotivationEngine.recordActualDispatch(
                confirmedState, confirmedAction, now
            )
            started = true
            dispatchedState.copy(
                messages = dispatchedState.messages.map { message ->
                    if (message.id == dispatchedAction.delivery.localMessageId) message.copy(
                        deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
                        deliveryUpdatedAt = now,
                        deliveryDetailCode = "dispatch_started"
                    ) else message
                },
                behavior = dispatchedState.behavior.copy(
                    intents = dispatchedState.behavior.intents + (dispatchedAction.id to dispatchedAction)
                )
            )
        }
        val gate = when {
            started -> HerBehaviorDispatchGate.Started
            deferredReason.isNotBlank() -> HerBehaviorDispatchGate.Deferred(result, deferredNext)
            else -> HerBehaviorDispatchGate.Denied(result, deniedReason.ifBlank { "dispatch_denied" })
        }
        val committedAction = if (started) {
            (result as? HerStateCommitResult.Committed)?.state?.behavior?.intents?.get(intentId)
        } else null
        val token = if (started && committedAction != null) {
            HerLocalDispatchRollbackToken(
                intentId = intentId,
                actionRevisionAfterBegin = committedAction.revision,
                beginDayKey = localDayKey(now),
                previousAction = previousAction,
                previousScope = previousScope,
                previousRoleBudget = previousRoleBudget
            )
        } else null
        return HerLocalDispatchBeginResult(gate, token)
    }

    /**
     * Compensates a provably NotStarted local dispatch against the CURRENT state using
     * deltas, never restoring stale whole-scope/budget snapshots. Unrelated concurrent
     * policy edits, messages, or other sends are preserved. Returns Applied/Stale/Failed
     * explicitly so the caller never reports a stale no-op as compensation applied.
     */
    internal suspend fun rollbackUndispatchedLocalDispatch(
        access: HerAccessContext,
        token: HerLocalDispatchRollbackToken,
        now: Long,
        reason: String
    ): HerLocalCompensationResult {
        val (commitResult, marker) = updateInternalWithResult(
            access = access,
            reason = "behavior.local.rollbackNotStarted",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val current = state.behavior.intents[token.intentId]
                ?: return@updateInternalWithResult state to "stale:action_missing"
            if (current.status != HER_ACTION_STATUS_PROCESSING ||
                current.revision != token.actionRevisionAfterBegin
            ) return@updateInternalWithResult state to "stale:action_changed:${current.status}"
            val previous = token.previousAction
                ?: return@updateInternalWithResult state to "stale:missing_previous_action"
            val currentScope = state.behavior.scopes[previous.scopeId]
                ?: return@updateInternalWithResult state to "stale:scope_missing"
            val nowDay = localDayKey(now)
            val currentReservation = current.budgetReservation
            val wasConfirmed = currentReservation?.state == HER_BUDGET_CONFIRMED

            val previousRole = token.previousRoleBudget
            val currentRole = state.behavior.roleGlobalOutreachBudget
            var nextRole = currentRole
            val confirmedGlobalDay = currentReservation?.confirmedGlobalDayKey
                ?.takeIf { it.isNotBlank() } ?: token.beginDayKey
            if (wasConfirmed && confirmedGlobalDay == nowDay) {
                nextRole = nextRole.copy(
                    globalOutreachCountToday = (nextRole.globalOutreachCountToday - 1).coerceAtLeast(0)
                )
            }
            if (previousRole != null && currentRole.lastGlobalOutreachIntentId == current.id) {
                nextRole = nextRole.copy(
                    lastGlobalOutreachAt = previousRole.lastGlobalOutreachAt,
                    lastGlobalOutreachIntentId = previousRole.lastGlobalOutreachIntentId,
                    globalCooldownUntil = previousRole.globalCooldownUntil
                )
            }
            if (nextRole != currentRole) nextRole = nextRole.copy(revision = currentRole.revision + 1)

            val currentScheduler = currentScope.scheduler
            val currentChannel = currentScheduler.localNotificationBudget
            var nextChannel = currentChannel
            val confirmedChannelDay = currentReservation?.confirmedChannelDayKey
                ?.takeIf { it.isNotBlank() } ?: token.beginDayKey
            if (wasConfirmed && confirmedChannelDay == nowDay) {
                nextChannel = nextChannel.copy(
                    outreachCountToday = (nextChannel.outreachCountToday - 1).coerceAtLeast(0)
                )
            }
            if (currentChannel.attemptDayKey == token.beginDayKey &&
                currentChannel.attemptCountToday > 0
            ) {
                nextChannel = nextChannel.copy(
                    attemptCountToday = currentChannel.attemptCountToday - 1
                )
            }
            if (currentChannel.lastOutreachIntentId == current.id) {
                val previousChannel = token.previousScope?.scheduler?.localNotificationBudget
                if (previousChannel != null) {
                    nextChannel = nextChannel.copy(
                        lastOutreachAt = previousChannel.lastOutreachAt,
                        lastOutreachIntentId = previousChannel.lastOutreachIntentId,
                        cooldownUntil = previousChannel.cooldownUntil
                    )
                }
            }
            if (nextChannel != currentChannel) {
                nextChannel = nextChannel.copy(revision = currentChannel.revision + 1)
            }
            val clearActive = currentScheduler.activeIntentId == current.id
            val nextScheduler = if (nextChannel != currentChannel || clearActive) {
                currentScheduler.copy(
                    localNotificationBudget = nextChannel,
                    activeIntentId = if (clearActive) null else currentScheduler.activeIntentId,
                    revision = currentScheduler.revision + 1
                )
            } else currentScheduler
            val nextScope = if (nextScheduler != currentScheduler) {
                currentScope.copy(scheduler = nextScheduler, revision = currentScope.revision + 1)
            } else currentScope

            val failedReservation = (currentReservation ?: previous.budgetReservation)?.copy(
                state = HER_BUDGET_RELEASED,
                releasedAt = now,
                releaseReasonCode = reason
            )
            val failed = previous.copy(
                status = HER_ACTION_STATUS_FAILED,
                deliveryState = HER_DELIVERY_FAILED,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                outcome = HerActionOutcome(
                    state = HER_OUTCOME_NOT_APPLICABLE,
                    settledAt = now,
                    reasonCode = reason
                ),
                budgetReservation = failedReservation,
                errorCode = reason,
                updatedAt = now,
                revision = current.revision + 1
            )
            var next = state.copy(
                behavior = state.behavior.copy(
                    roleGlobalOutreachBudget = nextRole,
                    scopes = if (nextScope != currentScope) {
                        state.behavior.scopes + (currentScope.scopeId to nextScope)
                    } else state.behavior.scopes,
                    intents = state.behavior.intents + (failed.id to failed)
                )
            )
            next = PrologueHerMotivationEngine.updateIntentionForAction(
                next, failed, HER_INTENTION_STATUS_ABANDONED, now, reason
            )
            // Only transition the current message (preserving edits/erasure); never restore
            // an old message snapshot or clobber unrelated concurrent message changes.
            next = PrologueHerMotivationEngine.updateMessageForAction(next, failed, now)
            next = clearActiveIntent(next, failed)
            next = addHistory(next, failed, now)
            next to "applied"
        }
        return when {
            marker == "applied" && commitResult is HerStateCommitResult.Committed ->
                HerLocalCompensationResult.Applied(commitResult.state, commitResult.revision)
            marker?.startsWith("stale:") == true ->
                HerLocalCompensationResult.Stale(marker.removePrefix("stale:"))
            else -> HerLocalCompensationResult.Failed(commitResult)
        }
    }

    internal suspend fun completeLocalMotivationNotification(
        access: HerAccessContext,
        intentId: String,
        accepted: Boolean,
        detail: String,
        now: Long
    ): HerStateCommitResult {
        // Both success and failure settlement require a trusted Ticket/Observation path.
        // Direct business completion must not claim local acceptance or convert a
        // possibly-sent attempt into FAILED.
        return HerStateCommitResult.PermissionDenied("direct_local_completion_forbidden")
    }

    private suspend fun completeLocalTrusted(
        access: HerAccessContext,
        intentId: String,
        accepted: Boolean,
        detail: String,
        now: Long,
        precondition: ((HerState) -> Boolean)? = null
    ): HerStateCommitResult = completeLocalMotivationInternal(
        access, intentId, accepted = accepted, detail, now, allowTrustedAccepted = true,
        precondition = precondition
    )

    private suspend fun completeLocalTrustedAccepted(
        access: HerAccessContext,
        intentId: String,
        detail: String,
        now: Long,
        precondition: ((HerState) -> Boolean)? = null
    ): HerStateCommitResult = completeLocalTrusted(access, intentId, true, detail, now, precondition)

    private suspend fun completeLocalMotivationInternal(
        access: HerAccessContext,
        intentId: String,
        accepted: Boolean,
        detail: String,
        now: Long,
        allowTrustedAccepted: Boolean,
        precondition: ((HerState) -> Boolean)? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "behavior.local.complete",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE),
        precondition = precondition
    ) { state ->
        if (accepted && !allowTrustedAccepted) return@updateInternal state
        val action = state.behavior.intents[intentId] ?: return@updateInternal state
        if (action.status != HER_ACTION_STATUS_PROCESSING) return@updateInternal state
        val targetStatus = if (accepted) HER_ACTION_STATUS_COMPLETED else HER_ACTION_STATUS_FAILED
        val targetDelivery = if (accepted) HER_DELIVERY_LOCAL_POSTED else HER_DELIVERY_FAILED
        if (!PrologueHerStateTransitions.canTransitionAction(action.status, targetStatus) ||
            !PrologueHerStateTransitions.canTransitionDelivery(action.deliveryState, targetDelivery)
        ) return@updateInternal state
        if (!accepted) {
            val failed = action.copy(
                status = HER_ACTION_STATUS_FAILED,
                deliveryState = HER_DELIVERY_FAILED,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = detail.ifBlank { "local_rejected" }),
                errorCode = detail,
                updatedAt = now,
                revision = action.revision + 1
            )
            var next = state.copy(behavior = state.behavior.copy(intents = state.behavior.intents + (intentId to failed)))
            next = PrologueHerMotivationEngine.updateIntentionForAction(next, failed, HER_INTENTION_STATUS_ABANDONED, now, detail)
            next = PrologueHerMotivationEngine.updateMessageForAction(next, failed, now)
            next = clearActiveIntent(next, failed)
            next = addHistory(next, failed, now)
            return@updateInternal next
        }
        val completed = action.copy(
            status = HER_ACTION_STATUS_COMPLETED,
            deliveryState = HER_DELIVERY_LOCAL_POSTED,
            outcomeState = HER_OUTCOME_PENDING,
            outcome = HerActionOutcome(
                state = HER_OUTCOME_PENDING,
                openedAt = now,
                replyDueAt = now + 24L * 60L * 60L * 1000L,
                reasonCode = "local_host_accepted_not_seen"
            ),
            updatedAt = now,
            revision = action.revision + 1
        )
        var next = state.copy(behavior = state.behavior.copy(intents = state.behavior.intents + (intentId to completed)))
        next = PrologueHerMotivationEngine.updateIntentionForAction(next, completed, HER_INTENTION_STATUS_COMPLETED, now, "local_host_accepted")
        next = PrologueHerMotivationEngine.updateMessageForAction(next, completed, now)
        next = clearActiveIntent(next, completed)
        next = addHistory(next, completed, now)
        next
    }

    internal suspend fun checkUnknownDispatches(
        access: HerAccessContext,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "unknown.check",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.checkUnknown(state, now).first }

    internal suspend fun requestUnknownReview(
        access: HerAccessContext,
        intentId: String,
        reason: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "unknown.review.request",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.requestUnknownReview(state, intentId, now, reason, "local_owner") }

    private fun ownerIdentityKey(access: HerAccessContext): String =
        "${access.characterInstanceId}:${access.userId.orEmpty()}"

    suspend fun issueOwnerUnknownAuthorization(
        access: HerAccessContext,
        actionIntentId: String,
        operation: String,
        reason: String,
        expectedRevision: Long,
        now: Long,
        ttlMs: Long = 60_000L
    ): HerOwnerUnknownIssueResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) {
            return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.PermissionDenied("restore_fence_closed")
            )
        }
        val read = loadLocked()
        val current = state
            ?: return@withLock HerOwnerUnknownIssueResult.Rejected(HerStateCommitResult.Unavailable(read))
        managementAccessFailure(current, access, setOf(HER_ADMIN_MANAGE))?.let {
            return@withLock HerOwnerUnknownIssueResult.Rejected(it)
        }
        if (current.stateRevision != expectedRevision) {
            return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.Conflict(current.stateRevision)
            )
        }
        val action = current.behavior.intents[actionIntentId]
            ?: return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.PermissionDenied("unknown_action_not_found")
            )
        if (action.status != HER_ACTION_STATUS_UNKNOWN) {
            return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.PermissionDenied("unknown_action_not_unknown")
            )
        }
        if (operation == "CLOSE_UNSENT") {
            return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.PermissionDenied("close_unsent_proof_unavailable")
            )
        }
        if (operation != HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED && operation != "RECEIPT_IMPOSSIBLE") {
            return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.PermissionDenied("unsupported_owner_operation")
            )
        }
        if (access.scopeId != null && access.scopeId != action.scopeId) {
            return@withLock HerOwnerUnknownIssueResult.Rejected(
                HerStateCommitResult.PermissionDenied("scope_mismatch")
            )
        }
        val expiredNonces = ownerUnknownAuthorizations.filterValues { it.expiresAt < now }.keys.toList()
        ownerUnknownAuthorizations.keys.removeAll(expiredNonces)
        val expiration = now + ttlMs.coerceIn(1_000L, 300_000L)
        val authorization = HerOwnerUnknownAuthorization(
            nonce = java.util.UUID.randomUUID().toString() + "-" + java.util.UUID.randomUUID().toString(),
            ownerKey = ownerIdentityKey(access),
            characterInstanceId = access.characterInstanceId,
            userId = access.userId,
            scopeId = action.scopeId,
            actionIntentId = action.id,
            operation = operation,
            reason = reason.take(200),
            expiresAt = expiration,
            epoch = current.identity.globalEpoch,
            stateRevision = current.stateRevision,
            actionRevision = action.revision
        )
        ownerUnknownAuthorizations[authorization.nonce] = authorization
        HerOwnerUnknownIssueResult.Issued(authorization)
    }

    suspend fun reviewUnknownByOwner(
        access: HerAccessContext,
        authorization: HerOwnerUnknownAuthorization,
        expectedRevision: Long,
        now: Long
    ): HerStateCommitResult = updateInternalDecision(
        access = access,
        reason = "unknown.owner.${authorization.operation}",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val stored = ownerUnknownAuthorizations.remove(authorization.nonce)
        fun denied(reason: String) = state to HerStateCommitResult.PermissionDenied(reason)
        if (stored == null || stored != authorization) {
            return@updateInternalDecision denied("owner_authorization_invalid_or_replayed")
        }
        if (ownerIdentityKey(access) != authorization.ownerKey ||
            access.characterInstanceId != authorization.characterInstanceId ||
            access.userId != authorization.userId
        ) return@updateInternalDecision denied("owner_identity_mismatch")
        if (authorization.scopeId != access.scopeId && access.scopeId != null) {
            return@updateInternalDecision denied("scope_mismatch")
        }
        if (now > authorization.expiresAt) {
            return@updateInternalDecision denied("owner_authorization_expired")
        }
        if (state.identity.globalEpoch != authorization.epoch) {
            return@updateInternalDecision denied("owner_authorization_epoch_mismatch")
        }
        if (expectedRevision != authorization.stateRevision || state.stateRevision != expectedRevision) {
            return@updateInternalDecision denied("owner_authorization_revision_mismatch")
        }
        val action = state.behavior.intents[authorization.actionIntentId]
            ?: return@updateInternalDecision denied("unknown_action_not_found")
        if (action.scopeId != authorization.scopeId) {
            return@updateInternalDecision denied("scope_mismatch")
        }
        if (action.status != HER_ACTION_STATUS_UNKNOWN) {
            return@updateInternalDecision denied("unknown_action_not_unknown")
        }
        if (action.revision != authorization.actionRevision) {
            return@updateInternalDecision denied("owner_authorization_revision_mismatch")
        }
        val actor = "owner:${authorization.ownerKey}"
        val (next, changed) = when (authorization.operation) {
            HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED -> PrologueHerMotivationEngine.completeUnknownReview(
                state = state,
                actionId = action.id,
                outcome = HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED,
                evidence = null,
                now = now,
                actor = actor,
                reason = authorization.reason
            )
            "RECEIPT_IMPOSSIBLE" -> PrologueHerMotivationEngine.governUnknownReceiptImpossible(
                state = state,
                actionId = action.id,
                now = now,
                actor = actor,
                reason = authorization.reason
            )
            else -> state to false
        }
        if (!changed) state to HerStateCommitResult.PermissionDenied("owner_governance_rejected")
        else next to null
    }

    /**
     * Public/manual UNKNOWN review is non-success governance only. It never accepts
     * Evidence, Receipt, externalId, trustedSource or success/failure outcomes;
     * trusted resolution is reachable only through the internal trusted completion path.
     */
    internal suspend fun completeUnknownReview(
        access: HerAccessContext,
        intentId: String,
        outcome: String,
        evidence: HerUnknownEvidence?,
        now: Long
    ): HerStateCommitResult {
        val current = (snapshot() as? HerStateReadResult.Success)?.state
        if (current?.behavior?.intents?.get(intentId) == null) {
            // Archived unknown has no live Action to complete; preserve the rejection audit
            // path only, never a synthetic success or Evidence adoption.
            return completeTrustedUnknownReview(
                access, intentId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, null, now
            )
        }
        // Legacy manual entry is closed; all live Owner governance must use a
        // one-time issued capability with CAS/replay/expiry/epoch checks.
        return HerStateCommitResult.PermissionDenied("owner_capability_required")
    }

    private suspend fun completeTrustedUnknownReview(
        access: HerAccessContext,
        intentId: String,
        outcome: String,
        evidence: HerUnknownEvidence?,
        now: Long,
        precondition: ((HerState) -> Boolean)? = null
    ): HerStateCommitResult = updateInternalDecision(
        access = access,
        reason = "unknown.review.complete",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE),
        precondition = precondition
    ) { state ->
        val actor = if (evidence != null) "trusted_adapter" else "local_owner"
        val action = state.behavior.intents[intentId]
        if (action == null) {
            // The Action was archived (no longer resolvable) or never existed. Explicitly
            // reject and preserve an audit trail; never synthesize a resolution.
            val prior = state.behavior.history.lastOrNull { it.actionIntentId == intentId }
            val rejected = HerActionHistoryEntry(
                actionIntentId = intentId,
                scopeId = prior?.scopeId.orEmpty(),
                actionType = prior?.actionType.orEmpty(),
                finalStatus = HER_ACTION_STATUS_UNKNOWN,
                deliveryState = HER_DELIVERY_UNKNOWN,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                channel = prior?.channel.orEmpty(),
                createdAt = prior?.createdAt ?: now,
                finishedAt = now,
                reasonCode = "late_receipt_rejected_archived",
                erasureAt = prior?.erasureAt,
                unknownCapacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
                unknownReviewState = prior?.unknownReviewState ?: HER_UNKNOWN_REVIEW_NONE,
                unknownSince = prior?.unknownSince,
                unknownIsolatedAt = prior?.unknownIsolatedAt,
                unknownArchivedAt = prior?.unknownArchivedAt,
                budgetConfirmed = prior?.budgetConfirmed ?: false,
                outboxId = prior?.outboxId.orEmpty(),
                receiptRef = prior?.receiptRef.orEmpty()
            )
            state.copy(behavior = state.behavior.copy(
                history = (state.behavior.history + rejected).takeLast(HER_MAX_ACTION_HISTORY)
            )) to HerStateCommitResult.PermissionDenied("unknown_receipt_rejected_archived")
        } else if (action.status != HER_ACTION_STATUS_UNKNOWN) {
            state to HerStateCommitResult.PermissionDenied("unknown_action_not_unknown")
        } else if (outcome != HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED &&
            !PrologueHerMotivationEngine.isTrustedEvidenceForAction(evidence, action, now)
        ) {
            val gov = action.unknownGovernance
            if (gov == null) {
                state to HerStateCommitResult.PermissionDenied("unknown_governance_missing")
            } else {
                val rejectedGov = gov.copy(
                    audit = (gov.audit + HerUnknownAuditEvent(
                        event = "receipt_rejected",
                        at = now,
                        actor = actor,
                        reasonCode = "receipt_identity_mismatch",
                        revision = action.revision + 1
                    )).takeLast(HER_MAX_UNKNOWN_AUDIT)
                )
                val next = state.copy(behavior = state.behavior.copy(
                    intents = state.behavior.intents + (intentId to action.copy(
                        unknownGovernance = rejectedGov,
                        updatedAt = now,
                        revision = action.revision + 1
                    ))
                ))
                next to HerStateCommitResult.PermissionDenied("unknown_receipt_identity_mismatch")
            }
        } else {
            val (next, changed) = PrologueHerMotivationEngine.completeUnknownReview(
                state = state,
                actionId = intentId,
                outcome = outcome,
                evidence = evidence,
                now = now,
                actor = actor,
                reason = outcome.lowercase()
            )
            if (!changed) {
                state to HerStateCommitResult.PermissionDenied("unknown_review_rejected")
            } else {
                val resolvedOutboxId = next.behavior.intents[intentId]?.delivery?.outboxId
                val withOutbox = if (!resolvedOutboxId.isNullOrBlank()) {
                    next.copy(qqOutbox = next.qqOutbox.map { record ->
                        if (record.id != resolvedOutboxId) record else when (outcome) {
                            HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED -> record.copy(
                                status = HER_QQ_OUTBOX_STATUS_SENT,
                                updatedAt = now,
                                sentAt = now,
                                externalMessageId = evidence?.externalMessageId ?: record.externalMessageId,
                                error = "",
                                content = ""
                            )
                            HER_UNKNOWN_REVIEW_OUTCOME_FAILED -> record.copy(
                                status = HER_QQ_OUTBOX_STATUS_FAILED,
                                updatedAt = now,
                                error = evidence?.externalMessageId?.let { "late_receipt_failed:$it" } ?: "late_receipt_failed",
                                content = ""
                            )
                            else -> record
                        }
                    })
                } else next
                clearActiveForUnknownIfIsolated(withOutbox, intentId) to null
            }
        }
    }

    internal suspend fun isolateUnknown(
        access: HerAccessContext,
        intentId: String,
        reason: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "unknown.isolate",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.isolateUnknown(state, intentId, now, reason, "local_owner") }

    internal suspend fun endUnknownIntention(
        access: HerAccessContext,
        intentionId: String,
        reason: String,
        now: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "unknown.intention.end",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> PrologueHerMotivationEngine.endUnknownIntention(state, intentionId, now, reason, "local_owner") }

    private fun clearActiveForUnknownIfIsolated(state: HerState, actionId: String): HerState {
        val action = state.behavior.intents[actionId] ?: return state
        if (action.unknownGovernance?.capacityState != HER_UNKNOWN_CAPACITY_ISOLATED) return state
        val scope = state.behavior.scopes[action.scopeId] ?: return state
        if (scope.scheduler.activeIntentId != actionId) return state
        return state.copy(behavior = state.behavior.copy(
            scopes = state.behavior.scopes + (action.scopeId to scope.copy(
                scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1)
            ))
        ))
    }

    private fun markActionError(state: HerState, action: HerActionIntent, error: String): HerState {
        val next = action.copy(errorCode = error, updatedAt = System.currentTimeMillis(), revision = action.revision + 1)
        return state.copy(behavior = state.behavior.copy(intents = state.behavior.intents + (action.id to next)))
    }

    private fun expireAction(state: HerState, action: HerActionIntent, now: Long, reason: String): HerState {
        var next = state
        val (releasedState, releasedAction) = PrologueHerMotivationEngine.releaseReservation(next, action, now, reason)
        next = releasedState
        val expired = releasedAction.copy(
            status = HER_ACTION_STATUS_EXPIRED,
            deliveryState = HER_DELIVERY_CANCELLED,
            outcomeState = HER_OUTCOME_NOT_APPLICABLE,
            outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = reason),
            errorCode = reason,
            updatedAt = now,
            revision = releasedAction.revision + 1
        )
        next = next.copy(
            qqOutbox = next.qqOutbox.map { outbox ->
                if (outbox.sourceActionIntentId == action.id) outbox.copy(
                    status = HER_QQ_OUTBOX_STATUS_FAILED,
                    updatedAt = now,
                    content = "",
                    error = reason
                ) else outbox
            },
            messages = next.messages.map { message ->
                if (message.id == expired.delivery.localMessageId) message.copy(
                    content = "",
                    deliveryStatus = HerChatMessageDeliveryStatus.CANCELLED,
                    deliveryUpdatedAt = now,
                    deliveryDetailCode = reason
                ) else message
            },
            behavior = next.behavior.copy(intents = next.behavior.intents + (expired.id to expired))
        )
        next = PrologueHerMotivationEngine.updateIntentionForAction(next, expired, HER_INTENTION_STATUS_EXPIRED, now, reason)
        next = clearActiveIntent(next, expired)
        next = addHistory(next, expired, now)
        return next
    }

    private fun clearActiveIntent(state: HerState, action: HerActionIntent): HerState {
        val scope = state.behavior.scopes[action.scopeId] ?: return state
        if (scope.scheduler.activeIntentId != action.id) return state
        return state.copy(behavior = state.behavior.copy(
            scopes = state.behavior.scopes + (action.scopeId to scope.copy(
                scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1)
            ))
        ))
    }

    private fun addHistory(state: HerState, action: HerActionIntent, now: Long): HerState {
        val entry = HerActionHistoryEntry(
            actionIntentId = action.id,
            scopeId = action.scopeId,
            actionType = action.actionType,
            finalStatus = action.status,
            deliveryState = action.deliveryState,
            outcomeState = action.outcomeState,
            channel = action.targetChannel,
            createdAt = action.createdAt,
            finishedAt = now,
            reasonCode = action.errorCode,
            erasureAt = action.erasureAt,
            unknownCapacityState = action.unknownGovernance?.capacityState ?: HER_UNKNOWN_CAPACITY_NONE,
            unknownReviewState = action.unknownGovernance?.reviewState ?: HER_UNKNOWN_REVIEW_NONE,
            unknownSince = action.unknownGovernance?.since,
            unknownIsolatedAt = action.unknownGovernance?.isolatedAt,
            budgetConfirmed = action.budgetReservation?.state == HER_BUDGET_CONFIRMED,
            outboxId = action.delivery.outboxId.orEmpty(),
            receiptRef = action.delivery.externalMessageId ?: action.delivery.outboxId ?: ""
        )
        return state.copy(behavior = state.behavior.copy(
            history = (state.behavior.history + entry).takeLast(HER_MAX_ACTION_HISTORY)
        ))
    }

    private fun resolveActionTarget(state: HerState, action: HerActionIntent): Pair<HerChannelBinding, HerChannel>? {
        val binding = state.identity.bindings.firstOrNull {
            it.id == action.targetBindingId && it.scopeId == action.scopeId &&
                it.bindingStatus == HER_BINDING_ACTIVE
        } ?: return null
        val channel = state.identity.channels.firstOrNull { it.id == binding.channelId } ?: return null
        if (action.targetChannel.isNotBlank() && channel.channelType != action.targetChannel) return null
        return binding to channel
    }

    /** Re-validate all policy/permission/budget/scope preconditions before and after model generation. */
    private fun outreachGenerationBlocker(state: HerState, action: HerActionIntent, now: Long): String? {
        if (action.actionType != HER_ACTION_TYPE_OUTREACH_PRIVATE) return "not_outreach"
        if (!state.isPrivateScope(action.scopeId)) return "scope_unavailable"
        if (!state.settings.behaviorEnabled ||
            state.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED
        ) return "behavior_disabled"
        if (action.expiresAt > 0L && now >= action.expiresAt) return "expired_before_generation"
        val scope = state.behavior.scopes[action.scopeId] ?: return "scope_unavailable"
        if (scope.policyOutreachOptOut) return "outreach_opt_out"
        if (PrologueHerMotivationEngine.isQuietNow(now, state.settings.activeQuietStart, state.settings.activeQuietEnd)) {
            return "quiet_window"
        }
        val target = resolveActionTarget(state, action) ?: return "no_authorized_channel"
        if (target.second.channelType == HER_CHANNEL_QQ_PRIVATE &&
            (!state.settings.qq.enabled || !state.settings.qq.activeEnabled)
        ) return "qq_channel_disabled"
        if (target.second.channelType == HER_CHANNEL_LOCAL && !state.settings.activeEnabled) {
            return "local_channel_disabled"
        }
        if (!PrologueHerMotivationEngine.budgetAvailable(state, action.scopeId, action.targetChannel, now)) {
            return "budget_or_cooldown"
        }
        return null
    }

    private fun nextDispatchEvaluation(
        state: HerState,
        action: HerActionIntent,
        now: Long,
        reason: String
    ): Long {
        val role = state.behavior.roleGlobalOutreachBudget
        val scope = state.behavior.scopes[action.scopeId]?.scheduler
        val channel = if (action.targetChannel == HER_CHANNEL_QQ_PRIVATE) scope?.qqPrivateBudget else scope?.localNotificationBudget
        val interval = state.settings.activeIntervalMinutes.coerceIn(15, 24 * 60) * 60_000L
        val recent = state.messages.filter {
            it.scopeId == action.scopeId && PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus)
        }.maxOfOrNull { it.createdAt } ?: 0L
        val nextDay = run {
            val zoned = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
            zoned.toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        val cooldown = listOfNotNull(role.globalCooldownUntil, channel?.cooldownUntil).maxOrNull() ?: now
        val candidates = listOf(now + 60_000L, cooldown, recent + interval)
        return maxOf(candidates.maxOrNull() ?: now, if (reason.contains("budget") || reason.contains("cooldown")) nextDay else now)
    }

    /**
     * Legacy trusted-state replacement used only by tests via test-source reflection.
     * Production imports must use restoreWithFence; app code cannot compile-call this.
     */
    private suspend fun replace(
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
        val scopedNewState = PrologueHerMotivationNormalize.normalize(newState.isolateUnresolvedScopes())
        scopedNewState.scopeIntegrityFailure()?.let { failure ->
            return@withLock HerStateCommitResult.PermissionDenied("scope integrity failed: $failure")
        }
        val next = scopedNewState.copy(
            stateRevision = current.stateRevision + 1,
            identity = scopedNewState.identity.copy(globalEpoch = nextEpoch)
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

    /**
     * Restore admission gate + epoch fencing + sanitizer.
     * Default behavior refuses Restore while any Ticket/IN_FLIGHT/START_MARKER work is unresolved.
     * While the marker is being persisted and State is committed, the gate is closed to every
     * mutation/dispatch/settlement path. Epoch invalidation clears Tickets and rotates the fixed
     * Trust runtime key, so old Evidence/Observation/Ticket/attempts cannot settle.
     */
    suspend fun restoreWithFence(
        access: HerAccessContext,
        reason: String,
        newState: HerState,
        expectedRevision: Long? = null,
        backupPrefix: String? = "restore",
        force: Boolean = false
    ): HerStateCommitResult = mutex.withLock {
        if (!restoreGateOpen || restoreMarkerPresent) {
            return@withLock HerStateCommitResult.PermissionDenied("restore_fence_closed")
        }
        val read = loadLocked()
        val current = state ?: return@withLock HerStateCommitResult.Unavailable(read)
        managementAccessFailure(current, access)?.let { return@withLock it }
        if (newState.characterInstanceId != current.characterInstanceId) {
            return@withLock HerStateCommitResult.PermissionDenied("restore character instance mismatch")
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        if (!ticketStore.tryBeginRestore()) {
            return@withLock HerStateCommitResult.PermissionDenied("restore_requires_recovery")
        }
        restoreGateOpen = false
        restoreAdmissionHook?.invoke()
        fun abortBeforeMarker(result: HerStateCommitResult): HerStateCommitResult {
            restoreGateOpen = true
            restoreMarkerPresent = false
            ticketStore.openAfterRestore()
            return result
        }
        val unresolvedOutboxStatuses = setOf(
            HER_QQ_OUTBOX_STATUS_PENDING, HER_QQ_OUTBOX_STATUS_SENDING, HER_QQ_OUTBOX_STATUS_RETRYABLE
        )
        val hasUnresolved = hostRecoveryUnresolved(current) ||
            current.qqOutbox.any { it.status in unresolvedOutboxStatuses } ||
            current.behavior.intents.values.any { it.status == HER_ACTION_STATUS_PROCESSING } ||
            newState.qqOutbox.any { it.status in unresolvedOutboxStatuses } ||
            newState.behavior.intents.values.any {
                it.status == HER_ACTION_STATUS_PROCESSING || it.status == HER_ACTION_STATUS_UNKNOWN
            }
        if (hasUnresolved && !force) {
            return@withLock abortBeforeMarker(HerStateCommitResult.PermissionDenied("restore_requires_recovery"))
        }
        val startedAt = System.currentTimeMillis()
        val nextEpoch = maxOf(newState.identity.globalEpoch, current.identity.globalEpoch + 1L)
        var marker = HerRestoreFenceMarker(
            restoreId = java.util.UUID.randomUUID().toString(),
            phase = "INTENT",
            stateEpoch = nextEpoch,
            startedAt = startedAt
        )
        // Restore 1/5: durable Intent. Failure before this point reopens admission cleanly.
        val intentSaved = withContext(NonCancellable) { storage.writeRestoreFence(marker) }
        if (intentSaved.isFailure) {
            return@withLock abortBeforeMarker(
                HerStateCommitResult.PersistFailed(
                    intentSaved.exceptionOrNull() ?: IllegalStateException("restore intent marker failed")
                )
            )
        }
        restoreMarkerPresent = true
        if (hasUnresolved && force) {
            // Restore 2/5: Disposition. Never assume old transport stopped; durably downgrade
            // every unresolved current attempt to UNKNOWN before epoch invalidation/state commit.
            val dispositionNow = System.currentTimeMillis()
            val disposition = forcedDispositionState(current, dispositionNow)
            val dispositionNext = PrologueHerMotivationNormalize.normalize(disposition)
                .copy(stateRevision = current.stateRevision + 1)
            val persisted = withContext(NonCancellable) { storage.save(dispositionNext) }
            if (persisted.isFailure) {
                return@withLock HerStateCommitResult.PersistFailed(
                    persisted.exceptionOrNull() ?: IllegalStateException("forced restore disposition failed")
                )
            }
            state = dispositionNext
            loadResult = HerStateReadResult.Success(dispositionNext)
            val dispositionMarker = marker.copy(phase = "DISPOSITION")
            marker = dispositionMarker
            if (withContext(NonCancellable) { storage.writeRestoreFence(dispositionMarker) }.isFailure) {
                // Marker remains durable; gate stays closed fail-closed.
                return@withLock HerStateCommitResult.PersistFailed(IllegalStateException("restore disposition marker failed"))
            }
            ticketStore.clearForRestore()
            rotateProductionRuntime()
        }
        if (backupPrefix != null) {
            val backedUp = withContext(NonCancellable) { storage.backup(backupPrefix) }
            if (backedUp.isFailure) {
                return@withLock HerStateCommitResult.BackupFailed(
                    backedUp.exceptionOrNull() ?: IllegalStateException("backup failed")
                )
            }
        }
        val scopedNewState = PrologueHerMotivationNormalize.normalize(newState.isolateUnresolvedScopes())
        scopedNewState.scopeIntegrityFailure()?.let { failure ->
            return@withLock HerStateCommitResult.PermissionDenied("scope integrity failed: $failure")
        }
        val now = System.currentTimeMillis()
        val sanitized = sanitizeRestoreState(scopedNewState, now)
        val next = sanitized.copy(
            stateRevision = (state?.stateRevision ?: current.stateRevision) + 1,
            identity = sanitized.identity.copy(globalEpoch = nextEpoch)
        )
        // Restore 3/5: Epoch invalidation marker is durable before State commit.
        val epochMarker = marker.copy(
            phase = "EPOCH_MARKER",
            sourceDigest = java.security.MessageDigest.getInstance("SHA-256")
                .digest("${reason}:${next.stateRevision}:${next.identity.globalEpoch}".toByteArray())
                .joinToString("") { "%02x".format(it) }
        )
        if (withContext(NonCancellable) { storage.writeRestoreFence(epochMarker) }.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(IllegalStateException("restore epoch marker failed"))
        }
        marker = epochMarker
        // Host journal epoch fence is durable before any new State epoch commit.
        val fenceRuntime = currentProductionRuntime()
        if (fenceRuntime == null || !runCatching {
                invokeRuntimeSuspend(fenceRuntime, "recordEpochFence", nextEpoch) as? Boolean ?: false
            }.getOrDefault(false)
        ) {
            return@withLock HerStateCommitResult.PersistFailed(
                IllegalStateException("host_epoch_fence_failed")
            )
        }
        // Epoch invalidation: any Tickets and old runtime key all become invalid.
        ticketStore.clearForRestore()
        rotateProductionRuntime()
        // Restore 4/5: sanitized State commit carrying stateEpoch+1.
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            // Marker remains durable, gate stays closed (fail-closed) until restart/reconciliation.
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("restore state commit failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        // Restore 5/5: Completion marker. If clearing fails, startup epoch reconciliation
        // observes State epoch >= marker epoch and completes idempotently.
        withContext(NonCancellable) {
            storage.writeRestoreFence(marker.copy(phase = "COMPLETED"))
            storage.clearRestoreFence()
        }
        restoreMarkerPresent = false
        restoreGateOpen = true
        ticketStore.openAfterRestore()
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    /**
     * Owner-controlled recovery after an interrupted Restore that persisted its epoch marker
     * but failed to commit sanitized State. Converts unresolved current attempts to UNKNOWN,
     * advances epoch to at least the marker epoch, clears the fence and reopens admission.
     * Never restores old Ticket/Evidence/attempts and never claims success.
     */
    suspend fun recoverInterruptedRestore(access: HerAccessContext): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state ?: return@withLock HerStateCommitResult.Unavailable(read)
        managementAccessFailure(current, access)?.let { return@withLock it }
        val markerResult = withContext(NonCancellable) { storage.readRestoreFence() }
        val marker = markerResult.getOrNull()
            ?: return@withLock abortInterruptedRecovery(HerStateCommitResult.PermissionDenied("no_interrupted_restore"))
        if ((marker.phase == "COMPLETED" || marker.phase == "RECOVERED") &&
            current.identity.globalEpoch >= marker.stateEpoch
        ) {
            runCatching { storage.clearRestoreFence() }
            restoreMarkerPresent = false
            restoreGateOpen = true
            ticketStore.clearForRestore()
            ticketStore.openAfterRestore()
            rotateProductionRuntime()
            return@withLock HerStateCommitResult.Committed(current, current.stateRevision)
        }
        val now = System.currentTimeMillis()
        val disposition = forcedDispositionState(current, now)
        val nextEpoch = maxOf(current.identity.globalEpoch + 1L, marker.stateEpoch)
        val next = PrologueHerMotivationNormalize.normalize(disposition).copy(
            stateRevision = current.stateRevision + 1,
            identity = current.identity.copy(globalEpoch = nextEpoch)
        )
        val fenceRuntime = currentProductionRuntime()
        if (fenceRuntime == null || !runCatching {
                invokeRuntimeSuspend(fenceRuntime, "recordEpochFence", nextEpoch) as? Boolean ?: false
            }.getOrDefault(false)
        ) {
            return@withLock HerStateCommitResult.PersistFailed(
                IllegalStateException("host_epoch_fence_failed")
            )
        }
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("restore recovery commit failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        withContext(NonCancellable) {
            storage.writeRestoreFence(marker.copy(phase = "RECOVERED", stateEpoch = nextEpoch))
            storage.clearRestoreFence()
        }
        restoreMarkerPresent = false
        restoreGateOpen = true
        ticketStore.clearForRestore()
        ticketStore.openAfterRestore()
        rotateProductionRuntime()
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    private fun abortInterruptedRecovery(result: HerStateCommitResult): HerStateCommitResult {
        // Nothing was changed; retain fail-closed gate if marker is missing/corrupt.
        return result
    }

    private suspend fun hostRecoveryUnresolved(current: HerState): Boolean {
        val runtime = currentProductionRuntime() ?: return true
        val raw = runCatching {
            invokeRuntimeSuspend(runtime, "hostRecoveryRequirements") as? List<*>
        }.getOrNull() ?: return true
        for (entry in raw) {
            val line = entry as? String ?: return true
            if (line == "BLOCK_ALL") return true
            val parts = line.split('|')
            if (parts.size < 7) return true
            val actionId = parts[1]
            val outboxId = parts[2]
            val action = actionId.takeIf { it.isNotBlank() }?.let { current.behavior.intents[it] }
            val outbox = outboxId.takeIf { it.isNotBlank() }?.let { id ->
                current.qqOutbox.firstOrNull { it.id == id }
            }
            if (action == null && outbox == null) {
                if (actionId.isBlank() && outboxId.isBlank()) return true
                continue
            }
            if (action != null && action.status !in setOf(
                    HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
                    HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
                )
            ) return true
            if (outbox != null && outbox.status !in setOf(
                    HER_QQ_OUTBOX_STATUS_SENT, HER_QQ_OUTBOX_STATUS_FAILED
                )
            ) return true
        }
        return false
    }

    private fun forcedDispositionState(input: HerState, now: Long): HerState {
        val unresolvedStatuses = setOf(
            HER_QQ_OUTBOX_STATUS_PENDING, HER_QQ_OUTBOX_STATUS_SENDING, HER_QQ_OUTBOX_STATUS_RETRYABLE
        )
        val downgradedOutbox = input.qqOutbox.map { record ->
            if (record.status in unresolvedStatuses) record.copy(
                status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                externalMessageId = null,
                sentAt = null,
                nextAttemptAt = null,
                error = "restore_forced_disposition",
                updatedAt = now
            ) else record
        }
        val downgradedIntents = input.behavior.intents.mapValues { (_, action) ->
            if (action.status == HER_ACTION_STATUS_PROCESSING) action.copy(
                status = HER_ACTION_STATUS_UNKNOWN,
                deliveryState = HER_DELIVERY_UNKNOWN,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                outcome = HerActionOutcome(
                    state = HER_OUTCOME_NOT_APPLICABLE,
                    settledAt = now,
                    reasonCode = "restore_forced_disposition"
                ),
                errorCode = "restore_forced_disposition",
                updatedAt = now,
                revision = action.revision + 1
            ) else action
        }
        val downgradedMessages = input.messages.map { message ->
            if (message.deliveryStatus in setOf(
                    HerChatMessageDeliveryStatus.PENDING_SEND,
                    HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
                    HerChatMessageDeliveryStatus.UNKNOWN
                )
            ) message.copy(
                deliveryStatus = HerChatMessageDeliveryStatus.UNKNOWN,
                externalMessageId = null,
                deliveryUpdatedAt = now,
                deliveryDetailCode = "restore_forced_disposition"
            ) else message
        }
        return input.copy(
            qqOutbox = downgradedOutbox,
            behavior = input.behavior.copy(intents = downgradedIntents),
            messages = downgradedMessages
        )
    }

    private fun sanitizeRestoreState(input: HerState, now: Long): HerState {
        val safeOutbox = input.qqOutbox.map { record ->
            record.copy(
                status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                externalMessageId = null,
                sentAt = null,
                lastAttemptAt = null,
                nextAttemptAt = null,
                attempts = 0,
                error = "import_sanitized",
                dispatchStartedAt = null,
                transportEligibleAt = null
            )
        }
        val terminalStatuses = setOf(
            HER_ACTION_STATUS_PROCESSING, HER_ACTION_STATUS_COMPLETED,
            HER_ACTION_STATUS_FAILED, HER_ACTION_STATUS_UNKNOWN,
            HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
        )
        val activeDeliveryStates = setOf(
            HER_DELIVERY_SENDING, HER_DELIVERY_PLATFORM_ACCEPTED,
            HER_DELIVERY_LOCAL_POSTED, HER_DELIVERY_UNKNOWN, HER_DELIVERY_FAILED
        )
        val safeIntents = input.behavior.intents.mapValues { (_, action) ->
            val wasDispatch = action.status in terminalStatuses ||
                action.deliveryState in activeDeliveryStates ||
                action.delivery.externalMessageId != null ||
                action.delivery.dispatchStartedAt != null ||
                action.outcomeState != HER_OUTCOME_NONE
            val base = if (wasDispatch) action.copy(
                status = HER_ACTION_STATUS_UNKNOWN,
                deliveryState = HER_DELIVERY_UNKNOWN,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                outcome = HerActionOutcome(
                    state = HER_OUTCOME_NOT_APPLICABLE,
                    settledAt = now,
                    reasonCode = "import_unverified"
                ),
                errorCode = "import_sanitized",
                updatedAt = now,
                revision = action.revision + 1
            ) else action
            base.copy(
                delivery = base.delivery.copy(externalMessageId = null),
                unknownGovernance = base.unknownGovernance?.copy(
                    reviewState = HER_UNKNOWN_REVIEW_UNRESOLVED,
                    reviewReasonCode = "import_unverified"
                )
            )
        }
        val outboundStatuses = setOf(
            HerChatMessageDeliveryStatus.PENDING_SEND,
            HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
            HerChatMessageDeliveryStatus.UNKNOWN,
            HerChatMessageDeliveryStatus.SENT,
            HerChatMessageDeliveryStatus.FAILED,
            HerChatMessageDeliveryStatus.CANCELLED
        )
        val safeMessages = input.messages.map { message ->
            val outbound = message.role == "assistant" || message.proactive ||
                message.sourceActionIntentId != null || message.outboxId != null
            if (outbound && message.deliveryStatus in outboundStatuses) {
                message.copy(
                    deliveryStatus = HerChatMessageDeliveryStatus.UNKNOWN,
                    externalMessageId = null,
                    sourceActionIntentId = null,
                    outboxId = null,
                    deliveryUpdatedAt = now,
                    deliveryDetailCode = "import_unverified"
                )
            } else message
        }
        return input.copy(
            qqOutbox = safeOutbox,
            behavior = input.behavior.copy(intents = safeIntents),
            messages = safeMessages,
            sampleEvidence = emptyList()
        )
    }

    fun currentRevision(): Long? = state?.stateRevision

    private suspend fun reconcileRestoreFenceLocked(current: HerState) {
        val markerRead = runCatching { storage.readRestoreFence() }.getOrElse {
            restoreGateOpen = false
            restoreMarkerPresent = true
            ticketStore.blockForRestore()
            return
        }
        if (markerRead.isFailure) {
            restoreGateOpen = false
            restoreMarkerPresent = true
            ticketStore.blockForRestore()
            return
        }
        val marker = markerRead.getOrNull() ?: run {
            restoreGateOpen = true
            restoreMarkerPresent = false
            return
        }
        if (marker.phase == "COMPLETED" || current.identity.globalEpoch >= marker.stateEpoch) {
            // State commit and epoch fencing are durable: clear incomplete marker after verifying State carries the new epoch.
            if (current.identity.globalEpoch >= marker.stateEpoch) {
                ticketStore.clearForRestore()
                ticketStore.openAfterRestore()
                rotateProductionRuntime()
                runCatching { storage.clearRestoreFence() }
                restoreGateOpen = true
                restoreMarkerPresent = false
            } else {
                restoreGateOpen = false
                restoreMarkerPresent = true
                ticketStore.blockForRestore()
            }
        } else {
            // Epoch marker persisted, State commit incomplete/ambiguous: fail closed.
            restoreGateOpen = false
            restoreMarkerPresent = true
            ticketStore.blockForRestore()
        }
    }

    private suspend fun loadLocked(): HerStateReadResult {
        if (loaded) return loadResult ?: HerStateReadResult.NotFound
        val result = storage.load()
        val effectiveResult = when (result) {
            is HerStateReadResult.Success -> {
                val normalized = PrologueHerMotivationNormalize.normalize(result.state)
                state = normalized
                reconcileRestoreFenceLocked(normalized)
                if (normalized == result.state) result else result.copy(state = normalized)
            }
            HerStateReadResult.NotFound -> {
                // First launch has no authoritative state yet. Bootstrap the local owner,
                // private scope, local channel and binding once, then persist that identity
                // before exposing it so a restart cannot mint a different local identity.
                val initial = PrologueHerMotivationNormalize.normalize(PrologueHerStateFactory.newLocalState())
                state = initial
                val persisted = withContext(NonCancellable) { storage.save(initial) }
                if (persisted.isSuccess) {
                    HerStateReadResult.Success(initial)
                } else {
                    HerStateReadResult.NotFound
                }
            }
            is HerStateReadResult.DecryptionFailed,
            is HerStateReadResult.JsonParseFailed,
            is HerStateReadResult.Corrupted,
            is HerStateReadResult.UnsupportedVersion,
            is HerStateReadResult.MigrationFailed -> {
                state = null
                result
            }
        }
        loadResult = effectiveResult
        loaded = true
        return effectiveResult
    }
}

private fun proposalSourceIds(proposal: HerMemoryProposal): List<String> =
    (proposal.sourceMessageIds + listOfNotNull(proposal.sourceMessageId) +
        proposal.sources.map { it.messageId })
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()

private fun memorySourceIds(memory: HerMemory): List<String> =
    (memory.sourceMessageIds + listOfNotNull(memory.sourceMessageId) +
        memory.sources.map { it.messageId })
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()

private fun memoryEvidenceAvailable(state: HerState, scopeId: String, id: String): Boolean =
    state.messages.any { it.id == id && it.scopeId == scopeId } ||
        state.memoryEvidences.any { it.scopeId == scopeId && it.sourceId == id }

private fun memoryIndependentEvidenceKey(memory: HerMemory): String =
    memory.proposalId?.takeIf { it.isNotBlank() }
        ?: memory.sourceMessageIds.sorted().joinToString(",").takeIf { it.isNotBlank() }
        ?: "memory:${memory.id}"

/**
 * Validates source evidence, Scope, target, current memory version, conflict references
 * and L2/L3 promotion rules immediately before applying a user/governed decision.
 * A non-null result is persisted as the rejection reason; no target is mutated.
 */
private fun validateProposalForAcceptance(
    state: HerState,
    proposal: HerMemoryProposal,
    access: HerAccessContext,
    now: Long
): String? {
    val scopeId = access.scopeId ?: return "proposal_scope_unavailable"
    if (proposal.scopeId != scopeId) return "proposal_scope_mismatch"
    val scope = state.identity.scopes.firstOrNull {
        it.id == scopeId && it.type == HER_SCOPE_TYPE_PRIVATE &&
            (it.characterInstanceId.isBlank() || it.characterInstanceId == state.characterInstanceId)
    } ?: return "proposal_scope_unavailable"
    if (scope.id != scopeId) return "proposal_scope_mismatch"
    val expiry = proposal.expiresAt
        ?: proposal.createdAt.takeIf { it > 0L }?.let { it + HER_MEMORY_PROPOSAL_TTL_MS }
    if (expiry != null && now > expiry) return "proposal_expired"
    val layer = proposal.layer.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 }
        ?: return "proposal_layer_invalid"
    if (proposal.targetType !in setOf(HER_MEMORY_TARGET_MEMORY, HER_MEMORY_TARGET_EVENT)) {
        return "proposal_target_type_invalid"
    }
    if (proposal.contentHash.isNotBlank() &&
        proposal.contentHash != memoryContentHash(proposal.content, scopeId, layer)
    ) return "proposal_content_hash_mismatch"
    if (proposal.normalizedKey.isNotBlank() &&
        proposal.normalizedKey != memoryNormalizedKey(
            proposal.content, scopeId, layer, normalizeMemoryKind(proposal.kind)
        )
    ) return "proposal_normalized_key_mismatch"
    val op = proposal.operation
    val evidenceRequired = when (proposal.targetType) {
        HER_MEMORY_TARGET_EVENT -> op in setOf(
            HER_MEMORY_PROPOSAL_OP_CREATE, HER_MEMORY_PROPOSAL_OP_UPDATE
        )
        else -> op in setOf(
            HER_MEMORY_PROPOSAL_OP_CREATE, HER_MEMORY_PROPOSAL_OP_UPDATE,
            HER_MEMORY_PROPOSAL_OP_MERGE, HER_MEMORY_PROPOSAL_OP_SUPERSEDE,
            HER_MEMORY_PROPOSAL_OP_DISPUTE, HER_MEMORY_PROPOSAL_OP_TIER
        )
    }
    val sourceIds = proposalSourceIds(proposal)
    if (evidenceRequired) {
        if (sourceIds.isEmpty()) return "proposal_evidence_missing"
        for (id in sourceIds) {
            if (!memoryEvidenceAvailable(state, scopeId, id)) {
                return "proposal_source_evidence_unavailable"
            }
        }
    }
    for (eventId in proposal.sourceEventIds) {
        if (state.events.none { it.id == eventId && it.scopeId == scopeId }) {
            return "proposal_source_event_unavailable"
        }
    }
    for (memoryId in proposal.evidenceMemoryIds) {
        if (state.memories.none { it.id == memoryId && it.scopeId == scopeId }) {
            return "proposal_evidence_memory_unavailable"
        }
    }
    for (conflictId in proposal.conflictWithIds) {
        if (state.memories.none { it.id == conflictId && it.scopeId == scopeId }) {
            return "proposal_conflict_reference_unavailable"
        }
    }
    if (proposal.targetType == HER_MEMORY_TARGET_EVENT) {
        return when (op) {
            HER_MEMORY_PROPOSAL_OP_CREATE -> {
                if (proposal.content.isBlank()) return "proposal_content_blank"
                if (layer != HER_MEMORY_LAYER_L1) return "event_proposal_layer_invalid"
                val wantedId = proposal.targetMemoryId?.takeIf { it.isNotBlank() }
                if (wantedId != null && state.events.any { it.id == wantedId }) {
                    return "proposal_event_id_collision"
                }
                null
            }
            HER_MEMORY_PROPOSAL_OP_UPDATE, HER_MEMORY_PROPOSAL_OP_REVOKE_EVENT -> {
                val target = state.events.firstOrNull {
                    it.id == proposal.targetMemoryId && it.scopeId == scopeId
                } ?: return "proposal_event_target_unavailable"
                if (target.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED ||
                    target.lifecycle == HER_MEMORY_LIFECYCLE_EXPIRED
                ) return "proposal_event_target_unavailable"
                if (op == HER_MEMORY_PROPOSAL_OP_UPDATE && proposal.content.isBlank()) {
                    return "proposal_content_blank"
                }
                null
            }
            else -> "proposal_event_operation_unsupported"
        }
    }
    if (op == HER_MEMORY_PROPOSAL_OP_CREATE || op == HER_MEMORY_PROPOSAL_OP_SUPERSEDE) {
        if (proposal.content.isBlank()) return "proposal_content_blank"
        if (layer == HER_MEMORY_LAYER_L3) return "proposal_l3_requires_governed_tier"
        if (layer == HER_MEMORY_LAYER_L2) {
            validateL2PromotionEvidence(state, scopeId, proposal)?.let { return it }
        }
        if (op == HER_MEMORY_PROPOSAL_OP_CREATE) {
            val wantedId = proposal.targetMemoryId?.takeIf { it.isNotBlank() }
            if (wantedId != null && state.memories.any { it.id == wantedId }) {
                return "proposal_target_already_exists"
            }
            return null
        }
        val targetId = proposal.targetMemoryId ?: return "proposal_target_unavailable"
        val target = state.memories.firstOrNull { it.id == targetId && it.scopeId == scopeId }
            ?: return "proposal_target_unavailable"
        if (target.lifecycle != HER_MEMORY_LIFECYCLE_ACTIVE) return "proposal_target_unavailable"
        if (target.layer == HER_MEMORY_LAYER_L2 || target.layer == HER_MEMORY_LAYER_L3) {
            return "proposal_l2_l3_requires_governed_promotion"
        }
        val base = proposal.baseMemoryVersion ?: return "proposal_base_memory_version_required"
        if (base != target.memoryVersion) return "proposal_base_memory_version_conflict"
        return null
    }
    if (op !in setOf(
            HER_MEMORY_PROPOSAL_OP_UPDATE, HER_MEMORY_PROPOSAL_OP_MERGE,
            HER_MEMORY_PROPOSAL_OP_DISPUTE, HER_MEMORY_PROPOSAL_OP_EXPIRE,
            HER_MEMORY_PROPOSAL_OP_ARCHIVE, HER_MEMORY_PROPOSAL_OP_TIER,
            HER_MEMORY_PROPOSAL_OP_ERASE
        )
    ) return "proposal_operation_unsupported"
    val targetId = proposal.targetMemoryId ?: return "proposal_target_unavailable"
    val target = state.memories.firstOrNull { it.id == targetId && it.scopeId == scopeId }
        ?: return "proposal_target_unavailable"
    if (op == HER_MEMORY_PROPOSAL_OP_ERASE) {
        if (proposal.createdBy != "user") return "proposal_erase_requires_user"
        if (target.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED && target.revokedAt == null) {
            return "proposal_target_unavailable"
        }
        val base = proposal.baseMemoryVersion ?: return "proposal_base_memory_version_required"
        if (base != target.memoryVersion) return "proposal_base_memory_version_conflict"
        return null
    }
    if (target.lifecycle != HER_MEMORY_LIFECYCLE_ACTIVE) return "proposal_target_unavailable"
    val base = proposal.baseMemoryVersion ?: return "proposal_base_memory_version_required"
    if (base != target.memoryVersion) return "proposal_base_memory_version_conflict"
    return when (op) {
        HER_MEMORY_PROPOSAL_OP_UPDATE -> {
            if (target.layer == HER_MEMORY_LAYER_L2 || target.layer == HER_MEMORY_LAYER_L3) {
                return "proposal_l2_l3_requires_governed_promotion"
            }
            if (layer != target.layer) return "proposal_tier_must_be_tier_operation"
            if (proposal.content.isBlank()) return "proposal_content_blank"
            null
        }
        HER_MEMORY_PROPOSAL_OP_MERGE -> {
            if (target.layer == HER_MEMORY_LAYER_L2 || target.layer == HER_MEMORY_LAYER_L3) {
                return "proposal_l2_l3_requires_governed_promotion"
            }
            if (proposal.conflictWithIds.isEmpty()) return "proposal_merge_conflict_missing"
            val conflicts = proposal.conflictWithIds.filter { it != targetId }
            if (conflicts.isEmpty()) return "proposal_merge_conflict_missing"
            if (conflicts.any { id ->
                    state.memories.none {
                        it.id == id && it.scopeId == scopeId &&
                            it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE
                    }
                }
            ) return "proposal_conflict_reference_unavailable"
            null
        }
        HER_MEMORY_PROPOSAL_OP_DISPUTE -> {
            val conflicts = proposal.conflictWithIds.filter { it != targetId }
            if (conflicts.isEmpty()) return "proposal_dispute_conflict_missing"
            if (conflicts.any { id ->
                    state.memories.none {
                        it.id == id && it.scopeId == scopeId &&
                            it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE
                    }
                }
            ) return "proposal_conflict_reference_unavailable"
            null
        }
        HER_MEMORY_PROPOSAL_OP_TIER -> validateTierProposal(state, scopeId, proposal, target)
        HER_MEMORY_PROPOSAL_OP_EXPIRE -> null
        HER_MEMORY_PROPOSAL_OP_ARCHIVE -> null
        else -> "proposal_operation_unsupported"
    }
}

private fun validateL2PromotionEvidence(
    state: HerState,
    scopeId: String,
    proposal: HerMemoryProposal
): String? {
    if (proposal.sourceNature !in setOf(
            HER_MEMORY_SOURCE_SYSTEM_OBSERVATION, HER_MEMORY_SOURCE_SOURCE_SUPPORTED
        )
    ) return "proposal_l2_source_nature_invalid"
    val evidenceIds = proposal.evidenceMemoryIds.filter { it.isNotBlank() }.distinct()
    if (evidenceIds.size < HER_MEMORY_PROPOSAL_MIN_INDEPENDENT_EVIDENCE_L2) {
        return "proposal_l2_insufficient_evidence_memories"
    }
    val memories = evidenceIds.map { id ->
        state.memories.firstOrNull {
            it.id == id && it.scopeId == scopeId &&
                it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE && it.layer == HER_MEMORY_LAYER_L1
        } ?: return "proposal_l2_evidence_memory_unavailable"
    }
    if (memories.map { memoryIndependentEvidenceKey(it) }.distinct().size <
        HER_MEMORY_PROPOSAL_MIN_INDEPENDENT_EVIDENCE_L2
    ) return "proposal_l2_evidence_not_independent"
    for (memory in memories) {
        val sourceIds = memorySourceIds(memory)
        if (sourceIds.isEmpty()) return "proposal_l2_evidence_sources_missing"
        if (sourceIds.any { !memoryEvidenceAvailable(state, scopeId, it) }) {
            return "proposal_l2_evidence_sources_unavailable"
        }
    }
    return null
}

private fun validateTierProposal(
    state: HerState,
    scopeId: String,
    proposal: HerMemoryProposal,
    target: HerMemory
): String? {
    return when (proposal.layer) {
        HER_MEMORY_LAYER_L3 -> {
            if (target.layer != HER_MEMORY_LAYER_L2) return "proposal_l3_target_not_l2"
            if (!target.userConfirmed) return "proposal_l3_requires_confirmed_l2"
            if (target.confidence < HER_MEMORY_PROPOSAL_L3_MIN_CONFIDENCE) {
                return "proposal_l3_confidence_too_low"
            }
            if (target.sourceNature == HER_MEMORY_SOURCE_MODEL_INFERENCE ||
                target.sourceNature == HER_MEMORY_SOURCE_LEGACY_UNVERIFIED
            ) return "proposal_l3_source_nature_invalid"
            val sources = (proposalSourceIds(proposal) + memorySourceIds(target)).distinct()
            if (sources.size < HER_MEMORY_PROPOSAL_MIN_SOURCE_MESSAGES_L3) {
                return "proposal_l3_insufficient_source_messages"
            }
            if (sources.any { !memoryEvidenceAvailable(state, scopeId, it) }) {
                return "proposal_l3_sources_unavailable"
            }
            null
        }
        HER_MEMORY_LAYER_L2 -> {
            if (target.layer != HER_MEMORY_LAYER_L1) return "proposal_l2_target_not_l1"
            validateL2PromotionEvidence(state, scopeId, proposal)
        }
        else -> "proposal_tier_layer_invalid"
    }
}

/**
 * Resolves proposal source IDs, retaining trimmed sources only when a same-Scope
 * encrypted MemoryEvidence record still exists for them.
 */
internal fun HerState.resolveProposalSources(
    access: HerAccessContext,
    proposal: HerMemoryProposal,
    scopeId: String
): HerExtractionSource {
    val raw = proposalSourceIds(proposal)
    val resolved = resolveCommitSources(access, raw, scopeId)
    val trimmedIds = raw.filter { id ->
        id !in resolved.messageIds && memoryEvidenceAvailable(this, scopeId, id)
    }
    if (trimmedIds.isEmpty()) return resolved
    val trimmedRefs = trimmedIds.map { id ->
        val evidence = memoryEvidences.firstOrNull { it.scopeId == scopeId && it.sourceId == id }
        HerSourceMessageRef(
            messageId = id,
            channelId = evidence?.channelId ?: proposal.sourceChannelId,
            conversationId = evidence?.conversationId ?: proposal.sourceConversationId
        )
    }
    val messageIds = (resolved.messageIds + trimmedIds).distinct()
    val sources = (resolved.sources + trimmedRefs).distinctBy { it.messageId }
    return resolved.copy(
        messageIds = messageIds,
        primaryMessageId = if (messageIds.size == 1) messageIds.single() else resolved.primaryMessageId,
        channelId = resolved.channelId.ifBlank { sources.map { it.channelId }.filter { it.isNotBlank() }.distinct().singleOrNull().orEmpty() },
        conversationId = resolved.conversationId.ifBlank { sources.map { it.conversationId }.filter { it.isNotBlank() }.distinct().singleOrNull().orEmpty() },
        sources = sources
    )
}

private fun applyAcceptedProposal(
    state: HerState,
    proposal: HerMemoryProposal,
    access: HerAccessContext,
    now: Long
): HerState {
    val scopeId = proposal.scopeId
    val sourceIds = proposalSourceIds(proposal)
    val source = state.resolveProposalSources(access, proposal, scopeId)
    val action = proposal.operation
    if (proposal.targetType == HER_MEMORY_TARGET_EVENT) {
        if (action == HER_MEMORY_PROPOSAL_OP_CREATE) {
            val key = memoryContentHash(proposal.content, scopeId, HER_MEMORY_LAYER_L1)
            if (state.events.any { it.scopeId == scopeId && it.contentHash == key && it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE }) return state
            val eventId = proposal.targetMemoryId?.takeIf { it.isNotBlank() } ?: newHerId("evt")
            val event = HerEvent(
                id = eventId,
                occurredAt = proposal.occurredAt,
                summary = proposal.content.trim().take(HER_MEMORY_CONTENT_MAX),
                importance = proposal.importance.coerceIn(1, 5),
                sourceMessageId = source.primaryMessageId,
                createdAt = now,
                updatedAt = now,
                scopeId = scopeId,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sourceMessageIds = source.messageIds,
                sources = source.sources,
                extractedAt = proposal.extractedAt ?: now,
                provenanceStatus = if (source.messageIds.isNotEmpty()) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN,
                lifecycle = HER_MEMORY_LIFECYCLE_CANDIDATE,
                sourceNature = proposal.sourceNature.takeIf { it in HER_MEMORY_SOURCE_NATURES } ?: HER_MEMORY_SOURCE_MODEL_INFERENCE,
                userConfirmed = false,
                proposalId = proposal.id,
                contentHash = key,
                updatedByRevision = 1
            )
            val evidence = addMemoryEvidence(state, state.memoryEvidences, source, "source", eventIds = listOf(event.id), now = now)
            return state.copy(
                events = state.events + event,
                memoryEvidences = evidence,
                eventRevisions = state.eventRevisions + event.toEventRevision(
                    HER_MEMORY_REVISION_ACTION_EVENT_CREATE, now, "proposal ${proposal.id}", state.stateRevision + 1
                )
            )
        }
        val target = state.events.firstOrNull { it.scopeId == scopeId && it.id == proposal.targetMemoryId } ?: return state
        return when (action) {
            HER_MEMORY_PROPOSAL_OP_UPDATE -> {
                val updated = target.copy(
                    summary = proposal.content.trim().take(HER_MEMORY_CONTENT_MAX).ifBlank { target.summary },
                    importance = proposal.importance.coerceIn(1, 5),
                    updatedAt = now,
                    updatedByRevision = target.updatedByRevision + 1
                )
                state.copy(
                    events = state.events.map { if (it.id == target.id) updated else it },
                    eventRevisions = state.eventRevisions + updated.toEventRevision(
                        HER_MEMORY_REVISION_ACTION_EVENT_UPDATE, now, "proposal ${proposal.id}", state.stateRevision + 1
                    )
                )
            }
            HER_MEMORY_PROPOSAL_OP_REVOKE_EVENT -> state.copy(
                events = state.events.map {
                    if (it.id == target.id) it.copy(
                        lifecycle = HER_MEMORY_LIFECYCLE_REVOKED, revokedAt = now, updatedAt = now,
                        updatedByRevision = it.updatedByRevision + 1
                    ) else it
                }
            )
            else -> state
        }
    }
    // MEMORY target
    if (action == HER_MEMORY_PROPOSAL_OP_CREATE || action == HER_MEMORY_PROPOSAL_OP_SUPERSEDE) {
        val key = memoryNormalizedKey(proposal.content, scopeId, proposal.layer, normalizeMemoryKind(proposal.kind))
        if (state.memories.any { it.scopeId == scopeId && it.normalizedKey == key && it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE }) return state
        val memoryId = proposal.targetMemoryId?.takeIf { id ->
            action == HER_MEMORY_PROPOSAL_OP_CREATE && id.isNotBlank() && state.memories.none { it.id == id }
        } ?: newHerId("mem")
        val memory = HerMemory(
            id = memoryId,
            kind = normalizeMemoryKind(proposal.kind),
            content = proposal.content.trim().take(HER_MEMORY_CONTENT_MAX),
            importance = proposal.importance.coerceIn(1, 5),
            sourceMessageId = source.primaryMessageId,
            occurredAt = proposal.occurredAt,
            scopeId = scopeId,
            sourceChannelId = source.channelId,
            sourceConversationId = source.conversationId,
            sourceMessageIds = source.messageIds,
            sources = source.sources,
            extractedAt = proposal.extractedAt ?: now,
            provenanceStatus = if (source.messageIds.isNotEmpty()) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN,
            confidence = proposal.confidence.coerceIn(0f, 1f),
            userConfirmed = false,
            createdAt = now,
            updatedAt = now,
            layer = proposal.layer.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 } ?: HER_MEMORY_LAYER_L1,
            lifecycle = HER_MEMORY_LIFECYCLE_CANDIDATE,
            sourceNature = proposal.sourceNature.takeIf { it in HER_MEMORY_SOURCE_NATURES } ?: HER_MEMORY_SOURCE_MODEL_INFERENCE,
            layerOrigin = "proposal",
            lifecycleChangedAt = now,
            validUntil = proposal.validUntil,
            contentHash = memoryContentHash(proposal.content, scopeId, proposal.layer),
            normalizedKey = key,
            proposalId = proposal.id,
            memoryVersion = 1
        )
        var nextMemories = state.memories + memory
        val supersededTargetId = if (action == HER_MEMORY_PROPOSAL_OP_SUPERSEDE) proposal.targetMemoryId else null
        if (supersededTargetId != null) {
            nextMemories = nextMemories.map {
                if (it.id == supersededTargetId && it.scopeId == scopeId) {
                    it.copy(
                        lifecycle = HER_MEMORY_LIFECYCLE_SUPERSEDED,
                        supersededBy = memory.id,
                        updatedAt = now,
                        lifecycleChangedAt = now,
                        memoryVersion = it.memoryVersion + 1
                    )
                } else it
            }
        }
        val evidence = addMemoryEvidence(state, state.memoryEvidences, source, "source", memoryIds = listOf(memory.id), now = now)
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_ACCEPT, now, "proposal ${proposal.id}: ${proposal.decidedBy}").copy(
                actor = if (proposal.decidedBy.startsWith("user")) "user" else "system",
                stateRevision = state.stateRevision + 1,
                proposalId = proposal.id
            ),
            now
        )
        return state.copy(
            memories = nextMemories,
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits,
            memoryEvidences = evidence
        )
    }
    if (action == HER_MEMORY_PROPOSAL_OP_ERASE) {
        return eraseMemoryFromState(
            state, proposal.scopeId, proposal.targetMemoryId.orEmpty(),
            proposal.rejectionReason.ifBlank { "proposal erase" }, now
        )
    }
    val targetId = proposal.targetMemoryId ?: return state
    val target = state.memories.firstOrNull { it.id == targetId && it.scopeId == scopeId } ?: return state
    if (proposal.baseMemoryVersion != null && proposal.baseMemoryVersion != target.memoryVersion) {
        error("proposal base memory version conflict")
    }
    val transitioned = when (action) {
        HER_MEMORY_PROPOSAL_OP_UPDATE, HER_MEMORY_PROPOSAL_OP_MERGE -> target.copy(
            content = if (proposal.content.isNotBlank()) proposal.content.trim().take(HER_MEMORY_CONTENT_MAX) else target.content,
            kind = if (proposal.content.isNotBlank()) normalizeMemoryKind(proposal.kind) else target.kind,
            importance = proposal.importance.coerceIn(1, 5),
            layer = if (action == HER_MEMORY_PROPOSAL_OP_UPDATE && proposal.layer in HER_MEMORY_LAYERS) proposal.layer else target.layer,
            mergedFromIds = if (action == HER_MEMORY_PROPOSAL_OP_MERGE) {
                (target.mergedFromIds + proposal.conflictWithIds).filter { it.isNotBlank() && it != target.id }.distinct()
            } else target.mergedFromIds,
            updatedAt = now,
            lifecycleChangedAt = now,
            contentHash = memoryContentHash(
                if (action == HER_MEMORY_PROPOSAL_OP_UPDATE) proposal.content.ifBlank { target.content } else target.content,
                scopeId,
                if (action == HER_MEMORY_PROPOSAL_OP_UPDATE && proposal.layer in HER_MEMORY_LAYERS) proposal.layer else target.layer
            ),
            normalizedKey = memoryNormalizedKey(
                if (action == HER_MEMORY_PROPOSAL_OP_UPDATE) proposal.content.ifBlank { target.content } else target.content,
                scopeId,
                if (action == HER_MEMORY_PROPOSAL_OP_UPDATE && proposal.layer in HER_MEMORY_LAYERS) proposal.layer else target.layer,
                if (action == HER_MEMORY_PROPOSAL_OP_UPDATE && proposal.content.isNotBlank()) normalizeMemoryKind(proposal.kind) else target.kind
            ),
            memoryVersion = target.memoryVersion + 1
        )
        HER_MEMORY_PROPOSAL_OP_DISPUTE -> target.copy(
            lifecycle = HER_MEMORY_LIFECYCLE_DISPUTED,
            conflictGroupId = proposal.conflictWithIds.firstOrNull() ?: proposal.id,
            lifecycleChangedAt = now, updatedAt = now, memoryVersion = target.memoryVersion + 1
        )
        HER_MEMORY_PROPOSAL_OP_EXPIRE -> target.copy(
            lifecycle = HER_MEMORY_LIFECYCLE_EXPIRED,
            validUntil = proposal.validUntil ?: target.validUntil,
            lifecycleChangedAt = now, updatedAt = now, memoryVersion = target.memoryVersion + 1
        )
        HER_MEMORY_PROPOSAL_OP_ARCHIVE -> target.copy(
            lifecycle = HER_MEMORY_LIFECYCLE_ARCHIVED,
            archivedAt = now, lifecycleChangedAt = now, updatedAt = now, memoryVersion = target.memoryVersion + 1
        )
        HER_MEMORY_PROPOSAL_OP_TIER -> target.copy(
            layer = proposal.layer.takeIf { it in HER_MEMORY_LAYERS } ?: target.layer,
            updatedAt = now, memoryVersion = target.memoryVersion + 1
        )
        else -> target
    }
    if (transitioned == target) return state
    val actionName = when (action) {
        HER_MEMORY_PROPOSAL_OP_UPDATE -> HER_MEMORY_REVISION_ACTION_UPDATE
        HER_MEMORY_PROPOSAL_OP_MERGE -> HER_MEMORY_REVISION_ACTION_MERGE
        HER_MEMORY_PROPOSAL_OP_DISPUTE -> HER_MEMORY_REVISION_ACTION_DISPUTE
        HER_MEMORY_PROPOSAL_OP_EXPIRE -> HER_MEMORY_REVISION_ACTION_EXPIRE
        HER_MEMORY_PROPOSAL_OP_ARCHIVE -> HER_MEMORY_REVISION_ACTION_ARCHIVE
        HER_MEMORY_PROPOSAL_OP_TIER -> HER_MEMORY_REVISION_ACTION_TIER
        else -> HER_MEMORY_REVISION_ACTION_ACCEPT
    }
    var nextMemories = state.memories.map { if (it.id == target.id) transitioned else it }
    var nextRevisions = state.memoryRevisions
    var nextAudits = state.memoryRevisionTrimAudits
    if (action == HER_MEMORY_PROPOSAL_OP_MERGE) {
        for (otherId in proposal.conflictWithIds.filter { it != target.id }) {
            val other = nextMemories.firstOrNull { it.id == otherId && it.scopeId == scopeId } ?: continue
            nextMemories = nextMemories.map {
                if (it.id == otherId) it.copy(
                    lifecycle = HER_MEMORY_LIFECYCLE_SUPERSEDED,
                    supersededBy = target.id,
                    lifecycleChangedAt = now, updatedAt = now, memoryVersion = it.memoryVersion + 1
                ) else it
            }
        }
    }
    val (revisions, audits) = appendMemoryRevision(
        nextRevisions, nextAudits,
        transitioned.toMemoryRevision(actionName, now, "proposal ${proposal.id}").copy(
            actor = "user",
            stateRevision = state.stateRevision + 1,
            proposalId = proposal.id
        ),
        now
    )
    return state.copy(
        memories = nextMemories,
        memoryRevisions = revisions,
        memoryRevisionTrimAudits = audits
    )
}

private fun transitionMemoryLifecycleInState(
    state: HerState,
    access: HerAccessContext,
    memoryId: String,
    lifecycle: String,
    reason: String,
    now: Long
): HerState {
    val scopeId = access.scopeId ?: error("missing private scope")
    check(lifecycle in HER_MEMORY_LIFECYCLES) { "unknown lifecycle $lifecycle" }
    val old = state.memories.firstOrNull { it.id == memoryId && it.scopeId == scopeId }
        ?: error("memory not found")
    check(canTransitionMemoryLifecycle(old.lifecycle, lifecycle)) {
        "illegal lifecycle transition ${old.lifecycle} -> $lifecycle"
    }
    if (old.lifecycle == lifecycle) return state
    val updated = old.copy(
        lifecycle = lifecycle,
        lifecycleChangedAt = now,
        updatedAt = now,
        revokedAt = if (lifecycle == HER_MEMORY_LIFECYCLE_REVOKED) now else old.revokedAt,
        archivedAt = if (lifecycle == HER_MEMORY_LIFECYCLE_ARCHIVED) now else old.archivedAt,
        supersededBy = if (lifecycle == HER_MEMORY_LIFECYCLE_SUPERSEDED) old.supersededBy ?: newHerId("mem") else old.supersededBy,
        memoryVersion = old.memoryVersion + 1
    )
    val (revisions, audits) = appendMemoryRevision(
        state.memoryRevisions,
        state.memoryRevisionTrimAudits,
        updated.toMemoryRevision(
            when (lifecycle) {
                HER_MEMORY_LIFECYCLE_REVOKED -> HER_MEMORY_REVISION_ACTION_REVOKE
                HER_MEMORY_LIFECYCLE_SUPERSEDED -> HER_MEMORY_REVISION_ACTION_SUPERSEDE
                HER_MEMORY_LIFECYCLE_EXPIRED -> HER_MEMORY_REVISION_ACTION_EXPIRE
                HER_MEMORY_LIFECYCLE_ARCHIVED -> HER_MEMORY_REVISION_ACTION_ARCHIVE
                HER_MEMORY_LIFECYCLE_DISPUTED -> HER_MEMORY_REVISION_ACTION_DISPUTE
                HER_MEMORY_LIFECYCLE_ACTIVE -> HER_MEMORY_REVISION_ACTION_CONFIRM
                else -> HER_MEMORY_REVISION_ACTION_UPDATE
            },
            now, reason
        ).copy(actor = "user", stateRevision = state.stateRevision + 1),
        now
    )
    return state.copy(
        memories = state.memories.map { if (it.id == memoryId) updated else it },
        memoryRevisions = revisions,
        memoryRevisionTrimAudits = audits
    )
}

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
        PrologueHerMotivationEngine.eraseReferences(
            state = erased,
            scopeId = scopeId,
            sourceIds = sourceIds.toSet(),
            removedMemoryIds = removedMemoryIds,
            removedEventIds = relatedEventIds,
            now = now
        )
    }.let { erased -> PrologueHerCognition.eraseReferences(erased, tombstone) }
}

internal fun addMemoryEvidence(
    state: HerState,
    existing: List<HerMemoryEvidence>,
    source: HerExtractionSource,
    role: String,
    memoryIds: List<String> = emptyList(),
    eventIds: List<String> = emptyList(),
    now: Long
): List<HerMemoryEvidence> {
    val messagesById = state.messages.associateBy { it.id }
    var result = existing
    for (messageId in source.messageIds) {
        val message = messagesById[messageId] ?: continue
        val scopeId = message.scopeId.ifBlank { source.channelId }
        if (scopeId.isBlank()) continue
        val hash = memoryContentHash(message.content, scopeId, message.role)
        val existingEvidence = result.firstOrNull {
            it.sourceId == messageId && it.scopeId == scopeId && it.contentHash == hash
        }
        if (existingEvidence != null) {
            val merged = existingEvidence.copy(
                memoryIds = (existingEvidence.memoryIds + memoryIds).distinct(),
                eventIds = (existingEvidence.eventIds + eventIds).distinct()
            )
            result = result.map { if (it.id == existingEvidence.id) merged else it }
        } else {
            val scopeCount = result.count { it.scopeId == scopeId }
            if (scopeCount >= HER_MEMORY_EVIDENCE_MAX_PER_SCOPE) {
                val oldest = result.filter { it.scopeId == scopeId }.minByOrNull { it.createdAt } ?: continue
                result = result.filterNot { it.id == oldest.id }
            }
            result = result + HerMemoryEvidence(
                sourceId = messageId,
                scopeId = scopeId,
                channelId = message.channelId,
                conversationId = message.conversationId,
                role = message.role,
                occurredAt = message.createdAt,
                contentHash = hash,
                excerpt = message.content.take(HER_MEMORY_EVIDENCE_EXCERPT_MAX),
                memoryIds = memoryIds.distinct(),
                eventIds = eventIds.distinct(),
                createdAt = now
            )
        }
    }
    return result
}

internal fun HerEvent.toEventRevision(
    action: String,
    now: Long,
    reason: String = "",
    stateRevision: Long = 0L
): HerEventRevision = HerEventRevision(
    eventId = id,
    scopeId = scopeId,
    action = action,
    summary = summary,
    importance = importance,
    occurredAt = occurredAt,
    sourceMessageIds = sourceMessageIds,
    sources = sources,
    provenanceStatus = provenanceStatus,
    userConfirmed = userConfirmed,
    sourceNature = sourceNature,
    lifecycle = lifecycle,
    revokedAt = revokedAt,
    reason = reason,
    createdAt = now
)

internal fun canTransitionMemoryLifecycle(from: String, to: String): Boolean {
    if (from == to) return true
    return when (from) {
        HER_MEMORY_LIFECYCLE_CANDIDATE -> to in setOf(
            HER_MEMORY_LIFECYCLE_ACTIVE, HER_MEMORY_LIFECYCLE_REVOKED,
            HER_MEMORY_LIFECYCLE_ARCHIVED, HER_MEMORY_LIFECYCLE_EXPIRED
        )
        HER_MEMORY_LIFECYCLE_ACTIVE -> to in setOf(
            HER_MEMORY_LIFECYCLE_DISPUTED, HER_MEMORY_LIFECYCLE_SUPERSEDED,
            HER_MEMORY_LIFECYCLE_REVOKED, HER_MEMORY_LIFECYCLE_EXPIRED,
            HER_MEMORY_LIFECYCLE_ARCHIVED
        )
        HER_MEMORY_LIFECYCLE_DISPUTED -> to in setOf(
            HER_MEMORY_LIFECYCLE_ACTIVE, HER_MEMORY_LIFECYCLE_SUPERSEDED,
            HER_MEMORY_LIFECYCLE_REVOKED, HER_MEMORY_LIFECYCLE_EXPIRED,
            HER_MEMORY_LIFECYCLE_ARCHIVED
        )
        HER_MEMORY_LIFECYCLE_SUPERSEDED -> to in setOf(
            HER_MEMORY_LIFECYCLE_ARCHIVED, HER_MEMORY_LIFECYCLE_REVOKED
        )
        HER_MEMORY_LIFECYCLE_REVOKED -> to == HER_MEMORY_LIFECYCLE_ARCHIVED
        HER_MEMORY_LIFECYCLE_EXPIRED -> to in setOf(
            HER_MEMORY_LIFECYCLE_ARCHIVED, HER_MEMORY_LIFECYCLE_REVOKED
        )
        HER_MEMORY_LIFECYCLE_ARCHIVED -> false
        else -> false
    }
}

/**
 * True only for a memory automatically activated from a verified explicit user
 * statement. `userConfirmed` stays false for this case so the system never
 * fabricates a user's manual confirmation record.
 */
internal fun HerMemory.isAutoConfirmedReliable(now: Long = System.currentTimeMillis()): Boolean =
    userConfirmed == false &&
        lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE &&
        sourceNature == HER_MEMORY_SOURCE_USER_STATEMENT &&
        sourceMessageIds.isNotEmpty() &&
        provenanceStatus in setOf(
            HER_PROVENANCE_APPROXIMATE, HER_PROVENANCE_VERIFIED, HER_PROVENANCE_UNAVAILABLE
        ) &&
        revokedAt == null &&
        supersededBy.isNullOrBlank() &&
        (validUntil == null || validUntil!! > now)

/** Effective confirmation shown to the user; never changes the stored manual flag. */
internal fun HerMemory.isEffectivelyConfirmed(now: Long = System.currentTimeMillis()): Boolean =
    userConfirmed || isAutoConfirmedReliable(now)

internal fun HerMemory.confirmationSourceLabel(now: Long = System.currentTimeMillis()): String = when {
    userConfirmed -> "用户确认"
    isAutoConfirmedReliable(now) -> "自动确认（可靠用户陈述）"
    else -> "待确认"
}

internal fun HerEvent.isAutoConfirmedReliable(now: Long = System.currentTimeMillis()): Boolean =
    userConfirmed == false &&
        lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE &&
        sourceNature == HER_MEMORY_SOURCE_USER_STATEMENT &&
        sourceMessageIds.isNotEmpty() &&
        provenanceStatus in setOf(
            HER_PROVENANCE_APPROXIMATE, HER_PROVENANCE_VERIFIED, HER_PROVENANCE_UNAVAILABLE
        ) &&
        revokedAt == null &&
        supersededBy.isNullOrBlank()

internal fun HerEvent.isEffectivelyConfirmed(now: Long = System.currentTimeMillis()): Boolean =
    userConfirmed || isAutoConfirmedReliable(now)

internal fun HerMemory.isRetrievableMemory(now: Long = System.currentTimeMillis()): Boolean =
    lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE &&
        revokedAt == null &&
        supersededBy.isNullOrBlank() &&
        (validUntil == null || validUntil!! > now)

internal fun HerEvent.isRetrievableEvent(now: Long = System.currentTimeMillis()): Boolean =
    lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE &&
        revokedAt == null &&
        supersededBy.isNullOrBlank()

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

private fun HerBehaviorState.withoutRevisions(): HerBehaviorState = copy(
    roleGlobalOutreachBudget = roleGlobalOutreachBudget.copy(revision = 0L),
    scopes = scopes.mapValues { (_, scope) ->
        scope.copy(
            revision = 0L,
            scheduler = scope.scheduler.copy(
                revision = 0L,
                localNotificationBudget = scope.scheduler.localNotificationBudget.copy(revision = 0L),
                qqPrivateBudget = scope.scheduler.qqPrivateBudget.copy(revision = 0L)
            )
        )
    },
    intents = intents.mapValues { (_, action) -> action.copy(revision = 0L) },
    scheduler = scheduler.copy(revision = 0L)
)

private fun validateScopeWrite(
    current: HerState,
    transformed: HerState,
    authorizedScopeId: String,
    channelType: String,
    governance: Boolean,
    allowQqReliability: Boolean
): String? {
    if (transformed.memoryProposals != current.memoryProposals ||
        transformed.memoryEvidences != current.memoryEvidences ||
        transformed.eventRevisions != current.eventRevisions ||
        transformed.memoryErasureTombstones != current.memoryErasureTombstones ||
        transformed.memoryRevisionTrimAudits != current.memoryRevisionTrimAudits ||
        transformed.sampleEvidence != current.sampleEvidence ||
        transformed.qqInbox != current.qqInbox ||
        transformed.qqOutbox != current.qqOutbox ||
        transformed.qqGatewaySession != current.qqGatewaySession
    ) {
        if (!governance) return "governance/reliability fields require a controlled Coordinator API"
    }
    if (governance) {
        if (transformed.sampleEvidence != current.sampleEvidence) return "sampleEvidence is management-only"
        if (!allowQqReliability &&
            (transformed.qqInbox != current.qqInbox || transformed.qqOutbox != current.qqOutbox ||
                transformed.qqGatewaySession != current.qqGatewaySession)
        ) return "QQ reliability fields are management-only"
    } else {
        if (transformed.memoryProposals != current.memoryProposals) return "memory proposals are governance-only"
        if (transformed.memoryEvidences != current.memoryEvidences) return "memory evidence is governance-only"
        if (transformed.eventRevisions != current.eventRevisions) return "event revisions are governance-only"
    }
    // Delivery status/external IDs/action linkage are trusted receipt state and may only
    // be changed by dedicated Coordinator completion/erasure paths, never by generic
    // non-governance scoped writes. Controlled governance paths are internal-only.
    if (!governance) {
        val oldMessagesById = current.messages.associateBy { it.id }
        for (message in transformed.messages) {
            val old = oldMessagesById[message.id] ?: continue
            if (message.deliveryStatus != old.deliveryStatus ||
                message.externalMessageId != old.externalMessageId ||
                message.sourceActionIntentId != old.sourceActionIntentId ||
                message.outboxId != old.outboxId ||
                message.deliveryDetailCode != old.deliveryDetailCode ||
                message.provenanceStatus != old.provenanceStatus
            ) {
                return "message delivery state requires a controlled Coordinator API"
            }
        }
    }
    if (!governance && transformed.behavior.withoutRevisions() != current.behavior.withoutRevisions()) {
        return "behavior state requires a controlled Coordinator API"
    }
    if (!governance && transformed.motivation != current.motivation) return "motivation state requires a controlled Coordinator API"
    if (!governance && transformed.characterBody != current.characterBody) return "character body state requires a controlled Coordinator API"
    if (transformed.identity != current.identity) return "identity/binding/epoch fields are management-only"
    if (transformed.groupDynamicStates != current.groupDynamicStates) {
        if (transformed.resolvedScope(authorizedScopeId)?.type != HER_SCOPE_TYPE_GROUP) {
            return "group dynamic state requires a group scope"
        }
        val before = current.groupDynamicStates.orEmpty()
        val after = transformed.groupDynamicStates.orEmpty()
        val changedKeys = (before.keys + after.keys).filter { before[it] != after[it] }
        if (changedKeys.any { it != authorizedScopeId }) {
            return "group dynamic state must stay in the authorized group scope"
        }
    }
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
    if (transformed.cognition != current.cognition) {
        if (transformed.cognition.global != current.cognition.global) {
            return "cognition global baseline is role-level only"
        }
        val scopeKeys = (transformed.cognition.scopes.keys + current.cognition.scopes.keys).distinct()
        for (key in scopeKeys) {
            if (transformed.cognition.scopes[key] != current.cognition.scopes[key] && key != authorizedScopeId) {
                return "cognition state can only change for the authorized scope"
            }
        }
    }
    val errors = listOf(
        validateScopedList("messages", current.messages, transformed.messages, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memories", current.memories, transformed.memories, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("events", current.events, transformed.events, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memoryProposals", current.memoryProposals, transformed.memoryProposals, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memoryEvidences", current.memoryEvidences, transformed.memoryEvidences, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("eventRevisions", current.eventRevisions, transformed.eventRevisions, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("diaries", current.diaries, transformed.diaries, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("reflections", current.reflections, transformed.reflections, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("selfVersions", current.selfVersions, transformed.selfVersions, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memoryRevisions", current.memoryRevisions, transformed.memoryRevisions, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memoryExtractionCursors", current.memoryExtractionCursors, transformed.memoryExtractionCursors, { it.scopeId }, { it.scopeId }, authorizedScopeId),
        validateScopedList("dialogueSamples", current.dialogueSamples, transformed.dialogueSamples, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("evaluationSamples", current.evaluationSamples, transformed.evaluationSamples, { it.id }, { it.scopeId }, authorizedScopeId)
    )
    errors.firstOrNull { it != null }?.let { return it }
    return validateChangedRecordScopes(current, transformed, authorizedScopeId)
}

/**
 * Strengthens validateScopedList with record-type/Scope semantics. Only records
 * added or changed in this transaction are checked, so untouched legacy records
 * remain preserved and isolated by the read boundary.
 */
private fun validateChangedRecordScopes(
    current: HerState,
    transformed: HerState,
    authorizedScopeId: String
): String? {
    val scope = transformed.resolvedScope(authorizedScopeId)
        ?: return "authorized scope identity is unresolved"
    if (scope.type != HER_SCOPE_TYPE_PRIVATE && scope.type != HER_SCOPE_TYPE_GROUP &&
        scope.type != HER_SCOPE_TYPE_CHARACTER
    ) return "unknown scope type"
    val oldMessages = current.messages.associateBy { it.id }
    val changedMessages = transformed.messages.filter { oldMessages[it.id] != it }
    val newMessages = changedMessages.filter { it.id !in oldMessages }
    val reownedMessages = changedMessages.filter { message ->
        val old = oldMessages[message.id] ?: return@filter false
        old.scopeId != message.scopeId || old.channelId != message.channelId ||
            old.conversationId != message.conversationId
    }
    if ((newMessages + reownedMessages).isNotEmpty() &&
        (newMessages + reownedMessages).any {
            it.channelId.isBlank() || !transformed.scopeMatchesChannel(
                it.scopeId, it.channelId, requireActiveBinding = true
            )
        }
    ) return "message must belong to an active channel binding in the authorized scope"
    val oldDiaries = current.diaries.associateBy { it.id }
    if (transformed.diaries.any { oldDiaries[it.id] != it } &&
        scope.type != HER_SCOPE_TYPE_PRIVATE
    ) return "diaries require a private scope"
    val oldReflections = current.reflections.associateBy { it.id }
    if (transformed.reflections.any { oldReflections[it.id] != it } &&
        scope.type != HER_SCOPE_TYPE_PRIVATE
    ) return "reflections require a private scope"
    val oldSelf = current.selfVersions.associateBy { it.id }
    if (transformed.selfVersions.any { oldSelf[it.id] != it } &&
        scope.type != HER_SCOPE_TYPE_PRIVATE
    ) return "self versions require a private scope"
    val oldCursors = current.memoryExtractionCursors.associateBy { it.scopeId }
    if (transformed.memoryExtractionCursors.any { oldCursors[it.scopeId] != it } &&
        scope.type != HER_SCOPE_TYPE_PRIVATE && scope.type != HER_SCOPE_TYPE_GROUP
    ) return "memory extraction cursors require a private or group scope"
    val oldMemories = current.memories.associateBy { it.id }
    if (transformed.memories.any { oldMemories[it.id] != it } &&
        scope.type == HER_SCOPE_TYPE_CHARACTER
    ) return "memory cannot be created in character scope"
    val oldEvents = current.events.associateBy { it.id }
    if (transformed.events.any { oldEvents[it.id] != it } &&
        scope.type == HER_SCOPE_TYPE_CHARACTER
    ) return "event cannot be created in character scope"
    return null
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

    override suspend fun purgeBackups(): Result<Unit> =
        PrologueHerStore.purgeBackups(context)

    override suspend fun eraseDerived(
        tombstone: HerMemoryErasureTombstone,
        committedState: HerState
    ): Result<Unit> = PrologueHerMemoryErasure.cleanup(context, tombstone, committedState)

    private fun fenceFile() = java.io.File(context.filesDir, "her_restore_fence.json")

    override suspend fun writeRestoreFence(marker: HerRestoreFenceMarker): Result<Unit> =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val gson = com.google.gson.Gson()
                val dir = context.filesDir
                val tmp = java.io.File(dir, "her_restore_fence.json.tmp")
                val target = fenceFile()
                java.io.FileOutputStream(tmp).use { out ->
                    out.write(gson.toJson(marker).toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        }

    override suspend fun readRestoreFence(): Result<HerRestoreFenceMarker?> =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val file = fenceFile()
                if (!file.isFile) null
                else com.google.gson.Gson().fromJson(
                    file.readText(Charsets.UTF_8), HerRestoreFenceMarker::class.java
                )
            }
        }

    override suspend fun clearRestoreFence(): Result<Unit> =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val file = fenceFile()
                if (file.exists() && !file.delete()) error("restore fence marker delete failed")
            }
        }
}

internal object PrologueHerRuntime {
    @Volatile private var coordinator: PrologueHerStateCoordinator? = null
    @Volatile private var memoryManager: PrologueHerMemoryManager? = null
    @Volatile private var taskStore: PrologueHerMemoryTaskStore? = null
    @Volatile private var graphStore: PrologueHerMemoryGraphStore? = null
    @Volatile private var modelGateway: PrologueHerModelGateway? = null

    fun coordinator(context: Context): PrologueHerStateCoordinator {
        coordinator?.let { return it }
        val appContext = context.applicationContext ?: context
        return synchronized(this) {
            coordinator ?: run {
                runCatching {
                    val dir = java.io.File(appContext.filesDir, "her")
                    if (dir.exists() || dir.mkdirs()) {
                        System.setProperty(
                            "moe.ouom.neriplayer.receipt.host.journal.path",
                            java.io.File(dir, "host_journal.bin").absolutePath
                        )
                    }
                }
                PrologueHerStateCoordinator(
                    PrologueHerStoreStateStorage(appContext)
                ).also { coordinator = it }
            }
        }
    }

    fun modelGateway(): PrologueHerModelGateway =
        modelGateway ?: synchronized(this) {
            modelGateway ?: PrologueHerModelGateway().also { modelGateway = it }
        }

    fun memoryTaskStore(context: Context): PrologueHerMemoryTaskStore {
        taskStore?.let { return it }
        val appContext = context.applicationContext ?: context
        return synchronized(this) {
            taskStore ?: PrologueHerMemoryTaskStore(
                PrologueHerFileTaskStorage(PrologueHerMemoryWorkFiles.file(appContext))
            ).also { taskStore = it }
        }
    }

    fun memoryGraphStore(context: Context): PrologueHerMemoryGraphStore {
        graphStore?.let { return it }
        val appContext = context.applicationContext ?: context
        return synchronized(this) {
            graphStore ?: PrologueHerMemoryGraphStore(
                PrologueHerGraphFileStorage(
                    java.io.File(java.io.File(appContext.filesDir, "her"), "graph.enc")
                )
            ).also { graphStore = it }
        }
    }

    fun memoryManager(context: Context): PrologueHerMemoryManager {
        memoryManager?.let { return it }
        val sharedCoordinator = coordinator(context)
        return synchronized(this) {
            memoryManager ?: PrologueHerMemoryManager(
                coordinator = sharedCoordinator,
                taskStore = memoryTaskStore(context),
                modelGateway = modelGateway()
            ).also { memoryManager = it }
        }
    }
}


internal data class HerOwnerUnknownAuthorization(
    val nonce: String,
    val ownerKey: String,
    val characterInstanceId: String,
    val userId: String?,
    val scopeId: String,
    val actionIntentId: String,
    val operation: String,
    val reason: String,
    val expiresAt: Long,
    val epoch: Long,
    val stateRevision: Long,
    val actionRevision: Long
)

internal sealed interface HerOwnerUnknownIssueResult {
    data class Issued(val authorization: HerOwnerUnknownAuthorization) : HerOwnerUnknownIssueResult
    data class Rejected(val result: HerStateCommitResult) : HerOwnerUnknownIssueResult
}
