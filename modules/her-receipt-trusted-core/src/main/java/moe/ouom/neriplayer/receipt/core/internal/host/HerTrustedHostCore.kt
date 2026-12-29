package moe.ouom.neriplayer.receipt.core.internal.host

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOperation
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOutcome
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceTargetKind

internal enum class HerHostTicketState {
    PENDING, IN_FLIGHT, OBSERVATION_READY, COMPLETING, COMPLETED,
    REVOKED, EXPIRED, FAILED, RECOVERY_REQUIRED
}

internal fun HerHostTicketState.isTerminal(): Boolean = this in setOf(
    HerHostTicketState.COMPLETED, HerHostTicketState.REVOKED,
    HerHostTicketState.EXPIRED, HerHostTicketState.FAILED
)

internal data class HerHostDispatchBinding(
    val dispatchAttemptId: String,
    val operation: HerEvidenceOperation,
    val actionIntentId: String,
    val outboxId: String?,
    val localMessageId: String?,
    val targetKind: HerEvidenceTargetKind,
    val targetId: String,
    val bindingId: String?,
    val scopeId: String,
    val authorizedRevision: Long,
    val requestFingerprint: ByteArray
)

internal class HerHostTicket internal constructor(
    val ticketId: String,
    val binding: HerHostDispatchBinding,
    val issuedAt: Long,
    val pendingExpiresAt: Long
)

internal class HerExecutionCapability internal constructor(
    val capabilityId: String,
    val ticketId: String,
    val executionId: String,
    val dispatchAttemptId: String,
    val operation: HerEvidenceOperation,
    val targetId: String,
    val bindingId: String?,
    val scopeId: String,
    val outboxId: String?,
    val localMessageId: String?,
    val requestFingerprint: ByteArray,
    val createdAt: Long,
    val expiresAt: Long
)

internal data class HerTransportObservationV2(
    val observationId: String,
    val operation: HerEvidenceOperation,
    val dispatchAttemptId: String,
    val requestFingerprint: ByteArray,
    val observedAt: Long,
    val outcome: HerEvidenceOutcome,
    val platformResponse: Boolean,
    val resultCode: Int?,
    val externalPlatformMessageId: String?,
    val resultDigest: ByteArray,
    val responseClass: Int,
    val tokenRefreshCount: Int,
    val requestAttemptCount: Int
)

internal data class HerObservationJournalRecord(
    val ticketIdHash: String,
    val dispatchAttemptId: String,
    val observationDigest: String,
    val observedAt: Long,
    val outcome: HerEvidenceOutcome,
    val recordedAt: Long,
    val sequence: Long = 0L
)

internal data class HerRecoveryLedgerRecord(
    val ticketIdHash: String,
    val dispatchAttemptId: String,
    val reason: String,
    val observationDigest: String?,
    val recordedAt: Long,
    val sequence: Long = 0L
)

internal data class HerHostLifecycleRecord(
    val event: String,
    val ticketIdHash: String,
    val dispatchAttemptId: String,
    val bindingFingerprint: String,
    val reason: String = "",
    val recordedAt: Long,
    val actionIntentId: String = "",
    val outboxId: String = "",
    val targetId: String = "",
    val scopeId: String = "",
    val dispatchRevision: Long = 0L,
    val sequence: Long = 0L
)

internal data class HerHostJournalReplay(
    val observations: List<HerObservationJournalRecord> = emptyList(),
    val recoveries: List<HerRecoveryLedgerRecord> = emptyList(),
    val lifecycles: List<HerHostLifecycleRecord> = emptyList()
)

internal interface HerHostJournal {
    suspend fun appendObservation(record: HerObservationJournalRecord): Result<Unit>
    suspend fun appendRecovery(record: HerRecoveryLedgerRecord): Result<Unit>
    suspend fun appendLifecycle(record: HerHostLifecycleRecord): Result<Unit> = Result.success(Unit)
    suspend fun readReplay(): Result<HerHostJournalReplay> = Result.success(HerHostJournalReplay())
}

