package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueHerOwnerUnknownCapabilityTest {
    private val base = System.currentTimeMillis()

    private class Storage(private val initial: HerState) : HerStateStorage {
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(initial)
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun save(state: HerState): Result<Unit> = Result.success(Unit)
    }

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private suspend fun fixture(): Triple<PrologueHerStateCoordinator, HerAccessContext, String> {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val binding = initial.identity.bindings.first {
            it.scopeId == scope.id && it.bindingStatus == HER_BINDING_ACTIVE
        }
        val intention = HerIntention(
            id = "intent-cap", scopeId = scope.id, summary = "capability", normalizedTopicKey = "capability",
            status = HER_INTENTION_STATUS_ACTION_PENDING, linkedActionIntentId = "act-cap",
            createdAt = base, updatedAt = base, revision = 1L
        )
        val action = HerActionIntent(
            id = "act-cap", scopeId = scope.id, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN, deliveryState = HER_DELIVERY_UNKNOWN,
            outcomeState = HER_OUTCOME_NONE, sourceIntentionId = intention.id,
            targetKind = "local", targetBindingId = binding.id, targetChannel = HER_CHANNEL_LOCAL,
            summary = "capability", generatedContent = "conservative",
            createdAt = base, updatedAt = base, expiresAt = base + 86_400_000L,
            idempotencyKey = "cap", unknownGovernance = HerUnknownGovernance(
                since = base, retentionDeadlineAt = base + HER_UNKNOWN_RETENTION_MS,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE, reviewState = HER_UNKNOWN_REVIEW_NONE
            ), revision = 1L
        )
        val seeded = initial.copy(
            settings = initial.settings.copy(behaviorEnabled = true, activeEnabled = true),
            behavior = initial.behavior.copy(
                migrationState = HerBehaviorMigrationState.CONFIRMED,
                intents = mapOf(action.id to action)
            ),
            motivation = initial.motivation.copy(intentions = listOf(intention))
        )
        val coordinator = PrologueHerStateCoordinator(Storage(initial))
        val access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-cap", seeded) is HerStateCommitResult.Committed)
        return Triple(coordinator, localAccess(coordinator), action.id)
    }

    private suspend fun issue(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        actionId: String,
        operation: String,
        now: Long,
        ttlMs: Long = 60_000L
    ): HerOwnerUnknownAuthorization {
        val revision = coordinator.currentRevision()!!
        val result = coordinator.issueOwnerUnknownAuthorization(
            access, actionId, operation, "manual_review", revision, now, ttlMs
        )
        assertTrue(result is HerOwnerUnknownIssueResult.Issued)
        return (result as HerOwnerUnknownIssueResult.Issued).authorization
    }

    @Test
    fun `close unsent without proof is rejected and stays unknown`() = runTest {
        val (coordinator, access, actionId) = fixture()
        val now = base + 1_000L
        val result = coordinator.issueOwnerUnknownAuthorization(
            access, actionId, "CLOSE_UNSENT", "manual_review",
            coordinator.currentRevision()!!, now
        )
        assertTrue(result is HerOwnerUnknownIssueResult.Rejected)
        val denied = (result as HerOwnerUnknownIssueResult.Rejected).result
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
        assertEquals(
            "close_unsent_proof_unavailable",
            (denied as HerStateCommitResult.PermissionDenied).reason
        )
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val action = state.behavior.intents.getValue(actionId)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, action.status)
        assertEquals(HER_UNKNOWN_REVIEW_NONE, action.unknownGovernance?.reviewState)
        assertTrue(state.messages.none { it.deliveryStatus == HerChatMessageDeliveryStatus.SENT })
    }

    @Test
    fun `valid owner capability records reason scope expiry nonce and audit`() = runTest {
        val (coordinator, access, actionId) = fixture()
        val now = base + 1_000L
        val auth = issue(coordinator, access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, now)
        assertEquals("manual_review", auth.reason)
        assertEquals(coordinator.currentRevision(), auth.stateRevision)
        assertTrue(auth.scopeId.isNotBlank())
        assertEquals(auth.scopeId, (coordinator.snapshot() as HerStateReadResult.Success)
            .state.behavior.intents.getValue(actionId).scopeId)
        assertEquals(now + 60_000L, auth.expiresAt)
        assertTrue(auth.nonce.length > 20)
        val revision = coordinator.currentRevision()!!
        assertTrue(
            coordinator.reviewUnknownByOwner(access, auth, revision, now)
                is HerStateCommitResult.Committed
        )
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val action = state.behavior.intents.getValue(actionId)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, action.status)
        assertEquals(HER_UNKNOWN_REVIEW_UNRESOLVED, action.unknownGovernance?.reviewState)
        assertEquals("manual_review", action.unknownGovernance?.reviewReasonCode)
        assertTrue(action.unknownGovernance?.audit?.any {
            it.event == "review_unresolved" && it.reasonCode == "manual_review" &&
                it.at == now && it.actor == "owner:${auth.ownerKey}"
        } == true)
    }

    @Test
    fun `owner capability is one-time and replay is rejected`() = runTest {
        val (coordinator, access, actionId) = fixture()
        val now = base + 1_000L
        val auth = issue(coordinator, access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, now)
        val revision = coordinator.currentRevision()!!
        assertTrue(coordinator.reviewUnknownByOwner(access, auth, revision, now) is HerStateCommitResult.Committed)
        val nextRevision = coordinator.currentRevision()!!
        val replay = coordinator.reviewUnknownByOwner(access, auth, nextRevision, now + 1_000L)
        assertTrue(replay is HerStateCommitResult.PermissionDenied)
    }

    @Test
    fun `owner capability expires revision changes and restore invalidate it`() = runTest {
        val (coordinator, access, actionId) = fixture()
        val expired = issue(coordinator, access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, base + 1_000L, 1_000L)
        val rev = coordinator.currentRevision()!!
        val expiryDenied = coordinator.reviewUnknownByOwner(access, expired, rev, base + 2_001L)
        assertTrue(expiryDenied is HerStateCommitResult.PermissionDenied)

        val stale = issue(coordinator, access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, base + 3_000L)
        val rev2 = coordinator.currentRevision()!!
        assertTrue(coordinator.updateWithAccess(access, reason = "bump") { state, _ ->
            state.copy(memories = state.memories + HerMemory(content = "bump"))
        } is HerStateCommitResult.Committed)
        val revisionDenied = coordinator.reviewUnknownByOwner(access, stale, rev2, base + 3_500L)
        assertTrue(revisionDenied is HerStateCommitResult.PermissionDenied)

        val preRestore = issue(coordinator, access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, base + 4_000L)
        val current = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(coordinator.restoreWithFence(
            access, "restore-cap", current, null, null, force = true
        ) is HerStateCommitResult.Committed)
        val postAccess = localAccess(coordinator)
        val epochDenied = coordinator.reviewUnknownByOwner(
            postAccess, preRestore, coordinator.currentRevision()!!, base + 4_500L
        )
        assertTrue(epochDenied is HerStateCommitResult.PermissionDenied)
    }

    @Test
    fun `owner governance does not modify attempt evidence or delivery references`() = runTest {
        val (coordinator, access, actionId) = fixture()
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val action = state0.behavior.intents.getValue(actionId).copy(
            evidenceIds = listOf("ev-1", "ev-2"),
            attemptCount = 3,
            delivery = HerActionDeliveryRef(
                outboxId = "out-owner", localMessageId = "msg-owner"
            )
        )
        assertTrue(coordinator.replace(
            access, "seed-owner-immutable",
            state0.copy(behavior = state0.behavior.copy(intents = mapOf(actionId to action)))
        ) is HerStateCommitResult.Committed)
        val fresh = localAccess(coordinator)
        val now = base + 1_000L
        val auth = issue(coordinator, fresh, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, now)
        assertTrue(
            coordinator.reviewUnknownByOwner(fresh, auth, coordinator.currentRevision()!!, now)
                is HerStateCommitResult.Committed
        )
        val after = (coordinator.snapshot() as HerStateReadResult.Success)
            .state.behavior.intents.getValue(actionId)
        assertEquals(listOf("ev-1", "ev-2"), after.evidenceIds)
        assertEquals(3, after.attemptCount)
        assertEquals("out-owner", after.delivery.outboxId)
        assertEquals("msg-owner", after.delivery.localMessageId)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, after.status)
        assertEquals(HER_UNKNOWN_REVIEW_UNRESOLVED, after.unknownGovernance?.reviewState)
    }

    @Test
    fun `owner capability binding rejects wrong scope and receipt impossible stays non-success`() = runTest {
        val (coordinator, access, actionId) = fixture()
        val now = base + 5_000L
        val auth = issue(coordinator, access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, now)
        val wrongScope = auth.copy(scopeId = "other-scope")
        val revision = coordinator.currentRevision()!!
        val scopeDenied = coordinator.reviewUnknownByOwner(access, wrongScope, revision, now)
        assertTrue(scopeDenied is HerStateCommitResult.PermissionDenied)

        val impossible = issue(coordinator, access, actionId, "RECEIPT_IMPOSSIBLE", now + 500L)
        val revision2 = coordinator.currentRevision()!!
        assertTrue(coordinator.reviewUnknownByOwner(access, impossible, revision2, now + 500L) is HerStateCommitResult.Committed)
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val action = state.behavior.intents.getValue(actionId)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, action.status)
        assertEquals(HER_DELIVERY_UNKNOWN, action.deliveryState)
        assertEquals(HER_UNKNOWN_REVIEW_RECEIPT_IMPOSSIBLE, action.unknownGovernance?.reviewState)
        assertTrue(action.unknownGovernance?.audit?.any { it.event == "owner_receipt_impossible" } == true)
        assertTrue(state.messages.none { it.deliveryStatus == HerChatMessageDeliveryStatus.SENT })
    }
}
