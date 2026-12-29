package moe.ouom.neriplayer.receipt.core.internal.motivation

import com.dsh.unzip.ui.her.*
import kotlin.math.min

internal object TrustedOutreachSupport {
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
