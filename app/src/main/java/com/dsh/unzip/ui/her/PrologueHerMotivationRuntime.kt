package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class HerAiOutreachDecision(
    val send: Boolean,
    val reason: String,
    val delayMinutes: Int,
    val content: String
)

/** Explicit distinction for local notification dispatch outcomes. */
internal sealed interface HerLocalDispatchResult {
    val tag: String

    /** Provably never entered a path that could produce an external notification. */
    data class NotStarted(val reason: String) : HerLocalDispatchResult {
        override val tag: String get() = "NOT_STARTED"
    }

    /** The trusted dispatch path accepted/completed the attempt. */
    object Dispatched : HerLocalDispatchResult {
        override val tag: String get() = "DISPATCHED"
    }

    /** A ticket/host attempt may have produced an external side effect; never roll back. */
    data class Unknown(val reason: String) : HerLocalDispatchResult {
        override val tag: String get() = "UNKNOWN"
    }
}

/**
 * A proactive action blocks new AI outreach decisions while it is active.
 * UNKNOWN/ACTIVE retains duplicate-send protection; UNKNOWN/ISOLATED is retained
 * for history/audit but no longer blocks a fresh decision.
 */
internal fun HerActionIntent.blocksNewProactiveDecision(): Boolean =
    actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE && when (status) {
        HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
        HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED -> false
        HER_ACTION_STATUS_UNKNOWN ->
            unknownGovernance?.capacityState != HER_UNKNOWN_CAPACITY_ISOLATED
        else -> true
    }

internal fun HerActionIntent.unknownGovernanceStage(): String =
    if (status == HER_ACTION_STATUS_UNKNOWN) {
        when (unknownGovernance?.capacityState) {
            HER_UNKNOWN_CAPACITY_ACTIVE -> "ACTIVE"
            HER_UNKNOWN_CAPACITY_ISOLATED -> "ISOLATED"
            else -> "NONE"
        }
    } else ""

/**
 * Human-readable governance transitions for Trace. No state is changed here.
 * Used for recovery/update paths and by the Service before/after tick comparison.
 */
internal fun unknownGovernanceTraceDetails(before: HerState, after: HerState): List<String> {
    val details = ArrayList<String>()
    val beforeIntents = before.behavior.intents
    val afterIntents = after.behavior.intents
    for (id in beforeIntents.keys + afterIntents.keys) {
        val old = beforeIntents[id] ?: continue
        val new = afterIntents[id]
        when {
            new == null && old.status == HER_ACTION_STATUS_UNKNOWN ->
                details += "archived:${id}:HISTORY"
            new != null && old.status != HER_ACTION_STATUS_UNKNOWN && new.status == HER_ACTION_STATUS_UNKNOWN ->
                details += "entered_unknown:${id}:${new.unknownGovernanceStage()}:${old.status}"
            new != null && old.status == HER_ACTION_STATUS_UNKNOWN && new.status == HER_ACTION_STATUS_UNKNOWN -> {
                val oldStage = old.unknownGovernanceStage()
                val newStage = new.unknownGovernanceStage()
                if (oldStage != newStage) details += "governance:${id}:${oldStage}->${newStage}"
                val oldBlocks = old.blocksNewProactiveDecision()
                val newBlocks = new.blocksNewProactiveDecision()
                if (oldBlocks != newBlocks) details += "blocking:${id}:${oldBlocks}->${newBlocks}:${newStage}"
            }
        }
    }
    return details
}

/**
 * Runtime coordination for model-backed outreach generation and local host delivery.
 * Service supplies the real model and NotificationManager adapters; tests can supply
 * deterministic adapters while exercising the same Coordinator transaction sequence.
 */
