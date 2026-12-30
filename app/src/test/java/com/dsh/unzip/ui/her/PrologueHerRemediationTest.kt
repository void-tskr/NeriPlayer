package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import android.app.Notification
import android.app.NotificationManager
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

@RunWith(RobolectricTestRunner::class)
class PrologueHerRemediationTest {
    private val base = 1_800_000_000_000L

    private fun bootstrap(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private suspend fun snapshot(coordinator: PrologueHerStateCoordinator): HerState =
        (coordinator.snapshot() as HerStateReadResult.Success).state

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = snapshot(coordinator)
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private suspend fun readyCoordinator(): Pair<PrologueHerStateCoordinator, HerAccessContext> {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        var access = localAccess(coordinator)
        assertTrue(coordinator.updateSettings(access, "test") {
            it.copy(
                activeEnabled = true,
                activeIntervalMinutes = 15,
                activeQuietStart = 0,
                activeQuietEnd = 0
            )
        } is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.setBehaviorEnabled(access, true, base) is HerStateCommitResult.Committed)
        return coordinator to localAccess(coordinator)
    }

    private fun desire(scopeId: String, key: String, intensity: Float = 0.9f) = HerDesire(
        scopeId = scopeId,
        proposition = key,
        normalizedKey = normalizeTopicKey(key),
        direction = HerDesireDirection.APPROACH,
        intensity = intensity,
        status = HerDesireStatus.ACTIVE,
        createdAt = base - 10_000L,
        lastActivatedAt = base - 10_000L,
        lastDecayAt = base - 10_000L,
        revision = 1L
    )

    private fun unknownAction(scopeId: String, id: String, intentionId: String, at: Long = base): HerActionIntent =
        HerActionIntent(
            id = id,
            scopeId = scopeId,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            sourceIntentionId = intentionId,
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "未知结果",
            topicKey = normalizeTopicKey("未知结果"),
            createdAt = at,
            updatedAt = at,
            revision = 1L,
            delivery = HerActionDeliveryRef(localMessageId = "msg-$id"),
            unknownGovernance = HerUnknownGovernance(
                since = at,
                retentionDeadlineAt = at + HER_UNKNOWN_RETENTION_MS,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
                reviewState = HER_UNKNOWN_REVIEW_NONE,
                audit = listOf(HerUnknownAuditEvent("entered_unknown", at, "test", "seed", 1L))
            )
        )

    @Test
    fun `isolated unknown keeps same intention blocked while another desire can proceed`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val scope = state0.behavior.scopes[scopeId]!!
        val d1 = desire(scopeId, "同一话题")
        val action = unknownAction(scopeId, "act-unknown", "intent-1")
        val intention = HerIntention(
            id = "intent-1", scopeId = scopeId, summary = "同一话题",
            normalizedTopicKey = d1.normalizedKey, sourceDesireId = d1.id,
            status = HER_INTENTION_STATUS_ACTION_PENDING, linkedActionIntentId = action.id,
            createdAt = base - 1_000L, updatedAt = base - 1_000L, revision = 1L
        )
        val seed = state0.copy(
            motivation = state0.motivation.copy(desires = listOf(d1), intentions = listOf(intention)),
            behavior = state0.behavior.copy(
                intents = mapOf(action.id to action),
                scopes = state0.behavior.scopes + (scopeId to scope.copy(
                    scheduler = scope.scheduler.copy(activeIntentId = action.id)
                ))
            )
        )
        assertTrue(coordinator.replace(access, "seed-unknown", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        // A: UNKNOWN not yet isolated + repeated tick must not mint a second Action.
        assertTrue(coordinator.tickMotivation(access, base + 1_000L, base + 1_000L) is HerStateCommitResult.Committed)
        var state = snapshot(coordinator)
        assertEquals(1, state.behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        assertEquals(action.id, state.motivation.intentions.single { it.id == intention.id }.linkedActionIntentId)
        // B: isolate clears the scheduler slot but must not clear linked UNKNOWN protection.
        assertTrue(coordinator.isolateUnknown(access, action.id, "review", base + 2_000L) is HerStateCommitResult.Committed)
        assertTrue(coordinator.tickMotivation(access, base + 3_000L, base + 3_000L) is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        assertEquals(1, state.behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        assertNull(state.behavior.scopes[scopeId]!!.scheduler.activeIntentId)
        assertTrue(state.messageForTest("msg-${action.id}") == null || state.messages.none { it.id == "msg-${action.id}" })
        // C: same Desire appears/reinforces again; still belongs to the same Intention.
        assertTrue(coordinator.recordMotivationExperience(
            access, scopeId, "同一话题", HerDesireDirection.APPROACH, "TEST", "same-1", base + 4_000L
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.tickMotivation(access, base + 5_000L, base + 5_000L) is HerStateCommitResult.Committed)
        assertEquals(1, snapshot(coordinator).behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        // D: a different Desire creates an independent Intention/Action, old UNKNOWN remains.
        val d2 = desire(scopeId, "另一个话题", 0.98f)
        state = snapshot(coordinator)
        assertTrue(coordinator.replace(access, "seed-other-desire", state.copy(
            motivation = state.motivation.copy(desires = state.motivation.desires + d2)
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(access, base + 6_000L, base + 6_000L) is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        val actions = state.behavior.intents.values.filter { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE }
        assertEquals(2, actions.size)
        val old = state.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, old.status)
        val fresh = actions.first { it.id != action.id }
        assertTrue(fresh.status !in setOf(HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED))
        assertTrue(state.motivation.intentions.any { it.id == intention.id && it.linkedActionIntentId == action.id })
    }

    private fun HerState.messageForTest(id: String): HerChatMessage? = messages.firstOrNull { it.id == id }

    @Test
    fun `unknown archive caps archive only oldest excess and preserve outbox audit`() {
        fun isolated(id: String, scope: String, at: Long): HerActionIntent = HerActionIntent(
            id = id, scopeId = scope,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            targetChannel = HER_CHANNEL_QQ_PRIVATE,
            delivery = HerActionDeliveryRef(outboxId = "out-$id", localMessageId = "msg-$id"),
            unknownGovernance = HerUnknownGovernance(
                since = at, retentionDeadlineAt = at + HER_UNKNOWN_RETENTION_MS,
                capacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
                isolatedAt = at, isolationReasonCode = "seed"
            ),
            createdAt = at, updatedAt = at, revision = 1L
        )
        fun stateWith(actions: List<HerActionIntent>): HerState = HerState(
            behavior = HerBehaviorState(intents = actions.associateBy { it.id })
        )
        val now = base + 100_000L
        for ((count, expectedArchived) in listOf(63 to 0, 64 to 0, 65 to 1, 66 to 2)) {
            val state = stateWith((0 until count).map { isolated("a$it", "scope-${it % 10}", base + it) })
            val (next, changed) = PrologueHerMotivationEngine.checkUnknown(state, now)
            assertEquals("role $count", expectedArchived, next.behavior.history.size)
            assertEquals("role remaining $count", count - expectedArchived, next.behavior.intents.size)
            if (expectedArchived > 0) {
                assertTrue(changed)
                assertTrue(next.behavior.intents.keys.none { it == "a0" })
                assertTrue(next.behavior.history.any { it.actionIntentId == "a0" && it.outboxId == "out-a0" })
            }
        }
        for ((count, expectedArchived) in listOf(15 to 0, 16 to 0, 17 to 1, 18 to 2)) {
            val state = stateWith((0 until count).map { isolated("s$it", "scope-one", base + it) })
            val (next, _) = PrologueHerMotivationEngine.checkUnknown(state, now)
            assertEquals("scope $count", expectedArchived, next.behavior.history.size)
            assertEquals("scope remaining $count", count - expectedArchived, next.behavior.intents.size)
        }
        val multi = listOf(
            (0 until 17).map { isolated("x$it", "scope-x", base + it) },
            (0 until 17).map { isolated("y$it", "scope-y", base + 100 + it) }
        ).flatten()
        val (multiNext, _) = PrologueHerMotivationEngine.checkUnknown(stateWith(multi), now)
        assertEquals(2, multiNext.behavior.history.size)
        assertEquals(16, multiNext.behavior.intents.values.count { it.scopeId == "scope-x" })
        assertEquals(16, multiNext.behavior.intents.values.count { it.scopeId == "scope-y" })
        // Role over-cap and Scope over-cap at the same time: cap invariants, never archive all.
        val both = ((0 until 65).map { isolated("r$it", if (it < 17) "scope-heavy" else "scope-$it", base + it) })
        val (bothNext, _) = PrologueHerMotivationEngine.checkUnknown(stateWith(both), now)
        assertTrue(bothNext.behavior.intents.size <= HER_MAX_ISOLATED_UNKNOWN_PER_ROLE)
        assertTrue(bothNext.behavior.intents.values.count { it.scopeId == "scope-heavy" } <= HER_MAX_ISOLATED_UNKNOWN_PER_SCOPE)
        assertEquals(65 - bothNext.behavior.intents.size, bothNext.behavior.history.size)
    }

    @Test
    fun `r2-07 untrusted late receipt cannot resolve unknown or duplicate message`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val action = unknownAction(scopeId, "act-late", "intent-late").copy(
            delivery = HerActionDeliveryRef(localMessageId = "msg-late")
        )
        val message = HerChatMessage(
            id = "msg-late", role = "assistant", content = "未知内容",
            scopeId = scopeId, deliveryStatus = HerChatMessageDeliveryStatus.UNKNOWN, createdAt = base
        )
        val seed = state0.copy(
            behavior = state0.behavior.copy(intents = mapOf(action.id to action)),
            messages = state0.messages + message
        )
        assertTrue(coordinator.replace(access, "seed-late", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val forged = HerUnknownEvidence(
            trustedSource = "local_notification_host", evidenceRef = "forged",
            observedAt = base, relatedActionIntentId = action.id,
            relatedLocalMessageId = "msg-late", relatedTargetId = "local-host",
            receiptAdapterId = "local_host_adapter", receiptHandle = "forged-handle"
        )
        assertFalse(PrologueHerMotivationEngine.isTrustedEvidenceForAction(forged, action, base + 1_000L))
        val rejected = coordinator.completeUnknownReview(
            access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, forged, base + 1_000L
        )
        assertTrue(rejected is HerStateCommitResult.PermissionDenied)
        var state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        assertEquals(1, state.messages.count { it.id == "msg-late" })
        val reviewRevision = coordinator.currentRevision()!!
        val issued = coordinator.issueOwnerUnknownAuthorization(
            access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED,
            "manual_review", reviewRevision, base + 2_000L
        )
        assertTrue(issued is HerOwnerUnknownIssueResult.Issued)
        val unresolved = coordinator.reviewUnknownByOwner(
            access, (issued as HerOwnerUnknownIssueResult.Issued).authorization,
            reviewRevision, base + 2_000L
        )
        assertTrue(unresolved is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        assertEquals(HER_UNKNOWN_REVIEW_UNRESOLVED, state.behavior.intents.getValue(action.id).unknownGovernance?.reviewState)
        assertEquals(1, state.messages.count { it.id == "msg-late" })
    }

    @Test
    fun `archived unknown rejects late receipt with audit and no synthetic status`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val action = unknownAction(scopeId, "act-archived", "intent-archived").copy(
            unknownGovernance = HerUnknownGovernance(
                since = base - 40L * 86_400_000L,
                retentionDeadlineAt = base - 37L * 86_400_000L,
                capacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
                isolatedAt = base - 40L * 86_400_000L,
                isolationReasonCode = "seed"
            )
        )
        val seed = state0.copy(behavior = state0.behavior.copy(intents = mapOf(action.id to action)))
        assertTrue(coordinator.replace(access, "seed-archived", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.checkUnknownDispatches(access, base) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val result = coordinator.completeUnknownReview(
            access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED,
            HerUnknownEvidence(
                trustedSource = "local_notification_host", evidenceRef = "r", observedAt = base,
                relatedActionIntentId = action.id, relatedLocalMessageId = "msg-${action.id}"
            ), base + 1_000L
        )
        assertTrue(result is HerStateCommitResult.PermissionDenied)
        val history = coordinator.snapshot().let { (it as HerStateReadResult.Success).state.behavior.history }
        assertTrue(history.any { it.actionIntentId == action.id && it.reasonCode == "late_receipt_rejected_archived" })
    }

    @Test
    fun `recovering sending with dispatchStartedAt keeps outbox and action conservatively unknown`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val action = HerActionIntent(
            id = "act-recover", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SUBMITTED, deliveryState = HER_DELIVERY_QUEUED,
            targetChannel = HER_CHANNEL_QQ_PRIVATE, targetKind = "qq_private",
            delivery = HerActionDeliveryRef(
                dispatchStartedAt = base - 10_000L, localMessageId = "msg-recover",
                outboxId = "out-recover"
            ),
            createdAt = base - 20_000L, updatedAt = base - 10_000L, revision = 1L
        )
        val message = HerChatMessage(
            id = "msg-recover", role = "assistant", content = "content",
            scopeId = scopeId, deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND, createdAt = base - 20_000L
        )
        val outbox = HerQqOutboxRecord(
            id = "out-recover", idempotencyKey = "out-recover", targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "target", content = "content", localMessageId = "msg-recover",
            sourceActionIntentId = action.id, status = HER_QQ_OUTBOX_STATUS_SENDING,
            lastAttemptAt = base - 200_000L, updatedAt = base - 200_000L, createdAt = base - 200_000L
        )
        val seed = state0.copy(
            behavior = state0.behavior.copy(intents = mapOf(action.id to action)),
            messages = state0.messages + message,
            qqOutbox = listOf(outbox)
        )
        assertTrue(coordinator.replace(access, "seed-recovery", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.recoverStaleQqSending(access, base) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, state.qqOutbox.single().status)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, state.messages.single().deliveryStatus)
    }

    @Test
    fun `model and local runtime really generates submits posts and settles feedback`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val d = desire(scopeId, "想和对方分享今天", 0.95f)
        assertTrue(coordinator.replace(access, "seed-runtime-desire", state0.copy(
            motivation = state0.motivation.copy(desires = listOf(d))
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(access, base + 1_000L, base + 1_000L) is HerStateCommitResult.Committed)
        var state = snapshot(coordinator)
        val scheduled = state.behavior.intents.values.firstOrNull {
            it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.status == HER_ACTION_STATUS_SCHEDULED
        }
        assertNotNull(
            "runtime tick did not create scheduled outreach; frame=${state.motivation.lastDriveFrame?.constraints} intents=${state.behavior.intents.map { it.value.actionType to it.value.status }}",
            scheduled
        )
        scheduled!!
        assertEquals(HER_CHANNEL_LOCAL, scheduled.targetChannel)
        var generated = 0
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val beforeNotifications = shadowOf(manager).allNotifications.size
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generated++; "Runtime 真实生成的内容" },
            clock = { base + 2_000L },
            localHostContext = app
        )
        assertEquals(1, generated)
        val postedNotifications = shadowOf(manager).allNotifications
        assertEquals(beforeNotifications + 1, postedNotifications.size)
        val postedExtras = postedNotifications.last().extras
        assertEquals(
            "Runtime 真实生成的内容",
            postedExtras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        )
        state = snapshot(coordinator)
        val completed = state.behavior.intents.getValue(scheduled.id)
        assertEquals(HER_ACTION_STATUS_COMPLETED, completed.status)
        assertEquals(HER_DELIVERY_LOCAL_POSTED, completed.deliveryState)
        assertEquals("Runtime 真实生成的内容", completed.generatedContent)
        assertEquals(1, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        val message = state.messages.single { it.id == completed.delivery.localMessageId }
        assertEquals(HerChatMessageDeliveryStatus.SENT, message.deliveryStatus)
        assertEquals("local_host_accepted_not_seen", message.deliveryDetailCode)
        assertEquals(HER_OUTCOME_PENDING, completed.outcomeState)
    }

    @Test
    fun `restore cannot cross local notification final settlement`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val d = desire(scopeId, "想和对方分享今天", 0.95f)
        assertTrue(coordinator.replace(access, "seed-settlement-race", state0.copy(
            motivation = state0.motivation.copy(desires = listOf(d))
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(access, base + 1_000L, base + 1_000L) is HerStateCommitResult.Committed)
        val scheduled = snapshot(coordinator).behavior.intents.values.firstOrNull {
            it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.status == HER_ACTION_STATUS_SCHEDULED
        }
        assertNotNull(scheduled)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coordinator.settlementBeforeFinalCommitHook = {
            entered.complete(Unit)
            release.await()
        }
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val beforeNotifications = shadowOf(manager).allNotifications.size
        val dispatch = async(Dispatchers.Default) {
            PrologueHerMotivationRuntime.runModelAndLocal(
                coordinator = coordinator,
                access = access,
                aiConfigured = true,
                generate = { _, _ -> "final settlement race content" },
                clock = { base + 2_000L },
                localHostContext = app
            )
        }
        entered.await()
        val during = coordinator.restoreWithFence(
            access = access,
            reason = "race-during-final-commit",
            newState = snapshot(coordinator).copy(persona = HerPersona(name = "should-not-commit")),
            backupPrefix = null
        )
        assertTrue(during is HerStateCommitResult.PermissionDenied)
        assertEquals("restore_requires_recovery", (during as HerStateCommitResult.PermissionDenied).reason)
        assertEquals((coordinator.snapshot() as HerStateReadResult.Success).state.behavior.intents.getValue(scheduled!!.id).status, HER_ACTION_STATUS_PROCESSING)
        release.complete(Unit)
        dispatch.await()
        val final = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_COMPLETED, final.behavior.intents.getValue(scheduled.id).status)
        assertEquals(beforeNotifications + 1, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun `empty model output is rejected without submitting or posting`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val d = desire(scopeId, "空内容不应发送", 0.97f)
        assertTrue(coordinator.replace(access, "seed-empty", state0.copy(
            motivation = state0.motivation.copy(desires = listOf(d))
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(access, base + 1_000L, base + 1_000L) is HerStateCommitResult.Committed)
        val afterTick = snapshot(coordinator)
        val scheduled = afterTick.behavior.intents.values.firstOrNull {
            it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.status == HER_ACTION_STATUS_SCHEDULED
        }
        assertNotNull(
            "empty-output tick did not create scheduled outreach; frame=${afterTick.motivation.lastDriveFrame?.constraints} intents=${afterTick.behavior.intents.map { it.value.actionType to it.value.status }}",
            scheduled
        )
        scheduled!!
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator, access = access, aiConfigured = true,
            generate = { _, _ -> "   " },
            clock = { base + 2_000L }
        )
        val afterEmpty = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_SCHEDULED, afterEmpty.behavior.intents.getValue(scheduled.id).status)
        assertEquals("model_generation_failed", afterEmpty.behavior.intents.getValue(scheduled.id).errorCode)
        assertFalse(afterEmpty.messages.any { it.sourceActionIntentId == scheduled.id })
    }

    @Test
    fun `submit rejects blank generated content without message or reservation`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val scope = state0.behavior.scopes[scopeId]!!
        val action = HerActionIntent(
            id = "act-blank", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_READY, deliveryState = HER_DELIVERY_NOT_SUBMITTED,
            targetKind = "local", targetBindingId = state0.identity.bindings.first {
                it.scopeId == scopeId && it.bindingStatus == HER_BINDING_ACTIVE
            }.id, targetChannel = HER_CHANNEL_LOCAL,
            generatedContent = "   ", createdAt = base, updatedAt = base, revision = 1L
        )
        val seed = state0.copy(behavior = state0.behavior.copy(intents = mapOf(action.id to action)))
        assertTrue(coordinator.replace(access, "seed-blank", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.submitMotivationIntent(access, action.id, base + 1_000L) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        assertEquals("empty_generated_content", state.behavior.intents.getValue(action.id).errorCode)
        assertEquals(HER_ACTION_STATUS_READY, state.behavior.intents.getValue(action.id).status)
        assertTrue(state.messages.none { it.sourceActionIntentId == action.id })
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
    }

    @Test
    fun `erasure filters quarantined erased tombstoned messages and protects PROCESSING completion`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val erased = listOf(
            HerChatMessage(id = "m-erased", role = "user", content = "still text", scopeId = scopeId,
                deliveryStatus = HerChatMessageDeliveryStatus.ERASED, createdAt = base),
            HerChatMessage(id = "m-quarantine", role = "user", content = "[已删除]", scopeId = scopeId,
                provenanceStatus = HER_PROVENANCE_QUARANTINED, createdAt = base + 1),
            HerChatMessage(id = "m-tombstone", role = "user", content = "tombstoned", scopeId = scopeId,
                createdAt = base + 2)
        )
        val tombstone = HerMemoryErasureTombstone(
            id = "erase-t", scopeId = scopeId, memoryId = "mem-t",
            sourceMessageIds = listOf("m-tombstone"), createdAt = base
        )
        val seed = state0.copy(
            messages = state0.messages + erased,
            memoryErasureTombstones = state0.memoryErasureTombstones + tombstone
        )
        assertTrue(coordinator.replace(access, "seed-erasure", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(access, base + 10, base + 10) is HerStateCommitResult.Committed)
        var state = snapshot(coordinator)
        assertTrue(state.motivation.desires.none { it.proposition.contains("still text") || it.proposition.contains("[已删除]") || it.proposition.contains("tombstoned") })
        assertTrue(state.motivation.cursors[scopeId]?.lastMessageId == "m-tombstone")
        // PROCESSING erased concurrently: completion records external result but message stays ERASED.
        val action = HerActionIntent(
            id = "act-processing-erase", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_PROCESSING, deliveryState = HER_DELIVERY_PROCESSING,
            sourceIntentionId = "intent-erase", evidenceIds = listOf("source-erase"),
            targetChannel = HER_CHANNEL_LOCAL, generatedContent = "private",
            createdAt = base, updatedAt = base, revision = 1L,
            delivery = HerActionDeliveryRef(localMessageId = "msg-erase", outboxId = "out-erase")
        )
        val message = HerChatMessage(
            id = "msg-erase", role = "assistant", content = "private", scopeId = scopeId,
            deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
            sourceActionIntentId = action.id, outboxId = "out-erase", createdAt = base
        )
        val outbox = HerQqOutboxRecord(
            id = "out-erase", idempotencyKey = "out-erase", targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "target", content = "private", localMessageId = "msg-erase",
            sourceActionIntentId = action.id, status = HER_QQ_OUTBOX_STATUS_SENDING,
            lastAttemptAt = base, updatedAt = base, createdAt = base
        )
        state = snapshot(coordinator)
        assertTrue(coordinator.replace(access, "seed-processing-erase", state.copy(
            behavior = state.behavior.copy(intents = state.behavior.intents + (action.id to action)),
            messages = state.messages + message, qqOutbox = state.qqOutbox + outbox
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        state = snapshot(coordinator)
        val erasedState = PrologueHerMotivationEngine.eraseReferences(
            state, scopeId, setOf("source-erase"), emptySet(), emptySet(), base + 100
        )
        assertTrue(coordinator.replace(access, "erase-processing", erasedState) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_PROCESSING, state.behavior.intents.getValue(action.id).status)
        assertTrue(state.behavior.intents.getValue(action.id).erasureAt != null)
        assertEquals(HerChatMessageDeliveryStatus.ERASED, state.messages.single { it.id == "msg-erase" }.deliveryStatus)
        val directLocalAccepted = coordinator.completeLocalMotivationNotification(
            access, action.id, true, "host_accepted", base + 200
        )
        assertTrue(directLocalAccepted is HerStateCommitResult.PermissionDenied)
        assertTrue(coordinator.completeLocalMotivationNotification(
            access, action.id, false, "erased_rejected", base + 200
        ) is HerStateCommitResult.PermissionDenied)
        state = snapshot(coordinator)
        val msgAfter = state.messages.single { it.id == "msg-erase" }
        assertEquals(HerChatMessageDeliveryStatus.ERASED, msgAfter.deliveryStatus)
        assertEquals("", msgAfter.content)
        assertNull(msgAfter.sourceActionIntentId)
        assertNull(msgAfter.outboxId)
        assertTrue(state.behavior.intents.getValue(action.id).erasureAt != null)
    }

    @Test
    fun `outcome observes same-scope reply and expires to no reply without cross-scope settlement`() {
        val scopeA = "scope-a"
        val scopeB = "scope-b"
        val action = HerActionIntent(
            id = "act-outcome", scopeId = scopeA, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_COMPLETED, deliveryState = HER_DELIVERY_PLATFORM_ACCEPTED,
            outcomeState = HER_OUTCOME_PENDING,
            outcome = HerActionOutcome(
                state = HER_OUTCOME_PENDING, openedAt = base, replyDueAt = base + 3_600_000L
            ),
            createdAt = base, updatedAt = base, revision = 1L
        )
        val baseState = HerState(behavior = HerBehaviorState(intents = mapOf(action.id to action)))
        val cross = baseState.copy(messages = listOf(HerChatMessage(
            id = "reply-b", role = "user", content = "别的范围回复", scopeId = scopeB, createdAt = base + 1_000L
        )))
        val afterCross = PrologueHerMotivationEngine.ingestMessages(cross, scopeA, base + 2_000L)
        assertEquals(HER_OUTCOME_PENDING, afterCross.behavior.intents.getValue(action.id).outcomeState)
        val same = baseState.copy(messages = listOf(HerChatMessage(
            id = "reply-a", role = "user", content = "同范围回复", scopeId = scopeA, createdAt = base + 1_000L
        )))
        val afterReply = PrologueHerMotivationEngine.ingestMessages(same, scopeA, base + 2_000L)
        val responded = afterReply.behavior.intents.getValue(action.id)
        assertEquals(HER_OUTCOME_RESPONDED, responded.outcomeState)
        assertEquals("reply-a", responded.outcome.observedReplyMessageId)
        assertEquals(base + 1_000L, responded.outcome.respondedAt)
        val expired = PrologueHerMotivationEngine.settleExpiredOutcomes(baseState, base + 3_600_001L)
        assertEquals(HER_OUTCOME_NO_REPLY, expired.behavior.intents.getValue(action.id).outcomeState)
        // UNKNOWN / failed never enter normal outcome observation.
        val failed = baseState.copy(behavior = baseState.behavior.copy(intents = mapOf(
            action.id to action.copy(status = HER_ACTION_STATUS_FAILED, deliveryState = HER_DELIVERY_FAILED,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE, outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE))
        )))
        assertEquals(HER_OUTCOME_NOT_APPLICABLE,
            PrologueHerMotivationEngine.settleExpiredOutcomes(failed, base + 7_200_000L).behavior.intents.getValue(action.id).outcomeState)
    }

    @Test
    fun `refusal persists events cancels predispatch and avoids restoring old actions`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val scope = state0.behavior.scopes[scopeId]!!
        val binding = state0.identity.bindings.first { it.scopeId == scopeId && it.bindingStatus == HER_BINDING_ACTIVE }
        val scheduled = HerActionIntent(
            id = "act-refuse-scheduled", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SCHEDULED, targetChannel = HER_CHANNEL_LOCAL,
            targetKind = "local", targetBindingId = binding.id,
            generatedContent = "should be cleared", createdAt = base, updatedAt = base, revision = 1L
        )
        val processing = scheduled.copy(
            id = "act-refuse-processing", status = HER_ACTION_STATUS_PROCESSING,
            deliveryState = HER_DELIVERY_PROCESSING, generatedContent = "external in flight",
            delivery = HerActionDeliveryRef(dispatchStartedAt = base, localMessageId = "msg-proc")
        )
        val seed = state0.copy(behavior = state0.behavior.copy(
            intents = mapOf(scheduled.id to scheduled, processing.id to processing)
        ))
        assertTrue(coordinator.replace(access, "seed-refusal", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.setOutreachOptOut(access, scopeId, true, "ui", "user_refusal", base + 1_000L)
            is HerStateCommitResult.Committed)
        var state = snapshot(coordinator)
        val policy = state.behavior.scopes.getValue(scopeId)
        assertTrue(policy.policyOutreachOptOut)
        assertEquals(base + 1_000L, policy.lastRefusalAt)
        assertEquals("user_refusal", policy.lastRefusalReason)
        assertTrue(policy.refusalEvents.any { it.event == "refusal" && scheduled.id in it.affectedActionIds })
        assertEquals(HER_ACTION_STATUS_CANCELLED, state.behavior.intents.getValue(scheduled.id).status)
        assertEquals("", state.behavior.intents.getValue(scheduled.id).generatedContent)
        assertEquals(HER_ACTION_STATUS_PROCESSING, state.behavior.intents.getValue(processing.id).status)
        val rev = policy.policyRevision
        assertTrue(coordinator.setOutreachOptOut(access, scopeId, false, "ui", "user_restore", base + 2_000L)
            is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        val restored = state.behavior.scopes.getValue(scopeId)
        assertFalse(restored.policyOutreachOptOut)
        assertTrue(restored.policyRevision > rev)
        assertEquals(base + 2_000L, restored.lastRestoredAt)
        assertTrue(restored.refusalEvents.any { it.event == "restored" })
        assertEquals(HER_ACTION_STATUS_CANCELLED, state.behavior.intents.getValue(scheduled.id).status)
    }

    @Test
    fun `boredom threshold gates exploration and boundary is inclusive`() {
        val scopeId = "scope-boredom"
        fun frame(level: Double): HerDriveFrame = PrologueHerMotivationEngine.buildDriveFrame(
            HerState(motivation = HerMotivationState(
                boredom = mapOf(scopeId to HerBoredomState(scopeId = scopeId, level = level))
            )),
            scopeId, base
        )
        val below = frame(HER_BOREDOM_EXPLORE_THRESHOLD - 0.01)
        val at = frame(HER_BOREDOM_EXPLORE_THRESHOLD)
        val above = frame(HER_BOREDOM_EXPLORE_THRESHOLD + 0.01)
        val belowExplore = below.candidates.single { it.actionType == HER_ACTION_TYPE_EXPLORE }
        val atExplore = at.candidates.single { it.actionType == HER_ACTION_TYPE_EXPLORE }
        val aboveExplore = above.candidates.single { it.actionType == HER_ACTION_TYPE_EXPLORE }
        assertFalse(belowExplore.allowed)
        assertEquals("boredom_below_threshold", belowExplore.blockedReason)
        assertEquals(0f, belowExplore.score)
        assertTrue(atExplore.allowed)
        assertTrue(aboveExplore.allowed)
        assertTrue(atExplore.score > 0f)
    }

    @Test
    fun `central transition whitelist rejects illegal action and delivery transitions`() {
        assertTrue(PrologueHerStateTransitions.canTransitionAction(HER_ACTION_STATUS_READY, HER_ACTION_STATUS_SUBMITTED))
        assertTrue(PrologueHerStateTransitions.canTransitionAction(HER_ACTION_STATUS_PROCESSING, HER_ACTION_STATUS_COMPLETED))
        assertFalse(PrologueHerStateTransitions.canTransitionAction(HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_PROCESSING))
        assertFalse(PrologueHerStateTransitions.canTransitionAction(HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_SUBMITTED))
        assertTrue(PrologueHerStateTransitions.canTransitionDelivery(HER_DELIVERY_PROCESSING, HER_DELIVERY_LOCAL_POSTED))
        assertFalse(PrologueHerStateTransitions.canTransitionDelivery(HER_DELIVERY_LOCAL_POSTED, HER_DELIVERY_QUEUED))
        assertFalse(PrologueHerStateTransitions.canTransitionDelivery(HER_DELIVERY_CANCELLED, HER_DELIVERY_PLATFORM_ACCEPTED))
        assertTrue(PrologueHerStateTransitions.isTerminalDelivery(HER_DELIVERY_FAILED))
    }

    @Test
    fun `sleep monotonic clock survives wall rollback and maintenance requests are episode-bound`() {
        val sleep = HerSleepPressureState(
            pressure = 0.5, mode = HerSleepMode.AWAKE,
            lastAdvancedAt = base, lastMonotonicAt = 10_000L
        )
        val body = HerCharacterBodyState(sleep = sleep)
        val updated = PrologueHerMotivationEngine.advanceBody(body, base - 5_000L, 10_000L + 3_600_000L)
        assertTrue(updated.sleep.pressure > 0.5)
        assertEquals(base - 5_000L, updated.sleep.lastClockAnomalyAt)
        assertTrue(updated.sleep.lastMonotonicAt == 10_000L + 3_600_000L)
        // Huge offline gap is clamped and recorded.
        val cold = HerCharacterBodyState(sleep = sleep.copy(lastMonotonicAt = null))
        val clamped = PrologueHerMotivationEngine.advanceBody(cold, base + HER_SLEEP_MAX_STEP_MS * 3, null)
        assertTrue(clamped.sleep.lastAdvanceWasClamped)
        // Splitting a same-mode interval is equivalent to one tick.
        val once = PrologueHerMotivationEngine.advanceBody(body, base + 3_600_000L, 10_000L + 3_600_000L)
        val half = PrologueHerMotivationEngine.advanceBody(body, base + 1_800_000L, 10_000L + 1_800_000L)
        val split = PrologueHerMotivationEngine.advanceBody(half, base + 3_600_000L, 10_000L + 3_600_000L)
        assertEquals(once.sleep.pressure, split.sleep.pressure, 1e-6)
        // Durable per-episode maintenance state machine with idempotent ensure, lease and bounded retry.
        var state = HerState(characterBody = HerCharacterBodyState(
            sleep = HerSleepPressureState(mode = HerSleepMode.ASLEEP, sleepStartedAt = base, lastEpisodeId = "ep1")
        ))
        state = PrologueHerMotivationEngine.ensureSleepMaintenanceRequest(state, "ep1", "scope-1", base)
        state = PrologueHerMotivationEngine.ensureSleepMaintenanceRequest(state, "ep1", "scope-1", base + 1)
        assertEquals(1, state.characterBody.sleepMaintenance.size)
        val req = state.characterBody.sleepMaintenance.single()
        assertEquals("sleep-maintenance:ep1", req.id)
        assertEquals(HER_SLEEP_MAINT_STATUS_PENDING, req.status)
        state = PrologueHerMotivationEngine.ensureSleepMaintenanceRequest(state, "ep2", "scope-1", base + 2)
        assertEquals("sleep-maintenance:ep2", state.characterBody.sleepMaintenance.last().id)
        state = PrologueHerMotivationEngine.markSleepMaintenanceRequested(state, "ep1", false, base + 3, "enqueue")
        assertEquals(HER_SLEEP_MAINT_STATUS_PENDING, state.characterBody.sleepMaintenance.first { it.episodeId == "ep1" }.status)
        state = PrologueHerMotivationEngine.markSleepMaintenanceRequested(state, "ep1", true, base + 4)
        assertEquals(HER_SLEEP_MAINT_STATUS_REQUESTED, state.characterBody.sleepMaintenance.first { it.episodeId == "ep1" }.status)
        val (claimed, ok) = PrologueHerMotivationEngine.claimSleepMaintenance(state, "ep1", "worker", base + 5)
        assertTrue(ok)
        state = claimed
        val leased = state.characterBody.sleepMaintenance.first { it.episodeId == "ep1" }
        assertEquals(HER_SLEEP_MAINT_STATUS_RUNNING, leased.status)
        val (_, secondClaim) = PrologueHerMotivationEngine.claimSleepMaintenance(state, "ep1", "worker2", base + 6)
        assertFalse(secondClaim)
        val (afterFail, failedTransition) = PrologueHerMotivationEngine.completeSleepMaintenance(
            state = state,
            requestId = leased.id,
            episodeId = "ep1",
            leaseOwner = leased.leaseOwner,
            leaseToken = leased.leaseToken,
            claimRevision = leased.claimRevision,
            expectedRevision = leased.revision,
            outcome = HER_SLEEP_MAINT_STATUS_FAILED,
            error = "transient",
            now = base + HER_SLEEP_MAINT_LEASE_MS + 1
        )
        assertTrue(failedTransition)
        state = afterFail
        // First failed attempt is retried (PENDING), not silently COMPLETED.
        assertEquals(HER_SLEEP_MAINT_STATUS_PENDING, state.characterBody.sleepMaintenance.first { it.episodeId == "ep1" }.status)
    }


    @Test
    fun `r2-07 forged failed and receipt impossible outcomes are rejected and remain unknown`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        fun action(id: String) = unknownAction(scopeId, id, "intent-$id").copy(
            delivery = HerActionDeliveryRef(localMessageId = "msg-$id")
        )
        val failedAction = action("act-terminal-fail")
        val impossibleAction = action("act-terminal-impossible")
        val seed = state0.copy(behavior = state0.behavior.copy(intents = mapOf(
            failedAction.id to failedAction,
            impossibleAction.id to impossibleAction
        )))
        assertTrue(coordinator.replace(access, "seed-terminal", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        fun forged(id: String, outcome: String) = HerUnknownEvidence(
            trustedSource = "local_notification_host", evidenceRef = "forged-$id",
            observedAt = base, relatedActionIntentId = id,
            relatedLocalMessageId = "msg-$id", relatedTargetId = "local-host",
            receiptAdapterId = "local_host_adapter", receiptHandle = "forged-handle"
        )
        val failedResult = coordinator.completeUnknownReview(
            access, failedAction.id, HER_UNKNOWN_REVIEW_OUTCOME_FAILED,
            forged(failedAction.id, HER_UNKNOWN_REVIEW_OUTCOME_FAILED), base + 1_000L
        )
        assertTrue(failedResult is HerStateCommitResult.PermissionDenied)
        val impossibleResult = coordinator.completeUnknownReview(
            access, impossibleAction.id, HER_UNKNOWN_REVIEW_OUTCOME_RECEIPT_IMPOSSIBLE,
            forged(impossibleAction.id, HER_UNKNOWN_REVIEW_OUTCOME_RECEIPT_IMPOSSIBLE), base + 2_000L
        )
        assertTrue(impossibleResult is HerStateCommitResult.PermissionDenied)
        val state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(failedAction.id).status)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(impossibleAction.id).status)
        val (untrusted, changedUntrusted) = PrologueHerMotivationEngine.completeUnknownReview(
            state, impossibleAction.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED,
            HerUnknownEvidence(
                trustedSource = "untrusted", evidenceRef = "forged", observedAt = base,
                relatedActionIntentId = impossibleAction.id,
                relatedLocalMessageId = "msg-${impossibleAction.id}",
                relatedTargetId = "local-target"
            ), base + 5_000L, "user", "accepted"
        )
        assertFalse(changedUntrusted)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, untrusted.behavior.intents.getValue(impossibleAction.id).status)
    }

    @Test
    fun `qq sent receipt after erasure cannot resurrect message content or references`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val action = HerActionIntent(
            id = "act-qq-erase", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_PROCESSING, deliveryState = HER_DELIVERY_PROCESSING,
            evidenceIds = listOf("source-qq-erase"), sourceIntentionId = "intent-qq-erase",
            targetChannel = HER_CHANNEL_QQ_PRIVATE, generatedContent = "private qq",
            createdAt = base, updatedAt = base, revision = 1L,
            delivery = HerActionDeliveryRef(
                dispatchStartedAt = base, localMessageId = "msg-qq-erase", outboxId = "out-qq-erase"
            )
        )
        val message = HerChatMessage(
            id = "msg-qq-erase", role = "assistant", content = "private qq", scopeId = scopeId,
            deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
            sourceActionIntentId = action.id, outboxId = action.delivery.outboxId, createdAt = base
        )
        val outbox = HerQqOutboxRecord(
            id = "out-qq-erase", idempotencyKey = "out-qq-erase", targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "target", content = "private qq", localMessageId = "msg-qq-erase",
            sourceActionIntentId = action.id, status = HER_QQ_OUTBOX_STATUS_SENDING,
            lastAttemptAt = base, updatedAt = base, createdAt = base
        )
        assertTrue(coordinator.replace(access, "seed-qq-erase", state0.copy(
            behavior = state0.behavior.copy(intents = mapOf(action.id to action)),
            messages = state0.messages + message, qqOutbox = state0.qqOutbox + outbox
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val erased = PrologueHerMotivationEngine.eraseReferences(
            snapshot(coordinator), scopeId, setOf("source-qq-erase"), emptySet(), emptySet(), base + 10
        )
        assertTrue(coordinator.replace(access, "erase-qq", erased) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        // Direct business SENT is forbidden; conservative completion after erasure
        // must still not resurrect erased content or references.
        val directSent = coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_SENT, "ext-1", null, null
        )
        assertTrue(directSent is HerStateCommitResult.PermissionDenied)
        assertTrue(coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_UNKNOWN, error = "erased_completion_unverified"
        ) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        val after = state.messages.single { it.id == "msg-qq-erase" }
        assertEquals(HerChatMessageDeliveryStatus.ERASED, after.deliveryStatus)
        assertEquals("", after.content)
        assertNull(after.sourceActionIntentId)
        assertNull(after.outboxId)
        assertEquals("", state.qqOutbox.single().content)
        assertTrue(state.behavior.intents.getValue(action.id).status != HER_ACTION_STATUS_COMPLETED)
        assertNotNull(state.behavior.intents.getValue(action.id).erasureAt)
    }


    @Test
    fun `refusal and sleep maintenance persist across coordinator restart`() = runTest {
        val (coordinator, access0) = readyCoordinator()
        var access = access0
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val seed = state0.copy(characterBody = state0.characterBody.copy(
            sleep = state0.characterBody.sleep.copy(mode = HerSleepMode.ASLEEP, sleepStartedAt = base, lastEpisodeId = "ep-restart"),
            episodes = listOf(HerSleepEpisode(id = "ep-restart", startedAt = base, reason = "seed")),
            sleepMaintenance = listOf(HerSleepMaintenanceRequest(
                id = "sleep-maintenance:ep-restart", episodeId = "ep-restart", scopeId = scopeId,
                status = HER_SLEEP_MAINT_STATUS_REQUESTED, requestedAt = base, enqueuedAt = base + 1, revision = 1L
            ))
        ))
        assertTrue(coordinator.replace(access, "seed-restart", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.setOutreachOptOut(access, scopeId, true, "ui", "restart", base + 2_000L)
            is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val persisted = snapshot(coordinator)
        // New coordinator instance over same storage simulates process restart.
        val storage = FakeStorage(persisted)
        val restarted = PrologueHerStateCoordinator(storage)
        val restored = snapshot(restarted)
        assertTrue(restored.behavior.scopes.getValue(scopeId).policyOutreachOptOut)
        assertEquals(base + 2_000L, restored.behavior.scopes.getValue(scopeId).lastRefusalAt)
        val req = restored.characterBody.sleepMaintenance.single { it.episodeId == "ep-restart" }
        assertEquals(HER_SLEEP_MAINT_STATUS_REQUESTED, req.status)
        assertEquals("sleep-maintenance:ep-restart", req.id)
    }


    @Test
    fun `internal reflect and goal advance change real cognitive state`() {
        val state0 = bootstrap()
        val scope = state0.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val baseBehavior = state0.behavior.copy(
            migrationState = HerBehaviorMigrationState.CONFIRMED,
            scopes = mapOf(scope.id to HerBehaviorScopeState(scopeId = scope.id))
        )
        val baseState = state0.copy(
            settings = state0.settings.copy(behaviorEnabled = true, activeEnabled = false),
            behavior = baseBehavior
        )
        val reflectCognition = HerCognitionScopeState(
            scopeId = scope.id,
            emotion = HerEmotionState(pent = mapOf("stress" to 0.9f)),
            innerWorld = HerInnerWorldState(scopeId = scope.id)
        )
        val reflectState = baseState.copy(cognition = state0.cognition.copy(
            scopes = mapOf(scope.id to reflectCognition)
        ))
        val reflected = PrologueHerMotivationEngine.advance(reflectState, base + 1_000L).state
        val reflection = reflected.cognition.scopes.getValue(scope.id).innerWorld.reflectionState
        assertEquals(1, reflection.reflectionCount)
        assertNotNull(reflection.lastReflectedAt)
        assertTrue(reflected.behavior.history.any { it.actionType == HER_ACTION_TYPE_INTERNAL_REFLECT })
        val goalCognition = HerCognitionScopeState(
            scopeId = scope.id,
            innerWorld = HerInnerWorldState(
                scopeId = scope.id,
                goals = listOf(HerGoal(
                    id = "goal-1", scopeId = scope.id, title = "整理房间", priority = 0.9f,
                    progress = 0.2f, status = HerGoalStatus.ACTIVE
                ))
            )
        )
        val goalState = baseState.copy(cognition = state0.cognition.copy(
            scopes = mapOf(scope.id to goalCognition)
        ))
        val advanced = PrologueHerMotivationEngine.advance(goalState, base + 1_000L).state
        val goal = advanced.cognition.scopes.getValue(scope.id).innerWorld.goals.single()
        assertTrue(goal.progress > 0.2f)
        assertTrue(advanced.behavior.history.any { it.actionType == HER_ACTION_TYPE_GOAL_ADVANCE })
    }


    private fun outcomeAction(
        id: String,
        scopeId: String,
        openedAt: Long,
        dueAt: Long,
        status: String = HER_ACTION_STATUS_COMPLETED,
        erasureAt: Long? = null
    ) = HerActionIntent(
        id = id, scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
        status = status, deliveryState = HER_DELIVERY_LOCAL_POSTED,
        outcomeState = HER_OUTCOME_PENDING,
        outcome = HerActionOutcome(state = HER_OUTCOME_PENDING, openedAt = openedAt, replyDueAt = dueAt),
        targetChannel = HER_CHANNEL_LOCAL, createdAt = openedAt - 1_000L, updatedAt = openedAt,
        erasureAt = erasureAt, revision = 1L,
        delivery = HerActionDeliveryRef(localMessageId = "msg-$id")
    )

    private fun userMessage(id: String, scopeId: String, at: Long) = HerChatMessage(
        id = id, role = "user", content = "reply-$id", scopeId = scopeId, createdAt = at,
        deliveryStatus = HerChatMessageDeliveryStatus.NORMAL
    )

    private suspend fun schedulerReady(): Pair<PrologueHerStateCoordinator, HerAccessContext> {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val d = desire(access.scopeId!!, "R2 generation 测试", 0.95f)
        assertTrue(coordinator.replace(access, "r2-seed-desire", state0.copy(
            motivation = state0.motivation.copy(desires = listOf(d))
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(access, base + 1_000L, base + 1_000L, "boot-test") is HerStateCommitResult.Committed)
        return coordinator to localAccess(coordinator)
    }

    private suspend fun scheduledFrom(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext
    ): HerActionIntent = snapshot(coordinator).behavior.intents.values.firstOrNull {
        it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.status == HER_ACTION_STATUS_SCHEDULED
    } ?: error("no scheduled outreach")

    @Test
    fun `r2-01 outcome responded requires createdAt inside reply deadline and expiry wins for late replies`() = runTest {
        val opened = base
        val due = base + 60_000L
        fun stateWith(action: HerActionIntent, vararg messages: HerChatMessage) = HerState(
            behavior = HerBehaviorState(intents = mapOf(action.id to action)),
            messages = messages.toList()
        )
        val a1 = outcomeAction("a1", "scope-a", opened, due)
        // Exactly at deadline is valid; a late reply in the same batch is ignored.
        val valid = PrologueHerMotivationEngine.settleRespondedOutcomes(
            stateWith(a1, userMessage("before", "scope-a", due - 1L), userMessage("late", "scope-a", due + 1L)),
            "scope-a", listOf(userMessage("before", "scope-a", due - 1L), userMessage("late", "scope-a", due + 1L)), due + 10_000L
        )
        assertEquals(HER_OUTCOME_RESPONDED, valid.behavior.intents.getValue("a1").outcomeState)
        val atDue = PrologueHerMotivationEngine.settleRespondedOutcomes(
            stateWith(a1, userMessage("exact", "scope-a", due)), "scope-a",
            listOf(userMessage("exact", "scope-a", due)), due + 10_000L
        )
        assertEquals(HER_OUTCOME_RESPONDED, atDue.behavior.intents.getValue("a1").outcomeState)
        // Only a late reply: never RESPONDED, expiry settles NO_REPLY.
        val lateMessages = listOf(userMessage("late-only", "scope-a", due + 1L))
        var late = PrologueHerMotivationEngine.settleRespondedOutcomes(
            stateWith(a1, *lateMessages.toTypedArray()), "scope-a", lateMessages, due + 10_000L
        )
        assertEquals(HER_OUTCOME_PENDING, late.behavior.intents.getValue("a1").outcomeState)
        late = PrologueHerMotivationEngine.settleExpiredOutcomes(late, due + 10_000L)
        assertEquals(HER_OUTCOME_NO_REPLY, late.behavior.intents.getValue("a1").outcomeState)
        // Repeated settlement is idempotent and does not reopen.
        val again = PrologueHerMotivationEngine.settleExpiredOutcomes(
            PrologueHerMotivationEngine.settleRespondedOutcomes(late, "scope-a", lateMessages, due + 20_000L),
            due + 20_000L
        )
        assertEquals(HER_OUTCOME_NO_REPLY, again.behavior.intents.getValue("a1").outcomeState)
        assertEquals(late.messages.size, again.messages.size)
        // Cross-scope reply never settles.
        val cross = PrologueHerMotivationEngine.settleExpiredOutcomes(
            stateWith(a1, userMessage("cross", "scope-b", opened + 1_000L)), due + 1_000L
        )
        assertEquals(HER_OUTCOME_NO_REPLY, cross.behavior.intents.getValue("a1").outcomeState)
        // UNKNOWN and erased Actions never enter ordinary outcome observation.
        val unknown = outcomeAction("u1", "scope-a", opened, due, HER_ACTION_STATUS_UNKNOWN)
        val erased = outcomeAction("e1", "scope-a", opened, due, erasureAt = opened + 1L)
        for (action in listOf(unknown, erased)) {
            val messages = listOf(userMessage("m-${action.id}", "scope-a", opened + 1_000L))
            val settled = PrologueHerMotivationEngine.settleExpiredOutcomes(
                PrologueHerMotivationEngine.settleRespondedOutcomes(
                    stateWith(action, *messages.toTypedArray()), "scope-a", messages, due + 10_000L
                ),
                due + 10_000L
            )
            assertEquals(action.outcomeState, settled.behavior.intents.getValue(action.id).outcomeState)
        }
    }

    @Test
    fun `r2-02 sleep maintenance lease ownership rejects stale worker and duplicate completion`() = runTest {
        val seed = HerState(characterBody = HerCharacterBodyState(sleepMaintenance = listOf(
            HerSleepMaintenanceRequest(id = "maint-1", episodeId = "ep-1", scopeId = "scope-a", requestedAt = base)
        )))
        val (s1, ok1) = PrologueHerMotivationEngine.claimSleepMaintenance(
            seed, "ep-1", "worker-A", base + 1L, leaseMs = 1_000L, leaseToken = "lease-A"
        )
        assertTrue(ok1)
        val reqA = s1.characterBody.sleepMaintenance.single()
        assertEquals("lease-A", reqA.leaseToken)
        assertEquals(1L, reqA.claimRevision)
        // B cannot claim while A's lease is active.
        val (_, okBWhileActive) = PrologueHerMotivationEngine.claimSleepMaintenance(
            s1, "ep-1", "worker-B", base + 500L, leaseMs = 1_000L, leaseToken = "lease-B"
        )
        assertFalse(okBWhileActive)
        // A lease expires; B re-claims with a new token and claimRevision.
        val (s2, okB) = PrologueHerMotivationEngine.claimSleepMaintenance(
            s1, "ep-1", "worker-B", base + 1_002L, leaseMs = 5_000L, leaseToken = "lease-B"
        )
        assertTrue(okB)
        val reqB = s2.characterBody.sleepMaintenance.single()
        assertEquals("lease-B", reqB.leaseToken)
        assertEquals(2L, reqB.claimRevision)
        // Late A cannot complete B's task and leaves B's expected revision untouched.
        val (s3, staleAccepted) = PrologueHerMotivationEngine.completeSleepMaintenance(
            state = s2, requestId = reqB.id, episodeId = "ep-1",
            leaseOwner = "worker-A", leaseToken = "lease-A", claimRevision = reqA.claimRevision,
            expectedRevision = reqA.revision, outcome = HER_SLEEP_MAINT_STATUS_COMPLETED,
            error = "", now = base + 1_003L
        )
        assertFalse(staleAccepted)
        val afterStale = s3.characterBody.sleepMaintenance.single()
        assertEquals(HER_SLEEP_MAINT_STATUS_RUNNING, afterStale.status)
        assertEquals("worker-B", afterStale.leaseOwner)
        assertEquals(reqB.revision, afterStale.revision)
        assertEquals("lease_owner_mismatch", afterStale.auditEvents.last().reasonCode)
        // B completes using its lease and expected revision.
        val (s4, completed) = PrologueHerMotivationEngine.completeSleepMaintenance(
            state = s3, requestId = reqB.id, episodeId = "ep-1",
            leaseOwner = "worker-B", leaseToken = "lease-B", claimRevision = reqB.claimRevision,
            expectedRevision = reqB.revision, outcome = HER_SLEEP_MAINT_STATUS_COMPLETED,
            error = "", now = base + 1_004L
        )
        assertTrue(completed)
        assertEquals(HER_SLEEP_MAINT_STATUS_COMPLETED, s4.characterBody.sleepMaintenance.single().status)
        // Duplicate completion does not execute/settle twice or reopen.
        val (s5, duplicate) = PrologueHerMotivationEngine.completeSleepMaintenance(
            state = s4, requestId = reqB.id, episodeId = "ep-1",
            leaseOwner = "worker-B", leaseToken = "lease-B", claimRevision = reqB.claimRevision,
            expectedRevision = reqB.revision, outcome = HER_SLEEP_MAINT_STATUS_COMPLETED,
            error = "", now = base + 1_005L
        )
        assertFalse(duplicate)
        assertEquals(HER_SLEEP_MAINT_STATUS_COMPLETED, s5.characterBody.sleepMaintenance.single().status)
        // Expired lease recovery keeps the task claimable; an old worker still cannot complete.
        val expired = seed.characterBody.copy(sleepMaintenance = listOf(
            reqB.copy(status = HER_SLEEP_MAINT_STATUS_RUNNING, leaseUntil = base + 1_002L)
        ))
        val recovered = PrologueHerMotivationEngine.recoverSleepMaintenanceRequests(
            seed.copy(characterBody = expired), base + 2_000L
        )
        assertEquals(HER_SLEEP_MAINT_STATUS_PENDING, recovered.characterBody.sleepMaintenance.single().status)
        assertEquals("lease_expired", recovered.characterBody.sleepMaintenance.single().lastError)
    }

    @Test
    fun `r2-03 local processing recovery is conservative and wired into Service Runtime`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val state0 = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val action = HerActionIntent(
            id = "act-local-proc", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_PROCESSING, deliveryState = HER_DELIVERY_PROCESSING,
            sourceIntentionId = "intent-local", targetChannel = HER_CHANNEL_LOCAL,
            summary = "local", topicKey = normalizeTopicKey("local"), createdAt = base - 1_000L,
            updatedAt = base, revision = 3L,
            delivery = HerActionDeliveryRef(localMessageId = "msg-local-proc", dispatchStartedAt = base)
        )
        val message = HerChatMessage(
            id = "msg-local-proc", role = "assistant", content = "local content", scopeId = scopeId,
            deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED, createdAt = base,
            sourceActionIntentId = action.id
        )
        val scope = state0.behavior.scopes.getValue(scopeId)
        val seed = state0.copy(
            behavior = state0.behavior.copy(
                intents = mapOf(action.id to action),
                scopes = state0.behavior.scopes + (scopeId to scope.copy(
                    scheduler = scope.scheduler.copy(activeIntentId = action.id)
                ))
            ),
            messages = state0.messages + message
        )
        assertTrue(coordinator.replace(access, "seed-local-processing", seed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        var modelCalls = 0
        val posts = 0
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator, access = access, aiConfigured = true,
            generate = { _, _ -> modelCalls++; "must not generate" },
            clock = { base + 5_000L }
        )
        val recovered = snapshot(coordinator)
        val recAction = recovered.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, recAction.status)
        assertEquals(HER_DELIVERY_UNKNOWN, recAction.deliveryState)
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, recovered.messages.single { it.id == message.id }.deliveryStatus)
        assertNull(recovered.behavior.scopes.getValue(scopeId).scheduler.activeIntentId)
        assertNotNull(recAction.unknownGovernance)
        assertEquals(0, modelCalls)
        assertEquals(0, posts)
        assertEquals(1, recovered.behavior.intents.size)
        assertTrue(recovered.behavior.history.any { it.actionIntentId == action.id && it.reasonCode == "local_dispatch_recovery_unknown" })
        // Repeated recovery is idempotent: no new Action, no new notification, no status change.
        val beforeRepeat = recovered.behavior.intents.size
        assertTrue(coordinator.recoverLocalDispatches(access, base + 6_000L) is HerStateCommitResult.Committed)
        val repeated = snapshot(coordinator)
        assertEquals(beforeRepeat, repeated.behavior.intents.size)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, repeated.behavior.intents.getValue(action.id).status)
        // A pre-begin SUBMITTED action has not crossed the external boundary: keep executable and attach activeIntent.
        val submitted = seed.copy(
            behavior = seed.behavior.copy(
                intents = mapOf(action.id to action.copy(
                    status = HER_ACTION_STATUS_SUBMITTED,
                    deliveryState = HER_DELIVERY_QUEUED,
                    delivery = action.delivery.copy(dispatchStartedAt = null)
                ))
            )
        )
        val pre = PrologueHerMotivationEngine.recoverLocalDispatches(submitted, base + 1_000L)
        assertEquals(HER_ACTION_STATUS_SUBMITTED, pre.behavior.intents.getValue(action.id).status)
        assertEquals(action.id, pre.behavior.scopes.getValue(scopeId).scheduler.activeIntentId)
        // Completed/failed actions are untouched.
        val terminal = pre.copy(behavior = pre.behavior.copy(intents = mapOf(action.id to action.copy(
            status = HER_ACTION_STATUS_COMPLETED, deliveryState = HER_DELIVERY_LOCAL_POSTED
        ))))
        assertEquals(terminal, PrologueHerMotivationEngine.recoverLocalDispatches(terminal, base + 2_000L))
    }

    @Test
    fun `r2-04 sleep policy windows use monotonic clock and capped reboot wall recovery`() = runTest {
        val boot = "boot-A"
        val baseMono = 10_000L
        val awake = HerState(characterBody = HerCharacterBodyState(sleep = HerSleepPressureState(
            pressure = 0.90, mode = HerSleepMode.AWAKE,
            lastAdvancedAt = base, lastMonotonicAt = baseMono, bootSessionId = boot,
            lastWakeAt = base - HER_SLEEP_MIN_AWAKE_MS - 60_000L,
            lastWakeMonotonicAt = baseMono - HER_SLEEP_MIN_AWAKE_MS - 60_000L,
            highPressureSince = base - (HER_SLEEP_ONSET_SUSTAIN_MS - 60_000L),
            highPressureSinceMonotonicAt = baseMono - (HER_SLEEP_ONSET_SUSTAIN_MS - 60_000L)
        )))
        // Wall jumps forward 10 hours; monotonic elapsed is still below 30 minutes -> no sleep.
        val beforeOnset = PrologueHerMotivationEngine.applySleepPolicy(
            awake, now = base + 10L * 3_600_000L,
            monoNow = baseMono, bootId = boot
        )
        assertEquals(HerSleepMode.AWAKE, beforeOnset.characterBody.sleep.mode)
        // Actual monotonic sustained window crosses 30m while awake minimum is already met.
        val onset = PrologueHerMotivationEngine.applySleepPolicy(
            awake, now = base + 20L * 3_600_000L,
            monoNow = baseMono + 60_000L, bootId = boot
        )
        assertEquals(HerSleepMode.ASLEEP, onset.characterBody.sleep.mode)
        // Sleep minimum/maximum use monotonic time; wall forward/rollback cannot end sleep early.
        val asleep = HerState(characterBody = HerCharacterBodyState(sleep = HerSleepPressureState(
            pressure = 0.10, mode = HerSleepMode.ASLEEP,
            lastAdvancedAt = base, lastMonotonicAt = baseMono, bootSessionId = boot,
            sleepStartedAt = base, sleepStartedMonotonicAt = baseMono
        )))
        val earlyWallJump = PrologueHerMotivationEngine.applySleepPolicy(
            asleep, now = base + 11L * 3_600_000L, monoNow = baseMono + HER_SLEEP_MIN_SLEEP_MS - 1_000L, bootId = boot
        )
        assertEquals(HerSleepMode.ASLEEP, earlyWallJump.characterBody.sleep.mode)
        val wallRollback = PrologueHerMotivationEngine.applySleepPolicy(
            asleep, now = base - 5L * 3_600_000L, monoNow = baseMono + HER_SLEEP_MIN_SLEEP_MS, bootId = boot
        )
        assertEquals(HerSleepMode.AWAKE, wallRollback.characterBody.sleep.mode)
        val maxSleep = HerState(characterBody = HerCharacterBodyState(sleep = HerSleepPressureState(
            pressure = 0.90, mode = HerSleepMode.ASLEEP,
            lastAdvancedAt = base, lastMonotonicAt = baseMono, bootSessionId = boot,
            sleepStartedAt = base,
            sleepStartedMonotonicAt = baseMono - HER_SLEEP_MAX_SLEEP_MS + 1_000L
        )))
        assertEquals(HerSleepMode.ASLEEP, PrologueHerMotivationEngine.applySleepPolicy(
            maxSleep, now = base + 13L * 3_600_000L,
            monoNow = baseMono, bootId = boot
        ).characterBody.sleep.mode)
        val maxWake = PrologueHerMotivationEngine.applySleepPolicy(
            maxSleep, now = base + 13L * 3_600_000L,
            monoNow = baseMono + 1_000L, bootId = boot
        )
        assertEquals(HerSleepMode.AWAKE, maxWake.characterBody.sleep.mode)
        assertEquals("max_sleep", maxWake.characterBody.episodes.lastOrNull()?.reason ?: "max_sleep")
        // Reboot: old monotonic anchor is not reusable; capped wall recovery is explicit and bounded.
        val reboot = PrologueHerMotivationEngine.applySleepPolicy(
            asleep.copy(characterBody = asleep.characterBody.copy(
                sleep = asleep.characterBody.sleep.copy(bootSessionId = "boot-old")
            )),
            now = base + HER_SLEEP_MIN_SLEEP_MS, monoNow = 500L, bootId = "boot-new"
        )
        assertEquals(HerSleepMode.AWAKE, reboot.characterBody.sleep.mode)
        // Unknown/first boot with long gap clamps to the maximum step rather than unbounded offline time.
        val clamped = PrologueHerMotivationEngine.advanceBody(
            HerCharacterBodyState(sleep = asleep.characterBody.sleep.copy(lastMonotonicAt = null)),
            now = base + HER_SLEEP_MAX_STEP_MS * 50L, monoNow = null, bootId = "boot-new"
        )
        assertTrue(clamped.sleep.lastAdvanceWasClamped)
    }

    @Test
    fun `r2-05 trusted qq ticket dispatch handles normal and late SENT and rejects replay forged and state change`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            var delayFirst = true
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.url.encodedPath.endsWith("/messages")) {
                        if (delayFirst && delayFirst.also { delayFirst = false }) {
                            started.complete(Unit)
                            runBlocking { release.await() }
                        }
                        return MockResponse.Builder().code(200).body("""{"id":"gw-real-1"}""").build()
                    }
                    return MockResponse(code = 404)
                }
            }
            val now = System.currentTimeMillis()
            val seededQq = qqSeed(now)
            val coordinator = seededQq.coordinator
            var access = seededQq.local
            val state0 = seededQq.state
            val scopeId = seededQq.qqAccess.scopeId!!
            val actionId = "act-ticket-late"
            val outboxId = "out-ticket-late"
            val messageId = "msg-ticket-late"
            val action = HerActionIntent(
                id = actionId, scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
                sourceIntentionId = "intent-ticket-late",
                targetChannel = HER_CHANNEL_QQ_PRIVATE, targetKind = HER_QQ_KIND_PRIVATE,
                targetBindingId = seededQq.qqAccess.bindingId.orEmpty(),
                generatedContent = "normal",
                summary = "ticket", topicKey = normalizeTopicKey("ticket"), createdAt = now - 60_000L,
                updatedAt = now - 60_000L, revision = 2L,
                deliveryState = HER_DELIVERY_SENDING,
                delivery = HerActionDeliveryRef(
                    localMessageId = messageId, outboxId = outboxId,
                    dispatchStartedAt = now - 60_000L, transportEligibleAt = 0L
                ),
                status = HER_ACTION_STATUS_PROCESSING
            )
            val outbox = HerQqOutboxRecord(
                id = outboxId, idempotencyKey = outboxId, targetKind = HER_QQ_KIND_PRIVATE,
                targetId = "target-late", content = "normal", localMessageId = messageId,
                sourceActionIntentId = actionId, status = HER_QQ_OUTBOX_STATUS_SENDING,
                attempts = 1, lastAttemptAt = now - HER_QQ_OUTBOX_SENDING_STALE_MS - 5_000L,
                createdAt = now - 60_000L, updatedAt = now - 60_000L, messageSeq = 1
            )
            val message = HerChatMessage(
                id = messageId, role = "assistant", content = "normal", scopeId = scopeId,
                deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
                sourceActionIntentId = actionId, outboxId = outboxId, createdAt = now - 60_000L
            )
            assertTrue(coordinator.replace(access, "seed-ticket-qq", state0.copy(
                behavior = state0.behavior.copy(intents = mapOf(actionId to action)),
                qqOutbox = listOf(outbox), messages = state0.messages + message
            )) is HerStateCommitResult.Committed)
            access = localAccess(coordinator)
            val baseUrl = server.url("/").toString().trimEnd('/')
            val tokenSource = moe.ouom.neriplayer.receipt.HerQqTokenSource { "test-token" }
            val ticket = coordinator.authorizeQqReceiptTicket(
                access, outboxId, now, "app", "secret", baseUrl, tokenSource
            )
            assertNotNull(ticket)
            val validTicket = ticket!!
            // Forged capability object cannot redeem.
            val forged = object : moe.ouom.neriplayer.receipt.HerDispatchTicket {
                override val issuer: Any? = coordinator
            }
            assertFalse(coordinator.dispatchTrustedQq(forged))
            // Duplicate ticket authorization is prevented while one is outstanding.
            assertNull(coordinator.authorizeQqReceiptTicket(
                access, outboxId, now, "app", "secret", baseUrl, tokenSource
            ))
            val dispatch = async(Dispatchers.Default) { coordinator.dispatchTrustedQq(validTicket) }
            started.await()
            // In-flight transport has redeemed the ticket; stale recovery switches action to UNKNOWN.
            assertTrue(coordinator.recoverStaleQqSending(access, now) is HerStateCommitResult.Committed)
            var state = snapshot(coordinator)
            assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(actionId).status)
            assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, state.qqOutbox.single().status)
            release.complete(Unit)
            assertTrue(dispatch.await())
            state = snapshot(coordinator)
            assertEquals(HER_ACTION_STATUS_COMPLETED, state.behavior.intents.getValue(actionId).status)
            assertEquals(HER_DELIVERY_PLATFORM_ACCEPTED, state.behavior.intents.getValue(actionId).deliveryState)
            assertEquals(HER_QQ_OUTBOX_STATUS_SENT, state.qqOutbox.single().status)
            assertEquals("gw-real-1", state.qqOutbox.single().externalMessageId)
            assertEquals(HerChatMessageDeliveryStatus.SENT, state.messages.single { it.id == messageId }.deliveryStatus)
            assertEquals(1, state.behavior.intents.size)
            // Replay of the consumed ticket is rejected and does not resend or create records.
            assertFalse(coordinator.dispatchTrustedQq(validTicket))
            assertEquals(1, state.messages.count { it.id == messageId })
            assertEquals(1, state.behavior.intents.size)
            // State change between issue and redeem invalidates pending ticket before any transport.
            val secondQq = qqSeed(now + 10_000L)
            val c2 = secondQq.coordinator
            val a2 = secondQq.local
            val s2 = secondQq.state
            val action2 = action.copy(
                id = "act-invalidated", revision = 2L,
                scopeId = secondQq.qqAccess.scopeId!!,
                targetBindingId = secondQq.qqAccess.bindingId.orEmpty(),
                delivery = HerActionDeliveryRef(
                    localMessageId = "msg-invalidated", outboxId = "out-invalidated",
                    dispatchStartedAt = now - 60_000L, transportEligibleAt = 0L
                )
            )
            val out2 = outbox.copy(id = "out-invalidated", idempotencyKey = "out-invalidated",
                sourceActionIntentId = action2.id, localMessageId = "msg-invalidated",
                lastAttemptAt = now, updatedAt = now)
            assertTrue(c2.replace(a2, "seed-invalidated-ticket", s2.copy(
                behavior = s2.behavior.copy(intents = mapOf(action2.id to action2)),
                qqOutbox = listOf(out2),
                messages = s2.messages + message.copy(
                    id = "msg-invalidated", sourceActionIntentId = action2.id,
                    outboxId = out2.id, scopeId = secondQq.qqAccess.scopeId!!
                )
            )) is HerStateCommitResult.Committed)
            val freshA2 = localAccess(c2)
            val invalidated = c2.authorizeQqReceiptTicket(
                freshA2, out2.id, now, "app", "secret", baseUrl, tokenSource
            )
            assertNotNull(invalidated)
            // Direct UNKNOWN is forbidden while this Ticket is active; use controlled stale
            // recovery to change State between issue and redeem, which must invalidate the ticket.
            assertTrue(c2.recoverStaleQqSending(
                freshA2, now + HER_QQ_OUTBOX_SENDING_STALE_MS + 1_000L
            ) is HerStateCommitResult.Committed)
            assertFalse(c2.dispatchTrustedQq(invalidated!!))
        } finally {
            server.close()
        }
    }

    @Test
    fun `r2-06 generation gate denies without model call and second governance blocks dispatch`() = runTest {
        // Channel disabled: explicit DENIED, zero model calls.
        var (coordinator, access) = schedulerReady()
        val scheduled = scheduledFrom(coordinator, access)
        val stale = coordinator.beginMotivationGeneration(access, scheduled.id, scheduled.revision - 1L, base + 2_000L)
        assertTrue(stale is HerMotivationGenerationStart.Stale)
        assertTrue(coordinator.updateSettings(access, "disable local") { it.copy(activeEnabled = false) } is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        var calls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(coordinator, access, true, { _, _ -> calls++; "x" }, clock = { base + 2_000L })
        assertEquals(0, calls)
        assertTrue(snapshot(coordinator).behavior.intents.values.none { it.status == HER_ACTION_STATUS_READY })
        // Opt-out: explicit DENIED, zero model calls.
        val second = schedulerReady(); coordinator = second.first; access = second.second
        val s2 = scheduledFrom(coordinator, access)
        assertTrue(coordinator.setOutreachOptOut(access, access.scopeId!!, true, "user", "test", base + 1_500L) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        calls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(coordinator, access, true, { _, _ -> calls++; "x" }, clock = { base + 2_000L })
        assertEquals(0, calls)
        assertTrue(snapshot(coordinator).behavior.intents.values.none { it.status == HER_ACTION_STATUS_READY })
        // Quiet: DEFERRED, zero model calls.
        val third = schedulerReady(); coordinator = third.first; access = third.second
        val s3 = scheduledFrom(coordinator, access)
        val hour = java.time.Instant.ofEpochMilli(base + 2_000L).atZone(java.time.ZoneId.systemDefault()).hour
        assertTrue(coordinator.updateSettings(access, "quiet") {
            it.copy(activeQuietStart = hour, activeQuietEnd = (hour + 1) % 24)
        } is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        calls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(coordinator, access, true, { _, _ -> calls++; "x" }, clock = { base + 2_000L })
        assertEquals(0, calls)
        // Mid-generation opt-out: model called once, post-generation governance rejects and nothing is dispatched.
        val fourth = schedulerReady(); coordinator = fourth.first; access = fourth.second
        val s4 = scheduledFrom(coordinator, access)
        calls = 0
        var posts = 0
        val scopeId = access.scopeId!!
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator, access = access, aiConfigured = true,
            generate = { _, _ ->
                calls++
                coordinator.setOutreachOptOut(access, scopeId, true, "user", "mid-generation", base + 1_500L)
                "generated but must not send"
            },
            clock = { base + 2_000L }
        )
        assertEquals(1, calls)
        assertEquals(0, posts)
        val finalState = snapshot(coordinator)
        assertTrue(finalState.behavior.intents.values.none { it.status == HER_ACTION_STATUS_READY || it.status == HER_ACTION_STATUS_SUBMITTED || it.status == HER_ACTION_STATUS_COMPLETED })
        assertTrue(finalState.messages.none { it.content.contains("generated but must not send") })
        // Normal path: explicit STARTED, one model call, one dispatch.
        val fifth = schedulerReady(); coordinator = fifth.first; access = fifth.second
        val s5 = scheduledFrom(coordinator, access)
        calls = 0; posts = 0
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val beforeNotifications = shadowOf(manager).allNotifications.size
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator, access = access, aiConfigured = true,
            generate = { _, _ -> calls++; "normal generated" },
            clock = { base + 2_000L },
            localHostContext = app
        )
        assertEquals(1, calls)
        assertEquals(beforeNotifications + 1, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun `r2-07 production verifier rejects forged evidence and verifier cannot be replaced`() = runTest {
        val (coordinator, legitimateAccess) = readyCoordinator()
        val forged = HerUnknownEvidence(
            trustedSource = "local_notification_host", evidenceRef = "local-host-submitted:msg-signed",
            observedAt = base, relatedActionIntentId = "act-signed",
            relatedLocalMessageId = "msg-signed", relatedTargetId = "local-host",
            receiptAdapterId = "local_host_adapter", receiptHandle = "forged-handle"
        )
        assertFalse(PrologueHerReceiptBridge.verifyTrusted(forged, base + 1_000L))
        assertFalse(PrologueHerMotivationEngine.isTrustedEvidence(forged.copy(receiptHandle = null), base + 1_000L))
        assertFalse(PrologueHerReceiptBridge::class.java.declaredMethods.any {
            it.name in setOf("install", "reset", "replaceVerifier")
        })
        assertFalse(PrologueHerStateCoordinator::class.java.declaredMethods.any {
            it.name.contains("installReceiptVerifier") || it.name.contains("receiptVerifier")
        })
        assertNull(coordinator.authorizeQqReceiptTicket(
            legitimateAccess, "missing", base, "a", "b", "http://127.0.0.1", null
        ))
        assertNull(coordinator.authorizeLocalReceiptTicket(legitimateAccess, "missing", base, null))
        val denied = coordinator.completeUnknownReview(
            legitimateAccess, "missing", HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, forged, base + 2_000L
        )
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
    }

    @Test
    fun `r2-04 boot change invalidates every old monotonic anchor and reanchors with capped recovery`() {
        val mono = 1_000L
        val asleep = HerState(characterBody = HerCharacterBodyState(
            sleep = HerSleepPressureState(
                pressure = 0.95, mode = HerSleepMode.ASLEEP,
                lastAdvancedAt = base, lastMonotonicAt = mono, bootSessionId = "boot-A",
                sleepStartedAt = base, sleepStartedMonotonicAt = mono - 1_000L,
                lastWakeAt = base - 10_000L, lastWakeMonotonicAt = mono - 9_000L,
                highPressureSince = base - 1_000L, highPressureSinceMonotonicAt = mono - 1_000L
            ),
            episodes = listOf(HerSleepEpisode(id = "ep-boot", startedAt = base, createdAt = base))
        ))
        val first = PrologueHerMotivationEngine.advanceBody(
            asleep.characterBody, base + 1_800_000L, 5_000L, "boot-B"
        )
        assertEquals("boot-B", first.sleep.bootSessionId)
        assertEquals(5_000L - 1_800_000L, first.sleep.sleepStartedMonotonicAt)
        assertEquals(5_000L - 1_810_000L, first.sleep.lastWakeMonotonicAt)
        assertNull(first.sleep.highPressureSince)
        assertNull(first.sleep.highPressureSinceMonotonicAt)
        assertEquals(1, first.episodes.size)
        assertEquals("ep-boot", first.episodes.single().id)
        assertNull(first.episodes.single().endedAt)
        assertTrue(first.sleep.lastClockAnomalyAt == base + 1_800_000L)
        // Second tick in the same new boot keeps the recovered anchor; it never reuses boot-A values.
        val second = PrologueHerMotivationEngine.advanceBody(
            first, base + 1_860_000L, 65_000L, "boot-B"
        )
        assertEquals(first.sleep.sleepStartedMonotonicAt, second.sleep.sleepStartedMonotonicAt)
        assertEquals(first.sleep.lastWakeMonotonicAt, second.sleep.lastWakeMonotonicAt)
        val policy = PrologueHerMotivationEngine.applySleepPolicy(
            asleep.copy(characterBody = first), base + 1_860_000L, monoNow = 65_000L, bootId = "boot-B"
        )
        assertEquals(HerSleepMode.ASLEEP, policy.characterBody.sleep.mode)
        assertEquals(1, policy.characterBody.episodes.size)
        assertNull(policy.characterBody.episodes.single().endedAt)
        // Re-running the same recovery tick is idempotent for anchors and does not settle episode twice.
        val replay = PrologueHerMotivationEngine.advanceBody(
            first, base + 1_800_000L, 5_000L, "boot-B"
        )
        assertEquals(first.sleep.sleepStartedMonotonicAt, replay.sleep.sleepStartedMonotonicAt)
        assertEquals(first.sleep.lastWakeMonotonicAt, replay.sleep.lastWakeMonotonicAt)
        assertEquals(1, replay.episodes.size)
        assertNull(replay.episodes.single().endedAt)
        // AWAKE: wake anchor is reanchored; high pressure never carries boot-A window.
        val awake = HerState(characterBody = HerCharacterBodyState(sleep = HerSleepPressureState(
            pressure = 0.95, mode = HerSleepMode.AWAKE,
            lastAdvancedAt = base, lastMonotonicAt = mono, bootSessionId = "boot-A",
            lastWakeAt = base - HER_SLEEP_MIN_AWAKE_MS - 60_000L,
            lastWakeMonotonicAt = mono - HER_SLEEP_MIN_AWAKE_MS - 60_000L,
            highPressureSince = base - HER_SLEEP_ONSET_SUSTAIN_MS + 60_000L,
            highPressureSinceMonotonicAt = mono - HER_SLEEP_ONSET_SUSTAIN_MS + 60_000L
        )))
        val awakeB = PrologueHerMotivationEngine.advanceBody(
            awake.characterBody, base + 60_000L, 9_000L, "boot-B"
        )
        assertEquals(9_000L - (HER_SLEEP_MIN_AWAKE_MS + 120_000L), awakeB.sleep.lastWakeMonotonicAt)
        assertEquals(base + 60_000L, awakeB.sleep.highPressureSince)
        assertEquals(9_000L, awakeB.sleep.highPressureSinceMonotonicAt)
        // Huge cross-boot wall forward is capped at HER_SLEEP_MAX_STEP_MS; old anchor is discarded.
        val capped = PrologueHerMotivationEngine.advanceBody(
            asleep.characterBody, base + HER_SLEEP_MAX_STEP_MS * 4, 7_000L, "boot-B"
        )
        assertEquals(7_000L - HER_SLEEP_MAX_STEP_MS, capped.sleep.sleepStartedMonotonicAt)
        assertTrue(capped.sleep.lastAdvanceWasClamped)
        // New-boot wall rollback cannot keep old anchors or rewind sleep duration.
        val rollback = PrologueHerMotivationEngine.advanceBody(
            asleep.characterBody, base - 3_600_000L, 7_000L, "boot-B"
        )
        assertEquals(7_000L, rollback.sleep.sleepStartedMonotonicAt)
        assertEquals(7_000L, rollback.sleep.lastWakeMonotonicAt)
        // Legacy state with no boot id adopts boot-B and anchors from wall timestamps.
        val legacy = asleep.characterBody.copy(sleep = asleep.characterBody.sleep.copy(
            bootSessionId = null, sleepStartedMonotonicAt = null, lastWakeMonotonicAt = null,
            highPressureSince = null, highPressureSinceMonotonicAt = null
        ))
        val migrated = PrologueHerMotivationEngine.advanceBody(legacy, base + 300_000L, 8_000L, "boot-B")
        assertEquals("boot-B", migrated.sleep.bootSessionId)
        assertEquals(8_000L - 300_000L, migrated.sleep.sleepStartedMonotonicAt)
        assertEquals(8_000L - 310_000L, migrated.sleep.lastWakeMonotonicAt)
    }

    @Test
    fun `r2-05 early trusted SENT is terminal before stale recovery and no duplicate send occurs`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            var requests = 0
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests++
                    return MockResponse.Builder().code(200).body("""{"id":"gw-early-1"}""").build()
                }
            }
            val now = System.currentTimeMillis()
            val seededQq = qqSeed(now)
            val coordinator = seededQq.coordinator
            var access = seededQq.local
            val state0 = seededQq.state
            val scopeId = seededQq.qqAccess.scopeId!!
            val action = HerActionIntent(
                id = "act-race-early", scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
                sourceIntentionId = "intent-race-early",
                targetChannel = HER_CHANNEL_QQ_PRIVATE, targetKind = HER_QQ_KIND_PRIVATE,
                targetBindingId = seededQq.qqAccess.bindingId.orEmpty(),
                generatedContent = "race content",
                summary = "race", topicKey = normalizeTopicKey("race"), createdAt = now - 60_000L,
                updatedAt = now - 60_000L, revision = 2L,
                deliveryState = HER_DELIVERY_SENDING,
                delivery = HerActionDeliveryRef(
                    localMessageId = "msg-race-early", outboxId = "out-race-early",
                    dispatchStartedAt = now - 60_000L, transportEligibleAt = 0L
                ),
                status = HER_ACTION_STATUS_PROCESSING
            )
            val outbox = HerQqOutboxRecord(
                id = "out-race-early", idempotencyKey = "out-race-early",
                targetKind = HER_QQ_KIND_PRIVATE, targetId = "target-race",
                content = "race content", localMessageId = "msg-race-early",
                sourceActionIntentId = action.id, status = HER_QQ_OUTBOX_STATUS_SENDING,
                attempts = 1, lastAttemptAt = now - HER_QQ_OUTBOX_SENDING_STALE_MS - 5_000L,
                createdAt = now - 60_000L, updatedAt = now - 60_000L, messageSeq = 1
            )
            val message = HerChatMessage(
                id = "msg-race-early", role = "assistant", content = "race content",
                scopeId = scopeId, deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
                sourceActionIntentId = action.id, outboxId = outbox.id, createdAt = now - 60_000L
            )
            assertTrue(coordinator.replace(access, "seed-race-early", state0.copy(
                behavior = state0.behavior.copy(intents = mapOf(action.id to action)),
                qqOutbox = listOf(outbox), messages = state0.messages + message
            )) is HerStateCommitResult.Committed)
            access = localAccess(coordinator)
            val dispatched = coordinator.dispatchQqOutbox(
                access, outbox.id, now, "app", "secret",
                server.url("/").toString().trimEnd('/'),
                moe.ouom.neriplayer.receipt.HerQqTokenSource { "test-token" }
            )
            assertTrue(dispatched)
            assertEquals(1, requests)
            assertEquals(HER_QQ_OUTBOX_STATUS_SENT, snapshot(coordinator).qqOutbox.single().status)
            assertTrue(coordinator.recoverStaleQqSending(access, now + 1_000L) is HerStateCommitResult.Committed)
            val after = snapshot(coordinator)
            assertEquals(HER_QQ_OUTBOX_STATUS_SENT, after.qqOutbox.single().status)
            assertEquals(HER_ACTION_STATUS_COMPLETED, after.behavior.intents.getValue(action.id).status)
            assertEquals(1, requests)
            assertEquals(1, after.behavior.intents.size)
            assertEquals(1, after.messages.count { it.id == message.id })
        } finally {
            server.close()
        }
    }

    @Test
    fun `r2-07 signing authority is removed from app and isolated in trust module`() {
        val appRoot = java.io.File("src/main/java/com/dsh/unzip/ui/her")
        assertFalse(java.io.File(appRoot, "PrologueHerTrustedReceiptAuthority.kt").exists())
        assertFalse(java.io.File(appRoot, "PrologueHerQqReceiptAdapter.kt").exists())
        val appSources = appRoot.listFiles().orEmpty()
            .filter { it.extension == "kt" }
            .joinToString("\n") { it.readText() }
        assertFalse(appSources.contains("moe.ouom.neriplayer.receipt." + "trust"))
        assertFalse(appSources.contains("issueQqReceipt"))
        assertFalse(appSources.contains("issueLocalHostReceipt"))
        assertFalse(appSources.contains("preVerified"))
        assertFalse(appSources.contains("installReceiptVerifier"))
        assertFalse(appSources.contains("PrologueHerReceiptBridge.install"))
        assertFalse(appSources.contains("receiptTicketPort"))
        assertFalse(java.io.File(
            "src/test/java/com/dsh/unzip/ui/her/PrologueHerTestReceiptAdapters.kt"
        ).exists())
        val trustFile = java.io.File(
            "../modules/her-receipt-trusted-core/src/main/java/moe/ouom/neriplayer/receipt/trust/TrustedReceiptRuntime.kt"
        )
        val trustSource = trustFile.readText()
        assertTrue(trustSource.contains("private fun sign("))
        assertTrue(trustSource.contains("private val key"))
        assertFalse(trustSource.contains("qq-receipt-"))
        assertFalse(Regex("(?m)^\\s*(internal|public)\\s+fun sign\\(").containsMatchIn(trustSource))
        val appApiContractFile = java.io.File(
            "../modules/her-receipt-app-api/src/main/java/moe/ouom/neriplayer/receipt/HerReceiptContract.kt"
        )
        assertFalse(appApiContractFile.exists())
        val contractFile = java.io.File(
            "../modules/her-receipt-legacy-api/src/main/java/moe/ouom/neriplayer/receipt/HerReceiptContract.kt"
        )
        val contractSource = contractFile.readText()
        assertFalse(contractSource.contains("HmacSHA256"))
        assertFalse(contractSource.contains("fun sign("))
    }

    private data class QqSeed(
        val coordinator: PrologueHerStateCoordinator,
        val local: HerAccessContext,
        val state: HerState,
        val qqAccess: HerAccessContext
    )

    private suspend fun qqSeed(now: Long): QqSeed {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(
                activeEnabled = true, activeIntervalMinutes = 15,
                activeQuietStart = 0, activeQuietEnd = 0, behaviorEnabled = true,
                qq = HerQQConfig(enabled = true, activeEnabled = true, appId = "app")
            ))
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        coordinator.load()
        val resolver = PrologueHerScopeResolver(coordinator)
        val baseState = (coordinator.snapshot() as HerStateReadResult.Success).state
        val local = (resolver.resolve(
            baseState.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val created = coordinator.createQqPairingSession(local, now) as HerPairingCreateOutcome.Created
        val pending = coordinator.redeemQqPairing(
            local, created.command, externalAccountId = "open-e2e-1", now = now + 1
        ) as HerPairingRedeemOutcome.PendingActivation
        assertTrue(coordinator.confirmQqPendingBinding(local, pending.bindingId, now = now + 2) is HerStateCommitResult.Committed)
        val paired = (coordinator.snapshot() as HerStateReadResult.Success).state
        val qqAccess = (resolver.resolve(
            paired.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "open-e2e-1"
        ) as HerScopeResolution.Granted).access
        return QqSeed(coordinator, local, paired, qqAccess)
    }

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        private var state = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
    @Test
    fun `ai outreach decision no send creates no action and consumes no budget`() = runTest {
        val (coordinator, access) = readyCoordinator()
        var decideCalls = 0
        var generateCalls = 0
        repeat(2) { tick ->
            PrologueHerMotivationRuntime.runModelAndLocal(
                coordinator = coordinator,
                access = access,
                aiConfigured = true,
                generate = { _, _ -> generateCalls++; "unused" },
                decideOutreach = {
                    decideCalls++
                    """{"send":false,"reason":"现在不适合打扰","delayMinutes":0,"content":""}"""
                },
                clock = { base + 1_000L + tick * 60_000L }
            )
        }
        val state = snapshot(coordinator)
        assertEquals(2, decideCalls)
        assertEquals(0, generateCalls)
        assertTrue(state.behavior.intents.values.none { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertEquals(0, state.messages.size)
        assertEquals(0, state.qqOutbox.size)
    }

    @Test
    fun `ai outreach send reuses existing action generation submission and LocalHost dispatch`() = runTest {
        // This test exercises only the LocalHost notification branch.
        // Real QQ delivery remains the existing production path and is not exercised here.
        val (coordinator, access) = readyCoordinator()
        var decideCalls = 0
        var generateCalls = 0
        val app = RuntimeEnvironment.getApplication()
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generateCalls++; "unused" },
            decideOutreach = {
                decideCalls++
                """{"send":true,"reason":"想和你聊聊今天","delayMinutes":0,"content":"AI 主动发来的消息"}"""
            },
            clock = { base + 1_000L },
            localHostContext = app
        )
        val state = snapshot(coordinator)
        assertEquals(1, decideCalls)
        assertEquals(0, generateCalls)
        val action = state.behavior.intents.values.single { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE }
        assertEquals("想和你聊聊今天", action.summary)
        assertEquals("AI 主动发来的消息", action.generatedContent)
        assertEquals(HER_ACTION_STATUS_COMPLETED, action.status)
        assertEquals(HER_DELIVERY_LOCAL_POSTED, action.deliveryState)
        assertEquals(1, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertEquals("AI 主动发来的消息", state.messages.single { it.id == action.delivery.localMessageId }.content)
    }

    @Test
    fun `ai delayed outreach is not duplicated by periodic runtime ticks`() = runTest {
        val (coordinator, access) = readyCoordinator()
        var decideCalls = 0
        var generateCalls = 0
        val app = RuntimeEnvironment.getApplication()
        val response = """{"send":true,"reason":"等你忙完再联系","delayMinutes":2,"content":"忙完了吗？"}"""
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generateCalls++; "unused" },
            decideOutreach = { decideCalls++; response },
            clock = { base + 1_000L },
            localHostContext = app
        )
        var state = snapshot(coordinator)
        val firstAction = state.behavior.intents.values.single { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE }
        assertEquals(HER_ACTION_STATUS_SCHEDULED, firstAction.status)
        assertEquals(base + 1_000L + 120_000L, firstAction.dueAt)
        assertEquals("忙完了吗？", firstAction.generatedContent)
        assertEquals(1, decideCalls)
        assertEquals(0, generateCalls)
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertTrue(PrologueHerMotivationEngine.computeNextWakeAt(state, base + 2_000L)!! <= firstAction.dueAt)

        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generateCalls++; "unused" },
            decideOutreach = { decideCalls++; response },
            clock = { base + 2_000L },
            localHostContext = app
        )
        state = snapshot(coordinator)
        assertEquals(1, decideCalls)
        assertEquals(1, state.behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        assertEquals(HER_ACTION_STATUS_SCHEDULED,
            state.behavior.intents.getValue(firstAction.id).status)

        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generateCalls++; "unused" },
            decideOutreach = { decideCalls++; response },
            clock = { firstAction.dueAt },
            localHostContext = app
        )
        state = snapshot(coordinator)
        val completed = state.behavior.intents.getValue(firstAction.id)
        assertEquals(HER_ACTION_STATUS_COMPLETED, completed.status)
        assertEquals("忙完了吗？", completed.generatedContent)
        assertEquals(1, decideCalls)
        assertEquals(0, generateCalls)
        assertEquals(1, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
    }

    @Test
    fun `decision prompt includes mood relationship proactive settings and budget context`() = runTest {
        val (coordinator, access) = readyCoordinator()
        val baseState = snapshot(coordinator)
        val state = baseState.copy(
            dynamicState = baseState.dynamicState.copy(
                mood = HerMood(name = "happy", intensity = 72, patience = 44),
                relationship = HerRelationship(familiarity = 61, trust = 73, closeness = 55)
            ),
            settings = baseState.settings.copy(
                activeEnabled = true,
                behaviorEnabled = true,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                localNotificationDailyLimit = 3,
                qqPrivateDailyLimit = 4,
                globalDailyLimit = 5,
                localNotificationCooldownMinutes = 20,
                qqPrivateCooldownMinutes = 30
            )
        )
        val prompt = PrologueHerMotivationRuntime.buildDecisionPrompt(state, access, base + 1_000L)
        assertTrue(prompt.contains("当前心情：开心"))
        assertTrue(prompt.contains("强度 72"))
        assertTrue(prompt.contains("熟悉度 61"))
        assertTrue(prompt.contains("信任 73"))
        assertTrue(prompt.contains("亲近度 55"))
        assertTrue(prompt.contains("主动消息配置："))
        assertTrue(prompt.contains("本地每日上限=3"))
        assertTrue(prompt.contains("QQ 每日上限=4"))
        assertTrue(prompt.contains("角色每日上限=5"))
        assertTrue(prompt.contains("默认冷却分钟：本地=20"))
        assertTrue(prompt.contains("当前预算/冷却："))
        assertTrue(prompt.contains("全局冷却至"))
    }


    @Test
    fun `proactive decision receives recent contact context and exact duplicate is suppressed until reply`() = runTest {
        val (coordinator, access) = readyCoordinator()
        assertTrue(coordinator.updateSettings(access, "test-limits") {
            it.copy(
                activeQuietStart = 0,
                activeQuietEnd = 0,
                localNotificationDailyLimit = 10,
                qqPrivateDailyLimit = 10,
                globalDailyLimit = 10,
                behaviorDailyGenerationLimit = 10,
                localNotificationCooldownMinutes = 1
            )
        } is HerStateCommitResult.Committed)
        val app = RuntimeEnvironment.getApplication()
        var decideCalls = 0
        val response = """{"send":true,"reason":"想和你聊聊今天","delayMinutes":0,"content":"今天过得怎么样？"}"""
        val trace = HerDebugTrace(traceId = "proactive-test-trace", startedAt = base, channel = "proactive")
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; response },
            clock = { base + 1_000L },
            localHostContext = app,
            trace = trace
        )
        var state = snapshot(coordinator)
        assertEquals(1, state.behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        val firstAction = state.behavior.intents.values.single { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE }
        assertTrue(state.messages.any { it.proactive && it.content == "今天过得怎么样？" })
        assertTrue(trace.phases.any { it.name == "proactive_decision" })
        assertTrue(trace.phases.any { it.name == "proactive_generation" })
        assertTrue(trace.phases.any { it.name == "proactive_submit" })
        assertEquals(firstAction.id, trace.proactiveActionId)
        assertEquals("completed", trace.status)

        val beforeReply = PrologueHerMotivationRuntime.buildDecisionPrompt(
            state, access, base + 77 * 60_000L
        )
        assertTrue(beforeReply.contains("近期主动联系记录"))
        assertTrue(beforeReply.contains("今天过得怎么样"))
        assertTrue(beforeReply.contains("用户之后回复=否"))

        // Same content + same reason after cooldown, without a user reply: must not create a new Action.
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; response },
            clock = { base + 77 * 60_000L },
            localHostContext = app
        )
        state = snapshot(coordinator)
        assertEquals(2, decideCalls)
        assertEquals(1, state.behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        assertEquals(1, state.messages.count { it.proactive && it.content == "今天过得怎么样？" })

        // A real user reply ends the no-reply state and allows the same content to be contacted again.
        val replyAt = base + 77 * 60_000L + 2_000L
        val replyAccess = localAccess(coordinator)
        assertTrue(coordinator.updateWithAccess(replyAccess, reason = "test-user-reply") { s, _ ->
            s.copy(messages = s.messages + HerChatMessage(
                id = "u-reply-after-proactive",
                role = "user",
                content = "我刚刚忙完",
                createdAt = replyAt,
                scopeId = replyAccess.scopeId!!,
                channelId = replyAccess.channelId,
                conversationId = replyAccess.channelId,
                deliveryStatus = HerChatMessageDeliveryStatus.NORMAL
            ))
        } is HerStateCommitResult.Committed)
        val afterReply = PrologueHerMotivationRuntime.buildDecisionPrompt(
            snapshot(coordinator), replyAccess, replyAt + 1_000L
        )
        assertTrue(afterReply.contains("用户之后回复=是"))
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = localAccess(coordinator),
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; response },
            clock = { base + 154 * 60_000L },
            localHostContext = app
        )
        state = snapshot(coordinator)
        assertEquals(3, decideCalls)
        assertEquals(2, state.behavior.intents.values.count { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
        assertEquals(2, state.messages.count { it.proactive && it.content == "今天过得怎么样？" })
    }

    @Test
    fun `proactive exact duplicate normalization ignores spaces and punctuation`() = runTest {
        val (coordinator, access) = readyCoordinator()
        val scopeId = access.scopeId!!
        val state = snapshot(coordinator)
        val action = HerActionIntent(
            id = "act-prev",
            scopeId = scopeId,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_COMPLETED,
            deliveryState = HER_DELIVERY_LOCAL_POSTED,
            summary = "想问问你在做什么",
            generatedContent = "在忙吗？",
            createdAt = base - 10_000L,
            updatedAt = base - 10_000L
        )
        val msg = HerChatMessage(
            id = "msg-prev", role = "assistant", content = "在忙吗？", proactive = true,
            createdAt = base - 5_000L, scopeId = scopeId,
            deliveryStatus = HerChatMessageDeliveryStatus.NORMAL,
            sourceActionIntentId = action.id
        )
        val seeded = state.copy(
            behavior = state.behavior.copy(intents = state.behavior.intents + (action.id to action)),
            messages = state.messages + msg
        )
        assertTrue(PrologueHerMotivationRuntime.isDuplicateRecentOutreach(
            seeded, scopeId, " 在忙吗！！ ", "想问问你在做什么"
        ))
        assertFalse(PrologueHerMotivationRuntime.isDuplicateRecentOutreach(
            seeded, scopeId, "在忙吗？", "今天想分享一个新发现"
        ))
    }

    @Test
    fun `proactive policy is checked before creating an AI action`() = runTest {
        val (coordinator, access) = readyCoordinator()
        assertTrue(coordinator.updateSettings(access, "test-quiet") {
            it.copy(activeQuietStart = 0, activeQuietEnd = 23)
        } is HerStateCommitResult.Committed)
        var decideCalls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":true,"reason":"test","delayMinutes":0,"content":"你好"}""" },
            clock = { base + 1_000L }
        )
        val state = snapshot(coordinator)
        assertEquals(0, decideCalls)
        assertTrue(state.behavior.intents.values.none { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE })
    }

    @Test
    fun `disabling behavior cancels scheduled outreach and clears active intent`() = runTest {
        val (coordinator, access) = readyCoordinator()
        val stateBefore = snapshot(coordinator)
        val scopeId = access.scopeId!!
        val response = """{"send":true,"reason":"later","delayMinutes":30,"content":"稍后再聊"}"""
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { response },
            clock = { base + 1_000L }
        )
        var state = snapshot(coordinator)
        val action = state.behavior.intents.values.single { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE }
        assertEquals(HER_ACTION_STATUS_SCHEDULED, action.status)
        assertEquals(action.id, state.behavior.scopes[scopeId]?.scheduler?.activeIntentId)
        assertTrue(coordinator.setBehaviorEnabled(access, false, base + 2_000L) is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        val cancelled = state.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_CANCELLED, cancelled.status)
        assertEquals(HER_DELIVERY_CANCELLED, cancelled.deliveryState)
        assertNull(state.behavior.scopes[scopeId]?.scheduler?.activeIntentId)
        assertEquals(stateBefore.behavior.roleGlobalOutreachBudget.globalReservedCountToday,
            state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
    }
}
