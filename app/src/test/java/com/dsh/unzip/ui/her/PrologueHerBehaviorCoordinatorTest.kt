package com.dsh.unzip.ui.her

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueHerBehaviorCoordinatorTest {
    private val base = System.currentTimeMillis()

    @Test
    fun `tick generates submits and dispatches local notification with real budget and message states`() = runTest {
        val storage = FakeStorage(PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState()))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val settingsResult = coordinator.updateSettings(access, "test") {
            it.copy(
                activeEnabled = true,
                activeIntervalMinutes = 60,
                activeQuietStart = 0,
                activeQuietEnd = 0
            )
        }
        assertTrue("updateSettings failed: $settingsResult", settingsResult is HerStateCommitResult.Committed)
        val enableResult = coordinator.setBehaviorEnabled(access, true, base)
        assertTrue("setBehaviorEnabled failed: $enableResult", enableResult is HerStateCommitResult.Committed)
        val seedResult = coordinator.updateWithAccess(access, reason = "seed-message") { state, current ->
            state.withMessage(HerChatMessage(
                role = "user",
                content = "今天想聊聊音乐",
                createdAt = base - 2 * 3_600_000L,
                scopeId = current.scopeId.orEmpty(),
                channelId = current.channelId,
                conversationId = current.conversationId ?: current.channelId
            ))
        }
        assertTrue("seed message failed: $seedResult", seedResult is HerStateCommitResult.Committed)
        val tick = coordinator.tickMotivation(access, base)
        assertTrue("tick failed: $tick", tick is HerStateCommitResult.Committed)
        var state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val scheduled = state.behavior.intents.values.singleOrNull {
            it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.status == HER_ACTION_STATUS_SCHEDULED
        } ?: error("no scheduled action; frame=${state.motivation.lastDriveFrame}; desires=${state.motivation.desires}; intents=${state.behavior.intents}; settings=${state.settings.behaviorEnabled}/${state.settings.activeEnabled}/${state.behavior.migrationState}")
        assertTrue(state.motivation.desires.any { it.scopeId == scheduled.scopeId })
        assertNotNull(state.motivation.lastDriveFrame)

        val started = coordinator.beginMotivationGeneration(access, scheduled.id, scheduled.revision, base)
        assertTrue(started is HerMotivationGenerationStart.Started)
        val startedRevision = (started as HerMotivationGenerationStart.Started).actionRevision
        val completed = coordinator.completeMotivationGeneration(
            access, scheduled.id, "今天听到一段旋律，忽然想起你。", startedRevision, base
        )
        assertTrue(completed is HerMotivationGenerationCompletion.Completed)
        assertTrue(coordinator.submitMotivationIntent(access, scheduled.id, base) is HerStateCommitResult.Committed)
        state = (coordinator.snapshot() as HerStateReadResult.Success).state
        var action = state.behavior.intents[scheduled.id]!!
        assertEquals(HER_ACTION_STATUS_SUBMITTED, action.status)
        assertEquals(HER_DELIVERY_QUEUED, action.deliveryState)
        assertEquals(1, state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        val hidden = state.messages.single { it.id == action.delivery.localMessageId }
        assertEquals(HerChatMessageDeliveryStatus.PENDING_SEND, hidden.deliveryStatus)
        assertFalse(PrologueHerMotivationEngine.isVisibleChatMessage(hidden.deliveryStatus))

        val gate = coordinator.beginLocalMotivationDispatch(access, scheduled.id, base)
        assertEquals(HerBehaviorDispatchGate.Started, gate)
        state = (coordinator.snapshot() as HerStateReadResult.Success).state
        action = state.behavior.intents[scheduled.id]!!
        assertEquals(HER_ACTION_STATUS_PROCESSING, action.status)
        assertEquals(1, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        val sending = state.messages.single { it.id == action.delivery.localMessageId }
        assertEquals(HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED, sending.deliveryStatus)
        assertFalse(PrologueHerMotivationEngine.isVisibleChatMessage(sending.deliveryStatus))

        assertTrue(coordinator.completeLocalMotivationNotification(access, scheduled.id, true, "host_accepted", base + 1_000L) is HerStateCommitResult.Committed)
        state = (coordinator.snapshot() as HerStateReadResult.Success).state
        action = state.behavior.intents[scheduled.id]!!
        assertEquals(HER_ACTION_STATUS_COMPLETED, action.status)
        assertEquals(HER_DELIVERY_LOCAL_POSTED, action.deliveryState)
        val sent = state.messages.single { it.id == action.delivery.localMessageId }
        assertEquals(HerChatMessageDeliveryStatus.SENT, sent.deliveryStatus)
        assertTrue(PrologueHerMotivationEngine.isVisibleChatMessage(sent.deliveryStatus))
        val intention = state.motivation.intentions.single { it.id == action.sourceIntentionId }
        assertEquals(HER_INTENTION_STATUS_COMPLETED, intention.status)
    }

    @Test
    fun `concurrent two-scope submit cannot exceed one role-global slot`() = runTest {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scopeA = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val ownerId = initial.identity.ownerUserId!!
        val scopeB = HerScope(
            id = "scope-b",
            type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = initial.characterInstanceId,
            ownerUserId = ownerId,
            createdAt = base,
            updatedAt = base
        )
        val channelB = HerChannel(
            id = "chan-b",
            characterInstanceId = initial.characterInstanceId,
            channelType = HER_CHANNEL_LOCAL,
            externalAccountId = "local-b",
            createdAt = base,
            updatedAt = base
        )
        val bindingB = HerChannelBinding(
            id = "bind-b",
            channelId = channelB.id,
            characterInstanceId = initial.characterInstanceId,
            scopeId = scopeB.id,
            userId = ownerId,
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = "test",
            verifiedAt = base,
            verifiedBy = ownerId,
            permissionVersion = 1L
        )
        val bindingA = initial.identity.bindings.first { it.scopeId == scopeA.id && it.bindingStatus == HER_BINDING_ACTIVE }
        val storage = FakeStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        var access = localAccess(coordinator)
        val seeded = initial.copy(
            identity = initial.identity.copy(
                scopes = initial.identity.scopes + scopeB,
                channels = initial.identity.channels + channelB,
                bindings = initial.identity.bindings + bindingB
            ),
            settings = initial.settings.copy(
                behaviorEnabled = true,
                activeEnabled = true,
                activeIntervalMinutes = 15,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                globalDailyLimit = 1,
                localNotificationDailyLimit = 5,
                qqPrivateDailyLimit = 2
            ),
            behavior = initial.behavior.copy(migrationState = HerBehaviorMigrationState.CONFIRMED)
        )
        val seedScopesResult = coordinator.replace(access, "seed-scopes", seeded)
        assertTrue("seed scopes failed: $seedScopesResult", seedScopesResult is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val a = HerActionIntent(
            id = "act-a",
            scopeId = scopeA.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_READY,
            targetKind = "local",
            targetBindingId = bindingA.id,
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "A",
            generatedContent = "来自 A 的消息",
            createdAt = base,
            updatedAt = base,
            expiresAt = base + 86_400_000L,
            idempotencyKey = "a",
            revision = 1L
        )
        val b = HerActionIntent(
            id = "act-b",
            scopeId = scopeB.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_READY,
            targetKind = "local",
            targetBindingId = bindingB.id,
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "B",
            generatedContent = "来自 B 的消息",
            createdAt = base,
            updatedAt = base,
            expiresAt = base + 86_400_000L,
            idempotencyKey = "b",
            revision = 1L
        )
        val seedActionsResult = coordinator.replace(
            access, "seed-actions",
            state.copy(behavior = state.behavior.copy(intents = mapOf(a.id to a, b.id to b)))
        )
        assertTrue("seed actions failed: $seedActionsResult", seedActionsResult is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val results = listOf(a.id, b.id).map { id ->
            async { coordinator.submitMotivationIntent(access, id, base) }
        }.awaitAll()
        assertTrue(results.all { it is HerStateCommitResult.Committed })
        val latest = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(1, latest.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        assertEquals(1L, latest.behavior.roleGlobalOutreachBudget.globalOutreachCountToday.toLong() + latest.behavior.roleGlobalOutreachBudget.globalReservedCountToday.toLong())
        val submitted = latest.behavior.intents.values.filter { it.status == HER_ACTION_STATUS_SUBMITTED }
        val blocked = latest.behavior.intents.values.filter { it.status == HER_ACTION_STATUS_READY }
        assertEquals(1, submitted.size)
        assertEquals(1, blocked.size)
        assertEquals(1, latest.messages.count { it.deliveryStatus == HerChatMessageDeliveryStatus.PENDING_SEND })
    }

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private class FakeStorage(
        private val initial: HerState = HerState(),
        private val failSave: Boolean = false
    ) : HerStateStorage {
        var savedState: HerState? = null
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(initial)
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun save(state: HerState): Result<Unit> {
            if (failSave) return Result.failure(IOException("injected save failure"))
            savedState = state
            return Result.success(Unit)
        }
    }

    @Test
    fun `unknown manual governance isolates and ends intention without sending`() = runTest {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val binding = initial.identity.bindings.first {
            it.scopeId == scope.id && it.bindingStatus == HER_BINDING_ACTIVE
        }
        val intention = HerIntention(
            id = "intent-unknown",
            scopeId = scope.id,
            summary = "等待确认的主动消息",
            normalizedTopicKey = "等待确认的主动消息",
            status = HER_INTENTION_STATUS_ACTION_PENDING,
            linkedActionIntentId = "act-unknown",
            createdAt = base,
            updatedAt = base,
            revision = 1L
        )
        val action = HerActionIntent(
            id = "act-unknown",
            scopeId = scope.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            outcomeState = HER_OUTCOME_NONE,
            sourceIntentionId = intention.id,
            targetKind = "local",
            targetBindingId = binding.id,
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "等待确认的主动消息",
            generatedContent = "不确定是否已发出的内容",
            createdAt = base,
            updatedAt = base,
            expiresAt = base + 86_400_000L,
            idempotencyKey = "unknown-test",
            unknownGovernance = HerUnknownGovernance(
                since = base,
                retentionDeadlineAt = base + HER_UNKNOWN_RETENTION_MS,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
                reviewState = HER_UNKNOWN_REVIEW_NONE
            ),
            revision = 1L
        )
        val seeded = initial.copy(
            settings = initial.settings.copy(behaviorEnabled = true, activeEnabled = true),
            behavior = initial.behavior.copy(
                migrationState = HerBehaviorMigrationState.CONFIRMED,
                intents = mapOf(action.id to action)
            ),
            motivation = initial.motivation.copy(intentions = listOf(intention))
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        var access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-unknown", seeded) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val isolate = coordinator.isolateUnknown(access, action.id, "manual_review", base + 1_000L)
        assertTrue("isolate failed: $isolate", isolate is HerStateCommitResult.Committed)
        var state = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, state.behavior.intents.getValue(action.id).unknownGovernance?.capacityState)
        assertTrue(state.messages.none { it.deliveryStatus == HerChatMessageDeliveryStatus.SENT })
        val end = coordinator.endUnknownIntention(access, intention.id, "manual_review", base + 2_000L)
        assertTrue("end intention failed: $end", end is HerStateCommitResult.Committed)
        state = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_INTENTION_STATUS_ABANDONED, state.motivation.intentions.single { it.id == intention.id }.status)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        val unresolved = coordinator.completeUnknownReview(
            access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, null, base + 3_000L
        )
        assertTrue("unresolved review failed: $unresolved", unresolved is HerStateCommitResult.Committed)
        state = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_UNKNOWN_REVIEW_UNRESOLVED, state.behavior.intents.getValue(action.id).unknownGovernance?.reviewState)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        assertTrue(state.messages.none { it.deliveryStatus == HerChatMessageDeliveryStatus.SENT })
    }


    @Test
    fun `unknown timeout check isolates action via coordinator`() = runTest {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val action = HerActionIntent(
            id = "act-unknown-timeout",
            scopeId = scope.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            summary = "超时未确认",
            createdAt = base,
            updatedAt = base,
            revision = 1L,
            unknownGovernance = HerUnknownGovernance(
                since = base,
                retentionDeadlineAt = base + 1_000L,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
                reviewState = HER_UNKNOWN_REVIEW_NONE
            )
        )
        val seeded = initial.copy(
            behavior = initial.behavior.copy(intents = mapOf(action.id to action))
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        var access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-timeout", seeded) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val checked = coordinator.checkUnknownDispatches(access, base + 2_000L)
        assertTrue("check failed: $checked", checked is HerStateCommitResult.Committed)
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val gov = state.behavior.intents.getValue(action.id).unknownGovernance!!
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, gov.capacityState)
        assertEquals(HER_UNKNOWN_REVIEW_NONE, gov.reviewState)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(action.id).status)
        assertTrue(state.messages.none { it.deliveryStatus == HerChatMessageDeliveryStatus.SENT })
    }

    @Test
    fun `unknown trusted accepted review completes action and message`() = runTest {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val binding = initial.identity.bindings.first {
            it.scopeId == scope.id && it.bindingStatus == HER_BINDING_ACTIVE
        }
        val action = HerActionIntent(
            id = "act-unknown-trusted",
            scopeId = scope.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            targetKind = "local",
            targetBindingId = binding.id,
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "可信确认",
            createdAt = base,
            updatedAt = base,
            revision = 1L,
            delivery = HerActionDeliveryRef(localMessageId = "msg-unknown-trusted"),
            unknownGovernance = HerUnknownGovernance(
                since = base,
                retentionDeadlineAt = base + HER_UNKNOWN_RETENTION_MS,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
                reviewState = HER_UNKNOWN_REVIEW_NONE
            )
        )
        val message = HerChatMessage(
            id = "msg-unknown-trusted",
            role = "assistant",
            content = "可信确认",
            scopeId = scope.id,
            deliveryStatus = HerChatMessageDeliveryStatus.UNKNOWN,
            createdAt = base
        )
        val seeded = initial.copy(
            behavior = initial.behavior.copy(intents = mapOf(action.id to action)),
            messages = listOf(message)
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        var access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-trusted", seeded) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val evidence = PrologueHerTrustedReceiptAuthority.issueLocalHostReceipt(
            externalMessageId = "local-host-1",
            evidenceRef = "receipt-1",
            observedAt = base,
            actionIntentId = action.id,
            localMessageId = "msg-unknown-trusted",
            targetId = "local-target",
            sessionRef = "test-session",
            now = base + 1_000L
        )!!
        val result = coordinator.completeUnknownReview(
            access, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED, evidence, base + 1_000L
        )
        assertTrue("review failed: $result", result is HerStateCommitResult.Committed)
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val reviewed = state.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_COMPLETED, reviewed.status)
        assertEquals(HER_DELIVERY_PLATFORM_ACCEPTED, reviewed.deliveryState)
        assertEquals(HER_OUTCOME_PENDING, reviewed.outcomeState)
        assertEquals(HER_UNKNOWN_REVIEW_TRUSTED, reviewed.unknownGovernance?.reviewState)
        val messageAfter = state.messages.single { it.id == message.id }
        assertEquals(HerChatMessageDeliveryStatus.SENT, messageAfter.deliveryStatus)
    }


    @Test
    fun `local dispatch defers and releases reservation when active policy is off`() = runTest {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val binding = initial.identity.bindings.first {
            it.scopeId == scope.id && it.bindingStatus == HER_BINDING_ACTIVE
        }
        val day = localDayKey(base)
        val action = HerActionIntent(
            id = "act-deferred-local",
            scopeId = scope.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SUBMITTED,
            deliveryState = HER_DELIVERY_QUEUED,
            targetKind = "local",
            targetBindingId = binding.id,
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "本地通知",
            createdAt = base,
            updatedAt = base,
            expiresAt = base + 86_400_000L,
            idempotencyKey = "deferred-local",
            budgetReservation = HerOutreachBudgetReservation(
                channel = HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION,
                globalDayKey = day,
                channelDayKey = day,
                reservedAt = base,
                state = HER_BUDGET_RESERVED
            ),
            delivery = HerActionDeliveryRef(localMessageId = "msg-deferred-local"),
            revision = 1L
        )
        val message = HerChatMessage(
            id = "msg-deferred-local",
            role = "assistant",
            content = "本地通知",
            scopeId = scope.id,
            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
            createdAt = base
        )
        val seeded = initial.copy(
            settings = initial.settings.copy(
                behaviorEnabled = true,
                activeEnabled = false,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                globalDailyLimit = 5,
                localNotificationDailyLimit = 5
            ),
            behavior = initial.behavior.copy(
                migrationState = HerBehaviorMigrationState.CONFIRMED,
                intents = mapOf(action.id to action)
            ),
            messages = listOf(message)
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        var access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-deferred", seeded) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val before = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(1, before.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        val gate = coordinator.beginLocalMotivationDispatch(access, action.id, base)
        assertTrue("expected Deferred, got $gate", gate is HerBehaviorDispatchGate.Deferred)
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        val afterAction = state.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_SUBMITTED, afterAction.status)
        assertEquals(HER_BUDGET_RELEASED, afterAction.budgetReservation?.state)
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        assertEquals(0, state.behavior.scopes.getValue(scope.id).scheduler.localNotificationBudget.reservedCountToday)
        assertEquals(HerChatMessageDeliveryStatus.PENDING_SEND, state.messages.single { it.id == message.id }.deliveryStatus)
    }

}