internal class HerInMemoryHostJournal : HerHostJournal {
    val observations = mutableListOf<HerObservationJournalRecord>()
    val recoveries = mutableListOf<HerRecoveryLedgerRecord>()
    val lifecycles = mutableListOf<HerHostLifecycleRecord>()
    var failNextObservation: Boolean = false
    var failNextRecovery: Boolean = false
    var failNextLifecycle: Boolean = false
    var appendDelayMs: Long = 0L
    private var nextSequence: Long = 0L

    override suspend fun appendObservation(record: HerObservationJournalRecord): Result<Unit> {
        if (appendDelayMs > 0) kotlinx.coroutines.delay(appendDelayMs)
        if (failNextObservation) {
            failNextObservation = false
            return Result.failure(IllegalStateException("journal_fsync_failed"))
        }
        observations += record.copy(sequence = ++nextSequence)
        return Result.success(Unit)
    }

    override suspend fun appendRecovery(record: HerRecoveryLedgerRecord): Result<Unit> {
        if (appendDelayMs > 0) kotlinx.coroutines.delay(appendDelayMs)
        if (failNextRecovery) {
            failNextRecovery = false
            return Result.failure(IllegalStateException("recovery_ledger_failed"))
        }
        recoveries += record.copy(sequence = ++nextSequence)
        return Result.success(Unit)
    }

    override suspend fun appendLifecycle(record: HerHostLifecycleRecord): Result<Unit> {
        if (failNextLifecycle) {
            failNextLifecycle = false
            return Result.failure(IllegalStateException("lifecycle_journal_failed"))
        }
        lifecycles += record.copy(sequence = ++nextSequence)
        return Result.success(Unit)
    }

    override suspend fun readReplay(): Result<HerHostJournalReplay> =
        Result.success(HerHostJournalReplay(observations.toList(), recoveries.toList(), lifecycles.toList()))
}

internal class HerHostLease internal constructor(
    val ticketId: String,
    val dispatchAttemptId: String,
    val leaseId: String,
    val settlementTxId: String,
    val leaseCreatedAt: Long,
    val leaseExpiresAt: Long,
    val ticketDeadlineAt: Long
)

internal sealed interface HerHostIssueResult {
    data class Issued(val ticket: HerHostTicket) : HerHostIssueResult
    data class Rejected(val reason: String) : HerHostIssueResult
}

internal sealed interface HerHostRedeemResult {
    data class Redeemed(val capability: HerExecutionCapability) : HerHostRedeemResult
    data class Rejected(val reason: String) : HerHostRedeemResult
}

internal sealed interface HerHostAttachResult {
    data object Attached : HerHostAttachResult
    data object Idempotent : HerHostAttachResult
    data class JournalFailed(val reason: String) : HerHostAttachResult
    data class ConflictRecovery(val ledgerPersisted: Boolean) : HerHostAttachResult
    data class Rejected(val reason: String) : HerHostAttachResult
}

internal sealed interface HerHostBeginResult {
    data class LeaseCreated(val lease: HerHostLease) : HerHostBeginResult
    data class Rejected(val reason: String) : HerHostBeginResult
}

internal sealed interface HerHostSettlementResult {
    data object Completed : HerHostSettlementResult
    data object RecoveryRequired : HerHostSettlementResult
    data class LedgerFailed(val reason: String) : HerHostSettlementResult
    data class Rejected(val reason: String) : HerHostSettlementResult
}

internal sealed interface HerHostCleanupResult {
    data class Summary(
        val expiredPending: Int,
        val recoveredInactive: Int,
        val archived: Int,
        val activeRemaining: Int
    ) : HerHostCleanupResult
}

/**
 * Authoritative in-module Host core. Every state transition is serialized by one
 * registry lock; journal fsync happens before IN_FLIGHT -> OBSERVATION_READY.
 * Capability objects are unforgeable in the runtime map: a same-package DTO can
 * never authorize attach just because it has the right fields.
 */
