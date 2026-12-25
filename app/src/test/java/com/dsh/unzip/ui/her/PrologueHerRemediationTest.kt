package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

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
    fun `trusted late receipt requires identity matching and does not duplicate message or refund`() = runTest {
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
        val wrong = HerUnknownEvidence(
            trustedSource = "local_notification_host", evidenceRef = "r1", observedAt = base,
            relatedActionIntentId = action.id, relatedLocalMessageId = "other-message"
        )
        assertTrue(coordinator.completeUnknownReview(access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, wrong, base + 1_000L)
            is HerStateCommitResult.PermissionDenied)
        var state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        assertEquals(1, state.messages.count { it.id == "msg-late" })
        val matching = HerUnknownEvidence(
            trustedSource = "local_notification_host", evidenceRef = "r2", observedAt = base,
            relatedActionIntentId = action.id, relatedLocalMessageId = "msg-late"
        )
        assertTrue(coordinator.completeUnknownReview(access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, matching, base + 2_000L)
            is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        val completed = state.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_COMPLETED, completed.status)
        assertEquals(HER_OUTCOME_PENDING, completed.outcomeState)
        assertEquals(1, state.messages.count { it.id == "msg-late" })
        assertEquals(HerChatMessageDeliveryStatus.SENT, state.messages.single { it.id == "msg-late" }.deliveryStatus)
        // Duplicate receipt is rejected, no new message, no budget change.
        val beforeBudget = state.behavior.roleGlobalOutreachBudget
        assertTrue(coordinator.completeUnknownReview(access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, matching, base + 3_000L)
            is HerStateCommitResult.PermissionDenied)
        state = snapshot(coordinator)
        assertEquals(beforeBudget, state.behavior.roleGlobalOutreachBudget)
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
        var posted = ""
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generated++; "Runtime 真实生成的内容" },
            publishLocal = { _, text -> posted = text; true },
            clock = { base + 2_000L }
        )
        assertEquals(1, generated)
        assertEquals("Runtime 真实生成的内容", posted)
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
            generate = { _, _ -> "   " }, publishLocal = { _, _ -> error("must not publish") },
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
        assertTrue(coordinator.completeLocalMotivationNotification(access, action.id, true, "host_accepted", base + 200)
            is HerStateCommitResult.Committed)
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
        assertEquals(HER_SLEEP_MAINT_STATUS_RUNNING, state.characterBody.sleepMaintenance.first { it.episodeId == "ep1" }.status)
        val (_, secondClaim) = PrologueHerMotivationEngine.claimSleepMaintenance(state, "ep1", "worker2", base + 6)
        assertFalse(secondClaim)
        state = PrologueHerMotivationEngine.completeSleepMaintenance(
            state, "ep1", HER_SLEEP_MAINT_STATUS_FAILED, "transient", base + HER_SLEEP_MAINT_LEASE_MS + 1
        )
        // First failed attempt is retried (PENDING), not silently COMPLETED.
        assertEquals(HER_SLEEP_MAINT_STATUS_PENDING, state.characterBody.sleepMaintenance.first { it.episodeId == "ep1" }.status)
    }


    @Test
    fun `late failed and receipt impossible outcomes are terminal trusted reviews`() {
        fun seeded(): Pair<HerState, HerActionIntent> {
            val action = unknownAction("scope-a", "act-outcome-terminal", "intent-1").copy(
                delivery = HerActionDeliveryRef(localMessageId = "msg-terminal")
            )
            return HerState(behavior = HerBehaviorState(intents = mapOf(action.id to action))) to action
        }
        val (state, action) = seeded()
        val evidence = HerUnknownEvidence(
            trustedSource = "local_notification_host", evidenceRef = "terminal-ref", observedAt = base,
            relatedActionIntentId = action.id, relatedLocalMessageId = "msg-terminal"
        )
        val (failed, changedFailed) = PrologueHerMotivationEngine.completeUnknownReview(
            state, action.id, HER_UNKNOWN_REVIEW_OUTCOME_FAILED, evidence, base + 1_000L,
            "trusted_adapter", "failed"
        )
        assertTrue(changedFailed)
        assertEquals(HER_ACTION_STATUS_FAILED, failed.behavior.intents.getValue(action.id).status)
        assertEquals(HER_OUTCOME_NOT_APPLICABLE, failed.behavior.intents.getValue(action.id).outcomeState)
        val (reopened, changedReopen) = PrologueHerMotivationEngine.completeUnknownReview(
            failed, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, evidence, base + 2_000L,
            "trusted_adapter", "accepted"
        )
        assertFalse(changedReopen)
        assertEquals(HER_ACTION_STATUS_FAILED, reopened.behavior.intents.getValue(action.id).status)
        val (impossible, changedImpossible) = PrologueHerMotivationEngine.completeUnknownReview(
            state, action.id, HER_UNKNOWN_REVIEW_OUTCOME_RECEIPT_IMPOSSIBLE, evidence, base + 3_000L,
            "trusted_adapter", "impossible"
        )
        assertTrue(changedImpossible)
        val impossibleAction = impossible.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, impossibleAction.status)
        assertEquals(HER_OUTCOME_NOT_APPLICABLE, impossibleAction.outcomeState)
        assertEquals(HER_UNKNOWN_REVIEW_TRUSTED, impossibleAction.unknownGovernance?.reviewState)
        val (again, changedAgain) = PrologueHerMotivationEngine.completeUnknownReview(
            impossible, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, evidence, base + 4_000L,
            "trusted_adapter", "accepted"
        )
        assertFalse(changedAgain)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, again.behavior.intents.getValue(action.id).status)
        // Untrusted source / wrong identity cannot resolve.
        val (untrusted, changedUntrusted) = PrologueHerMotivationEngine.completeUnknownReview(
            state, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED,
            evidence.copy(trustedSource = "untrusted"), base + 5_000L, "user", "accepted"
        )
        assertFalse(changedUntrusted)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, untrusted.behavior.intents.getValue(action.id).status)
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
        assertTrue(coordinator.completeQqOutbox(access, outbox.id, HER_QQ_OUTBOX_STATUS_SENT, "ext-1", null, null)
            is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        val after = state.messages.single { it.id == "msg-qq-erase" }
        assertEquals(HerChatMessageDeliveryStatus.ERASED, after.deliveryStatus)
        assertEquals("", after.content)
        assertNull(after.sourceActionIntentId)
        assertNull(after.outboxId)
        assertEquals("", state.qqOutbox.single().content)
        assertEquals(HER_ACTION_STATUS_COMPLETED, state.behavior.intents.getValue(action.id).status)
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

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        private var state = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
}
