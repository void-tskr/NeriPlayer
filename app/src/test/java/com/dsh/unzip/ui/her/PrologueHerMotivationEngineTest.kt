package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerMotivationEngineTest {
    private val base = 1_800_000_000_000L

    @Test
    fun `sleep pressure segmented tick equals one tick`() {
        val start = HerSleepPressureState(
            pressure = 0.25,
            mode = HerSleepMode.AWAKE,
            lastAdvancedAt = base
        )
        val one = PrologueHerMotivationEngine.advanceBody(
            HerCharacterBodyState(sleep = start), base + 3_600_000L
        ).sleep.pressure
        var body = HerCharacterBodyState(sleep = start)
        repeat(60) { body = PrologueHerMotivationEngine.advanceBody(body, base + (it + 1) * 60_000L) }
        assertEquals(one, body.sleep.pressure, 1e-9)
        assertTrue(body.sleep.pressure > 0.25)
    }

    @Test
    fun `sleep start and wake are idempotent and preserve residual pressure`() {
        var state = HerState()
        state = PrologueHerMotivationEngine.startSleep(state, base)
        state = PrologueHerMotivationEngine.startSleep(state, base + 1_000L)
        assertEquals(1, state.characterBody.episodes.size)
        state = PrologueHerMotivationEngine.advanceBody(state.characterBody, base + 2 * 3_600_000L).let {
            state.copy(characterBody = it)
        }
        val beforeWake = state.characterBody.sleep.pressure
        state = PrologueHerMotivationEngine.wake(state, base + 2 * 3_600_000L)
        state = PrologueHerMotivationEngine.wake(state, base + 2 * 3_600_000L + 1_000L)
        assertEquals(HerSleepMode.AWAKE, state.characterBody.sleep.mode)
        assertTrue(state.characterBody.sleep.pressure > 0.0)
        assertTrue(state.characterBody.sleep.pressure < beforeWake + 0.0001)
        assertNotNull(state.characterBody.episodes.single().endedAt)
    }

    @Test
    fun `desire merges by scope and direction and keeps evidence`() {
        var state = HerState()
        val (s1, d1) = PrologueHerMotivationEngine.recordDesireExperience(
            state, "scope-a", "想和她聊聊音乐", HerDesireDirection.APPROACH, "MESSAGE", "m1", base
        )
        val (s2, d2) = PrologueHerMotivationEngine.recordDesireExperience(
            s1, "scope-a", "想和她聊聊音乐", HerDesireDirection.APPROACH, "MESSAGE", "m2", base + 1_000
        )
        assertEquals(d1.id, d2.id)
        assertTrue(d2.intensity > d1.intensity)
        assertEquals(2, d2.evidence.size)
        val (s3, d3) = PrologueHerMotivationEngine.recordDesireExperience(
            s2, "scope-a", "想和她聊聊音乐", HerDesireDirection.AVOID, "MESSAGE", "m3", base + 2_000
        )
        assertEquals(2, s3.motivation.desires.size)
        assertEquals(HerDesireDirection.AVOID, d3.direction)
        val (s4, d4) = PrologueHerMotivationEngine.recordDesireExperience(
            s3, "scope-b", "想和她聊聊音乐", HerDesireDirection.APPROACH, "MESSAGE", "m4", base + 3_000
        )
        assertEquals(3, s4.motivation.desires.size)
        assertEquals("scope-b", d4.scopeId)
    }

    @Test
    fun `desire satisfy cooling and reactivation lifecycle`() {
        var state = HerState()
        val (s1, desire) = PrologueHerMotivationEngine.recordDesireExperience(
            state, "scope-a", "想完成一件事", HerDesireDirection.APPROACH, "EVENT", "e1", base
        )
        state = PrologueHerMotivationEngine.satisfyDesire(s1, desire.id, base)
        assertEquals(HerDesireStatus.SATISFIED, state.motivation.desires.single().status)
        state = PrologueHerMotivationEngine.advanceDesires(state, "scope-a", base + 10 * 60_000L)
        assertEquals(HerDesireStatus.COOLING, state.motivation.desires.single().status)
        state = PrologueHerMotivationEngine.advanceDesires(state, "scope-a", base + 7 * 3_600_000L)
        assertEquals(HerDesireStatus.ACTIVE, state.motivation.desires.single().status)
        state = PrologueHerMotivationEngine.letGoDesire(state, desire.id, base + 7 * 3_600_000L)
        assertEquals(HerDesireStatus.LET_GO, state.motivation.desires.single().status)
    }

    @Test
    fun `boredom accumulates awake and relieves with engagement and sleep pauses accumulation`() {
        var state = HerState(
            motivation = HerMotivationState(
                boredom = mapOf("scope-a" to HerBoredomState(
                    scopeId = "scope-a", level = 0.3, engagement = 0.2, lastAdvancedAt = base
                ))
            )
        )
        val awake = PrologueHerMotivationEngine.advanceBoredomAndNovelty(
            state, "scope-a", base + 3_600_000L, asleep = false
        )
        assertTrue(awake.motivation.boredom["scope-a"]!!.level > 0.3)
        val asleep = PrologueHerMotivationEngine.advanceBoredomAndNovelty(
            state, "scope-a", base + 3_600_000L, asleep = true
        )
        assertEquals(0.3, asleep.motivation.boredom["scope-a"]!!.level, 1e-9)
        val relieved = PrologueHerMotivationEngine.relieveBoredom(state, "scope-a", 0.8, 0.15, base + 1_000L)
        assertTrue(relieved.motivation.boredom["scope-a"]!!.level < 0.3)
    }

    @Test
    fun `novelty deduplicates stimuli and decays over time`() {
        var state = HerState()
        state = PrologueHerMotivationEngine.recordNoveltyStimulus(
            state, "scope-a", "音乐", "m1", "MESSAGE", base, 0.5
        )
        val once = state.motivation.novelty["scope-a"]!!.level
        state = PrologueHerMotivationEngine.recordNoveltyStimulus(
            state, "scope-a", "音乐", "m2", "MESSAGE", base + 1_000L, 0.5
        )
        assertEquals(once, state.motivation.novelty["scope-a"]!!.level, 1e-9)
        state = PrologueHerMotivationEngine.advanceBoredomAndNovelty(
            state, "scope-a", base + 24 * 3_600_000L, asleep = false
        )
        assertTrue(state.motivation.novelty["scope-a"]!!.level < once)
    }

    @Test
    fun `drive frame is deterministic and respects behavior switch`() {
        val state = HerState()
        val frame1 = PrologueHerMotivationEngine.buildDriveFrame(state, "scope-a", base)
        val frame2 = PrologueHerMotivationEngine.buildDriveFrame(state, "scope-a", base)
        assertEquals(frame1.primary, frame2.primary)
        assertEquals(frame1.candidates.map { it.actionType }, frame2.candidates.map { it.actionType })
        assertTrue("behavior_disabled" in frame1.constraints)
        val enabled = state.copy(
            settings = state.settings.copy(behaviorEnabled = true),
            behavior = state.behavior.copy(migrationState = HerBehaviorMigrationState.CONFIRMED)
        )
        val enabledFrame = PrologueHerMotivationEngine.buildDriveFrame(enabled, "scope-a", base)
        assertFalse("behavior_disabled" in enabledFrame.constraints)
    }

    @Test
    fun `role global budget shared by two scopes cannot be exceeded`() {
        val state = HerState(
            settings = HerSettings(
                behaviorEnabled = true,
                globalDailyLimit = 1,
                localNotificationDailyLimit = 5,
                qqPrivateDailyLimit = 2,
                activeEnabled = true
            ),
            behavior = HerBehaviorState(
                migrationState = HerBehaviorMigrationState.CONFIRMED,
                roleGlobalOutreachBudget = HerGlobalOutreachBudgetState(
                    globalOutreachDayKey = localDayKey(base),
                    globalDailyLimit = 1
                ),
                scopes = mapOf(
                    "scope-a" to HerBehaviorScopeState(
                        scopeId = "scope-a",
                        scheduler = HerBehaviorScopeSchedulerState(
                            scopeId = "scope-a",
                            localNotificationBudget = HerChannelBudgetState(
                                channel = HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION,
                                outreachDayKey = localDayKey(base),
                                dailyLimit = 5,
                                attemptDayKey = localDayKey(base),
                                retryDayKey = localDayKey(base)
                            )
                        )
                    ),
                    "scope-b" to HerBehaviorScopeState(
                        scopeId = "scope-b",
                        scheduler = HerBehaviorScopeSchedulerState(
                            scopeId = "scope-b",
                            localNotificationBudget = HerChannelBudgetState(
                                channel = HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION,
                                outreachDayKey = localDayKey(base),
                                dailyLimit = 5,
                                attemptDayKey = localDayKey(base),
                                retryDayKey = localDayKey(base)
                            )
                        )
                    )
                )
            )
        )
        val a = HerActionIntent(scopeId = "scope-a", targetChannel = HER_CHANNEL_LOCAL)
        val b = HerActionIntent(scopeId = "scope-b", targetChannel = HER_CHANNEL_LOCAL)
        val (s1, reservedA) = PrologueHerMotivationEngine.reserveBudget(state, a, base)
        assertNotNull(reservedA)
        assertEquals(1, s1.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        val (_, reservedB) = PrologueHerMotivationEngine.reserveBudget(s1, b, base)
        assertNull(reservedB)
    }

    @Test
    fun `unknown stays unknown after retention and capacity isolation does not settle budget or intention`() {
        val action = HerActionIntent(
            id = "act-1",
            scopeId = "scope-a",
            status = HER_ACTION_STATUS_PROCESSING,
            targetChannel = HER_CHANNEL_QQ_PRIVATE,
            budgetReservation = HerOutreachBudgetReservation(
                state = HER_BUDGET_CONFIRMED,
                channel = HER_OUTREACH_CHANNEL_QQ_PRIVATE
            )
        )
        var state = HerState(
            behavior = HerBehaviorState(
                intents = mapOf(action.id to action),
                scopes = mapOf("scope-a" to HerBehaviorScopeState(
                    scopeId = "scope-a",
                    scheduler = HerBehaviorScopeSchedulerState(scopeId = "scope-a", activeIntentId = action.id)
                ))
            ),
            motivation = HerMotivationState(
                intentions = listOf(HerIntention(
                    id = "intent-1",
                    scopeId = "scope-a",
                    status = HER_INTENTION_STATUS_ACTION_PENDING,
                    linkedActionIntentId = action.id
                ))
            )
        )
        val (entered, unknown) = PrologueHerMotivationEngine.enterUnknown(state, action, base, "test")
        assertEquals(HER_ACTION_STATUS_UNKNOWN, unknown.status)
        assertEquals(HER_OUTCOME_NONE, unknown.outcomeState)
        val (after, changed) = PrologueHerMotivationEngine.checkUnknown(
            entered, base + HER_UNKNOWN_RETENTION_MS + 1
        )
        assertTrue(changed)
        val isolated = after.behavior.intents["act-1"]!!
        assertEquals(HER_ACTION_STATUS_UNKNOWN, isolated.status)
        assertEquals(HER_UNKNOWN_CAPACITY_ISOLATED, isolated.unknownGovernance!!.capacityState)
        assertEquals(HER_INTENTION_STATUS_ACTION_PENDING, after.motivation.intentions.single().status)
        assertNull(after.behavior.scopes["scope-a"]!!.scheduler.activeIntentId)
        assertEquals(HER_BUDGET_CONFIRMED, isolated.budgetReservation!!.state)
        val ended = PrologueHerMotivationEngine.endUnknownIntention(after, "intent-1", base + HER_UNKNOWN_RETENTION_MS + 2, "unknown_unresolved", "local_owner")
        assertEquals(HER_INTENTION_STATUS_ABANDONED, ended.motivation.intentions.single().status)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, ended.behavior.intents["act-1"]!!.status)
        assertEquals(HER_BUDGET_CONFIRMED, ended.behavior.intents["act-1"]!!.budgetReservation!!.state)
    }

    @Test
    fun `trusted evidence resolves unknown but unresolved review does not`() = kotlinx.coroutines.test.runTest {
        val action = HerActionIntent(
            id = "act-1", scopeId = "scope-a", status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            delivery = HerActionDeliveryRef(localMessageId = "msg-act-1"),
            unknownGovernance = HerUnknownGovernance(
                since = base,
                retentionDeadlineAt = base + HER_UNKNOWN_RETENTION_MS,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE
            )
        )
        var state = HerState(behavior = HerBehaviorState(intents = mapOf(action.id to action)))
        val (unresolved, changed) = PrologueHerMotivationEngine.completeUnknownReview(
            state, action.id, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED, null, base + 1_000, "local_owner", "manual"
        )
        assertTrue(changed)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, unresolved.behavior.intents[action.id]!!.status)
        assertEquals(HER_OUTCOME_NONE, unresolved.behavior.intents[action.id]!!.outcomeState)
        val (rejected, rejectedChanged) = PrologueHerMotivationEngine.completeUnknownReview(
            state, action.id, HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED,
            HerUnknownEvidence(
                trustedSource = "user", evidenceRef = "fake", observedAt = base,
                relatedActionIntentId = action.id, relatedLocalMessageId = "msg-act-1"
            ), base + 2_000, "local_owner", "fake"
        )
        assertFalse(rejectedChanged)
        // Valid resolution goes through the production local-host adapter and Coordinator.
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        var stored = initial
        val coordinator = PrologueHerStateCoordinator(object : HerStateStorage {
            override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(stored)
            override suspend fun save(state: HerState): Result<Unit> { stored = state; return Result.success(Unit) }
            override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        })
        suspend fun access(): HerAccessContext = (PrologueHerScopeResolver(coordinator).resolve(
            initial.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        var ctx = access()
        val scopedAction = action.copy(scopeId = ctx.scopeId!!)
        val seedState = initial.copy(behavior = initial.behavior.copy(
            intents = mapOf(scopedAction.id to scopedAction)
        ))
        assertTrue(coordinator.replace(ctx, "seed-engine-trusted", seedState) is HerStateCommitResult.Committed)
        ctx = access()
        val acceptedResult = PrologueHerLocalHostReceiptAdapter.handleReceipt(
            coordinator, ctx,
            HerLocalHostReceipt(
                actionIntentId = action.id,
                localMessageId = "msg-act-1",
                targetId = "local-target",
                evidenceRef = "receipt-1",
                observedAt = base,
                sessionRef = "test-session",
                outcome = HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED
            ),
            base + 3_000
        )
        assertTrue("adapter review failed: $acceptedResult", acceptedResult is HerStateCommitResult.Committed)
        val accepted = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_ACTION_STATUS_COMPLETED, accepted.behavior.intents[action.id]!!.status)
    }

    @Test
    fun `message visibility only allows NORMAL and SENT`() {
        val visible = HerChatMessageDeliveryStatus.entries.filter {
            PrologueHerMotivationEngine.isVisibleChatMessage(it)
        }
        assertEquals(
            listOf(HerChatMessageDeliveryStatus.NORMAL, HerChatMessageDeliveryStatus.SENT),
            visible
        )
    }

    @Test
    fun `migration writes one role global limit and per-scope channel budgets`() {
        val identityState = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(
                schemaVersion = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                settings = HerSettings(
                    activeEnabled = true,
                    activeDailyLimit = 7,
                    qq = HerQQConfig(enabled = true, activeEnabled = true)
                )
            )
        )
        val migrated = PrologueHerInnerMotivationMigration.migrate(
            state = identityState,
            migrationId = "mig-test",
            backupRef = null,
            startedAt = base,
            now = base
        )
        assertEquals(HER_SCHEMA_VERSION, migrated.schemaVersion)
        assertEquals(7, migrated.behavior.roleGlobalOutreachBudget.globalDailyLimit)
        assertEquals(HerBehaviorMigrationState.LEGACY_ON_PENDING_CONFIRMATION, migrated.behavior.migrationState)
        assertFalse(migrated.settings.behaviorEnabled)
        assertTrue(migrated.settings.activeEnabled)
        assertTrue(migrated.settings.qq.activeEnabled)
        assertTrue(migrated.messages.all { it.deliveryStatus == HerChatMessageDeliveryStatus.NORMAL })
        val scope = migrated.behavior.scopes.values.single()
        assertEquals(7, scope.scheduler.localNotificationBudget.dailyLimit)
        assertEquals(2, scope.scheduler.qqPrivateBudget.dailyLimit)
    }

    @Test
    fun `internal behavior candidate executes locally without model or outreach budget`() {
        var state = PrologueHerMotivationNormalize.normalize(
            PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        )
        val scope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        state = state.copy(
            settings = state.settings.copy(
                behaviorEnabled = true,
                activeEnabled = true,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                activeIntervalMinutes = 60
            ),
            behavior = state.behavior.copy(migrationState = HerBehaviorMigrationState.CONFIRMED),
            characterBody = state.characterBody.copy(
                sleep = state.characterBody.sleep.copy(
                    pressure = 0.0,
                    mode = HerSleepMode.AWAKE,
                    lastAdvancedAt = base
                )
            ),
            motivation = state.motivation.copy(
                boredom = mapOf(scope to HerBoredomState(
                    scopeId = scope, level = 0.9, engagement = 0.1, lastAdvancedAt = base
                ))
            )
        )
        val result = PrologueHerMotivationEngine.advance(state, base + 1_000L)
        assertTrue(result.internalActionCreated >= 1)
        assertTrue(result.state.behavior.history.any {
            it.scopeId == scope && it.channel == "internal" && it.finalStatus == HER_ACTION_STATUS_COMPLETED
        })
        assertTrue(result.state.behavior.intents.values.any {
            it.scopeId == scope && it.status == HER_ACTION_STATUS_COMPLETED &&
                it.deliveryState == HER_DELIVERY_NOT_SUBMITTED
        })
        assertEquals(0, result.state.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
    }


    @Test
    fun `role global budget blocks qq after local reservation in same scope`() {
        var state = PrologueHerMotivationNormalize.normalize(
            PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        )
        val scope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        state = state.copy(
            settings = state.settings.copy(
                behaviorEnabled = true,
                activeEnabled = true,
                activeIntervalMinutes = 60,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                globalDailyLimit = 1,
                localNotificationDailyLimit = 5,
                qqPrivateDailyLimit = 5
            )
        )
        state = PrologueHerMotivationNormalize.normalize(state, base)
        val localAction = HerActionIntent(
            id = "act-local-budget",
            scopeId = scope,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_READY,
            targetKind = "local",
            targetChannel = HER_CHANNEL_LOCAL,
            summary = "local",
            createdAt = base,
            updatedAt = base,
            idempotencyKey = "local-budget",
            revision = 1L
        )
        val qqAction = localAction.copy(
            id = "act-qq-budget",
            targetKind = "qq",
            targetChannel = HER_CHANNEL_QQ_PRIVATE,
            idempotencyKey = "qq-budget"
        )
        val (afterLocal, reservedLocal) = PrologueHerMotivationEngine.reserveBudget(state, localAction, base)
        assertNotNull(reservedLocal)
        val (afterQq, reservedQq) = PrologueHerMotivationEngine.reserveBudget(afterLocal, qqAction, base)
        assertNull(reservedQq)
        assertEquals(1, afterQq.behavior.roleGlobalOutreachBudget.globalReservedCountToday)
        assertEquals(1, afterQq.behavior.scopes.getValue(scope).scheduler.localNotificationBudget.reservedCountToday)
        assertEquals(0, afterQq.behavior.scopes.getValue(scope).scheduler.qqPrivateBudget.reservedCountToday)
    }

    @Test
    fun `sleep policy starts at onset and wakes when pressure falls`() {
        var state = HerState()
        state = state.copy(characterBody = state.characterBody.copy(
            sleep = state.characterBody.sleep.copy(
                pressure = 0.9,
                mode = HerSleepMode.AWAKE,
                lastAdvancedAt = base,
                lastWakeAt = null
            )
        ))
        // A single high-pressure tick only starts the sustained-pressure window.
        val onset = PrologueHerMotivationEngine.applySleepPolicy(state, base + 1_000L)
        assertEquals(HerSleepMode.AWAKE, onset.characterBody.sleep.mode)
        assertNotNull(onset.characterBody.sleep.highPressureSince)
        val asleep = PrologueHerMotivationEngine.applySleepPolicy(
            onset, base + 1_000L + HER_SLEEP_ONSET_SUSTAIN_MS + 1L
        )
        assertEquals(HerSleepMode.ASLEEP, asleep.characterBody.sleep.mode)
        // Low pressure before min sleep must not be treated as normal wake.
        val lowPressure = asleep.copy(characterBody = asleep.characterBody.copy(
            sleep = asleep.characterBody.sleep.copy(pressure = 0.1)
        ))
        val stillAsleep = PrologueHerMotivationEngine.applySleepPolicy(lowPressure, base + 2_000L)
        assertEquals(HerSleepMode.ASLEEP, stillAsleep.characterBody.sleep.mode)
        val awake = PrologueHerMotivationEngine.applySleepPolicy(
            lowPressure, base + 1_000L + HER_SLEEP_ONSET_SUSTAIN_MS + 1L + HER_SLEEP_MIN_SLEEP_MS
        )
        assertEquals(HerSleepMode.AWAKE, awake.characterBody.sleep.mode)
    }

    @Test
    fun `asleep state blocks outreach drive candidate`() {
        var state = PrologueHerMotivationNormalize.normalize(
            PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        )
        val scope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        state = state.copy(
            settings = state.settings.copy(behaviorEnabled = true, activeEnabled = true),
            behavior = state.behavior.copy(migrationState = HerBehaviorMigrationState.CONFIRMED),
            characterBody = state.characterBody.copy(sleep = state.characterBody.sleep.copy(
                pressure = 0.9,
                mode = HerSleepMode.ASLEEP,
                lastAdvancedAt = base,
                sleepStartedAt = base
            )),
            motivation = state.motivation.copy(
                desires = listOf(HerDesire(
                    id = "desire-sleep",
                    scopeId = scope,
                    proposition = "想联系",
                    normalizedKey = "想联系",
                    intensity = 0.9f,
                    status = HerDesireStatus.ACTIVE,
                    createdAt = base,
                    revision = 1L
                ))
            )
        )
        val frame = PrologueHerMotivationEngine.buildDriveFrame(state, scope, base + 1_000L)
        assertTrue("asleep" in frame.constraints)
        val outreach = frame.candidates.single { it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE }
        assertFalse(outreach.allowed)
        assertEquals("asleep", outreach.blockedReason)
    }

    @Test
    fun `message visibility accepts only normal and sent`() {
        assertEquals(
            setOf(HerChatMessageDeliveryStatus.NORMAL, HerChatMessageDeliveryStatus.SENT),
            HerChatMessageDeliveryStatus.entries.filter { PrologueHerMotivationEngine.isVisibleChatMessage(it) }.toSet()
        )
    }


    @Test
    fun `erasure clears 1_8 desire intention action message and outbox references`() {
        val scope = "scope-erase"
        val desire = HerDesire(
            id = "desire-erase",
            scopeId = scope,
            proposition = "被擦除的来源",
            normalizedKey = "被擦除的来源",
            intensity = 0.6f,
            status = HerDesireStatus.ACTIVE,
            evidence = listOf(HerDesireEvidence(
                id = "evidence-erase",
                sourceType = "MESSAGE",
                sourceId = "msg-erased",
                scopeId = scope,
                observedAt = base,
                weight = 1f,
                fingerprint = "被擦除的来源"
            )),
            createdAt = base,
            lastDecayAt = base,
            revision = 1L
        )
        val intention = HerIntention(
            id = "intention-erase",
            scopeId = scope,
            summary = "被擦除的意图",
            normalizedTopicKey = "被擦除的意图",
            sourceDesireId = desire.id,
            evidenceIds = listOf("msg-erased"),
            status = HER_INTENTION_STATUS_ACTION_PENDING,
            linkedActionIntentId = "action-erase",
            createdAt = base,
            updatedAt = base,
            revision = 1L
        )
        val action = HerActionIntent(
            id = "action-erase",
            scopeId = scope,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SCHEDULED,
            sourceIntentionId = intention.id,
            sourceDesireId = desire.id,
            evidenceIds = listOf("msg-erased"),
            summary = "被擦除的行动",
            generatedContent = "敏感内容",
            createdAt = base,
            updatedAt = base,
            revision = 1L,
            delivery = HerActionDeliveryRef(localMessageId = "msg-action-erase")
        )
        val message = HerChatMessage(
            id = "msg-action-erase",
            role = "assistant",
            content = "敏感主动消息",
            scopeId = scope,
            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
            createdAt = base
        )
        val outbox = HerQqOutboxRecord(
            id = "outbox-erase",
            idempotencyKey = "outbox-erase",
            targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open-1",
            content = "敏感主动消息",
            status = HER_QQ_OUTBOX_STATUS_PENDING,
            sourceActionIntentId = action.id
        )
        val state = HerState().copy(
            motivation = HerState().motivation.copy(
                desires = listOf(desire),
                intentions = listOf(intention)
            ),
            behavior = HerState().behavior.copy(
                intents = mapOf(action.id to action)
            ),
            messages = listOf(message),
            qqOutbox = listOf(outbox)
        )
        val cleaned = PrologueHerMotivationEngine.eraseReferences(
            state = state,
            scopeId = scope,
            sourceIds = setOf("msg-erased"),
            removedMemoryIds = emptySet(),
            removedEventIds = emptySet(),
            now = base + 1_000L
        )
        val cleanedDesire = cleaned.motivation.desires.single()
        assertEquals(HerDesireStatus.EXPIRED, cleanedDesire.status)
        assertTrue(cleanedDesire.evidence.isEmpty())
        assertEquals(0f, cleanedDesire.intensity, 0.0001f)
        val cleanedIntention = cleaned.motivation.intentions.single()
        assertEquals(HER_INTENTION_STATUS_ABANDONED, cleanedIntention.status)
        assertTrue(cleanedIntention.summary.isEmpty())
        assertNull(cleanedIntention.linkedActionIntentId)
        val cleanedAction = cleaned.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_CANCELLED, cleanedAction.status)
        assertTrue(cleanedAction.generatedContent.isEmpty())
        assertTrue(cleanedAction.evidenceIds.isEmpty())
        val cleanedMessage = cleaned.messages.single()
        assertEquals("", cleanedMessage.content)
        assertEquals(HerChatMessageDeliveryStatus.ERASED, cleanedMessage.deliveryStatus)
        val cleanedOutbox = cleaned.qqOutbox.single()
        assertEquals(HER_QQ_OUTBOX_STATUS_FAILED, cleanedOutbox.status)
        assertEquals("", cleanedOutbox.content)
    }

}