internal class HerHostTicketRegistry(
    private val journal: HerHostJournal,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom(),
    private val maxActive: Int = 64,
    private val pendingTtlMs: Long = 30_000L,
    private val activeDeadlineMs: Long = 120_000L,
    private val leaseTtlMs: Long = 30_000L,
    private val archiveLimit: Int = 128
) {
    private val lock = Mutex()
    private val records = LinkedHashMap<String, Record>()
    private val archived = ArrayDeque<Record>()
    private val activeCapabilities = HashMap<String, String>()

    private data class Record(
        val ticket: HerHostTicket,
        var state: HerHostTicketState,
        val createdAt: Long,
        var redeemAt: Long? = null,
        var transportStartedAt: Long? = null,
        var transportActive: Boolean = false,
        var capability: HerExecutionCapability? = null,
        var observation: HerTransportObservationV2? = null,
        var observationDigest: String? = null,
        var lease: HerHostLease? = null,
        var terminalAt: Long? = null,
        var recoveryReason: String = "",
        var stateRevision: Long = 0L
    )

    suspend fun issue(binding: HerHostDispatchBinding): HerHostIssueResult = lock.withLock {
        val now = clock()
        if (activeCountLocked() >= maxActive) return@withLock HerHostIssueResult.Rejected("capacity_full")
        if (binding.dispatchAttemptId.isBlank() || binding.targetId.isBlank() || binding.scopeId.isBlank()) {
            return@withLock HerHostIssueResult.Rejected("invalid_binding")
        }
        val ticket = HerHostTicket(
            ticketId = randomToken(), binding = binding.copy(
                requestFingerprint = binding.requestFingerprint.copyOf()
            ), issuedAt = now, pendingExpiresAt = now + pendingTtlMs
        )
        val lifecycle = lifecycleRecord(ticket, "ISSUED", now)
        if (journal.appendLifecycle(lifecycle).isFailure) {
            return@withLock HerHostIssueResult.Rejected("journal_failed")
        }
        records[ticket.ticketId] = Record(ticket, HerHostTicketState.PENDING, createdAt = now)
        HerHostIssueResult.Issued(ticket)
    }

    suspend fun redeem(ticketId: String): HerHostRedeemResult = lock.withLock {
        val now = clock()
        val rec = records[ticketId] ?: return@withLock HerHostRedeemResult.Rejected("unknown_ticket")
        if (rec.state != HerHostTicketState.PENDING) return@withLock HerHostRedeemResult.Rejected("not_pending")
        if (now > rec.ticket.pendingExpiresAt) {
            transitionLocked(rec, HerHostTicketState.EXPIRED, now)
            return@withLock HerHostRedeemResult.Rejected("ticket_expired")
        }
        val cap = HerExecutionCapability(
            capabilityId = randomToken(), ticketId = ticketId,
            executionId = randomToken(), dispatchAttemptId = rec.ticket.binding.dispatchAttemptId,
            operation = rec.ticket.binding.operation, targetId = rec.ticket.binding.targetId,
            bindingId = rec.ticket.binding.bindingId, scopeId = rec.ticket.binding.scopeId,
            outboxId = rec.ticket.binding.outboxId, localMessageId = rec.ticket.binding.localMessageId,
            requestFingerprint = rec.ticket.binding.requestFingerprint.copyOf(),
            createdAt = now, expiresAt = now + activeDeadlineMs
        )
        if (journal.appendLifecycle(lifecycleRecord(rec.ticket, "REDEEMED", now)).isFailure) {
            return@withLock HerHostRedeemResult.Rejected("journal_failed")
        }
        rec.redeemAt = now
        rec.transportStartedAt = now
        rec.transportActive = true
        rec.capability = cap
        activeCapabilities[cap.capabilityId] = ticketId
        transitionLocked(rec, HerHostTicketState.IN_FLIGHT, now)
        HerHostRedeemResult.Redeemed(cap)
    }

    suspend fun attachObservation(
        capability: HerExecutionCapability,
        observation: HerTransportObservationV2
    ): HerHostAttachResult = lock.withLock {
        val now = clock()
        val ticketId = activeCapabilities[capability.capabilityId]
            ?: return@withLock HerHostAttachResult.Rejected("inactive_or_forged_capability")
        val rec = records[ticketId] ?: return@withLock HerHostAttachResult.Rejected("unknown_ticket")
        if (rec.capability?.capabilityId != capability.capabilityId ||
            rec.capability?.executionId != capability.executionId) {
            return@withLock HerHostAttachResult.Rejected("capability_mismatch")
        }
        val binding = rec.ticket.binding
        if (capability.ticketId != ticketId ||
            capability.dispatchAttemptId != binding.dispatchAttemptId ||
            observation.dispatchAttemptId != binding.dispatchAttemptId ||
            observation.operation != binding.operation ||
            capability.operation != binding.operation ||
            capability.targetId != binding.targetId ||
            capability.bindingId != binding.bindingId ||
            capability.scopeId != binding.scopeId ||
            capability.outboxId != binding.outboxId ||
            capability.localMessageId != binding.localMessageId ||
            !capability.requestFingerprint.contentEquals(binding.requestFingerprint) ||
            !observation.requestFingerprint.contentEquals(binding.requestFingerprint)) {
            return@withLock HerHostAttachResult.Rejected("binding_mismatch")
        }
        if (now > capability.expiresAt) {
            return@withLock HerHostAttachResult.Rejected("capability_expired")
        }
        val digest = observationDigest(observation)
        val existingDigest = rec.observationDigest
        if (rec.state in setOf(HerHostTicketState.OBSERVATION_READY, HerHostTicketState.COMPLETING, HerHostTicketState.COMPLETED)) {
            if (existingDigest == digest) return@withLock HerHostAttachResult.Idempotent
            // Conflicting result after a durable Observation: append recovery ledger before ending transportActive.
            val persisted = journal.appendRecovery(
                recoveryRecord(rec, "observation_digest_conflict", digest, now)
            ).isSuccess
            if (persisted) {
                rec.recoveryReason = "observation_digest_conflict"
                rec.transportActive = false
                transitionLocked(rec, HerHostTicketState.RECOVERY_REQUIRED, now)
            }
            return@withLock HerHostAttachResult.ConflictRecovery(persisted)
        }
        if (rec.state != HerHostTicketState.IN_FLIGHT || !rec.transportActive) {
            return@withLock HerHostAttachResult.Rejected("ticket_not_in_flight")
        }
        if (now > rec.ticket.pendingExpiresAt && !rec.transportActive) {
            return@withLock HerHostAttachResult.Rejected("deadline")
        }
        val started = rec.transportStartedAt ?: rec.redeemAt ?: now
        if (observation.observedAt !in (started - 30_000L)..(started + 100_000L)) {
            return@withLock HerHostAttachResult.Rejected("observation_time_outside_transport")
        }
        val journaled = journal.appendObservation(
            HerObservationJournalRecord(
                ticketIdHash = sha256Hex("her:ticket-v2\u0000" + rec.ticket.ticketId),
                dispatchAttemptId = binding.dispatchAttemptId,
                observationDigest = digest,
                observedAt = observation.observedAt,
                outcome = observation.outcome,
                recordedAt = now
            )
        ).isSuccess
        if (!journaled) {
            // No State change, keep transportActive; Host must not retry/refund/claim saved.
            return@withLock HerHostAttachResult.JournalFailed("observation_journal_fsync_failed")
        }
        // Journal is durable before the in-memory/state transition.
        rec.observation = observation
        rec.observationDigest = digest
        rec.transportActive = false
        transitionLocked(rec, HerHostTicketState.OBSERVATION_READY, now)
        // Explicit lifecycle marker for startup replay; the observation record is
        // already durable, so a failed audit append does not undo the observation.
        journal.appendLifecycle(lifecycleRecord(rec.ticket, "OBSERVATION_READY", now))
        HerHostAttachResult.Attached
    }

    /** Only ticketId is accepted; Lease/Tx are generated internally under the registry lock. */
    suspend fun beginCompleting(ticketId: String): HerHostBeginResult = lock.withLock {
        val now = clock()
        val rec = records[ticketId] ?: return@withLock HerHostBeginResult.Rejected("unknown_ticket")
        if (rec.state != HerHostTicketState.OBSERVATION_READY) {
            return@withLock HerHostBeginResult.Rejected("not_observation_ready")
        }
        val deadline = maxOf(rec.redeemAt ?: now, rec.transportStartedAt ?: now) + activeDeadlineMs
        val lease = HerHostLease(
            ticketId = ticketId, dispatchAttemptId = rec.ticket.binding.dispatchAttemptId,
            leaseId = randomToken(), settlementTxId = randomToken(),
            leaseCreatedAt = now, leaseExpiresAt = now + leaseTtlMs, ticketDeadlineAt = deadline
        )
        rec.lease = lease
        transitionLocked(rec, HerHostTicketState.COMPLETING, now)
        HerHostBeginResult.LeaseCreated(lease)
    }

    /** Coordinator result application; NeverCommitted/Indeterminate cannot claim unsent after START_MARKER. */
    suspend fun applyCoordinatorResult(
        lease: HerHostLease,
        committed: Boolean,
        now: Long = clock()
    ): HerHostSettlementResult = lock.withLock {
        val rec = records[lease.ticketId] ?: return@withLock HerHostSettlementResult.Rejected("unknown_ticket")
        if (rec.state != HerHostTicketState.COMPLETING ||
            rec.lease?.leaseId != lease.leaseId ||
            rec.lease?.settlementTxId != lease.settlementTxId ||
            rec.lease?.dispatchAttemptId != lease.dispatchAttemptId) {
            return@withLock HerHostSettlementResult.Rejected("lease_or_tx_mismatch")
        }
        if (now > lease.leaseExpiresAt) {
            // Expiry only triggers reconciliation; it never grants a second completion lease.
            return@withLock HerHostSettlementResult.Rejected("lease_expired_reconcile_only")
        }
        if (committed) {
            if (journal.appendLifecycle(lifecycleRecord(rec.ticket, "SETTLED", now, "coordinator_committed")).isFailure) {
                return@withLock HerHostSettlementResult.LedgerFailed("settlement_journal_fsync_failed")
            }
            transitionLocked(rec, HerHostTicketState.COMPLETED, now)
            return@withLock HerHostSettlementResult.Completed
        }
        val persisted = journal.appendRecovery(
            recoveryRecord(rec, "coordinator_not_committed_after_start", rec.observationDigest, now)
        ).isSuccess
        if (!persisted) return@withLock HerHostSettlementResult.LedgerFailed("recovery_ledger_fsync_failed")
        rec.recoveryReason = "coordinator_not_committed_after_start"
        transitionLocked(rec, HerHostTicketState.RECOVERY_REQUIRED, now)
        HerHostSettlementResult.RecoveryRequired
    }

    suspend fun revokePending(ticketId: String, reason: String): Boolean = lock.withLock {
        val now = clock()
        val rec = records[ticketId] ?: return@withLock false
        if (rec.state != HerHostTicketState.PENDING) return@withLock false
        rec.recoveryReason = reason
        transitionLocked(rec, HerHostTicketState.REVOKED, now)
        true
    }

    /**
     * Cleanup never deletes active IN_FLIGHT, OBSERVATION_READY, COMPLETING or RECOVERY_REQUIRED.
     * Terminal records are archived in bounded history and cannot be reactivated.
     */
    suspend fun cleanupExpired(): HerHostCleanupResult = lock.withLock {
        val now = clock()
        var expired = 0
        var recovered = 0
        for (rec in records.values.toList()) {
            when (rec.state) {
                HerHostTicketState.PENDING -> if (now > rec.ticket.pendingExpiresAt) {
                    transitionLocked(rec, HerHostTicketState.EXPIRED, now); expired++
                }
                HerHostTicketState.IN_FLIGHT -> if (!rec.transportActive) {
                    val started = rec.transportStartedAt ?: rec.redeemAt ?: now
                    if (now > started + activeDeadlineMs) {
                        val ok = journal.appendRecovery(
                            recoveryRecord(rec, "in_flight_deadline_without_observation", null, now)
                        ).isSuccess
                        if (ok) {
                            rec.recoveryReason = "in_flight_deadline_without_observation"
                            transitionLocked(rec, HerHostTicketState.RECOVERY_REQUIRED, now); recovered++
                        }
                    }
                }
                else -> Unit // active transport/OBSERVATION_READY/COMPLETING/recovery/terminal are never auto-cleaned
            }
        }
        var archivedCount = 0
        val terminal = records.values.filter { it.state.isTerminal() }.sortedBy { it.terminalAt ?: it.createdAt }
        for (rec in terminal) {
            records.remove(rec.ticket.ticketId)
            archived.addLast(rec)
            archivedCount++
        }
        while (archived.size > archiveLimit) archived.removeFirst()
        HerHostCleanupResult.Summary(expired, recovered, archivedCount, activeCountLocked())
    }

    suspend fun stateOf(ticketId: String): HerHostTicketState? = lock.withLock { records[ticketId]?.state }
    suspend fun observationOf(ticketId: String): HerTransportObservationV2? = lock.withLock { records[ticketId]?.observation }
    suspend fun activeCount(): Int = lock.withLock { activeCountLocked() }
    suspend fun archivedCount(): Int = lock.withLock { archived.size }
    suspend fun activeTicketIds(): List<String> = lock.withLock { records.values.filter { !it.state.isTerminal() }.map { it.ticket.ticketId } }

    private fun activeCountLocked(): Int = records.values.count { !it.state.isTerminal() }

    private fun transitionLocked(rec: Record, next: HerHostTicketState, now: Long) {
        rec.state = next
        rec.stateRevision++
        if (next.isTerminal()) rec.terminalAt = now
        if (next == HerHostTicketState.COMPLETED || next == HerHostTicketState.REVOKED ||
            next == HerHostTicketState.EXPIRED || next == HerHostTicketState.FAILED) {
            rec.transportActive = false
            rec.capability?.let { activeCapabilities.remove(it.capabilityId) }
        }
    }

    private fun lifecycleRecord(
        ticket: HerHostTicket,
        event: String,
        now: Long,
        reason: String = ""
    ) = HerHostLifecycleRecord(
        event = event,
        ticketIdHash = sha256Hex("her:ticket-v2\u0000" + ticket.ticketId),
        dispatchAttemptId = ticket.binding.dispatchAttemptId,
        bindingFingerprint = ticket.binding.requestFingerprint.joinToString("") { "%02x".format(it) },
        reason = reason,
        recordedAt = now,
        actionIntentId = ticket.binding.actionIntentId,
        outboxId = ticket.binding.outboxId.orEmpty(),
        targetId = ticket.binding.targetId,
        scopeId = ticket.binding.scopeId,
        dispatchRevision = ticket.binding.authorizedRevision
    )

    private fun recoveryRecord(rec: Record, reason: String, digest: String?, now: Long) =
        HerRecoveryLedgerRecord(
            ticketIdHash = sha256Hex("her:ticket-v2\u0000" + rec.ticket.ticketId),
            dispatchAttemptId = rec.ticket.binding.dispatchAttemptId,
            reason = reason, observationDigest = digest, recordedAt = now
        )

    private fun randomToken(): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun observationDigest(observation: HerTransportObservationV2): String {
        val out = java.io.ByteArrayOutputStream()
        fun put(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            out.write(bytes)
        }
        put("2"); put(observation.observationId); put(observation.operation.code.toString())
        put(observation.dispatchAttemptId); put(observation.requestFingerprint.joinToString("") { "%02x".format(it) })
        put(observation.observedAt.toString()); put(observation.outcome.code.toString())
        put(observation.platformResponse.toString()); put(observation.resultCode?.toString() ?: "NULL")
        put(observation.externalPlatformMessageId ?: "NULL")
        put(observation.resultDigest.joinToString("") { "%02x".format(it) })
        put(observation.responseClass.toString()); put(observation.tokenRefreshCount.toString())
        put(observation.requestAttemptCount.toString())
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("her:observation:v2\u0000".toByteArray() + out.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
