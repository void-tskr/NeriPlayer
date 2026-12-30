package com.dsh.unzip.ui.her

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Pure, deterministic 1.8 motivation/sleep/behavior engine. No IO, no LLM, no Coordinator access. */
internal object PrologueHerMotivationEngine {
    private const val INTERNAL_ACTION_COOLDOWN_MS = 20L * 60L * 1000L
    fun isTrustedEvidence(evidence: HerUnknownEvidence?, now: Long): Boolean =
        PrologueHerReceiptBridge.verifyTrusted(evidence, now)

    /**
     * A trusted receipt is accepted only when it was issued by an active trusted
     * adapter (verifiable handle) and its identity is bound to the original Action
     * and transport identity. Plain trustedSource/evidenceRef strings are insufficient.
     */
    fun isTrustedEvidenceForAction(
        evidence: HerUnknownEvidence?,
        action: HerActionIntent,
        now: Long
    ): Boolean {
        if (!isTrustedEvidence(evidence, now)) return false
        val e = evidence!!
        // Old scope:revision sessionRef is no longer legal; trusted evidence must bind
        // the exact Ticket dispatch attempt.
        val sessionRef = e.sessionRef
        if (sessionRef.isNullOrBlank() || !sessionRef.startsWith("attempt:")) return false
        if (e.relatedActionIntentId != action.id) return false
        if (e.relatedTargetId.isNullOrBlank()) return false
        val outboxId = action.delivery.outboxId
        val localMessageId = action.delivery.localMessageId
        if (outboxId.isNullOrBlank() && localMessageId.isNullOrBlank()) return false
        if (!outboxId.isNullOrBlank() && e.relatedOutboxId != outboxId) return false
        if (!localMessageId.isNullOrBlank() && e.relatedLocalMessageId != localMessageId) return false
        val knownExternal = action.delivery.externalMessageId
        if (!knownExternal.isNullOrBlank() && e.externalMessageId != knownExternal) return false
        return true
    }

    fun isVisibleChatMessage(status: HerChatMessageDeliveryStatus?): Boolean =
        status == HerChatMessageDeliveryStatus.NORMAL || status == HerChatMessageDeliveryStatus.SENT

    fun advance(
        state: HerState,
        now: Long,
        monoNow: Long? = null,
        bootId: String? = null,
        allowOutreach: Boolean = true
    ): HerMotivationAdvanceResult {
        var next = state
        next = expireDuePreDispatchActions(next, now)
        val body = advanceBody(next.characterBody, now, monoNow, bootId)
        next = next.copy(characterBody = body)
        var desireCreated = 0
        var desireReinforced = 0
        var intentionCreated = 0
        var actionCreated = 0
        var internalActionCreated = 0
        var actionId: String? = null
        var lastFrame: HerDriveFrame? = null
        val privateScopes = next.identity.scopes.filter {
            it.type == HER_SCOPE_TYPE_PRIVATE && it.characterInstanceId == next.characterInstanceId
        }
        for (scope in privateScopes) {
            val scopeId = scope.id
            val beforeDesires = next.motivation.desires.count { it.scopeId == scopeId }
            next = ingestMessages(next, scopeId, now)
            next = advanceDesires(next, scopeId, now)
            next = advanceBoredomAndNovelty(next, scopeId, now, body.sleep.mode == HerSleepMode.ASLEEP)
            val afterDesires = next.motivation.desires.count { it.scopeId == scopeId }
            desireCreated += (afterDesires - beforeDesires).coerceAtLeast(0)
            desireReinforced += 0
            val frame = buildDriveFrame(next, scopeId, now)
            lastFrame = frame
            next = next.copy(
                motivation = next.motivation.copy(lastDriveFrame = frame)
            )
            val chosen = frame.candidates.filter {
                it.allowed && (allowOutreach || it.actionType != HER_ACTION_TYPE_OUTREACH_PRIVATE)
            }
                .sortedWith(compareByDescending<HerDriveCandidate> { it.score }.thenBy { it.actionType })
                .firstOrNull()
            if (chosen == null) continue
            if (chosen.actionType != HER_ACTION_TYPE_OUTREACH_PRIVATE) {
                // Internal candidates (REST/EXPLORE/INTEREST/COMMITMENT/FOLLOW_UP) execute locally
                // without model calls or outreach budget; SLEEP is driven by SleepPolicy.
                if (chosen.actionType == HER_ACTION_TYPE_SLEEP) continue
                val behaviorReady = next.settings.behaviorEnabled &&
                    next.behavior.migrationState == HerBehaviorMigrationState.CONFIRMED &&
                    next.characterBody.sleep.mode == HerSleepMode.AWAKE
                if (!behaviorReady) continue
                val scheduler = next.behavior.scopes[scopeId]?.scheduler
                if (chosen.actionType == HER_ACTION_TYPE_REST) {
                    val until = scheduler?.restUntil
                    if (until != null && now < until) continue
                } else {
                    val lastInternal = next.behavior.history.lastOrNull {
                        it.scopeId == scopeId && it.actionType == chosen.actionType &&
                            it.finalStatus == HER_ACTION_STATUS_COMPLETED
                    }
                    if (lastInternal != null && now - lastInternal.finishedAt < INTERNAL_ACTION_COOLDOWN_MS) continue
                }
                val internalAction = HerActionIntent(
                    scopeId = scopeId,
                    actionType = chosen.actionType,
                    status = HER_ACTION_STATUS_COMPLETED,
                    deliveryState = HER_DELIVERY_NOT_SUBMITTED,
                    outcomeState = HER_OUTCOME_NONE,
                    sourceGoalId = if (chosen.actionType in setOf(HER_ACTION_TYPE_COMMITMENT, HER_ACTION_TYPE_GOAL_ADVANCE)) chosen.sourceIds.firstOrNull() else null,
                    sourceThreadId = if (chosen.actionType == HER_ACTION_TYPE_FOLLOW_UP) chosen.sourceIds.firstOrNull() else null,
                    summary = when (chosen.actionType) {
                        HER_ACTION_TYPE_REST -> "休息一下"
                        HER_ACTION_TYPE_EXPLORE -> "探索新事物"
                        HER_ACTION_TYPE_INTEREST_ACTIVITY -> "进行兴趣活动"
                        HER_ACTION_TYPE_COMMITMENT -> "推进当前承诺"
                        HER_ACTION_TYPE_GOAL_ADVANCE -> "推进当前目标"
                        HER_ACTION_TYPE_FOLLOW_UP -> "跟进未完成话题"
                        HER_ACTION_TYPE_INTERNAL_REFLECT -> "内在反思"
                        else -> chosen.actionType
                    },
                    topicKey = normalizeTopicKey(chosen.actionType),
                    createdAt = now,
                    updatedAt = now,
                    dueAt = now,
                    expiresAt = now + 60L * 60L * 1000L,
                    idempotencyKey = "internal:${chosen.actionType}:${now / INTERNAL_ACTION_COOLDOWN_MS}",
                    revision = 1L
                )
                val history = HerActionHistoryEntry(
                    actionIntentId = internalAction.id,
                    scopeId = scopeId,
                    actionType = chosen.actionType,
                    finalStatus = HER_ACTION_STATUS_COMPLETED,
                    deliveryState = HER_DELIVERY_NOT_SUBMITTED,
                    outcomeState = HER_OUTCOME_NONE,
                    channel = "internal",
                    createdAt = now,
                    finishedAt = now,
                    reasonCode = "internal_${chosen.actionType.lowercase()}"
                )
                val updatedScope = (next.behavior.scopes[scopeId] ?: HerBehaviorScopeState(scopeId = scopeId)).let { scope ->
                    scope.copy(
                        scheduler = if (chosen.actionType == HER_ACTION_TYPE_REST) {
                            scope.scheduler.copy(
                                restUntil = now + 30L * 60L * 1000L,
                                revision = scope.scheduler.revision + 1
                            )
                        } else scope.scheduler,
                        revision = if (chosen.actionType == HER_ACTION_TYPE_REST) scope.revision + 1 else scope.revision
                    )
                }
                next = next.copy(
                    behavior = next.behavior.copy(
                        scopes = next.behavior.scopes + (scopeId to updatedScope),
                        intents = next.behavior.intents + (internalAction.id to internalAction),
                        history = (next.behavior.history + history).takeLast(HER_MAX_ACTION_HISTORY)
                    )
                )
                next = applyInternalBehaviorEffects(
                    state = next,
                    scopeId = scopeId,
                    actionType = chosen.actionType,
                    actionId = internalAction.id,
                    sourceIds = chosen.sourceIds,
                    now = now
                )
                internalActionCreated++
                continue
            }
            val existingAction = next.behavior.scopes[scopeId]?.scheduler?.activeIntentId
            if (existingAction != null) continue
            val currentTopDesire = topDesire(next, scopeId)
            val desiredTopic = normalizeTopicKey(currentTopDesire?.proposition.orEmpty())
            val activeIntention = next.motivation.intentions.firstOrNull {
                it.scopeId == scopeId && it.status in setOf(
                    HER_INTENTION_STATUS_OPEN, HER_INTENTION_STATUS_DEFERRED, HER_INTENTION_STATUS_ACTION_PENDING
                ) && desiredTopic.isNotBlank() && it.normalizedTopicKey == desiredTopic
            }
            var intention = activeIntention
            // One Intention has at most one linked ActionIntent. In particular, an isolated UNKNOWN
            // Action clears activeIntentId for scheduler capacity, but it must never let the same
            // Intention mint a new Action ID and bypass UNKNOWN governance.
            if (intention?.linkedActionIntentId != null) continue
            if (intention == null) {
                val desire = topDesire(next, scopeId)
                val summary = when {
                    !desire?.proposition.isNullOrBlank() -> desire!!.proposition
                    !frame.primary.isBlank() -> frame.primary
                    else -> "想主动联系你"
                }
                val topic = normalizeTopicKey(summary)
                if (next.motivation.intentions.any {
                        it.scopeId == scopeId && it.normalizedTopicKey == topic &&
                            it.status in setOf(HER_INTENTION_STATUS_OPEN, HER_INTENTION_STATUS_DEFERRED, HER_INTENTION_STATUS_ACTION_PENDING)
                    }
                ) continue
                intention = HerIntention(
                    scopeId = scopeId,
                    summary = summary,
                    normalizedTopicKey = topic,
                    sourceDesireId = desire?.id,
                    sourceGoalId = topGoalId(next, scopeId),
                    evidenceIds = desire?.evidence?.map { it.id }.orEmpty(),
                    priority = (frame.desirePull * 0.7f + frame.boredomPull * 0.3f).coerceIn(0f, 1f),
                    motivationStrength = frame.desirePull.coerceIn(0f, 1f),
                    status = HER_INTENTION_STATUS_OPEN,
                    eligibleAfter = now,
                    expiresAt = now + 72L * 60L * 60L * 1000L,
                    createdAt = now,
                    updatedAt = now,
                    revision = 1L
                )
                next = next.copy(motivation = next.motivation.copy(intentions = next.motivation.intentions + intention))
                intentionCreated++
            }
            val target = resolveTarget(next, scopeId)
            if (target == null) continue
            val action = HerActionIntent(
                scopeId = scopeId,
                actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
                status = HER_ACTION_STATUS_SCHEDULED,
                deliveryState = HER_DELIVERY_NOT_SUBMITTED,
                outcomeState = HER_OUTCOME_NONE,
                sourceIntentionId = intention.id,
                sourceDesireId = intention.sourceDesireId,
                sourceGoalId = intention.sourceGoalId,
                sourceThreadId = intention.sourceThreadId,
                evidenceIds = intention.evidenceIds,
                targetKind = target.first,
                targetBindingId = target.second,
                targetChannel = target.third,
                summary = intention.summary,
                topicKey = intention.normalizedTopicKey,
                createdAt = now,
                updatedAt = now,
                dueAt = now,
                expiresAt = intention.expiresAt,
                idempotencyKey = "outreach:${intention.id}",
                revision = 1L
            )
            val linked = intention.copy(
                status = HER_INTENTION_STATUS_ACTION_PENDING,
                linkedActionIntentId = action.id,
                updatedAt = now,
                revision = intention.revision + 1
            )
            val scopeState = next.behavior.scopes[scopeId] ?: HerBehaviorScopeState(scopeId = scopeId)
            next = next.copy(
                behavior = next.behavior.copy(
                    scopes = next.behavior.scopes + (scopeId to scopeState.copy(
                        scheduler = scopeState.scheduler.copy(activeIntentId = action.id, revision = scopeState.scheduler.revision + 1),
                        revision = scopeState.revision + 1
                    )),
                    intents = next.behavior.intents + (action.id to action)
                ),
                motivation = next.motivation.copy(
                    intentions = next.motivation.intentions.map { if (it.id == linked.id) linked else it }
                )
            )
            actionCreated++
            actionId = action.id
        }
        next = settleExpiredOutcomes(next, now)
        next = next.copy(
            behavior = next.behavior.copy(
                scheduler = next.behavior.scheduler.copy(
                    lastTickAt = now,
                    nextWakeAt = computeNextWakeAt(next, now),
                    revision = next.behavior.scheduler.revision + 1
                )
            ),
            motivation = next.motivation.copy(lastAdvancedAt = now)
        )
        return HerMotivationAdvanceResult(
            state = next,
            desireCreated = desireCreated,
            desireReinforced = desireReinforced,
            intentionCreated = intentionCreated,
            actionCreated = actionCreated,
            internalActionCreated = internalActionCreated,
            actionId = actionId,
            driveFrame = lastFrame
        )
    }

