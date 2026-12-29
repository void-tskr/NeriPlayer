package moe.ouom.neriplayer.receipt.core.internal.motivation

import com.dsh.unzip.ui.her.*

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
}