internal object PrologueHerMotivationRuntime {
    suspend fun runModelAndLocal(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        aiConfigured: Boolean,
        generate: suspend (HerState, HerActionIntent) -> String,
        decideOutreach: (suspend (HerState) -> String?)? = null,
        clock: () -> Long = { System.currentTimeMillis() },
        localHostContext: android.content.Context? = null,
        trace: HerDebugTrace? = null
    ) {
        // Real Service Runtime entry: recover local PROCESSING from a previous process before
        // any model generation or local dispatch is attempted.
        val beforeRecovery = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
        val recoveryResult = coordinator.recoverLocalDispatches(access, clock())
        val afterRecovery = (recoveryResult as? HerStateCommitResult.Committed)?.state
        if (beforeRecovery != null && afterRecovery != null) {
            unknownGovernanceTraceDetails(beforeRecovery, afterRecovery).forEach { detail ->
                tracePhase(trace, "unknown_governance", clock(), success = true, detail = detail)
            }
        }
        val now = clock()
        var snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        if (!snapshot.settings.behaviorEnabled ||
            snapshot.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED
        ) return
        val observedUnknown = snapshot.behavior.intents.values.filter {
            it.scopeId == access.scopeId && it.status == HER_ACTION_STATUS_UNKNOWN
        }
        if (observedUnknown.isNotEmpty()) {
            tracePhase(
                trace, "unknown_governance", now, success = true,
                detail = "observed:" + observedUnknown.joinToString("|") {
                    "${it.id}:${it.status}:${it.unknownGovernanceStage()}:blocking=${it.blocksNewProactiveDecision()}"
                }
            )
        }
        // One model-backed outreach candidate per tick, for both local and QQ channels.
        val scheduled = snapshot.behavior.intents.values
            .filter {
                it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.status == HER_ACTION_STATUS_SCHEDULED &&
                    (it.dueAt == 0L || it.dueAt <= now)
            }
            .sortedBy { it.createdAt }
            .firstOrNull()
        if (scheduled != null &&
            (scheduled.generatedContent.isNotBlank() || aiConfigured) &&
            (scheduled.expiresAt == 0L || now < scheduled.expiresAt)
        ) {
            syncProactiveTrace(trace, snapshot, scheduled.id)
            val begin = coordinator.beginMotivationGeneration(
                access = access,
                intentId = scheduled.id,
                expectedRevision = scheduled.revision,
                now = now
            )
            if (begin is HerMotivationGenerationStart.Started) {
                // Use the latest committed snapshot and the exact revision authorized above.
                val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
                val latestAction = latest.behavior.intents[begin.actionId]
                if (latestAction != null && latestAction.revision == begin.actionRevision) {
                    val generated = latestAction.generatedContent
                    val generationStartedAt = clock()
                    val text = if (generated.isNotBlank()) generated else try {
                        generate(latest, latestAction)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        ""
                    }
                    val completedAt = clock()
                    if (text.isBlank()) {
                        tracePhase(
                            trace, "proactive_generation", generationStartedAt, false,
                            detail = "action=${begin.actionId}; empty output"
                        )
                        trace?.failureStage = "generation"
                        trace?.error = "model_generation_failed"
                        trace?.status = "failed"
                        trace?.finishedAt = completedAt
                        // Empty model output never becomes READY or dispatchable.
                        coordinator.failMotivationGeneration(
                            access, begin.actionId, "model_generation_failed", completedAt
                        )
                        return
                    }
                    trace?.reply = text.take(4_000)
                    val completed = coordinator.completeMotivationGeneration(
                        access = access,
                        intentId = begin.actionId,
                        generatedText = text,
                        expectedRevision = begin.actionRevision,
                        now = completedAt
                    )
                    when (completed) {
                        is HerMotivationGenerationCompletion.Completed -> {
                            tracePhase(
                                trace, "proactive_generation", generationStartedAt, true,
                                detail = "action=${completed.actionId}; generated=${generated.isNotBlank().toString()}"
                            )
                            coordinator.submitMotivationIntent(access, completed.actionId, completedAt)
                            val afterSubmit = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                            if (afterSubmit != null) {
                                syncProactiveTrace(trace, afterSubmit, completed.actionId)
                                val action = afterSubmit.behavior.intents[completed.actionId]
                                tracePhase(
                                    trace, "proactive_submit", completedAt,
                                    success = action?.status == HER_ACTION_STATUS_SUBMITTED,
                                    detail = "action=${completed.actionId}; status=${action?.status}; outbox=${action?.delivery?.outboxId ?: "无"}"
                                )
                            }
                        }
                        is HerMotivationGenerationCompletion.Failed ->
                            coordinator.failMotivationGeneration(access, begin.actionId, "generation_complete_failed", completedAt)
                        is HerMotivationGenerationCompletion.Rejected,
                        is HerMotivationGenerationCompletion.Stale -> {
                            // No creation or dispatch after failed post-generation governance.
                        }
                    }
                }
            }
        }
        // READY actions whose submit was deferred by policy/budget are retried.
        snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val ready = snapshot.behavior.intents.values
            .filter {
                it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.status == HER_ACTION_STATUS_READY &&
                    it.generatedContent.isNotBlank()
            }
            .sortedBy { it.createdAt }
            .firstOrNull()
        if (ready != null) {
            syncProactiveTrace(trace, snapshot, ready.id)
            coordinator.submitMotivationIntent(access, ready.id, clock())
            val after = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            if (after != null) {
                syncProactiveTrace(trace, after, ready.id)
                val status = after.behavior.intents[ready.id]?.status
                tracePhase(
                    trace, "proactive_submit", clock(),
                    success = status == HER_ACTION_STATUS_SUBMITTED,
                    detail = "retry action=${ready.id}; status=$status"
                )
            }
        }
        // AI decision replaces only the programmatic OUTREACH_PRIVATE decision.
        // Existing action generation/submission/transport below remains authoritative.
        if (decideOutreach != null && aiConfigured) {
            val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            if (latest != null) {
                val scopeId = access.scopeId.orEmpty()
                val blocking = latest.behavior.intents.values
                    .filter { it.scopeId == scopeId && it.blocksNewProactiveDecision() }
                    .sortedWith(compareBy<HerActionIntent> { it.createdAt }.thenBy { it.id })
                    .firstOrNull()
                if (blocking != null) {
                    val detail = "skipped:outstanding:${blocking.id}:${blocking.status}:${blocking.unknownGovernanceStage()};scope=$scopeId"
                    tracePhase(trace, "proactive_decision", clock(), success = false, detail = detail, error = "outstanding")
                    trace?.proactiveDecision = detail
                    trace?.failureStage = "decision"
                    trace?.error = "outstanding"
                    trace?.status = "completed"
                    trace?.finishedAt = clock()
                } else if (scopeId.isNotBlank()) {
                    val isolatedUnknown = latest.behavior.intents.values
                        .filter {
                            it.scopeId == scopeId && it.status == HER_ACTION_STATUS_UNKNOWN &&
                                it.unknownGovernance?.capacityState == HER_UNKNOWN_CAPACITY_ISOLATED
                        }.sortedBy { it.id }
                    if (isolatedUnknown.isNotEmpty()) {
                        tracePhase(
                            trace, "unknown_governance", clock(), success = true,
                            detail = "isolated_not_blocking:" + isolatedUnknown.joinToString("|") {
                                "${it.id}:${it.status}:${it.unknownGovernanceStage()}"
                            }
                        )
                    }
                    val blockReason = proactiveEligibilityBlockReason(latest, access, now)
                    if (blockReason != null) {
                        trace?.proactiveDecision = "policy_blocked:$blockReason"
                        tracePhase(trace, "proactive_policy", now, true, detail = "skipped:$blockReason")
                        trace?.status = "completed"
                        trace?.finishedAt = clock()
                    } else {
                        val decisionStartedAt = clock()
                        val raw = try {
                            decideOutreach(latest)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        val decision = raw?.let { parseAiOutreachDecision(it) }
                        trace?.proactiveDecision = raw?.take(2_000)
                        when {
                            decision == null -> {
                                tracePhase(
                                    trace, "proactive_decision", decisionStartedAt, false,
                                    detail = "invalid_or_unavailable",
                                    error = "decision_invalid_or_unavailable"
                                )
                                trace?.failureStage = "decision"
                                trace?.error = "decision_invalid_or_unavailable"
                                trace?.status = "failed"
                                trace?.finishedAt = clock()
                            }
                            !decision.send -> {
                                tracePhase(
                                    trace, "proactive_decision", decisionStartedAt, true,
                                    detail = "send=false; reason=${decision.reason.take(160)}"
                                )
                                trace?.status = "completed"
                                trace?.finishedAt = clock()
                            }
                            isDuplicateRecentOutreach(
                                latest, scopeId, decision.content, decision.reason
                            ) -> {
                                tracePhase(
                                    trace, "proactive_decision", decisionStartedAt, true,
                                    detail = "duplicate_suppressed; reason=${decision.reason.take(160)}"
                                )
                                trace?.status = "completed"
                                trace?.finishedAt = clock()
                            }
                            else -> {
                                tracePhase(
                                    trace, "proactive_decision", decisionStartedAt, true,
                                    detail = "send=true; delay=${decision.delayMinutes}; reason=${decision.reason.take(160)}"
                                )
                                val created = coordinator.createAiOutreachAction(
                                    access = access,
                                    scopeId = scopeId,
                                    reason = decision.reason,
                                    delayMinutes = decision.delayMinutes,
                                    content = decision.content,
                                    now = now
                                )
                                if (created is HerStateCommitResult.Committed) {
                                    val afterCreate = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                                    val actionId = afterCreate?.behavior?.scopes?.get(scopeId)?.scheduler?.activeIntentId
                                    val action = actionId?.let { afterCreate?.behavior?.intents?.get(it) }
                                    if (afterCreate != null && action != null) {
                                        syncProactiveTrace(trace, afterCreate, action.id)
                                        tracePhase(
                                            trace, "proactive_action", now, true,
                                            detail = "action=${action.id}; status=${action.status}; dueAt=${action.dueAt}; expiresAt=${action.expiresAt}"
                                        )
                                        if (action.status == HER_ACTION_STATUS_SCHEDULED &&
                                            (action.dueAt == 0L || action.dueAt <= now)
                                        ) {
                                            val begin = coordinator.beginMotivationGeneration(
                                                access = access,
                                                intentId = action.id,
                                                expectedRevision = action.revision,
                                                now = now
                                            )
                                            if (begin is HerMotivationGenerationStart.Started) {
                                                val completed = coordinator.completeMotivationGeneration(
                                                    access = access,
                                                    intentId = begin.actionId,
                                                    generatedText = action.generatedContent,
                                                    expectedRevision = begin.actionRevision,
                                                    now = now
                                                )
                                                if (completed is HerMotivationGenerationCompletion.Completed) {
                                                    tracePhase(
                                                        trace, "proactive_generation", now, true,
                                                        detail = "action=${completed.actionId}; generated=${action.generatedContent.isNotBlank().toString()}"
                                                    )
                                                    coordinator.submitMotivationIntent(
                                                        access, completed.actionId, now
                                                    )
                                                    val afterSubmit = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                                                    if (afterSubmit != null) {
                                                        syncProactiveTrace(trace, afterSubmit, completed.actionId)
                                                        val submittedAction = afterSubmit.behavior.intents[completed.actionId]
                                                        tracePhase(
                                                            trace, "proactive_submit", now,
                                                            success = submittedAction?.status == HER_ACTION_STATUS_SUBMITTED,
                                                            detail = "action=${completed.actionId}; status=${submittedAction?.status}; outbox=${submittedAction?.delivery?.outboxId ?: "无"}"
                                                        )
                                                        if (submittedAction?.delivery?.outboxId.isNullOrBlank()) {
                                                            trace?.status = "completed"
                                                            trace?.finishedAt = clock()
                                                        } else {
                                                            trace?.status = "running"
                                                            trace?.finishedAt = null
                                                        }
                                                    }
                                                } else {
                                                    tracePhase(
                                                        trace, "proactive_generation", now, false,
                                                        detail = "complete=$completed",
                                                        error = "generation_complete_failed"
                                                    )
                                                    trace?.failureStage = "generation"
                                                    trace?.error = "generation_complete_failed"
                                                    trace?.status = "failed"
                                                    trace?.finishedAt = clock()
                                                }
                                            } else {
                                                tracePhase(
                                                    trace, "proactive_generation", now, false,
                                                    detail = "begin=$begin",
                                                    error = "generation_not_started"
                                                )
                                                trace?.failureStage = "generation"
                                                trace?.error = "generation_not_started"
                                                trace?.status = "failed"
                                                trace?.finishedAt = clock()
                                            }
                                        }
                                    }
                                } else {
                                    tracePhase(
                                        trace, "proactive_action", now, false,
                                        detail = "create=${created.javaClass.simpleName}",
                                        error = "action_create_failed"
                                    )
                                    trace?.failureStage = "action_create"
                                    trace?.error = "action_create_failed"
                                    trace?.status = "failed"
                                    trace?.finishedAt = clock()
                                }
                            }
                        }
                    }
                }
            }
        }
        // Local host path uses the same ActionIntent/budget gate, never QQ fallback.
        snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val local = snapshot.behavior.intents.values
            .filter {
                it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.status == HER_ACTION_STATUS_SUBMITTED &&
                    it.targetChannel == HER_CHANNEL_LOCAL
            }
            .sortedBy { it.createdAt }
            .firstOrNull()
        if (local != null) {
            syncProactiveTrace(trace, snapshot, local.id)
            val dispatchStartedAt = clock()
            val begin = coordinator.beginLocalMotivationDispatchTracked(access, local.id, dispatchStartedAt)
            when (begin.gate) {
                HerBehaviorDispatchGate.Started -> {
                    val dispatchNow = clock()
                    val result = coordinator.dispatchLocalNotification(
                        access = access,
                        intentId = local.id,
                        now = dispatchNow,
                        hostContext = localHostContext
                    )
                    val localMessageId = local.delivery.localMessageId.orEmpty()
                    when (result) {
                        is HerLocalDispatchResult.NotStarted -> {
                            val rollback = begin.rollbackToken?.let {
                                coordinator.rollbackUndispatchedLocalDispatch(
                                    access = access,
                                    token = it,
                                    now = clock(),
                                    reason = result.reason
                                )
                            }
                            val compensation = when (rollback) {
                                is HerLocalCompensationResult.Applied -> "applied"
                                is HerLocalCompensationResult.Stale -> "stale:${rollback.reason}"
                                is HerLocalCompensationResult.Failed -> when (val failure = rollback.result) {
                                    is HerStateCommitResult.PermissionDenied -> "failed:${failure.reason}"
                                    is HerStateCommitResult.PersistFailed -> "failed:persist"
                                    is HerStateCommitResult.TransformFailed -> "failed:transform"
                                    is HerStateCommitResult.Conflict -> "failed:conflict"
                                    is HerStateCommitResult.Unavailable -> "failed:unavailable"
                                    else -> "failed:${failure.javaClass.simpleName}"
                                }
                                null -> "missing_token"
                            }
                            var afterCompensation = (rollback as? HerLocalCompensationResult.Applied)?.state
                                ?: (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                            var staleRecovery: String? = null
                            if (rollback is HerLocalCompensationResult.Stale &&
                                afterCompensation?.behavior?.intents?.get(local.id)?.status == HER_ACTION_STATUS_PROCESSING
                            ) {
                                val recovered = coordinator.recoverLocalDispatches(access, clock())
                                if (recovered is HerStateCommitResult.Committed) {
                                    afterCompensation = recovered.state
                                    staleRecovery = "UNKNOWN"
                                } else {
                                    staleRecovery = "failed"
                                }
                            }
                            val action = afterCompensation?.behavior?.intents?.get(local.id)
                            if (afterCompensation != null) syncProactiveTrace(trace, afterCompensation, local.id)
                            val compensationDetail = if (staleRecovery != null) {
                                "$compensation; staleRecovery=$staleRecovery"
                            } else compensation
                            tracePhase(
                                trace, "proactive_dispatch", dispatchStartedAt, success = false,
                                detail = "action=${local.id}; localMessage=$localMessageId; result=${result.tag}; stage=${result.reason}; compensation=$compensationDetail; finalStatus=${action?.status ?: "missing"}; scope=${local.scopeId}",
                                error = result.reason
                            )
                            trace?.failureStage = "dispatch"
                            trace?.error = result.reason
                            trace?.status = "failed"
                            trace?.finishedAt = clock()
                        }
                        is HerLocalDispatchResult.Dispatched -> {
                            val afterLocal = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                            if (afterLocal != null) {
                                syncProactiveTrace(trace, afterLocal, local.id)
                                val action = afterLocal.behavior.intents[local.id]
                                tracePhase(
                                    trace, "proactive_dispatch", dispatchStartedAt,
                                    success = action?.status == HER_ACTION_STATUS_COMPLETED,
                                    detail = "action=${local.id}; localMessage=$localMessageId; result=${result.tag}; stage=trusted_dispatch; compensation=none; finalStatus=${action?.status ?: "missing"}; scope=${local.scopeId}",
                                    error = if (action?.status == HER_ACTION_STATUS_COMPLETED) null else "local_dispatch_not_completed"
                                )
                                trace?.status = if (action?.status == HER_ACTION_STATUS_COMPLETED) "completed" else "failed"
                                trace?.finishedAt = clock()
                            }
                        }
                        is HerLocalDispatchResult.Unknown -> {
                            val recovery = coordinator.recoverLocalDispatches(access, clock())
                            val afterUnknown = (recovery as? HerStateCommitResult.Committed)?.state
                                ?: (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                            val action = afterUnknown?.behavior?.intents?.get(local.id)
                            if (afterUnknown != null) syncProactiveTrace(trace, afterUnknown, local.id)
                            tracePhase(
                                trace, "proactive_dispatch", dispatchStartedAt, success = false,
                                detail = "action=${local.id}; localMessage=$localMessageId; result=${result.tag}; stage=${result.reason}; compensation=none; finalStatus=${action?.status ?: "missing"}; unknownStage=${action?.unknownGovernanceStage().orEmpty()}; scope=${local.scopeId}",
                                error = result.reason
                            )
                            tracePhase(
                                trace, "unknown_governance", clock(), success = true,
                                detail = "entered_unknown:${local.id}:${action?.unknownGovernanceStage().orEmpty()}:${result.reason}"
                            )
                            trace?.failureStage = "dispatch"
                            trace?.error = result.reason
                            trace?.status = "failed"
                            trace?.finishedAt = clock()
                        }
                    }
                }
                else -> {
                    tracePhase(
                        trace, "proactive_dispatch", dispatchStartedAt, false,
                        detail = "local gate=${begin.gate}",
                        error = "local_dispatch_not_started"
                    )
                    trace?.failureStage = "dispatch"
                    trace?.error = "local_dispatch_not_started"
                    trace?.status = "failed"
                    trace?.finishedAt = clock()
                }
            }
        }
    }

    private fun tracePhase(
        trace: HerDebugTrace?,
        name: String,
        startedAt: Long,
        success: Boolean,
        detail: String? = null,
        error: String? = null
    ) {
        if (trace == null) return
        val finished = System.currentTimeMillis()
        trace.phases = trace.phases + HerDebugPhase(
            name = name,
            startedAt = startedAt,
            durationMs = (finished - startedAt).coerceAtLeast(0L),
            success = success,
            error = error,
            detail = detail?.take(500)
        )
    }

    private fun syncProactiveTrace(trace: HerDebugTrace?, state: HerState, actionId: String?) {
        if (trace == null || actionId.isNullOrBlank()) return
        trace.proactiveActionId = actionId
        val action = state.behavior.intents[actionId] ?: return
        action.generatedContent.takeIf { it.isNotBlank() }?.let { trace.reply = it.take(400) }
        val outboxId = action.delivery.outboxId
        if (!outboxId.isNullOrBlank()) {
            trace.proactiveOutboxId = outboxId
            trace.deliveryId = outboxId
            val outbox = state.qqOutbox.firstOrNull { it.id == outboxId }
            trace.deliveryStatus = outbox?.status ?: action.deliveryState
            trace.deliveryError = outbox?.error
        } else {
            trace.deliveryStatus = action.deliveryState
        }
    }

    internal fun normalizeOutreachContent(text: String): String =
        text.trim().lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /**
     * Exact duplicate guard for newly decided proactive text. A user reply after the
     * previous send, or a genuinely different reason, is allowed; semantic similarity
     * alone is never treated as a duplicate.
     */
    internal fun isDuplicateRecentOutreach(
        state: HerState,
        scopeId: String,
        content: String,
        reason: String
    ): Boolean {
        val normalized = normalizeOutreachContent(content)
        if (normalized.isBlank()) return false
        val recent = state.messages
            .filter {
                it.scopeId == scopeId && it.role == "assistant" && it.proactive &&
                    PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus) &&
                    it.content.isNotBlank()
            }
            .sortedByDescending { it.createdAt }
        val match = recent.firstOrNull { normalizeOutreachContent(it.content) == normalized }
            ?: return false
        val userReplied = state.messages.any {
            it.scopeId == scopeId && it.role == "user" && it.createdAt > match.createdAt
        }
        if (userReplied) return false
        val priorReason = normalizeOutreachContent(
            match.sourceActionIntentId?.let { state.behavior.intents[it]?.summary }.orEmpty()
        )
        val newReason = normalizeOutreachContent(reason)
        return priorReason.isEmpty() || newReason.isEmpty() || priorReason == newReason
    }

    private fun proactiveEligibilityBlockReason(
        state: HerState,
        access: HerAccessContext,
        now: Long
    ): String? {
        val scopeId = access.scopeId.orEmpty()
        if (scopeId.isBlank() || !state.isPrivateScope(scopeId)) return "invalid_scope"
        if (!state.settings.behaviorEnabled) return "behavior_disabled"
        if (state.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED) {
            return "migration_not_confirmed"
        }
        val scope = state.behavior.scopes[scopeId]
        if (scope?.policyOutreachOptOut == true) return "outreach_opt_out"
        if (PrologueHerMotivationEngine.isQuietNow(
                now,
                state.settings.activeQuietStart,
                state.settings.activeQuietEnd
            )
        ) return "quiet_window"
        val target = PrologueHerMotivationEngine.resolveTarget(state, scopeId)
            ?: return "target_unavailable"
        if (!PrologueHerMotivationEngine.budgetAvailable(state, scopeId, target.third, now)) {
            return "budget_or_cooldown"
        }
        val generationLimit = state.settings.behaviorDailyGenerationLimit.coerceAtLeast(1)
        val generationUsed = if (scope?.scheduler?.generationDayKey == localDayKey(now)) {
            scope.scheduler.generationCountToday
        } else 0
        if (generationUsed >= generationLimit) return "generation_quota"
        return null
    }

    internal fun recentProactiveContext(state: HerState, scopeId: String, now: Long): String {
        val records = state.messages
            .filter {
                it.scopeId == scopeId && it.role == "assistant" && it.proactive &&
                    PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus)
            }
            .sortedBy { it.createdAt }
            .takeLast(3)
        if (records.isEmpty()) return "（暂无近期主动联系记录）"
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return records.joinToString("\n") { message ->
            val action = message.sourceActionIntentId?.let { state.behavior.intents[it] }
            val outbox = message.outboxId?.let { id -> state.qqOutbox.firstOrNull { it.id == id } }
            val userReplied = state.messages.any {
                it.scopeId == scopeId && it.role == "user" && it.createdAt > message.createdAt
            }
            val outboxStatus = outbox?.status ?: action?.deliveryState ?: "unknown"
            val actionStatus = action?.status ?: "unknown"
            val reason = action?.summary?.take(100).orEmpty().ifBlank { "（未记录）" }
            "- 时间=${timeFormat.format(Date(message.createdAt))}；actionId=${message.sourceActionIntentId ?: "无"}；action状态=$actionStatus；outboxId=${message.outboxId ?: "无"}；outbox状态=$outboxStatus；用户之后回复=${if (userReplied) "是" else "否"}；上次理由=$reason；内容=${message.content.take(120)}"
        }
    }

    fun buildPrompt(state: HerState, action: HerActionIntent): String {
        val scopeId = action.scopeId
        val visible = state.messages
            .filter { it.scopeId == scopeId && it.role in setOf("user", "assistant") }
            .filter { PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus) }
            .takeLast(8)
        val transcript = visible.joinToString("\n") { message ->
            (if (message.role == "user") "对方" else "我") + "：" + message.content.take(300)
        }.ifBlank { "（暂无最近可见对话）" }
        val desire = state.motivation.desires
            .filter { it.scopeId == scopeId && it.status == HerDesireStatus.ACTIVE }
            .maxByOrNull { it.intensity }
        val motive = desire?.proposition?.take(240) ?: action.summary.take(240)
        return "当前内在牵引：$motive\n最近对话：\n$transcript\n\n请结合当前牵引与最近对话，写一条此刻自然想主动发给对方的话。只输出正文，不要解释。"
    }
    internal fun parseAiOutreachDecision(raw: String): HerAiOutreachDecision? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val json = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null
        val send = json.optBoolean("send", false)
        if (!send) return HerAiOutreachDecision(false, "", 0, "")
        val content = json.optString("content", "").trim()
        if (content.isBlank()) return null
        val reason = json.optString("reason", "").trim().ifBlank { "想主动联系你" }
        val delay = json.optInt("delayMinutes", 0).coerceIn(0, 24 * 60)
        return HerAiOutreachDecision(true, reason, delay, content.take(8_000))
    }

    internal fun buildDecisionPrompt(state: HerState, access: HerAccessContext, now: Long): String {
        val scopeId = access.scopeId.orEmpty()
        val persona = state.persona
        val recent = state.messages
            .filter { it.scopeId == scopeId && it.role in setOf("user", "assistant") }
            .filter { PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus) }
            .takeLast(8)
            .joinToString("\n") { message ->
                (if (message.role == "user") "对方" else "我") + "：" + message.content.take(300)
            }.ifBlank { "（暂无最近可见对话）" }
        val recentProactive = recentProactiveContext(state, scopeId, now)
        val activeLine = state.behavior.scopes[scopeId]?.scheduler?.activeIntentId
            ?.let { id -> state.behavior.intents[id]?.let { a -> "$id（${a.status}）" } }
            ?: "无"
        val outstanding = state.behavior.intents.values
            .filter {
                it.scopeId == scopeId && it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.status !in setOf(
                        HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
                        HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
                    )
            }
            .joinToString("、") { "${it.id}（${it.status}）" }
            .ifBlank { "无" }
        val memories = state.memories
            .filter {
                it.scopeId == scopeId && it.isRetrievableMemory(now) &&
                    it.content.isNotBlank()
            }
            .sortedByDescending { it.updatedAt }
            .take(6)
            .joinToString("\n") { memory ->
                val label = when (memory.sourceNature) {
                    HER_MEMORY_SOURCE_USER_STATEMENT -> "用户陈述"
                    HER_MEMORY_SOURCE_SOURCE_SUPPORTED -> "有来源支持"
                    HER_MEMORY_SOURCE_MODEL_INFERENCE -> "模型推断（未确认）"
                    else -> "未分类记忆"
                }
                "- [$label] " + memory.content.take(200)
            }
            .ifBlank { "（暂无可用记忆）" }
        val desires = state.motivation.desires
            .filter { it.scopeId == scopeId && it.status == HerDesireStatus.ACTIVE }
            .sortedByDescending { it.intensity }
            .take(3)
            .joinToString("\n") { "- " + it.proposition.take(200) + "（强度 " + String.format(Locale.US, "%.2f", it.intensity) + "）" }
            .ifBlank { "（暂无活跃动机）" }
        val currentTime = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(now))
        val mood = state.dynamicState.mood
        val relation = state.dynamicState.relationship
        val settings = state.settings
        val scopeState = state.behavior.scopes[scopeId]
        val globalBudget = state.behavior.roleGlobalOutreachBudget
        val localBudget = scopeState?.scheduler?.localNotificationBudget
        val qqBudget = scopeState?.scheduler?.qqPrivateBudget
        val remainingGlobal = (settings.globalDailyLimit - globalBudget.globalOutreachCountToday -
            globalBudget.globalReservedCountToday).coerceAtLeast(0)
        val localLimit = settings.localNotificationDailyLimit
        val qqLimit = settings.qqPrivateDailyLimit
        val remainingLocal = (localLimit - (localBudget?.outreachCountToday ?: 0) -
            (localBudget?.reservedCountToday ?: 0)).coerceAtLeast(0)
        val remainingQq = (qqLimit - (qqBudget?.outreachCountToday ?: 0) -
            (qqBudget?.reservedCountToday ?: 0)).coerceAtLeast(0)
        return buildString {
            appendLine("你是${persona.name.ifBlank { "她" }}。")
            appendLine("身份：${persona.identity.ifBlank { "（未设置）" }}；性格：${persona.personality.ifBlank { "（未设置）" }}；说话风格：${persona.style.ifBlank { "（未设置）" }}")
            appendLine("关系设定：${persona.relationship.ifBlank { "（未设置）" }}；关系原则：${persona.relationshipPrinciples.ifBlank { "（未设置）" }}")
            appendLine("当前心情：${HerMoodLabels[mood.name] ?: mood.name}（${mood.name}，强度 ${mood.intensity}，耐心 ${mood.patience}）")
            appendLine("当前关系状态：熟悉度 ${relation.familiarity}，信任 ${relation.trust}，亲近度 ${relation.closeness}")
            appendLine("当前时间：$currentTime；当前状态：${state.characterBody.sleep.mode}。")
            appendLine("主动消息配置：本地主动提醒=${settings.activeEnabled}；QQ 主动消息=${settings.qq.enabled && settings.qq.activeEnabled}；行为总开关=${settings.behaviorEnabled}；安静时段=${settings.activeQuietStart}-${settings.activeQuietEnd}；本地每日上限=$localLimit，QQ 每日上限=$qqLimit，角色每日上限=${settings.globalDailyLimit}，生成配额=${settings.behaviorDailyGenerationLimit}；默认冷却分钟：本地=${settings.localNotificationCooldownMinutes ?: "未设置"}，QQ=${settings.qqPrivateCooldownMinutes ?: "未设置"}；本 Scope 拒绝主动=${scopeState?.policyOutreachOptOut == true}")
            appendLine("当前预算/冷却：角色今日已用 ${globalBudget.globalOutreachCountToday}/${globalBudget.globalDailyLimit}（剩余 $remainingGlobal），预占 ${globalBudget.globalReservedCountToday}，全局冷却至 ${globalBudget.globalCooldownUntil ?: "无"}；本地今日已用 ${localBudget?.outreachCountToday ?: 0}/$localLimit（剩余 $remainingLocal），预占 ${localBudget?.reservedCountToday ?: 0}，冷却至 ${localBudget?.cooldownUntil ?: "无"}；QQ 今日已用 ${qqBudget?.outreachCountToday ?: 0}/$qqLimit（剩余 $remainingQq），预占 ${qqBudget?.reservedCountToday ?: 0}，冷却至 ${qqBudget?.cooldownUntil ?: "无"}。安静时段内不应主动联系。")
            appendLine("当前内在牵引（desire）：\n$desires")
            appendLine("可用记忆（用户明确陈述与其他可用记忆；模型推断不冒充事实）：\n$memories")
            appendLine("近期主动联系记录（时间、内容、Action/Outbox 状态、用户是否回复）：\n$recentProactive")
            appendLine("当前 activeIntentId：$activeLine；未终结主动 ActionResult：$outstanding")
            appendLine("最近对话：\n$recent")
            appendLine("连续性规则：结合近期主动联系记录决定延续、改变话题还是暂时不发送。用户未回复时可以适度自然追问，但不得机械重复上一次内容；连续未回复时应逐渐停止追问，可转为分享自己的想法、发现、情绪或日常，若没有新的联系理由可以 send=false。用户之后回复了，就结束之前的未回复等待，按新的互动判断。不要为了获得回复而催促，不要把主动联系做成固定话术或阶段轮播。")
            appendLine("行为规则：你可以决定主动联系，也可以决定暂时不联系；不要编造未提供的经历；只在自然、合适时联系。主动联系不得违反安静时段、主动开关、隐私 Scope 或预算限制。没有新的用户互动、没有新的联系理由时，不要重复发送近期已经发送过的相同内容。")
            appendLine("只输出一个 JSON 对象，格式：{\"send\": true 或 false, \"reason\": \"联系或不联系的原因\", \"delayMinutes\": 0 到 1440 的整数, \"content\": \"要发的自然消息，若不联系则为空\"}")
        }
    }

}