    /** Expire only pre-dispatch Actions; UNKNOWN/PROCESSING and terminal records are never re-sent or refunded here. */
    private fun expireDuePreDispatchActions(state: HerState, now: Long): HerState {
        val expirable = setOf(
            HER_ACTION_STATUS_PROPOSED, HER_ACTION_STATUS_VALIDATED,
            HER_ACTION_STATUS_SCHEDULED, HER_ACTION_STATUS_GENERATING,
            HER_ACTION_STATUS_READY
        )
        var next = state
        val due = state.behavior.intents.values
            .filter { it.expiresAt in 1L..now && it.status in expirable }
            .sortedBy { it.expiresAt }
        for (action in due) {
            val (releasedState, released) = releaseReservation(next, action, now, "expired_pre_dispatch")
            next = releasedState
            val expired = released.copy(
                status = HER_ACTION_STATUS_EXPIRED,
                deliveryState = HER_DELIVERY_CANCELLED,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "expired_pre_dispatch"),
                errorCode = "expired_pre_dispatch",
                updatedAt = now,
                revision = released.revision + 1
            )
            next = next.copy(behavior = next.behavior.copy(
                intents = next.behavior.intents + (expired.id to expired)
            ))
            val messageId = expired.delivery.localMessageId
            if (!messageId.isNullOrBlank()) {
                next = next.copy(messages = next.messages.map { message ->
                    if (message.id == messageId && message.deliveryStatus != HerChatMessageDeliveryStatus.ERASED) {
                        message.copy(
                            content = "",
                            deliveryStatus = HerChatMessageDeliveryStatus.CANCELLED,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = "expired_pre_dispatch"
                        )
                    } else message
                })
            }
            next = updateIntentionForAction(next, expired, HER_INTENTION_STATUS_EXPIRED, now, "expired_pre_dispatch")
            val scope = next.behavior.scopes[expired.scopeId]
            if (scope?.scheduler?.activeIntentId == expired.id) {
                next = next.copy(behavior = next.behavior.copy(
                    scopes = next.behavior.scopes + (expired.scopeId to scope.copy(
                        scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1)
                    ))
                ))
            }
            val history = HerActionHistoryEntry(
                actionIntentId = expired.id,
                scopeId = expired.scopeId,
                actionType = expired.actionType,
                finalStatus = expired.status,
                deliveryState = expired.deliveryState,
                outcomeState = expired.outcomeState,
                channel = expired.targetChannel,
                createdAt = expired.createdAt,
                finishedAt = now,
                reasonCode = "expired_pre_dispatch",
                outboxId = expired.delivery.outboxId.orEmpty(),
                receiptRef = expired.delivery.externalMessageId ?: expired.delivery.outboxId ?: ""
            )
            next = next.copy(behavior = next.behavior.copy(
                history = (next.behavior.history + history).takeLast(HER_MAX_ACTION_HISTORY)
            ))
        }
        return next
    }

    /** Pure next-wake estimate for sleep pressure, UNKNOWN governance, expiry and cooldowns. */
    fun computeNextWakeAt(state: HerState, now: Long): Long? {
        val candidates = ArrayList<Long>()
        fun add(at: Long?) { if (at != null && at > now) candidates += at }
        val sleep = state.characterBody.sleep
        if (sleep.mode == HerSleepMode.AWAKE) {
            if (sleep.pressure < HER_SLEEP_ONSET_THRESHOLD) {
                val ratio = (1.0 - sleep.pressure) / (1.0 - HER_SLEEP_ONSET_THRESHOLD)
                if (ratio.isFinite() && ratio > 1.0) {
                    val ms = (kotlin.math.ln(ratio) * HER_SLEEP_TAU_WAKE_MS.toDouble()).toLong()
                    add(now + ms + HER_SLEEP_ONSET_SUSTAIN_MS)
                }
            } else if (sleep.highPressureSince != null) {
                add(sleep.highPressureSince!! + HER_SLEEP_ONSET_SUSTAIN_MS)
            }
            sleep.lastWakeAt?.let { add(it + HER_SLEEP_MIN_AWAKE_MS) }
        } else {
            if (sleep.pressure > HER_SLEEP_WAKE_THRESHOLD) {
                val ratio = sleep.pressure / HER_SLEEP_WAKE_THRESHOLD
                if (ratio.isFinite() && ratio > 1.0) {
                    val ms = (kotlin.math.ln(ratio) * HER_SLEEP_TAU_SLEEP_MS.toDouble()).toLong()
                    add(now + ms)
                }
            }
            sleep.sleepStartedAt?.let {
                add(it + HER_SLEEP_MIN_SLEEP_MS)
                add(it + HER_SLEEP_MAX_SLEEP_MS)
            }
        }
        for (action in state.behavior.intents.values) {
            if (action.expiresAt > now) add(action.expiresAt)
            if (action.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                action.status == HER_ACTION_STATUS_SCHEDULED &&
                action.dueAt > now
            ) add(action.dueAt)
            val gov = action.unknownGovernance ?: continue
            if (gov.capacityState == HER_UNKNOWN_CAPACITY_ACTIVE) add(gov.retentionDeadlineAt)
            if (gov.capacityState == HER_UNKNOWN_CAPACITY_ISOLATED) {
                val isolatedAt = gov.isolatedAt ?: continue
                add(isolatedAt + HER_UNKNOWN_QUARANTINE_RETENTION_MS)
            }
        }
        state.motivation.intentions.forEach { if (it.expiresAt > now) add(it.expiresAt) }
        state.behavior.roleGlobalOutreachBudget.globalCooldownUntil?.let { add(it) }
        for (scope in state.behavior.scopes.values) {
            scope.scheduler.localNotificationBudget.cooldownUntil?.let { add(it) }
            scope.scheduler.qqPrivateBudget.cooldownUntil?.let { add(it) }
        }
        for (request in state.characterBody.sleepMaintenance) {
            if (request.status == HER_SLEEP_MAINT_STATUS_PENDING ||
                request.status == HER_SLEEP_MAINT_STATUS_REQUESTED
            ) add(request.requestedAt + 60_000L)
            if (request.status == HER_SLEEP_MAINT_STATUS_RUNNING && request.leaseUntil > now) {
                add(request.leaseUntil)
            }
        }
        return candidates.minOrNull()?.let { maxOf(it, now + 60_000L) }
    }

    fun advanceBody(
        body: HerCharacterBodyState,
        now: Long,
        monoNow: Long? = null,
        bootId: String? = null
    ): HerCharacterBodyState {
        val sleep = body.sleep
        if (sleep.lastAdvancedAt <= 0L) {
            return body.copy(
                sleep = sleep.copy(
                    lastAdvancedAt = now,
                    lastMonotonicAt = monoNow,
                    bootSessionId = bootId ?: sleep.bootSessionId,
                    revision = sleep.revision + 1
                ),
                lastUpdatedAt = now
            )
        }
        val wallDelta = now - sleep.lastAdvancedAt
        var anomalyAt = sleep.lastClockAnomalyAt
        val priorBoot = sleep.bootSessionId
        val bootChanged = bootId != null && priorBoot != null && bootId != priorBoot
        var useMono = false
        var delta = wallDelta
        val lastMono = sleep.lastMonotonicAt
        if (!bootChanged && monoNow != null && lastMono != null && monoNow >= lastMono) {
            val monoDelta = monoNow - lastMono
            val sameBoot = bootId == null || priorBoot == null || bootId == priorBoot
            val wallRollback = wallDelta < 0L
            val withinAgreement = kotlin.math.abs(monoDelta - wallDelta) <= 5L * 60L * 1000L
            if (sameBoot && (bootId != null || wallRollback || withinAgreement)) {
                useMono = true
                delta = monoDelta
                if (wallRollback) anomalyAt = now
            }
        }
        if (!useMono) {
            delta = wallDelta
            if (wallDelta < 0L) anomalyAt = now
        }
        var clamped = false
        if (delta < 0L) {
            delta = 0L
            anomalyAt = now
        } else if (delta > HER_SLEEP_MAX_STEP_MS) {
            delta = HER_SLEEP_MAX_STEP_MS
            clamped = true
        }
        val pressure = herSleepPressureAt(sleep.pressure, sleep.mode, delta)
        // New boot: every elapsedRealtime-derived anchor from the old boot is invalid.
        // Rebuild monotonic anchors from persisted wall anchors using a capped recovery
        // interval; high-pressure continuity is never carried across a boot boundary.
        val recoveryWindow = HER_SLEEP_MAX_STEP_MS
        fun wallRecoveredElapsed(anchor: Long?): Long? =
            anchor?.let { (now - it).coerceIn(0L, recoveryWindow) }
        if (bootChanged) anomalyAt = now
        val priorHighSince = if (bootChanged) null else sleep.highPressureSince
        val highPressureSince = if (sleep.mode == HerSleepMode.AWAKE &&
            pressure >= HER_SLEEP_ONSET_THRESHOLD
        ) (priorHighSince ?: now) else null
        var sleepStartedMono = if (bootChanged) null else sleep.sleepStartedMonotonicAt
        var lastWakeMono = if (bootChanged) null else sleep.lastWakeMonotonicAt
        val highPressureMono = when {
            highPressureSince == null -> null
            priorHighSince == null -> monoNow
            bootChanged -> null
            sleep.highPressureSinceMonotonicAt != null -> sleep.highPressureSinceMonotonicAt
            monoNow != null -> monoNow - (wallRecoveredElapsed(priorHighSince) ?: 0L)
            else -> null
        }
        if (monoNow != null) {
            if (sleepStartedMono == null && sleep.sleepStartedAt != null && sleep.mode == HerSleepMode.ASLEEP) {
                sleepStartedMono = monoNow - (wallRecoveredElapsed(sleep.sleepStartedAt) ?: 0L)
            }
            if (lastWakeMono == null && sleep.lastWakeAt != null) {
                lastWakeMono = monoNow - (wallRecoveredElapsed(sleep.lastWakeAt) ?: 0L)
            }
            if (highPressureMono == null && highPressureSince != null && priorHighSince != null &&
                !bootChanged
            ) {
                // filled below via variable; kept for clarity
            }
        }
        val resolvedHighPressureMono = if (highPressureMono == null && highPressureSince != null &&
            priorHighSince != null && !bootChanged && monoNow != null
        ) monoNow - (wallRecoveredElapsed(priorHighSince) ?: 0L) else highPressureMono
        return body.copy(
            sleep = sleep.copy(
                pressure = pressure,
                lastAdvancedAt = now,
                lastMonotonicAt = if (bootChanged) monoNow else (monoNow ?: sleep.lastMonotonicAt),
                bootSessionId = bootId ?: sleep.bootSessionId,
                highPressureSince = highPressureSince,
                highPressureSinceMonotonicAt = if (highPressureSince == null) null else resolvedHighPressureMono,
                sleepStartedMonotonicAt = if (bootChanged) sleepStartedMono else if (sleep.mode == HerSleepMode.ASLEEP) sleepStartedMono else sleep.sleepStartedMonotonicAt,
                lastWakeMonotonicAt = lastWakeMono,
                lastClockAnomalyAt = anomalyAt,
                lastAdvanceWasClamped = clamped,
                revision = sleep.revision + 1
            ),
            lastUpdatedAt = now
        )
    }

    /** Duration source for policy windows: verified same-boot monotonic anchor, else capped wall recovery. */
    private fun policyElapsed(
        priorSleep: HerSleepPressureState,
        now: Long,
        monoNow: Long?,
        bootId: String?,
        wallAnchor: Long?,
        monoAnchor: Long?
    ): Long? {
        if (wallAnchor == null) return null
        val sameBoot = bootId == null || priorSleep.bootSessionId == null || bootId == priorSleep.bootSessionId
        val lastMonotonic = priorSleep.lastMonotonicAt
        val validMono = sameBoot && monoNow != null && lastMonotonic != null &&
            monoNow >= lastMonotonic && monoAnchor != null && monoNow >= monoAnchor
        val raw = if (validMono) monoNow!! - monoAnchor!! else now - wallAnchor
        return raw.coerceIn(0L, HER_SLEEP_MAX_STEP_MS)
    }

    fun startSleep(
        state: HerState,
        now: Long,
        reason: String = "explicit",
        monoNow: Long? = null,
        bootId: String? = null
    ): HerState {
        val body = advanceBody(state.characterBody, now, monoNow, bootId)
        val sleep = body.sleep
        if (sleep.mode == HerSleepMode.ASLEEP) return state.copy(characterBody = body)
        val id = newHerId("sleep")
        val episode = HerSleepEpisode(
            id = id,
            startedAt = now,
            startPressure = sleep.pressure,
            reason = reason,
            createdAt = now
        )
        val next = body.copy(
            sleep = sleep.copy(
                mode = HerSleepMode.ASLEEP,
                sleepStartedAt = now,
                sleepStartedMonotonicAt = monoNow,
                lastEpisodeId = id,
                lastWakeMonotonicAt = sleep.lastWakeMonotonicAt,
                highPressureSince = null,
                highPressureSinceMonotonicAt = null,
                bootSessionId = bootId ?: sleep.bootSessionId,
                revision = sleep.revision + 1
            ),
            episodes = (body.episodes + episode).takeLast(HER_SLEEP_MAX_EPISODES),
            sleepMaintenance = (body.sleepMaintenance + HerSleepMaintenanceRequest(
                id = "sleep-maintenance:$id",
                episodeId = id,
                status = HER_SLEEP_MAINT_STATUS_PENDING,
                requestedAt = now,
                revision = 1L
            )).takeLast(HER_SLEEP_MAINT_MAX_RECORDS)
        )
        return state.copy(characterBody = next)
    }

    fun wake(
        state: HerState,
        now: Long,
        reason: String = "explicit",
        monoNow: Long? = null,
        bootId: String? = null
    ): HerState {
        val priorSleep = state.characterBody.sleep
        val slept = policyElapsed(
            priorSleep = priorSleep,
            now = now,
            monoNow = monoNow,
            bootId = bootId,
            wallAnchor = priorSleep.sleepStartedAt,
            monoAnchor = priorSleep.sleepStartedMonotonicAt
        ) ?: 0L
        val body = advanceBody(state.characterBody, now, monoNow, bootId)
        val sleep = body.sleep
        if (sleep.mode == HerSleepMode.AWAKE) return state.copy(characterBody = body)
        val interrupted = slept < HER_SLEEP_MIN_SLEEP_MS ||
            reason == "explicit" || reason == "explicit_user" || reason == "user_wake"
        val episodes = body.episodes.map { episode ->
            if (episode.id == sleep.lastEpisodeId && episode.endedAt == null) {
                episode.copy(
                    endedAt = now,
                    endPressure = sleep.pressure,
                    interrupted = interrupted,
                    reason = reason
                )
            } else episode
        }
        val next = body.copy(
            sleep = sleep.copy(
                mode = HerSleepMode.AWAKE,
                sleepStartedAt = null,
                sleepStartedMonotonicAt = null,
                lastWakeAt = now,
                lastWakeMonotonicAt = monoNow,
                highPressureSince = null,
                highPressureSinceMonotonicAt = null,
                bootSessionId = bootId ?: sleep.bootSessionId,
                revision = sleep.revision + 1
            ),
            episodes = episodes
        )
        return state.copy(characterBody = next)
    }

    fun applySleepPolicy(
        state: HerState,
        now: Long,
        reason: String = "sleep_policy",
        monoNow: Long? = null,
        bootId: String? = null
    ): HerState {
        val prior = state.characterBody.sleep
        val body = advanceBody(state.characterBody, now, monoNow, bootId)
        val sleep = body.sleep
        var next = state.copy(characterBody = body)
        if (sleep.mode == HerSleepMode.AWAKE) {
            val sinceWake = policyElapsed(
                prior, now, monoNow, bootId, sleep.lastWakeAt, prior.lastWakeMonotonicAt
            ) ?: Long.MAX_VALUE
            val highSince = sleep.highPressureSince
            val sustainedElapsed = policyElapsed(
                prior, now, monoNow, bootId, highSince, sleep.highPressureSinceMonotonicAt
            ) ?: 0L
            val sustained = highSince != null && sustainedElapsed >= HER_SLEEP_ONSET_SUSTAIN_MS
            if (sleep.pressure >= HER_SLEEP_ONSET_THRESHOLD && sustained &&
                sinceWake >= HER_SLEEP_MIN_AWAKE_MS
            ) next = startSleep(next, now, reason, monoNow, bootId)
        } else {
            val slept = policyElapsed(
                prior, now, monoNow, bootId, sleep.sleepStartedAt, prior.sleepStartedMonotonicAt
            ) ?: 0L
            val wakeReason = when {
                slept >= HER_SLEEP_MAX_SLEEP_MS -> "max_sleep"
                slept >= HER_SLEEP_MIN_SLEEP_MS &&
                    sleep.pressure <= HER_SLEEP_WAKE_THRESHOLD -> "pressure_low"
                else -> null
            }
            if (wakeReason != null) next = wake(next, now, wakeReason, monoNow, bootId)
        }
        return next
    }

    private fun isEligibleOutcomeUserMessage(state: HerState, message: HerChatMessage): Boolean {
        if (message.role != "user") return false
        if (message.deliveryStatus == HerChatMessageDeliveryStatus.ERASED) return false
        if (message.provenanceStatus == HER_PROVENANCE_QUARANTINED) return false
        if (message.sourceActionIntentId != null || message.outboxId != null) return false
        val text = message.content.trim()
        if (text.isBlank() || text == "[已删除]") return false
        val erased = state.memoryErasureTombstones.flatMap { it.sourceMessageIds }.toSet()
        return message.id !in erased
    }

    private fun isOutcomeObservable(action: HerActionIntent): Boolean =
        action.status == HER_ACTION_STATUS_COMPLETED &&
            action.erasureAt == null &&
            action.deliveryState in setOf(
                HER_DELIVERY_PLATFORM_ACCEPTED,
                HER_DELIVERY_PLATFORM_DELIVERED,
                HER_DELIVERY_LOCAL_POSTED
            )

    fun settleRespondedOutcomes(
        state: HerState,
        scopeId: String,
        userMessages: List<HerChatMessage>,
        now: Long
    ): HerState {
        if (userMessages.isEmpty()) return state
        var changed = false
        val intents = state.behavior.intents.mapValues { (_, action) ->
            if (action.scopeId != scopeId || !isOutcomeObservable(action) ||
                action.outcome.state != HER_OUTCOME_PENDING
            ) action
            else {
                val openedAt = action.outcome.openedAt ?: action.updatedAt
                val dueAt = action.outcome.replyDueAt ?: return@mapValues action
                val reply = userMessages
                    .filter {
                        it.createdAt in openedAt..dueAt &&
                            isEligibleOutcomeUserMessage(state, it)
                    }
                    .minByOrNull { it.createdAt }
                if (reply == null) action
                else {
                    changed = true
                    action.copy(
                        outcomeState = HER_OUTCOME_RESPONDED,
                        outcome = action.outcome.copy(
                            state = HER_OUTCOME_RESPONDED,
                            respondedAt = reply.createdAt,
                            settledAt = now,
                            observedReplyMessageId = reply.id,
                            reasonCode = "same_scope_user_reply"
                        ),
                        updatedAt = now,
                        revision = action.revision + 1
                    )
                }
            }
        }
        return if (!changed) state else state.copy(behavior = state.behavior.copy(intents = intents))
    }

    fun settleExpiredOutcomes(state: HerState, now: Long): HerState {
        var changed = false
        val intents = state.behavior.intents.mapValues { (_, action) ->
            if (!isOutcomeObservable(action) || action.outcome.state != HER_OUTCOME_PENDING) action
            else {
                val due = action.outcome.replyDueAt
                if (due == null || now < due) action
                else {
                    val openedAt = action.outcome.openedAt ?: action.createdAt
                    val reply = state.messages
                        .filter { it.scopeId == action.scopeId }
                        .filter { it.createdAt in openedAt..due }
                        .filter { isEligibleOutcomeUserMessage(state, it) }
                        .minByOrNull { it.createdAt }
                    changed = true
                    if (reply != null) {
                        action.copy(
                            outcomeState = HER_OUTCOME_RESPONDED,
                            outcome = action.outcome.copy(
                                state = HER_OUTCOME_RESPONDED,
                                respondedAt = reply.createdAt,
                                settledAt = now,
                                observedReplyMessageId = reply.id,
                                reasonCode = "same_scope_user_reply_before_due"
                            ),
                            updatedAt = now,
                            revision = action.revision + 1
                        )
                    } else {
                        action.copy(
                            outcomeState = HER_OUTCOME_NO_REPLY,
                            outcome = action.outcome.copy(
                                state = HER_OUTCOME_NO_REPLY,
                                settledAt = now,
                                reasonCode = "reply_window_elapsed_no_reply"
                            ),
                            updatedAt = now,
                            revision = action.revision + 1
                        )
                    }
                }
            }
        }
        return if (!changed) state else state.copy(behavior = state.behavior.copy(intents = intents))
    }

    fun ingestMessages(state: HerState, scopeId: String, now: Long): HerState {
        val cursor = state.motivation.cursors[scopeId] ?: HerMotivationCursor(scopeId = scopeId)
        val candidates = state.messages
            .filter { it.scopeId == scopeId && it.role == "user" }
            .filter { msg ->
                val lastId = cursor.lastMessageId
                msg.createdAt > cursor.lastMessageAt ||
                    (msg.createdAt == cursor.lastMessageAt && lastId != null && msg.id > lastId)
            }
            .sortedWith(compareBy<HerChatMessage> { it.createdAt }.thenBy { it.id })
        if (candidates.isEmpty()) return state
        val erasedSourceIds = state.memoryErasureTombstones
            .flatMap { it.sourceMessageIds }.toSet()
        fun ingestible(message: HerChatMessage): Boolean {
            if (message.deliveryStatus == HerChatMessageDeliveryStatus.ERASED) return false
            if (message.provenanceStatus == HER_PROVENANCE_QUARANTINED) return false
            if (message.id in erasedSourceIds) return false
            val text = message.content.trim()
            if (text.isBlank() || text == "[已删除]") return false
            // An erased Action's linked message is never a live user input.
            if (message.sourceActionIntentId != null || message.outboxId != null) return false
            return true
        }
        val skipped = candidates.filterNot { ingestible(it) }
        val pending = candidates.filter { ingestible(it) }.take(8)
        val skippedKeys = skipped.map { "msg:${it.id}" }
        if (pending.isEmpty()) {
            val last = candidates.last()
            val keys = (cursor.processedEventKeys + skippedKeys).takeLast(64)
            return state.copy(motivation = state.motivation.copy(
                cursors = state.motivation.cursors + (scopeId to HerMotivationCursor(
                    scopeId = scopeId,
                    lastMessageAt = last.createdAt,
                    lastMessageId = last.id,
                    processedEventKeys = keys
                ))
            ))
        }
        var next = settleRespondedOutcomes(state, scopeId, candidates.filter { ingestible(it) }, now)
        for (message in pending) {
            val key = "msg:${message.id}"
            if (key in cursor.processedEventKeys) continue
            val proposition = message.content.trim().take(240)
            next = recordDesireExperience(
                state = next,
                scopeId = scopeId,
                proposition = proposition,
                direction = HerDesireDirection.APPROACH,
                sourceType = "MESSAGE",
                sourceId = message.id,
                now = now,
                weight = 1f
            ).first
            next = recordNoveltyStimulus(
                state = next,
                scopeId = scopeId,
                fingerprint = normalizeTopicKey(proposition),
                sourceId = message.id,
                sourceType = "MESSAGE",
                now = now,
                novelty = 0.35
            )
        }
        val last = pending.last()
        val keys = (cursor.processedEventKeys + pending.map { "msg:${it.id}" } + skippedKeys).takeLast(64)
        next = next.copy(
            motivation = next.motivation.copy(
                cursors = next.motivation.cursors + (scopeId to HerMotivationCursor(
                    scopeId = scopeId,
                    lastMessageAt = last.createdAt,
                    lastMessageId = last.id,
                    processedEventKeys = keys
                ))
            )
        )
        return next
    }

    fun recordDesireExperience(
        state: HerState,
        scopeId: String,
        proposition: String,
        direction: HerDesireDirection,
        sourceType: String,
        sourceId: String,
        now: Long,
        weight: Float = 1f
    ): Pair<HerState, HerDesire> {
        val clean = proposition.trim().take(600)
        val key = normalizeTopicKey(clean)
        val evidenceId = "ev:${sourceType.lowercase()}:$sourceId:${direction.name}".take(160)
        val evidence = HerDesireEvidence(
            id = evidenceId,
            sourceType = sourceType,
            sourceId = sourceId,
            scopeId = scopeId,
            observedAt = now,
            weight = weight.coerceIn(0f, 2f),
            fingerprint = key
        )
        val existing = state.motivation.desires.firstOrNull {
            it.scopeId == scopeId && it.direction == direction && it.normalizedKey == key &&
                it.status in setOf(HerDesireStatus.ACTIVE, HerDesireStatus.SATISFIED, HerDesireStatus.COOLING)
        }
        val nextDesires: List<HerDesire>
        val result: HerDesire
        if (existing != null) {
            val repeated = existing.evidence.any { it.id == evidenceId }
            val adaptation = if (repeated) 0.15f else HER_DESIRE_REPEAT_ADAPTATION.toFloat().pow(
                existing.reinforcementCount.coerceIn(0, 8)
            )
            val gain = (1f - existing.intensity) * 0.28f * weight.coerceIn(0f, 2f) * adaptation
            val newIntensity = (existing.intensity + gain).coerceIn(0f, 1f)
            val evidenceList = (existing.evidence.filterNot { it.id == evidenceId } + evidence)
                .takeLast(HER_DESIRE_MAX_EVIDENCE)
            val reactivated = if (existing.status == HerDesireStatus.ACTIVE) existing.status else HerDesireStatus.ACTIVE
            result = existing.copy(
                intensity = newIntensity,
                status = reactivated,
                evidence = evidenceList,
                activationCount = existing.activationCount + 1,
                reinforcementCount = existing.reinforcementCount + 1,
                lastActivatedAt = now,
                coolingUntil = null,
                revision = existing.revision + 1
            )
            nextDesires = state.motivation.desires.map { if (it.id == existing.id) result else it }
        } else {
            val base = 0.24f * weight.coerceIn(0.2f, 2f)
            result = HerDesire(
                scopeId = scopeId,
                proposition = clean,
                normalizedKey = key,
                direction = direction,
                intensity = base.coerceIn(0f, 1f),
                status = HerDesireStatus.ACTIVE,
                evidence = listOf(evidence),
                activationCount = 1,
                reinforcementCount = 0,
                createdAt = now,
                lastActivatedAt = now,
                lastDecayAt = now,
                revision = 1L
            )
            nextDesires = (state.motivation.desires + result)
                .let { list ->
                    val scoped = list.filter { it.scopeId == scopeId }
                        .sortedWith(compareByDescending<HerDesire> { it.intensity }.thenBy { it.createdAt })
                    val active = scoped.filter { it.status == HerDesireStatus.ACTIVE }.take(HER_DESIRE_MAX_ACTIVE_PER_SCOPE)
                    val rest = scoped.filter { it.status != HerDesireStatus.ACTIVE }
                    val kept = (active + rest).take(HER_DESIRE_MAX_TOTAL_PER_SCOPE).map { it.id }.toSet()
                    list.filter { it.scopeId != scopeId || it.id in kept }
                }
        }
        return state.copy(
            motivation = state.motivation.copy(desires = nextDesires)
        ) to result
    }

    fun satisfyDesire(state: HerState, desireId: String, now: Long): HerState {
        val desires = state.motivation.desires.map { desire ->
            if (desire.id != desireId) desire
            else desire.copy(
                intensity = (desire.intensity * HER_DESIRE_SATISFY_DECAY.toFloat()).coerceIn(0f, 1f),
                status = HerDesireStatus.SATISFIED,
                lastSatisfiedAt = now,
                coolingUntil = now + HER_DESIRE_COOLING_MS,
                lastDecayAt = now,
                revision = desire.revision + 1
            )
        }
        return state.copy(motivation = state.motivation.copy(desires = desires))
    }

    fun letGoDesire(state: HerState, desireId: String, now: Long): HerState {
        val desires = state.motivation.desires.map { desire ->
            if (desire.id != desireId) desire
            else desire.copy(status = HerDesireStatus.LET_GO, lastDecayAt = now, revision = desire.revision + 1)
        }
        return state.copy(motivation = state.motivation.copy(desires = desires))
    }

    fun expireDesire(state: HerState, desireId: String, now: Long): HerState {
        val desires = state.motivation.desires.map { desire ->
            if (desire.id != desireId) desire
            else desire.copy(status = HerDesireStatus.EXPIRED, lastDecayAt = now, revision = desire.revision + 1)
        }
        return state.copy(motivation = state.motivation.copy(desires = desires))
    }

    fun advanceDesires(state: HerState, scopeId: String, now: Long): HerState {
        val desires = state.motivation.desires.map { desire ->
            if (desire.scopeId != scopeId) desire
            else when (desire.status) {
                HerDesireStatus.ACTIVE -> {
                    val deltaDays = ((now - desire.lastDecayAt).coerceAtLeast(0L)) / 86_400_000.0
                    val decayed = (desire.intensity.toDouble() * HER_DESIRE_DECAY_PER_DAY.pow(deltaDays)).toFloat()
                    val expired = decayed < HER_DESIRE_ACTIVE_MIN.toFloat()
                    desire.copy(
                        intensity = decayed.coerceIn(0f, 1f),
                        status = if (expired) HerDesireStatus.EXPIRED else HerDesireStatus.ACTIVE,
                        lastDecayAt = now,
                        revision = desire.revision + 1
                    )
                }
                HerDesireStatus.SATISFIED -> {
                    val satisfiedAt = desire.lastSatisfiedAt ?: now
                    val cooling = now - satisfiedAt >= HER_DESIRE_COOLING_START_MS
                    desire.copy(
                        status = if (cooling) HerDesireStatus.COOLING else HerDesireStatus.SATISFIED,
                        lastDecayAt = now,
                        revision = desire.revision + 1
                    )
                }
                HerDesireStatus.COOLING -> {
                    val until = desire.coolingUntil ?: now
                    val reactivate = now >= until
                    desire.copy(
                        status = if (reactivate && desire.intensity >= HER_DESIRE_ACTIVE_MIN.toFloat()) HerDesireStatus.ACTIVE else HerDesireStatus.COOLING,
                        lastDecayAt = now,
                        revision = desire.revision + 1
                    )
                }
                HerDesireStatus.LET_GO, HerDesireStatus.EXPIRED -> desire
            }
        }
        return state.copy(motivation = state.motivation.copy(desires = desires))
    }

    fun advanceBoredomAndNovelty(
        state: HerState,
        scopeId: String,
        now: Long,
        asleep: Boolean
    ): HerState {
        val boredom = state.motivation.boredom[scopeId] ?: HerBoredomState(scopeId = scopeId, lastAdvancedAt = now)
        val novelty = state.motivation.novelty[scopeId] ?: HerNoveltyState(scopeId = scopeId, lastAdvancedAt = now)
        val boredomDelta = (now - boredom.lastAdvancedAt).coerceAtLeast(0L)
        val noveltyDelta = (now - novelty.lastAdvancedAt).coerceAtLeast(0L)
        val hours = boredomDelta / 3_600_000.0
        val rate = when {
            asleep -> 0.0
            boredom.engagement < 0.5 -> HER_BOREDOM_ACCUM_PER_HOUR
            boredom.engagement > 0.65 -> -HER_BOREDOM_RELIEF_PER_HOUR
            else -> 0.0
        }
        val nextBoredom = boredom.copy(
            level = (boredom.level + rate * hours).coerceIn(0.0, HER_BOREDOM_MAX),
            lastAdvancedAt = now,
            revision = boredom.revision + 1
        )
        val noveltyHours = noveltyDelta / 3_600_000.0
        val nextNovelty = novelty.copy(
            level = (novelty.level * exp(-HER_NOVELTY_DECAY_PER_HOUR * noveltyHours)).coerceIn(0.0, HER_NOVELTY_MAX),
            lastAdvancedAt = now,
            revision = novelty.revision + 1
        )
        return state.copy(
            motivation = state.motivation.copy(
                boredom = state.motivation.boredom + (scopeId to nextBoredom),
                novelty = state.motivation.novelty + (scopeId to nextNovelty)
            )
        )
    }

    fun recordNoveltyStimulus(
        state: HerState,
        scopeId: String,
        fingerprint: String,
        sourceId: String,
        sourceType: String,
        now: Long,
        novelty: Double
    ): HerState {
        val key = normalizeTopicKey(fingerprint)
        if (key.isBlank()) return state
        val current = state.motivation.novelty[scopeId] ?: HerNoveltyState(scopeId = scopeId, lastAdvancedAt = now)
        if (current.stimuli.any { it.fingerprint == key }) {
            // Repeated stimulus does not manufacture additional novelty.
            return state
        }
        val stimulus = HerNoveltyStimulus(
            fingerprint = key,
            sourceId = sourceId,
            sourceType = sourceType,
            at = now,
            novelty = novelty.coerceIn(0.0, 1.0)
        )
        val stimuli = (current.stimuli + stimulus).takeLast(HER_NOVELTY_MAX_STIMULI)
        val next = current.copy(
            level = (current.level * 0.9 + novelty.coerceIn(0.0, 1.0) * 0.4).coerceIn(0.0, HER_NOVELTY_MAX),
            stimuli = stimuli,
            lastAdvancedAt = now,
            revision = current.revision + 1
        )
        return state.copy(motivation = state.motivation.copy(novelty = state.motivation.novelty + (scopeId to next)))
    }

    fun relieveBoredom(state: HerState, scopeId: String, engagement: Double, relief: Double, now: Long): HerState {
        val current = state.motivation.boredom[scopeId] ?: HerBoredomState(scopeId = scopeId, lastAdvancedAt = now)
        val next = current.copy(
            level = (current.level - relief.coerceAtLeast(0.0)).coerceIn(0.0, HER_BOREDOM_MAX),
            engagement = engagement.coerceIn(0.0, 1.0),
            lastRelievedAt = now,
            lastAdvancedAt = now,
            revision = current.revision + 1
        )
        return state.copy(motivation = state.motivation.copy(boredom = state.motivation.boredom + (scopeId to next)))
    }

    private fun applyInternalBehaviorEffects(
        state: HerState,
        scopeId: String,
        actionType: String,
        actionId: String,
        sourceIds: List<String>,
        now: Long
    ): HerState {
        var next = when (actionType) {
            HER_ACTION_TYPE_REST -> relieveBoredom(state, scopeId, 0.3, 0.05, now)
            HER_ACTION_TYPE_EXPLORE, HER_ACTION_TYPE_INTEREST_ACTIVITY -> {
                val relieved = relieveBoredom(state, scopeId, 0.7, 0.2, now)
                recordNoveltyStimulus(
                    relieved, scopeId, "internal:${actionType}:${now / INTERNAL_ACTION_COOLDOWN_MS}",
                    actionId, "internal_action", now, 0.3
                )
            }
            else -> relieveBoredom(state, scopeId, 0.6, 0.1, now)
        }
        val cognition = next.cognition
        val cognitionScope = cognition.scopes[scopeId] ?: return next
        val world = cognitionScope.innerWorld
        val nextWorld = when (actionType) {
            HER_ACTION_TYPE_INTEREST_ACTIVITY -> {
                val targetId = sourceIds.firstOrNull()
                val interests = world.interests.map { interest ->
                    if (interest.id == targetId || (targetId == null && interest.status == HerInterestStatus.ACTIVE)) {
                        interest.copy(
                            lastEngagedAt = now,
                            updatedAt = now,
                            reinforcementCount = interest.reinforcementCount.coerceAtLeast(0) + 1,
                            strength = (interest.strength + 0.05f).coerceIn(0f, 1f)
                        )
                    } else interest
                }
                world.copy(interests = interests)
            }
            HER_ACTION_TYPE_COMMITMENT, HER_ACTION_TYPE_GOAL_ADVANCE -> {
                val targetId = sourceIds.firstOrNull() ?: world.goals
                    .filter { it.status == HerGoalStatus.ACTIVE }
                    .maxByOrNull { it.priority }?.id
                val goals = world.goals.map { goal ->
                    if (goal.id == targetId) {
                        val progress = (goal.progress + if (actionType == HER_ACTION_TYPE_GOAL_ADVANCE) 0.08f else 0.04f)
                            .coerceIn(0f, 1f)
                        goal.copy(
                            progress = progress,
                            status = if (progress >= 1f) HerGoalStatus.COMPLETED else goal.status,
                            updatedAt = now
                        )
                    } else goal
                }
                world.copy(goals = goals)
            }
            HER_ACTION_TYPE_FOLLOW_UP -> {
                val targetId = sourceIds.firstOrNull()
                val threads = world.openThreads.map { thread ->
                    if (thread.id == targetId || (targetId == null && thread.status == HerOpenThreadStatus.OPEN)) {
                        thread.copy(
                            lastRelevantAt = now,
                            updatedAt = now,
                            importance = (thread.importance + 0.03f).coerceIn(0f, 1f)
                        )
                    } else thread
                }
                world.copy(openThreads = threads)
            }
            HER_ACTION_TYPE_INTERNAL_REFLECT -> {
                val reflection = world.reflectionState.copy(
                    lastReflectedAt = now,
                    lastReflectionId = actionId,
                    reflectionCount = world.reflectionState.reflectionCount.coerceAtLeast(0) + 1
                )
                world.copy(reflectionState = reflection)
            }
            else -> world
        }
        if (nextWorld !== world) {
            next = next.copy(cognition = cognition.copy(
                scopes = cognition.scopes + (scopeId to cognitionScope.copy(innerWorld = nextWorld))
            ))
        }
        return next
    }

    fun buildDriveFrame(state: HerState, scopeId: String, now: Long): HerDriveFrame {
        val desires = state.motivation.desires.filter { it.scopeId == scopeId && it.status == HerDesireStatus.ACTIVE }
        val topDesire = desires.maxByOrNull { it.intensity }
        val desirePull = topDesire?.intensity ?: 0f
        val boredom = state.motivation.boredom[scopeId] ?: HerBoredomState(scopeId = scopeId)
        val novelty = state.motivation.novelty[scopeId] ?: HerNoveltyState(scopeId = scopeId)
        val sleepPressure = state.characterBody.sleep.pressure.toFloat().coerceIn(0f, 1f)
        val cognition = state.cognition.scopes[scopeId]
        val stress = ((cognition?.emotion?.pent?.values?.sum() ?: 0f) + (cognition?.emotion?.ruminationLoad ?: 0f))
            .coerceIn(0f, 1f)
        val energy = (1f - sleepPressure * 0.6f - stress * 0.25f).coerceIn(0.1f, 1f)
        val inner = cognition?.innerWorld
        val activeGoals = inner?.goals?.filter { it.status == HerGoalStatus.ACTIVE }.orEmpty()
        val openThreads = inner?.openThreads?.filter { it.status == HerOpenThreadStatus.OPEN }.orEmpty()
        val activeInterests = inner?.interests?.filter { it.status == HerInterestStatus.ACTIVE }.orEmpty()
        val constraints = mutableListOf<String>()
        if (!state.settings.behaviorEnabled) constraints += "behavior_disabled"
        if (state.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED) constraints += "migration_pending"
        if (state.characterBody.sleep.mode == HerSleepMode.ASLEEP) constraints += "asleep"
        val scopePolicy = state.behavior.scopes[scopeId]
        if (scopePolicy?.policyOutreachOptOut == true) constraints += "outreach_opt_out"
        if (isQuietNow(now, state.settings.activeQuietStart, state.settings.activeQuietEnd)) constraints += "quiet_window"
        val latestMessageAt = state.messages.filter {
            it.scopeId == scopeId && isVisibleChatMessage(it.deliveryStatus)
        }.maxOfOrNull { it.createdAt } ?: 0L
        val intervalMs = state.settings.activeIntervalMinutes.coerceIn(15, 24 * 60) * 60_000L
        if (latestMessageAt > 0L && now - latestMessageAt < intervalMs) constraints += "recent_chat_guard"
        val target = resolveTarget(state, scopeId)
        if (target == null) constraints += "no_authorized_channel"
        val budgetBlocked = target != null && !budgetAvailable(state, scopeId, target.third, now)
        if (budgetBlocked) constraints += "budget_or_cooldown_blocked"
        val candidates = buildList {
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_SLEEP,
                score = (sleepPressure - 0.5f).coerceIn(0f, 1f),
                reasonCode = "sleep_pressure",
                sourceIds = emptyList()
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_REST,
                score = (0.7f - energy).coerceAtLeast(0f),
                reasonCode = "low_energy",
                sourceIds = emptyList()
            ))
            val belowBoredomThreshold = boredom.level < HER_BOREDOM_EXPLORE_THRESHOLD
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_EXPLORE,
                score = if (belowBoredomThreshold) 0f
                    else (boredom.level.toFloat() * 0.8f + novelty.level.toFloat() * 0.2f).coerceIn(0f, 1f),
                reasonCode = if (belowBoredomThreshold) "boredom_below_threshold" else "boredom_novelty",
                sourceIds = emptyList(),
                allowed = !belowBoredomThreshold,
                blockedReason = if (belowBoredomThreshold) "boredom_below_threshold" else ""
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_INTERNAL_REFLECT,
                score = (stress * 0.8f + (1f - energy) * 0.15f).coerceIn(0f, 1f),
                reasonCode = "reflection_pressure",
                sourceIds = emptyList()
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_GOAL_ADVANCE,
                score = activeGoals.filter { it.progress < 1f }
                    .maxOfOrNull { it.priority }?.times(0.95f) ?: 0f,
                reasonCode = "active_goal_advance",
                sourceIds = activeGoals.filter { it.progress < 1f }
                    .sortedByDescending { it.priority }.take(3).map { it.id }
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_INTEREST_ACTIVITY,
                score = activeInterests.maxOfOrNull { it.strength }?.times(0.7f) ?: 0f,
                reasonCode = "active_interest",
                sourceIds = activeInterests.take(3).map { it.id }
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_COMMITMENT,
                score = activeGoals.maxOfOrNull { it.priority }?.times(0.9f) ?: 0f,
                reasonCode = "active_goal",
                sourceIds = activeGoals.take(3).map { it.id }
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_FOLLOW_UP,
                score = openThreads.maxOfOrNull { it.importance }?.times(0.75f) ?: 0f,
                reasonCode = "open_thread",
                sourceIds = openThreads.take(3).map { it.id }
            ))
            add(HerDriveCandidate(
                actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
                score = (desirePull * 1.1f + (1f - energy) * 0.1f + boredom.level.toFloat() * 0.1f)
                    .coerceIn(0f, 1f),
                reasonCode = "desire_outreach",
                sourceIds = topDesire?.let { listOf(it.id) } ?: emptyList(),
                allowed = constraints.isEmpty(),
                blockedReason = constraints.firstOrNull().orEmpty(),
                requiresModel = true
            ))
        }
        val allowedPrimary = candidates.filter { it.allowed }.maxByOrNull { it.score }
        val primary = allowedPrimary?.actionType
            ?: if (sleepPressure >= HER_SLEEP_ONSET_THRESHOLD.toFloat()) HER_ACTION_TYPE_SLEEP
            else if (constraints.isNotEmpty()) "BLOCKED"
            else HER_ACTION_TYPE_REST
        return HerDriveFrame(
            scopeId = scopeId,
            primary = primary,
            desirePull = desirePull,
            boredomPull = boredom.level.toFloat().coerceIn(0f, 1f),
            noveltyPull = novelty.level.toFloat().coerceIn(0f, 1f),
            sleepPressure = sleepPressure,
            energyModulation = energy,
            stressModulation = 1f - stress,
            candidates = candidates,
            constraints = constraints,
            sourceIds = topDesire?.let { listOf(it.id) } ?: emptyList(),
            computedAt = now,
            revision = state.motivation.lastDriveFrame?.revision?.plus(1) ?: 1L
        )
    }

    fun isQuietNow(now: Long, start: Int, end: Int): Boolean {
        val s = start.coerceIn(0, 23)
        val e = end.coerceIn(0, 23)
        if (s == e) return false
        val hour = java.time.Instant.ofEpochMilli(now)
            .atZone(java.time.ZoneId.systemDefault()).hour
        return if (s > e) hour >= s || hour < e else hour in s until e
    }

    fun resolveTarget(state: HerState, scopeId: String): Triple<String, String, String>? {
        val scope = state.identity.scopes.firstOrNull { it.id == scopeId } ?: return null
        if (scope.type != HER_SCOPE_TYPE_PRIVATE) return null
        val bindings = state.identity.bindings.filter {
            it.scopeId == scopeId && it.bindingStatus == HER_BINDING_ACTIVE
        }
        fun channelOf(binding: HerChannelBinding): HerChannel? =
            state.identity.channels.firstOrNull { it.id == binding.channelId }
        val qq = bindings.firstOrNull { channelOf(it)?.channelType == HER_CHANNEL_QQ_PRIVATE }
        if (qq != null && state.settings.qq.enabled && state.settings.qq.activeEnabled) {
            return Triple("qq_private", qq.id, HER_CHANNEL_QQ_PRIVATE)
        }
        val local = bindings.firstOrNull { channelOf(it)?.channelType == HER_CHANNEL_LOCAL }
        if (local != null && state.settings.activeEnabled) {
            return Triple("local", local.id, HER_CHANNEL_LOCAL)
        }
        return null
    }

    fun topDesire(state: HerState, scopeId: String): HerDesire? =
        state.motivation.desires.filter { it.scopeId == scopeId && it.status == HerDesireStatus.ACTIVE }
            .maxByOrNull { it.intensity }

    fun topGoalId(state: HerState, scopeId: String): String? =
        state.cognition.scopes[scopeId]?.innerWorld?.goals
            ?.filter { it.status == HerGoalStatus.ACTIVE }
            ?.maxByOrNull { it.priority }?.id

    // ---------- Role-level budget / per-Scope channel budget ----------
    fun budgetChannelFor(targetChannel: String): String = when (targetChannel) {
        HER_CHANNEL_QQ_PRIVATE -> HER_OUTREACH_CHANNEL_QQ_PRIVATE
        else -> HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION
    }

    fun normalizeBudgetDate(state: HerState, now: Long): HerState {
        val day = localDayKey(now)
        val global = state.behavior.roleGlobalOutreachBudget
        val role = if (day > global.globalOutreachDayKey) {
            global.copy(
                globalOutreachDayKey = day,
                globalDailyLimit = state.settings.globalDailyLimit.coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
                globalOutreachCountToday = 0,
                globalReservedCountToday = 0,
                revision = global.revision + 1
            )
        } else global.copy(
            globalDailyLimit = state.settings.globalDailyLimit.coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
            revision = global.revision + 1
        )
        val scopes = state.behavior.scopes.mapValues { (_, scope) ->
            scope.copy(scheduler = scope.scheduler.copy(
                localNotificationBudget = advanceChannelDay(
                    scope.scheduler.localNotificationBudget,
                    day,
                    state.settings.localNotificationDailyLimit,
                    scope.scheduler.localNotificationBudget.channel
                ),
                qqPrivateBudget = advanceChannelDay(
                    scope.scheduler.qqPrivateBudget,
                    day,
                    state.settings.qqPrivateDailyLimit,
                    scope.scheduler.qqPrivateBudget.channel
                )
            ))
        }
        return state.copy(behavior = state.behavior.copy(
            roleGlobalOutreachBudget = role,
            scopes = scopes
        ))
    }

    private fun advanceChannelDay(
        raw: HerChannelBudgetState,
        day: String,
        limit: Int,
        channel: String
    ): HerChannelBudgetState {
        val reset = day > raw.outreachDayKey
        val base = raw.copy(
            channel = channel,
            dailyLimit = limit.coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
            revision = raw.revision + 1
        )
        return if (reset) base.copy(
            outreachDayKey = day,
            outreachCountToday = 0,
            reservedCountToday = 0,
            attemptDayKey = day,
            attemptCountToday = 0,
            retryDayKey = day,
            retryCountToday = 0
        ) else base
    }

    fun budgetAvailable(state: HerState, scopeId: String, targetChannel: String, now: Long): Boolean {
        val normalized = normalizeBudgetDate(state, now)
        val role = normalized.behavior.roleGlobalOutreachBudget
        if (role.globalOutreachCountToday + role.globalReservedCountToday >= role.globalDailyLimit) return false
        val channel = budgetChannelFor(targetChannel)
        val scope = normalized.behavior.scopes[scopeId]?.scheduler ?: return false
        val budget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE) scope.qqPrivateBudget else scope.localNotificationBudget
        if (budget.outreachCountToday + budget.reservedCountToday >= budget.dailyLimit) return false
        val globalCooldownUntil = role.globalCooldownUntil
        val budgetCooldownUntil = budget.cooldownUntil
        if (globalCooldownUntil != null && now < globalCooldownUntil) return false
        if (budgetCooldownUntil != null && now < budgetCooldownUntil) return false
        val recent = normalized.messages.filter {
            it.scopeId == scopeId && isVisibleChatMessage(it.deliveryStatus)
        }.maxOfOrNull { it.createdAt } ?: 0L
        val interval = normalized.settings.activeIntervalMinutes.coerceIn(15, 24 * 60) * 60_000L
        if (recent > 0L && now - recent < interval) return false
        return true
    }

    fun reserveBudget(
        state: HerState,
        action: HerActionIntent,
        now: Long
    ): Pair<HerState, HerActionIntent?> {
        val normalized = normalizeBudgetDate(state, now)
        val scopeId = action.scopeId
        val channel = budgetChannelFor(action.targetChannel)
        val scope = normalized.behavior.scopes[scopeId] ?: return normalized to null
        val budget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE) scope.scheduler.qqPrivateBudget else scope.scheduler.localNotificationBudget
        val role = normalized.behavior.roleGlobalOutreachBudget
        if (role.globalOutreachCountToday + role.globalReservedCountToday >= role.globalDailyLimit) return normalized to null
        if (budget.outreachCountToday + budget.reservedCountToday >= budget.dailyLimit) return normalized to null
        val day = localDayKey(now)
        val reservation = HerOutreachBudgetReservation(
            channel = channel,
            globalDayKey = day,
            channelDayKey = day,
            reservedAt = now,
            state = HER_BUDGET_RESERVED
        )
        val updatedAction = action.copy(
            budgetReservation = reservation,
            updatedAt = now,
            revision = action.revision + 1
        )
        val nextRole = role.copy(
            globalReservedCountToday = role.globalReservedCountToday + 1,
            globalOutreachDayKey = role.globalOutreachDayKey.ifBlank { day },
            revision = role.revision + 1
        )
        val nextScope = scope.copy(scheduler = scope.scheduler.copy(
            localNotificationBudget = if (channel == HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION)
                budget.copy(reservedCountToday = budget.reservedCountToday + 1, revision = budget.revision + 1)
            else budget,
            qqPrivateBudget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE)
                budget.copy(reservedCountToday = budget.reservedCountToday + 1, revision = budget.revision + 1)
            else scope.scheduler.qqPrivateBudget,
            revision = scope.scheduler.revision + 1
        ))
        val next = normalized.copy(
            behavior = normalized.behavior.copy(
                roleGlobalOutreachBudget = nextRole,
                scopes = normalized.behavior.scopes + (scopeId to nextScope),
                intents = normalized.behavior.intents + (action.id to updatedAction)
            )
        )
        return next to updatedAction
    }

    fun releaseReservation(
        state: HerState,
        action: HerActionIntent,
        now: Long,
        reason: String
    ): Pair<HerState, HerActionIntent> {
        val reservation = action.budgetReservation
        if (reservation == null || reservation.state != HER_BUDGET_RESERVED) {
            return state to action
        }
        val normalized = normalizeBudgetDate(state, now)
        val day = localDayKey(now)
        val sameDay = reservation.globalDayKey == day
        val scope = normalized.behavior.scopes[action.scopeId]
        val role = normalized.behavior.roleGlobalOutreachBudget
        val channel = reservation.channel
        val nextAction = action.copy(
            budgetReservation = reservation.copy(
                state = HER_BUDGET_RELEASED,
                releasedAt = now,
                releaseReasonCode = reason
            ),
            updatedAt = now,
            revision = action.revision + 1
        )
        if (scope == null) return normalized.copy(
            behavior = normalized.behavior.copy(
                intents = normalized.behavior.intents + (action.id to nextAction)
            )
        ) to nextAction
        val nextScope = if (sameDay) {
            scope.copy(scheduler = scope.scheduler.copy(
                localNotificationBudget = if (channel == HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION)
                    scope.scheduler.localNotificationBudget.copy(
                        reservedCountToday = (scope.scheduler.localNotificationBudget.reservedCountToday - 1).coerceAtLeast(0),
                        revision = scope.scheduler.localNotificationBudget.revision + 1
                    ) else scope.scheduler.localNotificationBudget,
                qqPrivateBudget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE)
                    scope.scheduler.qqPrivateBudget.copy(
                        reservedCountToday = (scope.scheduler.qqPrivateBudget.reservedCountToday - 1).coerceAtLeast(0),
                        revision = scope.scheduler.qqPrivateBudget.revision + 1
                    ) else scope.scheduler.qqPrivateBudget
            ))
        } else scope
        val nextRole = if (sameDay) role.copy(
            globalReservedCountToday = (role.globalReservedCountToday - 1).coerceAtLeast(0),
            revision = role.revision + 1
        ) else role
        val next = normalized.copy(
            behavior = normalized.behavior.copy(
                roleGlobalOutreachBudget = nextRole,
                scopes = normalized.behavior.scopes + (action.scopeId to nextScope),
                intents = normalized.behavior.intents + (action.id to nextAction)
            )
        )
        return next to nextAction
    }

    fun confirmBudget(
        state: HerState,
        action: HerActionIntent,
        now: Long
    ): Pair<HerState, HerActionIntent?> {
        val normalized = normalizeBudgetDate(state, now)
        val reservation = action.budgetReservation
        val day = localDayKey(now)
        val scope = normalized.behavior.scopes[action.scopeId] ?: return normalized to null
        val channel = budgetChannelFor(action.targetChannel)
        val budget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE) scope.scheduler.qqPrivateBudget else scope.scheduler.localNotificationBudget
        val role = normalized.behavior.roleGlobalOutreachBudget
        val alreadyConfirmed = reservation?.state == HER_BUDGET_CONFIRMED
        if (!alreadyConfirmed) {
            val hasCurrentReservation = reservation?.state == HER_BUDGET_RESERVED &&
                reservation.globalDayKey == day && reservation.channelDayKey == day
            if (!hasCurrentReservation) {
                if (role.globalOutreachCountToday + role.globalReservedCountToday >= role.globalDailyLimit) return normalized to null
                if (budget.outreachCountToday + budget.reservedCountToday >= budget.dailyLimit) return normalized to null
            }
            // Confirm role + channel counts atomically.
            val roleReserved = if (hasCurrentReservation) 1 else 0
            val roleConfirmed = if (hasCurrentReservation) 1 else 1
            val nextRole = role.copy(
                globalReservedCountToday = (role.globalReservedCountToday - roleReserved).coerceAtLeast(0),
                globalOutreachCountToday = role.globalOutreachCountToday + roleConfirmed,
                revision = role.revision + 1
            )
            val channelReserved = if (hasCurrentReservation) 1 else 0
            val nextBudget = budget.copy(
                reservedCountToday = (budget.reservedCountToday - channelReserved).coerceAtLeast(0),
                outreachCountToday = budget.outreachCountToday + 1,
                revision = budget.revision + 1
            )
            val nextScope = scope.copy(scheduler = scope.scheduler.copy(
                localNotificationBudget = if (channel == HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION) nextBudget else scope.scheduler.localNotificationBudget,
                qqPrivateBudget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE) nextBudget else scope.scheduler.qqPrivateBudget,
                revision = scope.scheduler.revision + 1
            ))
            val nextAction = action.copy(
                budgetReservation = HerOutreachBudgetReservation(
                    reservationId = reservation?.reservationId ?: newHerId("resv"),
                    channel = channel,
                    globalDayKey = day,
                    channelDayKey = day,
                    reservedAt = reservation?.reservedAt ?: now,
                    state = HER_BUDGET_CONFIRMED,
                    confirmedAt = now,
                    confirmedGlobalDayKey = day,
                    confirmedChannelDayKey = day
                ),
                updatedAt = now,
                revision = action.revision + 1
            )
            val next = normalized.copy(
                behavior = normalized.behavior.copy(
                    roleGlobalOutreachBudget = nextRole,
                    scopes = normalized.behavior.scopes + (action.scopeId to nextScope),
                    intents = normalized.behavior.intents + (action.id to nextAction)
                )
            )
            return next to nextAction
        }
        val nextAction = action.copy(
            updatedAt = now,
            revision = action.revision + 1
        )
        return normalized.copy(
            behavior = normalized.behavior.copy(intents = normalized.behavior.intents + (action.id to nextAction))
        ) to nextAction
    }

    fun recordActualDispatch(
        state: HerState,
        action: HerActionIntent,
        now: Long
    ): Pair<HerState, HerActionIntent> {
        if (!PrologueHerStateTransitions.canTransitionAction(action.status, HER_ACTION_STATUS_PROCESSING) ||
            !PrologueHerStateTransitions.canTransitionDelivery(action.deliveryState, HER_DELIVERY_PROCESSING)
        ) return state to action
        val channel = budgetChannelFor(action.targetChannel)
        val scope = state.behavior.scopes[action.scopeId] ?: return state to action
        val role = state.behavior.roleGlobalOutreachBudget
        val intervalMs = state.settings.activeIntervalMinutes.coerceIn(15, 24 * 60) * 60_000L
        val override = when (action.targetChannel) {
            HER_CHANNEL_QQ_PRIVATE -> state.settings.qqPrivateCooldownMinutes
            else -> state.settings.localNotificationCooldownMinutes
        }?.coerceAtLeast(0)?.times(60_000L) ?: 0L
        val nextRole = role.copy(
            lastGlobalOutreachAt = now,
            lastGlobalOutreachIntentId = action.id,
            globalCooldownUntil = now + intervalMs,
            revision = role.revision + 1
        )
        val nextScope = scope.copy(scheduler = scope.scheduler.copy(
            localNotificationBudget = if (channel == HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION)
                scope.scheduler.localNotificationBudget.copy(
                    lastOutreachAt = now,
                    lastOutreachIntentId = action.id,
                    cooldownUntil = now + maxOf(intervalMs, override),
                    attemptDayKey = localDayKey(now),
                    attemptCountToday = scope.scheduler.localNotificationBudget.attemptCountToday + 1,
                    revision = scope.scheduler.localNotificationBudget.revision + 1
                ) else scope.scheduler.localNotificationBudget,
            qqPrivateBudget = if (channel == HER_OUTREACH_CHANNEL_QQ_PRIVATE)
                scope.scheduler.qqPrivateBudget.copy(
                    lastOutreachAt = now,
                    lastOutreachIntentId = action.id,
                    cooldownUntil = now + maxOf(intervalMs, override),
                    attemptDayKey = localDayKey(now),
                    attemptCountToday = scope.scheduler.qqPrivateBudget.attemptCountToday + 1,
                    revision = scope.scheduler.qqPrivateBudget.revision + 1
                ) else scope.scheduler.qqPrivateBudget,
            revision = scope.scheduler.revision + 1
        ))
        val nextAction = action.copy(
            status = HER_ACTION_STATUS_PROCESSING,
            deliveryState = HER_DELIVERY_PROCESSING,
            delivery = action.delivery.copy(dispatchStartedAt = now, transportEligibleAt = null),
            attemptCount = action.attemptCount + 1,
            updatedAt = now,
            revision = action.revision + 1
        )
        return state.copy(
            behavior = state.behavior.copy(
                roleGlobalOutreachBudget = nextRole,
                scopes = state.behavior.scopes + (action.scopeId to nextScope),
                intents = state.behavior.intents + (action.id to nextAction)
            )
        ) to nextAction
    }

    // ---------- UNKNOWN governance ----------
    fun enterUnknown(
        state: HerState,
        action: HerActionIntent,
        now: Long,
        reason: String
    ): Pair<HerState, HerActionIntent> {
        if (!PrologueHerStateTransitions.canTransitionAction(action.status, HER_ACTION_STATUS_UNKNOWN) ||
            !PrologueHerStateTransitions.canTransitionDelivery(action.deliveryState, HER_DELIVERY_UNKNOWN)
        ) return state to action
        val governance = HerUnknownGovernance(
            since = now,
            retentionDeadlineAt = now + HER_UNKNOWN_RETENTION_MS,
            capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
            nextCheckAt = now + HER_UNKNOWN_RETENTION_MS,
            audit = listOf(HerUnknownAuditEvent(
                event = "entered_unknown",
                at = now,
                actor = "system_scheduler",
                reasonCode = reason,
                revision = action.revision + 1
            ))
        )
        val nextAction = action.copy(
            status = HER_ACTION_STATUS_UNKNOWN,
            deliveryState = HER_DELIVERY_UNKNOWN,
            outcomeState = if (action.erasureAt != null) HER_OUTCOME_NOT_APPLICABLE else HER_OUTCOME_NONE,
            unknownGovernance = governance,
            updatedAt = now,
            revision = action.revision + 1
        )
        return state.copy(
            behavior = state.behavior.copy(intents = state.behavior.intents + (action.id to nextAction))
        ) to nextAction
    }

    fun checkUnknown(state: HerState, now: Long): Pair<HerState, Boolean> {
        var next = state
        var changed = false
        val unknownActions = next.behavior.intents.values
            .filter { it.status == HER_ACTION_STATUS_UNKNOWN }
            .sortedBy { it.unknownGovernance?.since ?: it.updatedAt }
        for (action in unknownActions) {
            val gov = action.unknownGovernance ?: continue
            if (gov.capacityState == HER_UNKNOWN_CAPACITY_ACTIVE &&
                now >= gov.retentionDeadlineAt
            ) {
                next = isolateUnknown(next, action.id, now, "retention_exceeded", "system_scheduler")
                changed = true
            }
        }
        // Archive isolated entries over retention/cap, oldest first. End Intention separately before archiving.
        var isolated = next.behavior.intents.values
            .filter {
                it.status == HER_ACTION_STATUS_UNKNOWN &&
                    it.unknownGovernance?.capacityState == HER_UNKNOWN_CAPACITY_ISOLATED
            }
            .sortedBy { it.unknownGovernance?.isolatedAt ?: it.updatedAt }
        val perScopeCounts = isolated.groupingBy { it.scopeId }.eachCount().toMutableMap()
        var roleCount = isolated.size
        // Oldest first, recompute remaining capacity after every archived record.
        // Never archive the whole role/scope just because the count is over its cap.
        for (action in isolated) {
            val gov = action.unknownGovernance ?: continue
            val isolatedAt = gov.isolatedAt ?: now
            val expired = now >= isolatedAt + HER_UNKNOWN_QUARANTINE_RETENTION_MS
            val roleOver = roleCount > HER_MAX_ISOLATED_UNKNOWN_PER_ROLE
            val scopeOver = (perScopeCounts[action.scopeId] ?: 0) > HER_MAX_ISOLATED_UNKNOWN_PER_SCOPE
            if (!expired && !roleOver && !scopeOver) continue
            roleCount = (roleCount - 1).coerceAtLeast(0)
            perScopeCounts[action.scopeId] = ((perScopeCounts[action.scopeId] ?: 1) - 1).coerceAtLeast(0)
            val intention = next.motivation.intentions.firstOrNull {
                it.id == action.sourceIntentionId && it.status == HER_INTENTION_STATUS_ACTION_PENDING
            }
            if (intention != null) {
                val ended = intention.copy(
                    status = HER_INTENTION_STATUS_ABANDONED,
                    expirationReason = "unknown_quarantined_archive",
                    updatedAt = now,
                    revision = intention.revision + 1
                )
                next = next.copy(
                    motivation = next.motivation.copy(
                        intentions = next.motivation.intentions.map { if (it.id == ended.id) ended else it }
                    )
                )
            }
            val archived = action.copy(
                updatedAt = now,
                unknownGovernance = gov.copy(
                    audit = (gov.audit + HerUnknownAuditEvent(
                        event = "archived",
                        at = now,
                        actor = "system_scheduler",
                        reasonCode = "quarantine_cap_or_retention",
                        revision = action.revision + 1
                    )).takeLast(HER_MAX_UNKNOWN_AUDIT)
                )
            )
            val history = HerActionHistoryEntry(
                actionIntentId = archived.id,
                scopeId = archived.scopeId,
                actionType = archived.actionType,
                finalStatus = HER_ACTION_STATUS_UNKNOWN,
                deliveryState = HER_DELIVERY_UNKNOWN,
                outcomeState = archived.outcomeState,
                channel = archived.targetChannel,
                createdAt = archived.createdAt,
                finishedAt = now,
                reasonCode = "archived_unresolved",
                erasureAt = archived.erasureAt,
                unknownCapacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
                unknownReviewState = gov.reviewState,
                unknownSince = gov.since,
                unknownIsolatedAt = gov.isolatedAt,
                unknownArchivedAt = now,
                budgetConfirmed = archived.budgetReservation?.state == HER_BUDGET_CONFIRMED,
                outboxId = archived.delivery.outboxId.orEmpty(),
                receiptRef = archived.delivery.externalMessageId ?: archived.delivery.outboxId ?: ""
            )
            next = next.copy(
                behavior = next.behavior.copy(
                    intents = next.behavior.intents - archived.id,
                    history = (next.behavior.history + history).takeLast(HER_MAX_ACTION_HISTORY)
                )
            )
            next = clearMessageForArchivedAction(next, archived)
            changed = true
        }
        return next to changed
    }

    private fun clearMessageForArchivedAction(state: HerState, action: HerActionIntent): HerState {
        val messageId = action.delivery.localMessageId
        if (messageId.isNullOrBlank()) return state
        val messages = state.messages.map { message ->
            if (message.id == messageId && message.deliveryStatus == HerChatMessageDeliveryStatus.UNKNOWN) {
                message.copy(content = "", deliveryDetailCode = "archived_unresolved", deliveryUpdatedAt = System.currentTimeMillis())
            } else message
        }
        return state.copy(messages = messages)
    }

    fun isolateUnknown(
        state: HerState,
        actionId: String,
        now: Long,
        reason: String,
        actor: String
    ): HerState {
        val action = state.behavior.intents[actionId] ?: return state
        if (action.status != HER_ACTION_STATUS_UNKNOWN) return state
        val gov = action.unknownGovernance ?: return state
        if (gov.capacityState == HER_UNKNOWN_CAPACITY_ISOLATED) return state
        val nextGov = gov.copy(
            capacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
            isolatedAt = now,
            isolationReasonCode = reason,
            nextCheckAt = now + HER_UNKNOWN_QUARANTINE_RETENTION_MS,
            audit = (gov.audit + HerUnknownAuditEvent(
                event = "isolate",
                at = now,
                actor = actor,
                reasonCode = reason,
                revision = action.revision + 1
            )).takeLast(HER_MAX_UNKNOWN_AUDIT)
        )
        val nextAction = action.copy(unknownGovernance = nextGov, updatedAt = now, revision = action.revision + 1)
        val scope = state.behavior.scopes[action.scopeId]
        val nextScope = if (scope?.scheduler?.activeIntentId == actionId) {
            scope.copy(scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1))
        } else scope
        return state.copy(behavior = state.behavior.copy(
            intents = state.behavior.intents + (actionId to nextAction),
            scopes = if (nextScope != null) state.behavior.scopes + (action.scopeId to nextScope) else state.behavior.scopes
        ))
    }

    fun requestUnknownReview(state: HerState, actionId: String, now: Long, reason: String, actor: String): HerState {
        val action = state.behavior.intents[actionId] ?: return state
        if (action.status != HER_ACTION_STATUS_UNKNOWN) return state
        val gov = action.unknownGovernance ?: return state
        val nextGov = gov.copy(
            reviewState = HER_UNKNOWN_REVIEW_PENDING,
            reviewRequestedAt = now,
            reviewReasonCode = reason,
            audit = (gov.audit + HerUnknownAuditEvent("review_requested", now, actor, reason, action.revision + 1))
                .takeLast(HER_MAX_UNKNOWN_AUDIT)
        )
        return state.copy(behavior = state.behavior.copy(
            intents = state.behavior.intents + (actionId to action.copy(unknownGovernance = nextGov, revision = action.revision + 1, updatedAt = now))
        ))
    }

    fun completeUnknownReview(
        state: HerState,
        actionId: String,
        outcome: String,
        evidence: HerUnknownEvidence?,
        now: Long,
        actor: String,
        reason: String
    ): Pair<HerState, Boolean> {
        val action = state.behavior.intents[actionId] ?: return state to false
        if (action.status != HER_ACTION_STATUS_UNKNOWN) return state to false
        val gov = action.unknownGovernance ?: return state to false
        // receipt_impossible remains UNKNOWN but is a final trusted decision; do not reopen it.
        if (gov.reviewState == HER_UNKNOWN_REVIEW_TRUSTED) return state to false
        if (outcome !in setOf(
                HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED,
                HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED,
                HER_UNKNOWN_REVIEW_OUTCOME_FAILED,
                HER_UNKNOWN_REVIEW_OUTCOME_RECEIPT_IMPOSSIBLE
            )
        ) return state to false
        if (outcome == HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED) {
            val nextGov = gov.copy(
                reviewState = HER_UNKNOWN_REVIEW_UNRESOLVED,
                reviewFinishedAt = now,
                reviewer = actor,
                reviewReasonCode = reason,
                audit = (gov.audit + HerUnknownAuditEvent("review_unresolved", now, actor, reason, action.revision + 1))
                    .takeLast(HER_MAX_UNKNOWN_AUDIT)
            )
            return state.copy(behavior = state.behavior.copy(
                intents = state.behavior.intents + (actionId to action.copy(unknownGovernance = nextGov, updatedAt = now, revision = action.revision + 1))
            )) to true
        }
        if (!isTrustedEvidenceForAction(evidence, action, now)) return state to false
        val targetActionStatus = when (outcome) {
            HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED -> HER_ACTION_STATUS_COMPLETED
            HER_UNKNOWN_REVIEW_OUTCOME_FAILED -> HER_ACTION_STATUS_FAILED
            else -> HER_ACTION_STATUS_UNKNOWN
        }
        val targetDelivery = when (outcome) {
            HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED -> HER_DELIVERY_PLATFORM_ACCEPTED
            HER_UNKNOWN_REVIEW_OUTCOME_FAILED -> HER_DELIVERY_FAILED
            else -> HER_DELIVERY_UNKNOWN
        }
        if (!PrologueHerStateTransitions.canTransitionAction(action.status, targetActionStatus) ||
            !PrologueHerStateTransitions.canTransitionDelivery(action.deliveryState, targetDelivery)
        ) return state to false
        val trusted = evidence!!
        val nextGov = gov.copy(
            reviewState = HER_UNKNOWN_REVIEW_TRUSTED,
            reviewFinishedAt = now,
            reviewer = actor,
            reviewReasonCode = reason,
            capacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
            isolatedAt = gov.isolatedAt ?: now,
            isolationReasonCode = "trusted_evidence_resolved",
            audit = (gov.audit + HerUnknownAuditEvent("review_trusted", now, actor, outcome, action.revision + 1))
                .takeLast(HER_MAX_UNKNOWN_AUDIT)
        )
        val (nextAction, nextIntentionStatus) = when (outcome) {
            HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED -> Pair(
                action.copy(
                    status = HER_ACTION_STATUS_COMPLETED,
                    deliveryState = HER_DELIVERY_PLATFORM_ACCEPTED,
                    outcomeState = HER_OUTCOME_PENDING,
                    outcome = HerActionOutcome(
                        state = HER_OUTCOME_PENDING,
                        openedAt = now,
                        replyDueAt = now + 24L * 60L * 60L * 1000L,
                        reasonCode = "trusted_accepted"
                    ),
                    delivery = action.delivery.copy(externalMessageId = trusted.externalMessageId ?: action.delivery.externalMessageId),
                    unknownGovernance = nextGov,
                    updatedAt = now,
                    revision = action.revision + 1
                ),
                HER_INTENTION_STATUS_COMPLETED
            )
            HER_UNKNOWN_REVIEW_OUTCOME_FAILED -> Pair(
                action.copy(
                    status = HER_ACTION_STATUS_FAILED,
                    deliveryState = HER_DELIVERY_FAILED,
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "trusted_failed"),
                    unknownGovernance = nextGov,
                    updatedAt = now,
                    revision = action.revision + 1
                ),
                HER_INTENTION_STATUS_ABANDONED
            )
            else -> Pair(
                action.copy(
                    status = HER_ACTION_STATUS_UNKNOWN,
                    deliveryState = HER_DELIVERY_UNKNOWN,
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "trusted_receipt_impossible"),
                    unknownGovernance = nextGov,
                    updatedAt = now,
                    revision = action.revision + 1
                ),
                HER_INTENTION_STATUS_ABANDONED
            )
        }
        var next = state.copy(behavior = state.behavior.copy(
            intents = state.behavior.intents + (actionId to nextAction)
        ))
        next = updateIntentionForAction(next, nextAction, nextIntentionStatus, now, outcome)
        next = updateMessageForAction(next, nextAction, now)
        if (nextAction.unknownGovernance?.capacityState == HER_UNKNOWN_CAPACITY_ISOLATED) {
            val scope = next.behavior.scopes[nextAction.scopeId]
            if (scope?.scheduler?.activeIntentId == nextAction.id) {
                next = next.copy(behavior = next.behavior.copy(
                    scopes = next.behavior.scopes + (nextAction.scopeId to scope.copy(
                        scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1)
                    ))
                ))
            }
        }
        return next to true
    }

    fun governUnknownReceiptImpossible(
        state: HerState,
        actionId: String,
        now: Long,
        actor: String,
        reason: String
    ): Pair<HerState, Boolean> {
        val action = state.behavior.intents[actionId] ?: return state to false
        if (action.status != HER_ACTION_STATUS_UNKNOWN) return state to false
        val gov = action.unknownGovernance ?: return state to false
        if (gov.reviewState == HER_UNKNOWN_REVIEW_TRUSTED) return state to false
        val nextGov = gov.copy(
            reviewState = HER_UNKNOWN_REVIEW_RECEIPT_IMPOSSIBLE,
            reviewFinishedAt = now,
            reviewer = actor,
            reviewReasonCode = reason,
            audit = (gov.audit + HerUnknownAuditEvent(
                "owner_receipt_impossible", now, actor, reason, action.revision + 1
            )).takeLast(HER_MAX_UNKNOWN_AUDIT)
        )
        val next = state.copy(behavior = state.behavior.copy(
            intents = state.behavior.intents + (actionId to action.copy(
                unknownGovernance = nextGov,
                updatedAt = now,
                revision = action.revision + 1
            ))
        ))
        return next to true
    }

    fun endUnknownIntention(state: HerState, intentionId: String, now: Long, reason: String, actor: String): HerState {
        val intention = state.motivation.intentions.firstOrNull { it.id == intentionId } ?: return state
        if (intention.status != HER_INTENTION_STATUS_ACTION_PENDING) return state
        val action = intention.linkedActionIntentId?.let { state.behavior.intents[it] } ?: return state
        if (action.status != HER_ACTION_STATUS_UNKNOWN) return state
        val gov = action.unknownGovernance ?: return state
        if (gov.capacityState != HER_UNKNOWN_CAPACITY_ISOLATED) return state
        val nextIntention = intention.copy(
            status = HER_INTENTION_STATUS_ABANDONED,
            expirationReason = reason,
            updatedAt = now,
            revision = intention.revision + 1
        )
        val nextGov = gov.copy(
            audit = (gov.audit + HerUnknownAuditEvent("intention_ended", now, actor, reason, action.revision + 1))
                .takeLast(HER_MAX_UNKNOWN_AUDIT)
        )
        return state.copy(
            motivation = state.motivation.copy(
                intentions = state.motivation.intentions.map { if (it.id == intentionId) nextIntention else it }
            ),
            behavior = state.behavior.copy(
                intents = state.behavior.intents + (action.id to action.copy(unknownGovernance = nextGov, revision = action.revision + 1, updatedAt = now))
            )
        )
    }

    // ---------- Message/Outcome helpers ----------
    fun updateIntentionForAction(
        state: HerState,
        action: HerActionIntent,
        targetStatus: String,
        now: Long,
        reason: String
    ): HerState {
        val intentionId = action.sourceIntentionId ?: return state
        val intention = state.motivation.intentions.firstOrNull { it.id == intentionId } ?: return state
        if (intention.status !in setOf(
                HER_INTENTION_STATUS_OPEN, HER_INTENTION_STATUS_DEFERRED, HER_INTENTION_STATUS_ACTION_PENDING
            )
        ) return state
        val next = intention.copy(
            status = targetStatus,
            expirationReason = reason,
            updatedAt = now,
            revision = intention.revision + 1
        )
        return state.copy(motivation = state.motivation.copy(
            intentions = state.motivation.intentions.map { if (it.id == intentionId) next else it }
        ))
    }

    fun updateMessageForAction(state: HerState, action: HerActionIntent, now: Long): HerState {
        val messageId = action.delivery.localMessageId ?: return state
        val status = when (action.status) {
            HER_ACTION_STATUS_COMPLETED -> if (action.deliveryState == HER_DELIVERY_LOCAL_POSTED) HerChatMessageDeliveryStatus.SENT
                else HerChatMessageDeliveryStatus.SENT
            HER_ACTION_STATUS_FAILED -> HerChatMessageDeliveryStatus.FAILED
            HER_ACTION_STATUS_UNKNOWN -> HerChatMessageDeliveryStatus.UNKNOWN
            HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED -> HerChatMessageDeliveryStatus.CANCELLED
            HER_ACTION_STATUS_PROCESSING -> HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED
            HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED -> HerChatMessageDeliveryStatus.PENDING_SEND
            else -> null
        } ?: return state
        val messages = state.messages.map { message ->
            if (message.id == messageId && message.deliveryStatus == HerChatMessageDeliveryStatus.ERASED) {
                // ERASED is terminal: a late result may update the Action for external audit,
                // but it must never resurrect content, visibility, or private references.
                message
            } else if (message.id == messageId && action.erasureAt != null) {
                message
            } else if (message.id == messageId) message.copy(
                deliveryStatus = status,
                deliveryUpdatedAt = now,
                deliveryDetailCode = when (action.status) {
                    HER_ACTION_STATUS_COMPLETED ->
                        if (action.deliveryState == HER_DELIVERY_LOCAL_POSTED) "local_host_accepted_not_seen"
                        else "platform_accepted"
                    HER_ACTION_STATUS_FAILED -> "delivery_failed"
                    HER_ACTION_STATUS_UNKNOWN -> "result_unknown"
                    HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED -> "cancelled_before_dispatch"
                    HER_ACTION_STATUS_PROCESSING -> "dispatch_started"
                    else -> message.deliveryDetailCode
                }
            ) else message
        }
        return state.copy(messages = messages)
    }
    // ---------- SleepEpisode-bound memory maintenance request state machine ----------
    fun ensureSleepMaintenanceRequest(
        state: HerState,
        episodeId: String,
        scopeId: String,
        now: Long
    ): HerState {
        if (episodeId.isBlank()) return state
        val id = "sleep-maintenance:$episodeId"
        val existing = state.characterBody.sleepMaintenance.firstOrNull {
            it.id == id || it.episodeId == episodeId
        }
        if (existing != null) {
            if (scopeId.isNotBlank() && existing.scopeId.isBlank()) {
                return state.copy(characterBody = state.characterBody.copy(
                    sleepMaintenance = state.characterBody.sleepMaintenance.map {
                        if (it.id == existing.id) it.copy(scopeId = scopeId, revision = it.revision + 1) else it
                    }
                ))
            }
            return state
        }
        val request = HerSleepMaintenanceRequest(
            id = id,
            episodeId = episodeId,
            scopeId = scopeId,
            status = HER_SLEEP_MAINT_STATUS_PENDING,
            requestedAt = now,
            revision = 1L
        )
        return state.copy(characterBody = state.characterBody.copy(
            sleepMaintenance = (state.characterBody.sleepMaintenance + request)
                .takeLast(HER_SLEEP_MAINT_MAX_RECORDS)
        ))
    }

    fun markSleepMaintenanceRequested(
        state: HerState,
        episodeId: String,
        enqueued: Boolean,
        now: Long,
        error: String = ""
    ): HerState {
        val request = state.characterBody.sleepMaintenance.firstOrNull { it.episodeId == episodeId }
            ?: return state
        if (request.status != HER_SLEEP_MAINT_STATUS_PENDING) return state
        val next = if (enqueued) {
            request.copy(
                status = HER_SLEEP_MAINT_STATUS_REQUESTED,
                enqueuedAt = now,
                lastError = "",
                revision = request.revision + 1
            )
        } else {
            val attempts = request.enqueueAttempts + 1
            val failed = attempts >= request.maxAttempts.coerceAtLeast(1)
            request.copy(
                status = if (failed) HER_SLEEP_MAINT_STATUS_FAILED else HER_SLEEP_MAINT_STATUS_PENDING,
                enqueueAttempts = attempts,
                completedAt = if (failed) now else request.completedAt,
                lastError = error.ifBlank { "enqueue_failed" },
                revision = request.revision + 1
            )
        }
        return state.copy(characterBody = state.characterBody.copy(
            sleepMaintenance = state.characterBody.sleepMaintenance.map { if (it.id == request.id) next else it }
        ))
    }

    fun claimSleepMaintenance(
        state: HerState,
        episodeId: String,
        owner: String,
        now: Long,
        leaseMs: Long = HER_SLEEP_MAINT_LEASE_MS,
        leaseToken: String = newHerId("lease")
    ): Pair<HerState, Boolean> {
        val request = state.characterBody.sleepMaintenance.firstOrNull { it.episodeId == episodeId }
            ?: return state to false
        if (request.status in setOf(
                HER_SLEEP_MAINT_STATUS_COMPLETED,
                HER_SLEEP_MAINT_STATUS_SKIPPED,
                HER_SLEEP_MAINT_STATUS_FAILED
            )
        ) return state to false
        if (request.status == HER_SLEEP_MAINT_STATUS_RUNNING && request.leaseUntil > now) {
            return state to false
        }
        if (request.attemptCount >= request.maxAttempts.coerceAtLeast(1)) {
            val failed = request.copy(
                status = HER_SLEEP_MAINT_STATUS_FAILED,
                completedAt = now,
                lastError = request.lastError.ifBlank { "attempt_limit" },
                leaseOwner = "",
                leaseToken = "",
                leaseUntil = 0L,
                revision = request.revision + 1
            )
            return state.copy(characterBody = state.characterBody.copy(
                sleepMaintenance = state.characterBody.sleepMaintenance.map { if (it.id == request.id) failed else it }
            )) to false
        }
        val claimRevision = request.claimRevision + 1L
        val running = request.copy(
            status = HER_SLEEP_MAINT_STATUS_RUNNING,
            runningAt = now,
            leaseOwner = owner.ifBlank { "worker" },
            leaseUntil = now + leaseMs.coerceAtLeast(1_000L),
            leaseToken = leaseToken.ifBlank { newHerId("lease") },
            claimRevision = claimRevision,
            attemptCount = request.attemptCount + 1,
            lastError = "",
            auditEvents = (request.auditEvents + HerSleepMaintenanceAuditEvent(
                event = "claimed", at = now, actor = owner.ifBlank { "worker" },
                reasonCode = "claim_revision_$claimRevision", claimRevision = claimRevision
            )).takeLast(16),
            revision = request.revision + 1
        )
        return state.copy(characterBody = state.characterBody.copy(
            sleepMaintenance = state.characterBody.sleepMaintenance.map { if (it.id == request.id) running else it }
        )) to true
    }

    fun completeSleepMaintenance(
        state: HerState,
        requestId: String,
        episodeId: String,
        leaseOwner: String,
        leaseToken: String,
        claimRevision: Long,
        expectedRevision: Long,
        outcome: String,
        error: String,
        now: Long
    ): Pair<HerState, Boolean> {
        val request = state.characterBody.sleepMaintenance.firstOrNull {
            it.id == requestId && it.episodeId == episodeId
        } ?: return state to false
        val rejection = when {
            request.status != HER_SLEEP_MAINT_STATUS_RUNNING -> "not_running"
            request.leaseOwner != leaseOwner -> "lease_owner_mismatch"
            request.leaseToken.isBlank() || request.leaseToken != leaseToken -> "lease_token_mismatch"
            request.claimRevision != claimRevision -> "claim_revision_mismatch"
            request.revision != expectedRevision -> "revision_mismatch"
            request.leaseUntil <= now -> "lease_expired"
            else -> null
        }
        if (rejection != null) {
            // Reject the stale owner but leave the current owner's task state intact.
            val audit = request.copy(
                auditEvents = (request.auditEvents + HerSleepMaintenanceAuditEvent(
                    event = "completion_rejected",
                    at = now,
                    actor = leaseOwner,
                    reasonCode = rejection,
                    claimRevision = claimRevision
                )).takeLast(16)
                // Audit only: do not bump the task revision owned by the current lease holder.
            )
            return state.copy(characterBody = state.characterBody.copy(
                sleepMaintenance = state.characterBody.sleepMaintenance.map { if (it.id == request.id) audit else it }
            )) to false
        }
        val normalizedOutcome = when (outcome) {
            HER_SLEEP_MAINT_STATUS_COMPLETED,
            HER_SLEEP_MAINT_STATUS_SKIPPED,
            HER_SLEEP_MAINT_STATUS_FAILED -> outcome
            else -> HER_SLEEP_MAINT_STATUS_FAILED
        }
        val next = if (normalizedOutcome == HER_SLEEP_MAINT_STATUS_FAILED &&
            request.attemptCount < request.maxAttempts.coerceAtLeast(1)
        ) {
            request.copy(
                status = HER_SLEEP_MAINT_STATUS_PENDING,
                leaseOwner = "",
                leaseToken = "",
                leaseUntil = 0L,
                lastError = error.ifBlank { "maintenance_failed" },
                auditEvents = (request.auditEvents + HerSleepMaintenanceAuditEvent(
                    event = "retry_pending", at = now, actor = leaseOwner,
                    reasonCode = normalizedOutcome, claimRevision = claimRevision
                )).takeLast(16),
                revision = request.revision + 1
            )
        } else {
            request.copy(
                status = normalizedOutcome,
                leaseOwner = "",
                leaseToken = "",
                leaseUntil = 0L,
                completedAt = now,
                lastError = error,
                auditEvents = (request.auditEvents + HerSleepMaintenanceAuditEvent(
                    event = "completed", at = now, actor = leaseOwner,
                    reasonCode = normalizedOutcome, claimRevision = claimRevision
                )).takeLast(16),
                revision = request.revision + 1
            )
        }
        return state.copy(characterBody = state.characterBody.copy(
            sleepMaintenance = state.characterBody.sleepMaintenance.map { if (it.id == request.id) next else it }
        )) to true
    }

    fun recoverSleepMaintenanceRequests(state: HerState, now: Long): HerState {
        val running = state.characterBody.sleepMaintenance.filter {
            it.status == HER_SLEEP_MAINT_STATUS_RUNNING && it.leaseUntil > 0L && it.leaseUntil <= now
        }
        if (running.isEmpty()) return state
        val byId = running.associateBy { it.id }
        return state.copy(characterBody = state.characterBody.copy(
            sleepMaintenance = state.characterBody.sleepMaintenance.map { request ->
                val stale = byId[request.id] ?: return@map request
                val audit = HerSleepMaintenanceAuditEvent(
                    event = "lease_expired_recovered", at = now,
                    actor = stale.leaseOwner, reasonCode = "lease_expired",
                    claimRevision = stale.claimRevision
                )
                if (stale.attemptCount >= stale.maxAttempts.coerceAtLeast(1)) {
                    stale.copy(
                        status = HER_SLEEP_MAINT_STATUS_FAILED,
                        leaseOwner = "",
                        leaseToken = "",
                        leaseUntil = 0L,
                        completedAt = now,
                        lastError = "lease_expired_attempt_limit",
                        auditEvents = (stale.auditEvents + audit).takeLast(16),
                        revision = stale.revision + 1
                    )
                } else {
                    stale.copy(
                        status = HER_SLEEP_MAINT_STATUS_PENDING,
                        leaseOwner = "",
                        leaseToken = "",
                        leaseUntil = 0L,
                        lastError = "lease_expired",
                        auditEvents = (stale.auditEvents + audit).takeLast(16),
                        revision = stale.revision + 1
                    )
                }
            }
        ))
    }

    /**
     * Recover local notification dispatch after a process crash.
     * - SUBMITTED/QUEUED never crossed the local host-call boundary: keep executable.
     * - PROCESSING may already have called the host and no accepted result was committed:
     *   enter conservative UNKNOWN, never resend, never refund.
     */
    fun recoverLocalDispatches(state: HerState, now: Long): HerState {
        var next = state
        val localOutreach = next.behavior.intents.values
            .filter {
                it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.targetChannel == HER_CHANNEL_LOCAL
            }
            .sortedBy { it.createdAt }
        for (action in localOutreach) {
            when (action.status) {
                HER_ACTION_STATUS_PROCESSING -> {
                    val (entered, unknown) = enterUnknown(next, action, now, "local_dispatch_recovery_unknown")
                    next = entered
                    next = updateMessageForAction(next, unknown, now)
                    val scope = next.behavior.scopes[action.scopeId]
                    if (scope?.scheduler?.activeIntentId == action.id) {
                        next = next.copy(behavior = next.behavior.copy(
                            scopes = next.behavior.scopes + (action.scopeId to scope.copy(
                                scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1)
                            ))
                        ))
                    }
                    val history = HerActionHistoryEntry(
                        actionIntentId = unknown.id,
                        scopeId = unknown.scopeId,
                        actionType = unknown.actionType,
                        finalStatus = HER_ACTION_STATUS_UNKNOWN,
                        deliveryState = HER_DELIVERY_UNKNOWN,
                        outcomeState = unknown.outcomeState,
                        channel = unknown.targetChannel,
                        createdAt = unknown.createdAt,
                        finishedAt = now,
                        reasonCode = "local_dispatch_recovery_unknown",
                        erasureAt = unknown.erasureAt,
                        unknownCapacityState = unknown.unknownGovernance?.capacityState ?: HER_UNKNOWN_CAPACITY_NONE,
                        unknownReviewState = unknown.unknownGovernance?.reviewState ?: HER_UNKNOWN_REVIEW_NONE,
                        unknownSince = unknown.unknownGovernance?.since,
                        outboxId = unknown.delivery.outboxId.orEmpty(),
                        receiptRef = unknown.delivery.localMessageId.orEmpty()
                    )
                    next = next.copy(behavior = next.behavior.copy(
                        history = (next.behavior.history + history).takeLast(HER_MAX_ACTION_HISTORY)
                    ))
                }
                HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_QUEUED -> {
                    val scope = next.behavior.scopes[action.scopeId] ?: continue
                    if (scope.scheduler.activeIntentId == null) {
                        next = next.copy(behavior = next.behavior.copy(
                            scopes = next.behavior.scopes + (action.scopeId to scope.copy(
                                scheduler = scope.scheduler.copy(activeIntentId = action.id, revision = scope.scheduler.revision + 1)
                            ))
                        ))
                    }
                }
                else -> Unit
            }
        }
        return next
    }

    /** Refusal is a persisted policy transaction; pre-dispatch Actions are cancelled, never sent. */
    fun setOutreachOptOut(
        state: HerState,
        scopeId: String,
        optOut: Boolean,
        source: String,
        reason: String,
        actor: String,
        now: Long
    ): HerState {
        if (!state.isPrivateScope(scopeId)) return state
        val scope0 = state.behavior.scopes[scopeId] ?: return state
        if (scope0.policyOutreachOptOut == optOut) return state
        var next = state
        val affected = ArrayList<String>()
        if (optOut) {
            val preDispatch = setOf(
                HER_ACTION_STATUS_PROPOSED, HER_ACTION_STATUS_VALIDATED,
                HER_ACTION_STATUS_SCHEDULED, HER_ACTION_STATUS_GENERATING,
                HER_ACTION_STATUS_READY, HER_ACTION_STATUS_SUBMITTED,
                HER_ACTION_STATUS_QUEUED
            )
            val actions = next.behavior.intents.values
                .filter { it.scopeId == scopeId && it.status in preDispatch }
                .sortedBy { it.createdAt }
            for (action in actions) {
                if (!PrologueHerStateTransitions.canTransitionAction(action.status, HER_ACTION_STATUS_CANCELLED)) continue
                val (releasedState, releasedAction) = releaseReservation(next, action, now, "outreach_opt_out")
                next = releasedState
                val cancelled = releasedAction.copy(
                    status = HER_ACTION_STATUS_CANCELLED,
                    deliveryState = HER_DELIVERY_CANCELLED,
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "outreach_opt_out"),
                    generatedContent = "",
                    errorCode = "outreach_opt_out",
                    updatedAt = now,
                    revision = releasedAction.revision + 1
                )
                val messageId = cancelled.delivery.localMessageId
                next = next.copy(
                    qqOutbox = next.qqOutbox.map { outbox ->
                        if (outbox.sourceActionIntentId == cancelled.id) outbox.copy(
                            status = HER_QQ_OUTBOX_STATUS_FAILED,
                            content = "",
                            updatedAt = now,
                            error = "outreach_opt_out"
                        ) else outbox
                    },
                    messages = next.messages.map { message ->
                        if (message.id == messageId) message.copy(
                            content = "",
                            deliveryStatus = HerChatMessageDeliveryStatus.CANCELLED,
                            sourceActionIntentId = null,
                            outboxId = null,
                            deliveryUpdatedAt = now,
                            deliveryDetailCode = "outreach_opt_out"
                        ) else message
                    },
                    behavior = next.behavior.copy(
                        intents = next.behavior.intents + (cancelled.id to cancelled)
                    )
                )
                next = updateIntentionForAction(next, cancelled, HER_INTENTION_STATUS_ABANDONED, now, "outreach_opt_out")
                val scope = next.behavior.scopes[scopeId]
                if (scope?.scheduler?.activeIntentId == cancelled.id) {
                    next = next.copy(behavior = next.behavior.copy(
                        scopes = next.behavior.scopes + (scopeId to scope.copy(
                            scheduler = scope.scheduler.copy(activeIntentId = null, revision = scope.scheduler.revision + 1)
                        ))
                    ))
                }
                val history = HerActionHistoryEntry(
                    actionIntentId = cancelled.id,
                    scopeId = cancelled.scopeId,
                    actionType = cancelled.actionType,
                    finalStatus = cancelled.status,
                    deliveryState = cancelled.deliveryState,
                    outcomeState = cancelled.outcomeState,
                    channel = cancelled.targetChannel,
                    createdAt = cancelled.createdAt,
                    finishedAt = now,
                    reasonCode = "outreach_opt_out",
                    outboxId = cancelled.delivery.outboxId.orEmpty(),
                    receiptRef = cancelled.delivery.externalMessageId ?: cancelled.delivery.outboxId ?: ""
                )
                next = next.copy(behavior = next.behavior.copy(
                    history = (next.behavior.history + history).takeLast(HER_MAX_ACTION_HISTORY)
                ))
                affected += cancelled.id
            }
        }
        val scope = next.behavior.scopes[scopeId] ?: return next
        val event = HerBehaviorRefusalEvent(
            scopeId = scopeId,
            event = if (optOut) "refusal" else "restored",
            at = now,
            actor = actor,
            source = source,
            reason = reason,
            policyRevision = scope.policyRevision + 1,
            affectedActionIds = affected
        )
        val updated = scope.copy(
            policyOutreachOptOut = optOut,
            policyRevision = scope.policyRevision + 1,
            lastRefusalAt = if (optOut) now else scope.lastRefusalAt,
            lastRefusalSource = if (optOut) source else scope.lastRefusalSource,
            lastRefusalReason = if (optOut) reason else scope.lastRefusalReason,
            lastRefusedBy = if (optOut) actor else scope.lastRefusedBy,
            lastRestoredAt = if (!optOut) now else scope.lastRestoredAt,
            lastRestoredBy = if (!optOut) actor else scope.lastRestoredBy,
            refusalEvents = (scope.refusalEvents + event).takeLast(32),
            revision = scope.revision + 1
        )
        return next.copy(behavior = next.behavior.copy(
            scopes = next.behavior.scopes + (scopeId to updated)
        ))
    }

    /**
     * Cancel only undispatched outreach Actions and release their reservations.
     * Used when the behavior master switch is disabled; dispatched/UNKNOWN records
     * are intentionally untouched so the QQ delivery state machine stays authoritative.
     */
    fun cancelUndispatchedOutreachActions(
        state: HerState,
        now: Long,
        reason: String,
        scopeIds: Set<String>? = null
    ): HerState {
        val preDispatch = setOf(
            HER_ACTION_STATUS_PROPOSED, HER_ACTION_STATUS_VALIDATED,
            HER_ACTION_STATUS_SCHEDULED, HER_ACTION_STATUS_GENERATING,
            HER_ACTION_STATUS_READY, HER_ACTION_STATUS_SUBMITTED,
            HER_ACTION_STATUS_QUEUED
        )
        val actions = state.behavior.intents.values
            .filter {
                it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.status in preDispatch &&
                    (scopeIds == null || it.scopeId in scopeIds)
            }
            .sortedBy { it.createdAt }
        var next = state
        for (action in actions) {
            if (!PrologueHerStateTransitions.canTransitionAction(
                    action.status, HER_ACTION_STATUS_CANCELLED
                )
            ) continue
            val (releasedState, releasedAction) = releaseReservation(next, action, now, reason)
            next = releasedState
            val cancelled = releasedAction.copy(
                status = HER_ACTION_STATUS_CANCELLED,
                deliveryState = HER_DELIVERY_CANCELLED,
                outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                outcome = HerActionOutcome(
                    state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = reason
                ),
                generatedContent = "",
                errorCode = reason,
                updatedAt = now,
                revision = releasedAction.revision + 1
            )
            val messageId = cancelled.delivery.localMessageId
            next = next.copy(
                qqOutbox = next.qqOutbox.map { outbox ->
                    if (outbox.sourceActionIntentId == cancelled.id) outbox.copy(
                        status = HER_QQ_OUTBOX_STATUS_FAILED,
                        content = "",
                        updatedAt = now,
                        error = reason
                    ) else outbox
                },
                messages = next.messages.map { message ->
                    if (message.id == messageId) message.copy(
                        content = "",
                        deliveryStatus = HerChatMessageDeliveryStatus.CANCELLED,
                        sourceActionIntentId = null,
                        outboxId = null,
                        deliveryUpdatedAt = now,
                        deliveryDetailCode = reason
                    ) else message
                },
                behavior = next.behavior.copy(
                    intents = next.behavior.intents + (cancelled.id to cancelled)
                )
            )
            next = updateIntentionForAction(
                next, cancelled, HER_INTENTION_STATUS_ABANDONED, now, reason
            )
            val scope = next.behavior.scopes[cancelled.scopeId]
            if (scope?.scheduler?.activeIntentId == cancelled.id) {
                next = next.copy(behavior = next.behavior.copy(
                    scopes = next.behavior.scopes + (cancelled.scopeId to scope.copy(
                        scheduler = scope.scheduler.copy(
                            activeIntentId = null,
                            revision = scope.scheduler.revision + 1
                        )
                    ))
                ))
            }
            val history = HerActionHistoryEntry(
                actionIntentId = cancelled.id,
                scopeId = cancelled.scopeId,
                actionType = cancelled.actionType,
                finalStatus = cancelled.status,
                deliveryState = cancelled.deliveryState,
                outcomeState = cancelled.outcomeState,
                channel = cancelled.targetChannel,
                createdAt = cancelled.createdAt,
                finishedAt = now,
                reasonCode = reason,
                outboxId = cancelled.delivery.outboxId.orEmpty(),
                receiptRef = cancelled.delivery.outboxId.orEmpty()
            )
            next = next.copy(behavior = next.behavior.copy(
                history = (next.behavior.history + history).takeLast(HER_MAX_ACTION_HISTORY)
            ))
        }
        return next
    }

    fun eraseReferences(
        state: HerState,
        scopeId: String,
        sourceIds: Set<String>,
        removedMemoryIds: Set<String>,
        removedEventIds: Set<String>,
        now: Long
    ): HerState {
        if (scopeId.isBlank()) return state
        val erasedIds = sourceIds + removedMemoryIds + removedEventIds
        var next = state
        // Desire evidence: remove erased sources; invalidate desires with no valid evidence.
        val desires = next.motivation.desires.map { desire ->
            if (desire.scopeId != scopeId) desire
            else {
                val remaining = desire.evidence.filterNot {
                    it.sourceId in erasedIds || it.id in erasedIds
                }
                if (remaining.size == desire.evidence.size) desire
                else if (remaining.isEmpty()) desire.copy(
                    status = HerDesireStatus.EXPIRED,
                    evidence = emptyList(),
                    intensity = 0f,
                    lastDecayAt = now,
                    revision = desire.revision + 1
                ) else {
                    val evidenceIntensity = remaining.maxOfOrNull { it.weight }?.times(0.55f) ?: 0.2f
                    desire.copy(
                        evidence = remaining,
                        intensity = min(desire.intensity, evidenceIntensity.coerceIn(0f, 1f)),
                        status = if (desire.intensity > HER_DESIRE_ACTIVE_MIN.toFloat()) HerDesireStatus.ACTIVE else HerDesireStatus.EXPIRED,
                        lastDecayAt = now,
                        revision = desire.revision + 1
                    )
                }
            }
        }
        next = next.copy(motivation = next.motivation.copy(desires = desires))
        // Novelty stimuli with erased sources are removed; level is recomputed from remaining stimuli.
        val novelty = next.motivation.novelty.mapValues { (id, value) ->
            if (id != scopeId) value
            else {
                val remaining = value.stimuli.filterNot { it.sourceId in erasedIds }
                if (remaining.size == value.stimuli.size) value
                else value.copy(
                    stimuli = remaining,
                    level = remaining.maxOfOrNull { it.novelty }?.times(0.35) ?: 0.0,
                    revision = value.revision + 1
                )
            }
        }
        next = next.copy(motivation = next.motivation.copy(novelty = novelty))
        // Intentions whose evidence/source disappeared are terminated without re-sending.
        val erasedIntentionIds = next.motivation.intentions.filter {
            it.scopeId == scopeId && (
                it.evidenceIds.any { id -> id in erasedIds } ||
                    (it.sourceDesireId != null && it.sourceDesireId in erasedIds) || (it.sourceGoalId != null && it.sourceGoalId in erasedIds)
                )
        }.mapTo(HashSet()) { it.id }
        next = next.copy(motivation = next.motivation.copy(
            intentions = next.motivation.intentions.map { intention ->
                if (intention.id in erasedIntentionIds) intention.copy(
                    summary = "", normalizedTopicKey = "", evidenceIds = emptyList(),
                    status = HER_INTENTION_STATUS_ABANDONED,
                    expirationReason = "erasure",
                    linkedActionIntentId = null,
                    updatedAt = now,
                    revision = intention.revision + 1
                ) else intention
            }
        ))
        // Actions: cancel pre-dispatch, preserve PROCESSING/UNKNOWN per P0-2, clear private content.
        var behavior = next.behavior
        for (action in behavior.intents.values.filter { it.scopeId == scopeId }) {
            val related = action.evidenceIds.any { it in erasedIds } ||
                action.sourceIntentionId != null && action.sourceIntentionId in erasedIntentionIds ||
                (action.sourceDesireId != null && action.sourceDesireId in erasedIds) || (action.sourceGoalId != null && action.sourceGoalId in erasedIds)
            if (!related) continue
            val updated: HerActionIntent
            if (action.status == HER_ACTION_STATUS_PROCESSING) {
                updated = action.copy(
                    erasureAt = now,
                    cancelRequestedByErasure = true,
                    generatedContent = "",
                    sourceIntentionId = null,
                    sourceDesireId = null,
                    sourceGoalId = null,
                    sourceThreadId = null,
                    evidenceIds = emptyList(),
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "erasure"),
                    errorCode = "erasure_processing",
                    updatedAt = now,
                    revision = action.revision + 1
                )
            } else if (action.status == HER_ACTION_STATUS_UNKNOWN) {
                val gov = action.unknownGovernance
                updated = action.copy(
                    erasureAt = now,
                    cancelRequestedByErasure = true,
                    generatedContent = "",
                    sourceIntentionId = null,
                    sourceDesireId = null,
                    sourceGoalId = null,
                    sourceThreadId = null,
                    evidenceIds = emptyList(),
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "erasure"),
                    unknownGovernance = gov?.copy(
                        capacityState = HER_UNKNOWN_CAPACITY_ISOLATED,
                        isolatedAt = gov.isolatedAt ?: now,
                        isolationReasonCode = "erasure",
                        audit = (gov.audit + HerUnknownAuditEvent("erasure_isolated", now, "local_owner", "erasure", action.revision + 1))
                            .takeLast(HER_MAX_UNKNOWN_AUDIT)
                    ),
                    updatedAt = now,
                    revision = action.revision + 1
                )
            } else if (action.status in setOf(
                    HER_ACTION_STATUS_PROPOSED, HER_ACTION_STATUS_VALIDATED, HER_ACTION_STATUS_SCHEDULED,
                    HER_ACTION_STATUS_GENERATING, HER_ACTION_STATUS_READY, HER_ACTION_STATUS_SUBMITTED,
                    HER_ACTION_STATUS_QUEUED
                )
            ) {
                val (releasedState, releasedAction) = releaseReservation(next, action, now, "erasure")
                next = releasedState
                behavior = releasedState.behavior
                updated = releasedAction.copy(
                    status = HER_ACTION_STATUS_CANCELLED,
                    deliveryState = HER_DELIVERY_CANCELLED,
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "erasure"),
                    generatedContent = "",
                    sourceIntentionId = null,
                    sourceDesireId = null,
                    sourceGoalId = null,
                    sourceThreadId = null,
                    evidenceIds = emptyList(),
                    erasureAt = now,
                    cancelRequestedByErasure = true,
                    errorCode = "erasure",
                    updatedAt = now,
                    revision = releasedAction.revision + 1
                )
            } else {
                updated = action.copy(
                    erasureAt = now,
                    generatedContent = "",
                    sourceIntentionId = null,
                    sourceDesireId = null,
                    sourceGoalId = null,
                    sourceThreadId = null,
                    evidenceIds = emptyList(),
                    outcomeState = HER_OUTCOME_NOT_APPLICABLE,
                    outcome = HerActionOutcome(state = HER_OUTCOME_NOT_APPLICABLE, settledAt = now, reasonCode = "erasure"),
                    updatedAt = now,
                    revision = action.revision + 1
                )
            }
            behavior = behavior.copy(intents = behavior.intents + (action.id to updated))
        }
        // Clear linked outbox/message private content and terminalize pre-dispatch outboxes.
        val relatedActions = behavior.intents.values.filter {
            it.scopeId == scopeId && (it.erasureAt == now || it.cancelRequestedByErasure)
        }
        val relatedActionIds = relatedActions.map { it.id }.toSet()
        val relatedMessageIds = relatedActions.mapNotNull { it.delivery.localMessageId }.toSet()
        next = next.copy(
            behavior = behavior,
            qqOutbox = next.qqOutbox.map { outbox ->
                if (outbox.sourceActionIntentId in relatedActionIds) {
                    val action = behavior.intents[outbox.sourceActionIntentId]
                    outbox.copy(
                        content = "",
                        status = if (action?.status in setOf(HER_ACTION_STATUS_PROCESSING, HER_ACTION_STATUS_UNKNOWN)) outbox.status
                        else HER_QQ_OUTBOX_STATUS_FAILED,
                        updatedAt = now,
                        error = "erasure"
                    )
                } else outbox
            },
            messages = next.messages.map { message ->
                if (message.scopeId == scopeId && message.id in relatedMessageIds) {
                    message.copy(
                        content = "",
                        deliveryStatus = HerChatMessageDeliveryStatus.ERASED,
                        sourceActionIntentId = null,
                        outboxId = null,
                        deliveryUpdatedAt = now,
                        deliveryDetailCode = "erasure"
                    )
                } else message
            }
        )
        return next
    }

}
