package com.dsh.unzip.ui.her

import android.app.NotificationManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class PrologueHerProactiveStateMachineTest {
    private val base = 1_800_000_000_000L

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        private var state = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun purgeBackups(): Result<Unit> = Result.success(Unit)
        override suspend fun eraseDerived(
            tombstone: HerMemoryErasureTombstone,
            committedState: HerState
        ): Result<Unit> = Result.success(Unit)
    }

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
                activeQuietEnd = 0,
                behaviorDailyGenerationLimit = 20,
                localNotificationDailyLimit = 20,
                qqPrivateDailyLimit = 20,
                globalDailyLimit = 20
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

    private suspend fun submittedLocalAction(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext
    ): HerActionIntent {
        val initial = snapshot(coordinator)
        val scopeId = access.scopeId.orEmpty()
        assertTrue(coordinator.replace(access, "seed-desire", initial.copy(
            motivation = initial.motivation.copy(desires = listOf(desire(scopeId, "想和你聊聊今天")))
        )) is HerStateCommitResult.Committed)
        val local = localAccess(coordinator)
        assertTrue(coordinator.tickMotivation(local, base + 1_000L, base + 1_000L) is HerStateCommitResult.Committed)
        var state = snapshot(coordinator)
        val scheduled = state.behavior.intents.values.firstOrNull {
            it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.status == HER_ACTION_STATUS_SCHEDULED
        } ?: error("no scheduled action")
        val began = coordinator.beginMotivationGeneration(
            local, scheduled.id, scheduled.revision, base + 2_000L
        )
        assertTrue(began is HerMotivationGenerationStart.Started)
        val revision = (began as HerMotivationGenerationStart.Started).actionRevision
        assertTrue(coordinator.completeMotivationGeneration(
            local, scheduled.id, "本地主动消息", revision, base + 3_000L
        ) is HerMotivationGenerationCompletion.Completed)
        assertTrue(coordinator.submitMotivationIntent(local, scheduled.id, base + 4_000L) is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        val action = state.behavior.intents.getValue(scheduled.id)
        assertEquals(HER_ACTION_STATUS_SUBMITTED, action.status)
        assertEquals(HER_DELIVERY_QUEUED, action.deliveryState)
        assertNotNull(action.delivery.localMessageId)
        return action
    }

    private fun unknownAction(
        scopeId: String,
        id: String,
        channel: String = HER_CHANNEL_LOCAL,
        capacity: String = HER_UNKNOWN_CAPACITY_ACTIVE,
        targetBindingId: String = "",
        outboxId: String? = null,
        localMessageId: String? = null,
        createdAt: Long = base - 10_000L,
        retentionDeadlineAt: Long = createdAt + HER_UNKNOWN_RETENTION_MS
    ): HerActionIntent = HerActionIntent(
        id = id,
        scopeId = scopeId,
        actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
        status = HER_ACTION_STATUS_UNKNOWN,
        deliveryState = HER_DELIVERY_UNKNOWN,
        targetChannel = channel,
        targetKind = if (channel == HER_CHANNEL_QQ_PRIVATE) HER_QQ_KIND_PRIVATE else "local",
        targetBindingId = targetBindingId,
        summary = "未知结果",
        topicKey = normalizeTopicKey("未知结果"),
        createdAt = createdAt,
        updatedAt = createdAt,
        revision = 1L,
        delivery = HerActionDeliveryRef(outboxId = outboxId, localMessageId = localMessageId),
        unknownGovernance = HerUnknownGovernance(
            since = createdAt,
            retentionDeadlineAt = retentionDeadlineAt,
            capacityState = capacity,
            isolatedAt = if (capacity == HER_UNKNOWN_CAPACITY_ISOLATED) createdAt + 1L else null,
            audit = listOf(HerUnknownAuditEvent("entered_unknown", createdAt, "test", "seed", 1L))
        )
    )

    @Test
    fun `status matrix blocks active unknown and releases isolated unknown only`() {
        fun action(status: String, capacity: String? = null) = HerActionIntent(
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = status,
            unknownGovernance = capacity?.let {
                HerUnknownGovernance(capacityState = it, since = base, retentionDeadlineAt = base + 1)
            }
        )
        assertTrue(action(HER_ACTION_STATUS_PROCESSING).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_UNKNOWN, HER_UNKNOWN_CAPACITY_ACTIVE).blocksNewProactiveDecision())
        assertFalse(action(HER_ACTION_STATUS_UNKNOWN, HER_UNKNOWN_CAPACITY_ISOLATED).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_SUBMITTED).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_READY).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_PROPOSED).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_VALIDATED).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_SCHEDULED).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_GENERATING).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_QUEUED).blocksNewProactiveDecision())
        assertFalse(action(HER_ACTION_STATUS_COMPLETED).blocksNewProactiveDecision())
        assertFalse(action(HER_ACTION_STATUS_FAILED).blocksNewProactiveDecision())
        assertFalse(action(HER_ACTION_STATUS_CANCELLED).blocksNewProactiveDecision())
        assertFalse(action(HER_ACTION_STATUS_EXPIRED).blocksNewProactiveDecision())
        assertTrue(action(HER_ACTION_STATUS_UNKNOWN, null).blocksNewProactiveDecision()) // conservative: missing governance blocks
        assertFalse(HerActionIntent(actionType = "internal", status = HER_ACTION_STATUS_PROCESSING).blocksNewProactiveDecision())
    }

    @Test
    fun `not started local dispatch compensates action message budgets and permits next decision`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val submitted = submittedLocalAction(coordinator, access)
        access = localAccess(coordinator)
        var state = snapshot(coordinator)
        val localMessageId = submitted.delivery.localMessageId!!
        // Force ticket authorization to fail after beginLocal has set PROCESSING/SENDING_UNCONFIRMED.
        assertTrue(coordinator.replace(access, "seed-bad-local-linkage", state.copy(
            messages = state.messages.map {
                if (it.id == localMessageId) it.copy(sourceActionIntentId = "foreign-action") else it
            }
        )) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val before = snapshot(coordinator)
        val trace = HerDebugTrace(traceId = "trace-not-started", startedAt = base + 5_000L, channel = "proactive")
        var decideCalls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"test","delayMinutes":0,"content":""}""" },
            clock = { base + 5_000L },
            localHostContext = RuntimeEnvironment.getApplication(),
            trace = trace
        )
        state = snapshot(coordinator)
        val failed = state.behavior.intents.getValue(submitted.id)
        assertEquals(HER_ACTION_STATUS_FAILED, failed.status)
        assertEquals(HER_DELIVERY_FAILED, failed.deliveryState)
        assertEquals(HER_BUDGET_RELEASED, failed.budgetReservation?.state)
        assertEquals(HerChatMessageDeliveryStatus.FAILED, state.messages.single { it.id == localMessageId }.deliveryStatus)
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertEquals(0, state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        assertNull(state.behavior.roleGlobalOutreachBudget.globalCooldownUntil)
        assertNull(state.behavior.roleGlobalOutreachBudget.lastGlobalOutreachIntentId)
        val scopeBudget = state.behavior.scopes.getValue(access.scopeId.orEmpty()).scheduler.localNotificationBudget
        assertEquals(0, scopeBudget.outreachCountToday)
        assertEquals(0, scopeBudget.reservedCountToday)
        assertNull(scopeBudget.cooldownUntil)
        assertNull(scopeBudget.lastOutreachIntentId)
        assertEquals(before.behavior.roleGlobalOutreachBudget.globalOutreachDayKey, state.behavior.roleGlobalOutreachBudget.globalOutreachDayKey)
        assertEquals(0, decideCalls)
        assertTrue(trace.phases.any {
            it.name == "proactive_dispatch" && it.detail?.contains("result=NOT_STARTED") == true &&
                it.detail?.contains("action=${submitted.id}") == true &&
                it.detail?.contains("localMessage=$localMessageId") == true &&
                it.detail?.contains("compensation=applied") == true &&
                it.detail?.contains("finalStatus=FAILED") == true
        })
        // Next decision is possible because the failed Action is terminal and budget is restored.
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = localAccess(coordinator),
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"next","delayMinutes":0,"content":""}""" },
            clock = { base + 6_000L }
        )
        assertEquals(1, decideCalls)
        assertEquals(1, snapshot(coordinator).behavior.intents.size)
    }

    @Test
    fun `unknown local dispatch does not roll back and isolated unknown allows new decision without resend`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val submitted = submittedLocalAction(coordinator, access)
        access = localAccess(coordinator)
        val localMessageId = submitted.delivery.localMessageId!!
        val trace = HerDebugTrace(traceId = "trace-unknown", startedAt = base + 5_000L, channel = "proactive")
        var decideCalls = 0
        // No host context: trusted local dispatch can only return UNKNOWN; it must not be compensated.
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"test","delayMinutes":0,"content":""}""" },
            clock = { base + 5_000L },
            localHostContext = null,
            trace = trace
        )
        var state = snapshot(coordinator)
        var action = state.behavior.intents.getValue(submitted.id)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, action.status)
        assertEquals(HER_UNKNOWN_CAPACITY_ACTIVE, action.unknownGovernance?.capacityState)
        assertEquals(HER_BUDGET_CONFIRMED, action.budgetReservation?.state)
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, state.messages.single { it.id == localMessageId }.deliveryStatus)
        assertEquals(1, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertNotNull(state.behavior.roleGlobalOutreachBudget.globalCooldownUntil)
        assertTrue(trace.phases.any {
            it.name == "proactive_dispatch" && it.detail?.contains("result=UNKNOWN") == true &&
                it.detail?.contains("localMessage=$localMessageId") == true &&
                it.detail?.contains("finalStatus=UNKNOWN") == true
        })
        assertTrue(trace.phases.any { it.name == "unknown_governance" && it.detail?.contains("entered_unknown:${submitted.id}") == true })

        // ACTIVE UNKNOWN still blocks a new decision.
        val activeTrace = HerDebugTrace(traceId = "trace-active", startedAt = base + 6_000L, channel = "proactive")
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"should-not-call","delayMinutes":0,"content":""}""" },
            clock = { base + 6_000L },
            trace = activeTrace
        )
        assertEquals(0, decideCalls)
        assertTrue(activeTrace.phases.any { it.detail?.startsWith("skipped:outstanding:${submitted.id}:UNKNOWN:ACTIVE") == true })

        val isolateAt = base + 5_000L + HER_UNKNOWN_RETENTION_MS + 1_000L
        access = localAccess(coordinator)
        assertTrue(coordinator.checkUnknownDispatches(access, isolateAt) is HerStateCommitResult.Committed)
        state = snapshot(coordinator)
        action = state.behavior.intents.getValue(submitted.id)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, action.unknownGovernance?.capacityState)
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, state.messages.single { it.id == localMessageId }.deliveryStatus)
        val isolatedTrace = HerDebugTrace(traceId = "trace-isolated", startedAt = isolateAt + 1_000L, channel = "proactive")
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"isolated-allows","delayMinutes":0,"content":""}""" },
            clock = { isolateAt + 1_000L },
            trace = isolatedTrace
        )
        assertEquals(1, decideCalls)
        state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(submitted.id).status)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, state.behavior.intents.getValue(submitted.id).unknownGovernance?.capacityState)
        assertEquals(1, state.behavior.intents.size)
        assertTrue(isolatedTrace.phases.any { it.name == "unknown_governance" && it.detail?.contains("isolated_not_blocking") == true })
    }

    @Test
    fun `restarted processing recovers to unknown and does not resend or reset governance timers`() = runTest {
        val (coordinator, access) = readyCoordinator()
        val submitted = submittedLocalAction(coordinator, access)
        var state = snapshot(coordinator)
        val messageId = submitted.delivery.localMessageId!!
        val processing = submitted.copy(
            status = HER_ACTION_STATUS_PROCESSING,
            deliveryState = HER_DELIVERY_PROCESSING,
            delivery = submitted.delivery.copy(dispatchStartedAt = base - 1_000L),
            revision = submitted.revision + 1
        )
        state = state.copy(
            behavior = state.behavior.copy(intents = state.behavior.intents + (processing.id to processing)),
            messages = state.messages.map {
                if (it.id == messageId) it.copy(
                    deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
                    deliveryUpdatedAt = base - 1_000L
                ) else it
            }
        )
        // Simulate a fresh process after an app update: same persisted state, new coordinator.
        val storage = FakeStorage(state)
        val restarted = PrologueHerStateCoordinator(storage)
        val restartedAccess = localAccess(restarted)
        var decideCalls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = restarted,
            access = restartedAccess,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"restart","delayMinutes":0,"content":""}""" },
            clock = { base + 2_000L }
        )
        state = snapshot(restarted)
        var recovered = state.behavior.intents.getValue(processing.id)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, recovered.status)
        assertEquals(HER_UNKNOWN_CAPACITY_ACTIVE, recovered.unknownGovernance?.capacityState)
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, state.messages.single { it.id == messageId }.deliveryStatus)
        assertEquals(0, decideCalls)
        // Existing ACTIVE deadline is preserved; isolation follows the existing timer, not a fresh
        // 72-hour cycle from the upgrade time.
        val originalDeadline = recovered.unknownGovernance!!.retentionDeadlineAt
        assertTrue(restarted.checkUnknownDispatches(restartedAccess, originalDeadline) is HerStateCommitResult.Committed)
        state = snapshot(restarted)
        recovered = state.behavior.intents.getValue(processing.id)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, recovered.unknownGovernance?.capacityState)
        assertEquals(originalDeadline, recovered.unknownGovernance?.retentionDeadlineAt)
        val afterIsolation = HerDebugTrace(traceId = "trace-old-isolated", startedAt = originalDeadline + 1, channel = "proactive")
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = restarted,
            access = localAccess(restarted),
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            decideOutreach = { decideCalls++; """{"send":false,"reason":"old-isolated","delayMinutes":0,"content":""}""" },
            clock = { originalDeadline + 1_000L },
            trace = afterIsolation
        )
        assertEquals(1, decideCalls)
        state = snapshot(restarted)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(processing.id).status)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, state.behavior.intents.getValue(processing.id).unknownGovernance?.capacityState)
        assertTrue(state.behavior.intents.containsKey(processing.id))
    }

    @Test
    fun `unknown governance trace details cover entry isolation blocking release and archive`() = runTest {
        val (coordinator, accessState) = readyCoordinator()
        val baseState = snapshot(coordinator)
        val scopeId = accessState.scopeId.orEmpty()
        val active = unknownAction(scopeId, "act-trace", capacity = HER_UNKNOWN_CAPACITY_ACTIVE)
        val isolated = unknownAction(scopeId, "act-trace", capacity = HER_UNKNOWN_CAPACITY_ISOLATED)
        fun stateWith(action: HerActionIntent) = baseState.copy(
            behavior = baseState.behavior.copy(intents = mapOf(action.id to action))
        )
        val entered = unknownGovernanceTraceDetails(
            stateWith(active.copy(status = HER_ACTION_STATUS_PROCESSING)),
            stateWith(active)
        )
        assertTrue(entered.any { it.startsWith("entered_unknown:act-trace:ACTIVE:PROCESSING") })
        val governed = unknownGovernanceTraceDetails(stateWith(active), stateWith(isolated))
        assertTrue(governed.any { it == "governance:act-trace:ACTIVE->ISOLATED" })
        assertTrue(governed.any { it == "blocking:act-trace:true->false:ISOLATED" })
        val archived = unknownGovernanceTraceDetails(
            stateWith(isolated),
            stateWith(isolated).copy(behavior = stateWith(isolated).behavior.copy(intents = emptyMap()))
        )
        assertTrue(archived.any { it == "archived:act-trace:HISTORY" })
    }

    @Test
    fun `QQ unknown follows same bounded isolation without old outbox resend`() = runTest {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(
                activeEnabled = true, activeIntervalMinutes = 15,
                activeQuietStart = 0, activeQuietEnd = 0, behaviorEnabled = true,
                behaviorDailyGenerationLimit = 20, localNotificationDailyLimit = 20,
                qqPrivateDailyLimit = 20, globalDailyLimit = 20,
                qq = HerQQConfig(enabled = true, activeEnabled = true, appId = "app")
            ))
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        coordinator.load()
        val resolver = PrologueHerScopeResolver(coordinator)
        val state0 = snapshot(coordinator)
        val local = (resolver.resolve(
            state0.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val created = coordinator.createQqPairingSession(local, base) as HerPairingCreateOutcome.Created
        val pending = coordinator.redeemQqPairing(
            local, created.command, externalAccountId = "open-proactive", now = base + 1L
        ) as HerPairingRedeemOutcome.PendingActivation
        assertTrue(coordinator.confirmQqPendingBinding(local, pending.bindingId, base + 2L) is HerStateCommitResult.Committed)
        assertTrue(coordinator.setBehaviorEnabled(local, true, base + 3L) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val qqBinding = state.identity.bindings.first { binding ->
            state.identity.channels.firstOrNull { it.id == binding.channelId }?.channelType == HER_CHANNEL_QQ_PRIVATE
        }
        val oldAction = unknownAction(
            scopeId = privateScope.id,
            id = "act-qq-unknown",
            channel = HER_CHANNEL_QQ_PRIVATE,
            targetBindingId = qqBinding.id,
            outboxId = "out-old-qq",
            localMessageId = "msg-old-qq",
            createdAt = base - 10_000L
        )
        val oldMessage = HerChatMessage(
            id = "msg-old-qq", role = "assistant", content = "旧的未知QQ主动",
            proactive = true, scopeId = privateScope.id,
            channelId = qqBinding.channelId, conversationId = "open-proactive",
            deliveryStatus = HerChatMessageDeliveryStatus.UNKNOWN,
            sourceActionIntentId = oldAction.id, outboxId = "out-old-qq",
            createdAt = base - 9_000L
        )
        val oldOutbox = HerQqOutboxRecord(
            id = "out-old-qq", idempotencyKey = "old-qq-proactive",
            targetKind = HER_QQ_KIND_PRIVATE, targetId = "open-proactive",
            content = "旧的未知QQ主动", status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
            localMessageId = "msg-old-qq", sourceActionIntentId = oldAction.id,
            createdAt = base - 9_000L, updatedAt = base - 9_000L
        )
        val seed = state.copy(
            behavior = state.behavior.copy(intents = mapOf(oldAction.id to oldAction)),
            messages = state.messages + oldMessage,
            qqOutbox = state.qqOutbox + oldOutbox
        )
        assertTrue(coordinator.replace(local, "seed-old-qq-unknown", seed) is HerStateCommitResult.Committed)
        val access = localAccess(coordinator)
        var decideCalls = 0
        val response = """{"send":true,"reason":"新的QQ主动","delayMinutes":0,"content":"新的QQ主动消息"}"""
        // ACTIVE UNKNOWN blocks new decision.
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "新的QQ主动消息" },
            decideOutreach = { decideCalls++; response },
            clock = { base + 1_000L }
        )
        assertEquals(0, decideCalls)
        assertEquals(1, snapshot(coordinator).behavior.intents.size)
        // Isolated UNKNOWN no longer blocks; old action/outbox remain untouched and are not resent.
        val isolateAt = base - 10_000L + HER_UNKNOWN_RETENTION_MS + 1_000L
        assertTrue(coordinator.checkUnknownDispatches(access, isolateAt) is HerStateCommitResult.Committed)
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "新的QQ主动消息" },
            decideOutreach = { decideCalls++; response },
            clock = { isolateAt + 1_000L }
        )
        assertEquals(1, decideCalls)
        val after = snapshot(coordinator)
        val oldAfter = after.behavior.intents.getValue(oldAction.id)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, oldAfter.status)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, oldAfter.unknownGovernance?.capacityState)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, after.qqOutbox.single { it.id == "out-old-qq" }.status)
        assertEquals("旧的未知QQ主动", after.qqOutbox.single { it.id == "out-old-qq" }.content)
        val fresh = after.behavior.intents.values.filter { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && it.id != oldAction.id }
        assertEquals(1, fresh.size)
        assertNotEquals(oldAction.id, fresh.single().id)
        assertEquals(HER_CHANNEL_QQ_PRIVATE, fresh.single().targetChannel)
        assertEquals("新的QQ主动消息", fresh.single().generatedContent)
    }

    @Test
    fun `local dispatched completion is idempotent and does not repost notification`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val submitted = submittedLocalAction(coordinator, access)
        access = localAccess(coordinator)
        val localMessageId = submitted.delivery.localMessageId!!
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val beforeNotifications = shadowOf(manager).allNotifications.size
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            clock = { base + 5_000L },
            localHostContext = app
        )
        var state = snapshot(coordinator)
        val completed = state.behavior.intents.getValue(submitted.id)
        assertEquals(HER_ACTION_STATUS_COMPLETED, completed.status)
        assertEquals(HER_DELIVERY_LOCAL_POSTED, completed.deliveryState)
        assertEquals(HerChatMessageDeliveryStatus.SENT, state.messages.single { it.id == localMessageId }.deliveryStatus)
        assertEquals(beforeNotifications + 1, shadowOf(manager).allNotifications.size)
        val countAfter = shadowOf(manager).allNotifications.size
        val budgetAfter = state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = localAccess(coordinator),
            aiConfigured = true,
            generate = { _, _ -> "unused" },
            clock = { base + 6_000L },
            localHostContext = app
        )
        state = snapshot(coordinator)
        assertEquals(HER_ACTION_STATUS_COMPLETED, state.behavior.intents.getValue(submitted.id).status)
        assertEquals(countAfter, shadowOf(manager).allNotifications.size)
        assertEquals(budgetAfter, state.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertEquals(1, state.behavior.intents.size)
    }
    @Test
    fun `rollback applies deltas and preserves concurrent policy messages and other dispatch budget`() = runTest {
        val (coordinator, initialAccess) = readyCoordinator()
        var access = initialAccess
        val submitted = submittedLocalAction(coordinator, access)
        access = localAccess(coordinator)
        val localMessageId = submitted.delivery.localMessageId!!
        val started = coordinator.beginLocalMotivationDispatchTracked(access, submitted.id, base + 5_000L)
        assertEquals(HerBehaviorDispatchGate.Started, started.gate)
        val token = started.rollbackToken ?: error("missing rollback token")
        val afterBegin = snapshot(coordinator)
        val scopeId = access.scopeId.orEmpty()
        assertEquals(HER_ACTION_STATUS_PROCESSING, afterBegin.behavior.intents.getValue(submitted.id).status)
        assertEquals(HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED, afterBegin.messages.single { it.id == localMessageId }.deliveryStatus)
        val scope = afterBegin.behavior.scopes.getValue(scopeId)
        val role = afterBegin.behavior.roleGlobalOutreachBudget
        val localBudget = scope.scheduler.localNotificationBudget
        val concurrentAt = base + 5_500L
        val changed = afterBegin.copy(
            behavior = afterBegin.behavior.copy(
                roleGlobalOutreachBudget = role.copy(
                    globalOutreachCountToday = role.globalOutreachCountToday + 1,
                    lastGlobalOutreachAt = concurrentAt,
                    lastGlobalOutreachIntentId = "act-other-concurrent",
                    globalCooldownUntil = concurrentAt + 60_000L
                ),
                scopes = afterBegin.behavior.scopes + (scopeId to scope.copy(
                    policyOutreachOptOut = true,
                    scheduler = scope.scheduler.copy(
                        localNotificationBudget = localBudget.copy(
                            outreachCountToday = localBudget.outreachCountToday + 1,
                            lastOutreachAt = concurrentAt,
                            lastOutreachIntentId = "act-other-concurrent",
                            cooldownUntil = concurrentAt + 60_000L,
                            attemptCountToday = localBudget.attemptCountToday + 1,
                            attemptDayKey = localDayKey(base + 5_000L)
                        )
                    )
                ))
            ),
            messages = afterBegin.messages + HerChatMessage(
                id = "msg-concurrent-edit", role = "user", content = "concurrent edit",
                scopeId = scopeId, createdAt = concurrentAt
            )
        )
        assertTrue(coordinator.replace(access, "seed-concurrent-update", changed) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val result = coordinator.rollbackUndispatchedLocalDispatch(access, token, base + 6_000L, "test_not_started")
        assertTrue("expected Applied but was $result", result is HerLocalCompensationResult.Applied)
        val final = snapshot(coordinator)
        val finalScope = final.behavior.scopes.getValue(scopeId)
        assertTrue(finalScope.policyOutreachOptOut)
        val finalRole = final.behavior.roleGlobalOutreachBudget
        assertEquals(1, finalRole.globalOutreachCountToday)
        assertEquals("act-other-concurrent", finalRole.lastGlobalOutreachIntentId)
        assertEquals(concurrentAt, finalRole.lastGlobalOutreachAt)
        assertEquals(concurrentAt + 60_000L, finalRole.globalCooldownUntil)
        val finalLocal = finalScope.scheduler.localNotificationBudget
        assertEquals(1, finalLocal.outreachCountToday)
        assertEquals(1, finalLocal.attemptCountToday)
        assertEquals("act-other-concurrent", finalLocal.lastOutreachIntentId)
        assertEquals(concurrentAt, finalLocal.lastOutreachAt)
        assertEquals(concurrentAt + 60_000L, finalLocal.cooldownUntil)
        val failed = final.behavior.intents.getValue(submitted.id)
        assertEquals(HER_ACTION_STATUS_FAILED, failed.status)
        assertEquals(HER_BUDGET_RELEASED, failed.budgetReservation?.state)
        assertEquals(HerChatMessageDeliveryStatus.FAILED, final.messages.single { it.id == localMessageId }.deliveryStatus)
        assertTrue(final.messages.any { it.id == "msg-concurrent-edit" && it.content == "concurrent edit" })
    }

    @Test
    fun `legacy unknown timers are preserved and empty governance is promoted without reset`() = runTest {
        val (coordinator, access) = readyCoordinator()
        val baseState = snapshot(coordinator)
        val scopeId = access.scopeId.orEmpty()
        val old = unknownAction(
            scopeId, "act-old-timer", capacity = HER_UNKNOWN_CAPACITY_ACTIVE,
            createdAt = base - 80_000L, retentionDeadlineAt = base + 1_000L
        )
        val empty = unknownAction(
            scopeId, "act-empty-governance", capacity = HER_UNKNOWN_CAPACITY_NONE,
            createdAt = base - 80_000L, retentionDeadlineAt = base + 2_000L
        )
        val seed = baseState.copy(
            behavior = baseState.behavior.copy(intents = mapOf(old.id to old, empty.id to empty))
        )
        val normalized = PrologueHerMotivationNormalize.normalize(seed, base + 500L)
        val oldNorm = normalized.behavior.intents.getValue(old.id)
        assertEquals(base + 1_000L, oldNorm.unknownGovernance?.retentionDeadlineAt)
        assertEquals(base - 80_000L, oldNorm.unknownGovernance?.since)
        val emptyNorm = normalized.behavior.intents.getValue(empty.id)
        assertEquals(HER_UNKNOWN_CAPACITY_ACTIVE, emptyNorm.unknownGovernance?.capacityState)
        assertEquals(base + 2_000L, emptyNorm.unknownGovernance?.retentionDeadlineAt)
        val (checked, changed) = PrologueHerMotivationEngine.checkUnknown(normalized, base + 2_000L)
        assertTrue(changed)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, checked.behavior.intents.getValue(old.id).unknownGovernance?.capacityState)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, checked.behavior.intents.getValue(empty.id).unknownGovernance?.capacityState)
        assertEquals(base + 1_000L, checked.behavior.intents.getValue(old.id).unknownGovernance?.retentionDeadlineAt)
        assertEquals(base + 2_000L, checked.behavior.intents.getValue(empty.id).unknownGovernance?.retentionDeadlineAt)
    }

}
