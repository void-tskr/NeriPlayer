package moe.ouom.neriplayer.receipt.core.internal.host

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOperation
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOutcome
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceTargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HerTrustedHostCoreTest {
    private var now = 1_000_000L
    private val journal = HerInMemoryHostJournal()
    private val registry = HerHostTicketRegistry(journal, clock = { now })

    private fun binding(attemptSuffix: String = "A".repeat(43)) = HerHostDispatchBinding(
        dispatchAttemptId = "attempt:$attemptSuffix",
        operation = HerEvidenceOperation.QQ_PRIVATE,
        actionIntentId = "act-1", outboxId = "out-1", localMessageId = null,
        targetKind = HerEvidenceTargetKind.QQ_PRIVATE, targetId = "target-1",
        bindingId = "bind-1", scopeId = "scope-1", authorizedRevision = 3L,
        requestFingerprint = ByteArray(32) { 5 }
    )

    private fun observation(attemptSuffix: String = "A".repeat(43), id: String = "m1") = HerTransportObservationV2(
        observationId = "obs-1", operation = HerEvidenceOperation.QQ_PRIVATE,
        dispatchAttemptId = "attempt:$attemptSuffix",
        requestFingerprint = ByteArray(32) { 5 }, observedAt = now + 100L,
        outcome = HerEvidenceOutcome.SENT, platformResponse = true,
        resultCode = 200, externalPlatformMessageId = id,
        resultDigest = ByteArray(32) { 6 }, responseClass = 1,
        tokenRefreshCount = 0, requestAttemptCount = 1
    )

    private suspend fun issuedAndRedeemed(): Pair<HerHostTicket, HerExecutionCapability> {
        val issued = (registry.issue(binding()) as HerHostIssueResult.Issued).ticket
        val redeemed = (registry.redeem(issued.ticketId) as HerHostRedeemResult.Redeemed).capability
        return issued to redeemed
    }

    @Test
    fun `ticket lifecycle issue redeem attach observation ready lease complete`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
        assertTrue(registry.attachObservation(capability, observation()) is HerHostAttachResult.Attached)
        assertEquals(HerHostTicketState.OBSERVATION_READY, registry.stateOf(ticket.ticketId))
        assertEquals(1, journal.observations.size)
        assertEquals(1, journal.lifecycles.count { it.event == "OBSERVATION_READY" })
        val lease = (registry.beginCompleting(ticket.ticketId) as HerHostBeginResult.LeaseCreated).lease
        assertEquals(ticket.ticketId, lease.ticketId)
        assertEquals(HerHostTicketState.COMPLETING, registry.stateOf(ticket.ticketId))
        assertTrue(registry.applyCoordinatorResult(lease, committed = true) is HerHostSettlementResult.Completed)
        assertEquals(HerHostTicketState.COMPLETED, registry.stateOf(ticket.ticketId))
        assertFalse(registry.revokePending(ticket.ticketId, "late"))
    }

    @Test
    fun `forged observation or capability cannot attach`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        val forgedCapability = HerExecutionCapability(
            capabilityId = "forged", ticketId = ticket.ticketId, executionId = "x",
            dispatchAttemptId = binding().dispatchAttemptId, operation = HerEvidenceOperation.QQ_PRIVATE,
            targetId = "target-1", bindingId = "bind-1", scopeId = "scope-1", outboxId = "out-1",
            localMessageId = null, requestFingerprint = ByteArray(32) { 5 },
            createdAt = now, expiresAt = now + 120_000L
        )
        assertEquals("inactive_or_forged_capability",
            (registry.attachObservation(forgedCapability, observation()) as HerHostAttachResult.Rejected).reason)
        val mismatched = observation().copy(dispatchAttemptId = "attempt:${"B".repeat(43)}")
        val wrongAttempt = registry.attachObservation(capability, mismatched)
        assertTrue(wrongAttempt is HerHostAttachResult.Rejected)
        assertEquals("binding_mismatch", (wrongAttempt as HerHostAttachResult.Rejected).reason)
        val wrongOperation = registry.attachObservation(
            capability, observation().copy(operation = HerEvidenceOperation.LOCAL_NOTIFICATION)
        )
        assertTrue(wrongOperation is HerHostAttachResult.Rejected)
        assertEquals("binding_mismatch", (wrongOperation as HerHostAttachResult.Rejected).reason)
        val wrongFingerprint = registry.attachObservation(
            capability, observation().copy(requestFingerprint = ByteArray(32) { 7 })
        )
        assertTrue(wrongFingerprint is HerHostAttachResult.Rejected)
        assertEquals("binding_mismatch", (wrongFingerprint as HerHostAttachResult.Rejected).reason)
        fun capabilityWith(
            ticketId: String = capability.ticketId,
            targetId: String = capability.targetId,
            scopeId: String = capability.scopeId,
            outboxId: String? = capability.outboxId,
            localMessageId: String? = capability.localMessageId,
            bindingId: String? = capability.bindingId
        ) = HerExecutionCapability(
            capabilityId = capability.capabilityId,
            ticketId = ticketId,
            executionId = capability.executionId,
            dispatchAttemptId = capability.dispatchAttemptId,
            operation = capability.operation,
            targetId = targetId,
            bindingId = bindingId,
            scopeId = scopeId,
            outboxId = outboxId,
            localMessageId = localMessageId,
            requestFingerprint = capability.requestFingerprint,
            createdAt = capability.createdAt,
            expiresAt = capability.expiresAt
        )
        for (badCapability in listOf(
            capabilityWith(ticketId = "other-ticket"),
            capabilityWith(targetId = "other-target"),
            capabilityWith(scopeId = "other-scope"),
            capabilityWith(outboxId = "other-outbox"),
            capabilityWith(localMessageId = "other-message"),
            capabilityWith(bindingId = "other-binding")
        )) {
            val result = registry.attachObservation(badCapability, observation())
            assertTrue(result is HerHostAttachResult.Rejected)
            assertEquals("binding_mismatch", (result as HerHostAttachResult.Rejected).reason)
        }
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
        assertTrue(journal.observations.isEmpty())
    }

    @Test
    fun `expired capability cannot attach observation`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now = capability.expiresAt + 1L
        val result = registry.attachObservation(capability, observation())
        assertTrue(result is HerHostAttachResult.Rejected)
        assertEquals("capability_expired", (result as HerHostAttachResult.Rejected).reason)
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
        assertTrue(journal.observations.isEmpty())
    }

    @Test
    fun `journal fsync failure keeps ticket active and no state change then retry same observation succeeds`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        journal.failNextObservation = true
        assertTrue(registry.attachObservation(capability, observation()) is HerHostAttachResult.JournalFailed)
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
        assertTrue(journal.observations.isEmpty())
        // Active ticket cannot be cleaned by expired deadline.
        now += 500_000L
        registry.cleanupExpired()
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
        now = 1_000_100L
        assertTrue(registry.attachObservation(capability, observation()) is HerHostAttachResult.Attached)
        assertEquals(1, journal.observations.size)
    }

    @Test
    fun `same digest is idempotent and conflicting digest persists recovery ledger fail closed`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        assertTrue(registry.attachObservation(capability, observation(id = "m1")) is HerHostAttachResult.Attached)
        assertTrue(registry.attachObservation(capability, observation(id = "m1")) is HerHostAttachResult.Idempotent)
        assertEquals(1, journal.observations.size)
        val conflict = registry.attachObservation(capability, observation(id = "m2"))
        assertTrue(conflict is HerHostAttachResult.ConflictRecovery && conflict.ledgerPersisted)
        assertEquals(HerHostTicketState.RECOVERY_REQUIRED, registry.stateOf(ticket.ticketId))
        assertEquals(1, journal.recoveries.size)
        // Recovery ticket is never auto-cleaned.
        now += 500_000L
        registry.cleanupExpired()
        assertEquals(HerHostTicketState.RECOVERY_REQUIRED, registry.stateOf(ticket.ticketId))
    }

    @Test
    fun `beginCompleting only accepts ticket id and concurrent calls create one lease`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        registry.attachObservation(capability, observation())
        val results = (1..8).map { async { registry.beginCompleting(ticket.ticketId) } }.awaitAll()
        assertEquals(1, results.count { it is HerHostBeginResult.LeaseCreated })
        assertEquals(7, results.count { it is HerHostBeginResult.Rejected })
        val lease = results.filterIsInstance<HerHostBeginResult.LeaseCreated>().single().lease
        assertTrue(lease.leaseId.length > 30)
        assertTrue(lease.settlementTxId.length > 30)
        assertTrue(registry.beginCompleting(ticket.ticketId) is HerHostBeginResult.Rejected)
    }

    @Test
    fun `duplicate committed settlement result is rejected and completes once`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        assertEquals(HerHostAttachResult.Attached, registry.attachObservation(capability, observation()))
        val lease = (registry.beginCompleting(ticket.ticketId) as HerHostBeginResult.LeaseCreated).lease
        assertEquals(HerHostSettlementResult.Completed, registry.applyCoordinatorResult(lease, committed = true))
        val settledCount = journal.lifecycles.count { it.event == "SETTLED" }
        assertEquals(1, settledCount)
        val duplicate = registry.applyCoordinatorResult(lease, committed = true)
        assertTrue(duplicate is HerHostSettlementResult.Rejected)
        assertEquals("lease_or_tx_mismatch", (duplicate as HerHostSettlementResult.Rejected).reason)
        assertEquals(HerHostTicketState.COMPLETED, registry.stateOf(ticket.ticketId))
        assertEquals(1, journal.lifecycles.count { it.event == "SETTLED" })
    }

    @Test
    fun `not committed after start marker never becomes failed or sent and requires recovery ledger`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        registry.attachObservation(capability, observation())
        val lease = (registry.beginCompleting(ticket.ticketId) as HerHostBeginResult.LeaseCreated).lease
        journal.failNextRecovery = true
        assertTrue(registry.applyCoordinatorResult(lease, committed = false) is HerHostSettlementResult.LedgerFailed)
        assertEquals(HerHostTicketState.COMPLETING, registry.stateOf(ticket.ticketId))
        assertTrue(registry.applyCoordinatorResult(lease, committed = false) is HerHostSettlementResult.RecoveryRequired)
        assertEquals(HerHostTicketState.RECOVERY_REQUIRED, registry.stateOf(ticket.ticketId))
        // Expired lease cannot be used for a second completion.
        now += 60_000L
        assertTrue(registry.applyCoordinatorResult(lease, committed = true) is HerHostSettlementResult.Rejected)
        assertEquals(HerHostTicketState.RECOVERY_REQUIRED, registry.stateOf(ticket.ticketId))
    }

    @Test
    fun `capacity full rejects new ticket without eviction and cleanup never removes observation ready`() = runTest {
        val small = HerHostTicketRegistry(journal, clock = { now }, maxActive = 2)
        assertTrue(small.issue(binding("A".repeat(43))) is HerHostIssueResult.Issued)
        assertTrue(small.issue(binding("B".repeat(43))) is HerHostIssueResult.Issued)
        val rejected = small.issue(binding("C".repeat(43)))
        assertTrue(rejected is HerHostIssueResult.Rejected && rejected.reason == "capacity_full")
        assertEquals(2, small.activeCount())
        val ids = small.activeTicketIds().toList()
        val cap1 = (small.redeem(ids[0]) as HerHostRedeemResult.Redeemed).capability
        val cap2 = (small.redeem(ids[1]) as HerHostRedeemResult.Redeemed).capability
        now += 100L
        val obs1 = observation().copy(dispatchAttemptId = cap1.dispatchAttemptId)
        val obs2 = observation(id = "m2").copy(dispatchAttemptId = cap2.dispatchAttemptId)
        assertTrue(small.attachObservation(cap1, obs1) is HerHostAttachResult.Attached)
        assertTrue(small.attachObservation(cap2, obs2) is HerHostAttachResult.Attached)
        now += 1_000_000L
        small.cleanupExpired()
        assertEquals(HerHostTicketState.OBSERVATION_READY, small.stateOf(ids[0]))
        assertEquals(HerHostTicketState.OBSERVATION_READY, small.stateOf(ids[1]))
        assertEquals(2, small.activeCount())
    }
    @Test
    fun `beginCompleting before observation attach is rejected`() = runTest {
        val (ticket, _) = issuedAndRedeemed()
        val result = registry.beginCompleting(ticket.ticketId)
        assertTrue(result is HerHostBeginResult.Rejected)
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
    }

    @Test
    fun `active in flight ticket is not expired by cleanup past 120 seconds`() = runTest {
        val (ticket, _) = issuedAndRedeemed()
        now += 120_000L + 1L
        registry.cleanupExpired()
        assertEquals(HerHostTicketState.IN_FLIGHT, registry.stateOf(ticket.ticketId))
    }

    @Test
    fun `cleanup never removes completing or recovery tickets`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        registry.attachObservation(capability, observation())
        val secondTicket = (registry.issue(binding("B".repeat(43))) as HerHostIssueResult.Issued).ticket
        val secondCapability = (registry.redeem(secondTicket.ticketId) as HerHostRedeemResult.Redeemed).capability
        registry.attachObservation(secondCapability, observation("B".repeat(43), id = "m1"))
        assertTrue(registry.attachObservation(secondCapability, observation("B".repeat(43), id = "m2")) is HerHostAttachResult.ConflictRecovery)
        registry.beginCompleting(ticket.ticketId)
        now += 10_000_000L
        registry.cleanupExpired()
        assertEquals(HerHostTicketState.COMPLETING, registry.stateOf(ticket.ticketId))
        assertEquals(HerHostTicketState.RECOVERY_REQUIRED, registry.stateOf(secondTicket.ticketId))
    }

    @Test
    fun `consumed capability after settlement cannot attach observation`() = runTest {
        val (ticket, capability) = issuedAndRedeemed()
        now += 100L
        assertTrue(registry.attachObservation(capability, observation()) is HerHostAttachResult.Attached)
        val lease = (registry.beginCompleting(ticket.ticketId) as HerHostBeginResult.LeaseCreated).lease
        assertTrue(registry.applyCoordinatorResult(lease, committed = true) is HerHostSettlementResult.Completed)
        val late = registry.attachObservation(capability, observation(id = "m2"))
        assertTrue(late is HerHostAttachResult.Rejected)
        assertEquals("inactive_or_forged_capability", (late as HerHostAttachResult.Rejected).reason)
    }

}
