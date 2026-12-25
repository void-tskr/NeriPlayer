package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException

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
        publishLocal: (String, String) -> Boolean,
        clock: () -> Long = { System.currentTimeMillis() },
        receiptRuntime: moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntime? = null,
        receiptPort: moe.ouom.neriplayer.receipt.HerTicketRedeemPort? = null
    ) {
        // Real Service Runtime entry: recover local PROCESSING from a previous process before
        // any model generation or local dispatch is attempted.
        coordinator.recoverLocalDispatches(access, clock())
        val now = clock()
        var snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        if (!snapshot.settings.behaviorEnabled ||
            snapshot.behavior.migrationState != HerBehaviorMigrationState.CONFIRMED
        ) return
        // One model-backed outreach candidate per tick, for both local and QQ channels.
        val scheduled = snapshot.behavior.intents.values
            .filter {
                it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                    it.status == HER_ACTION_STATUS_SCHEDULED
            }
            .sortedBy { it.createdAt }
            .firstOrNull()
        if (scheduled != null && aiConfigured &&
            (scheduled.expiresAt == 0L || now < scheduled.expiresAt)
        ) {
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
                    val text = try {
                        generate(latest, latestAction)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        ""
                    }
                    val completedAt = clock()
                    if (text.isBlank()) {
                        // Empty model output never becomes READY or dispatchable.
                        coordinator.failMotivationGeneration(
                            access, begin.actionId, "model_generation_failed", completedAt
                        )
                        return
                    }
                    val completed = coordinator.completeMotivationGeneration(
                        access = access,
                        intentId = begin.actionId,
                        generatedText = text,
                        expectedRevision = begin.actionRevision,
                        now = completedAt
                    )
                    when (completed) {
                        is HerMotivationGenerationCompletion.Completed -> {
                            coordinator.submitMotivationIntent(access, completed.actionId, completedAt)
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
            coordinator.submitMotivationIntent(access, ready.id, clock())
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
            when (coordinator.beginLocalMotivationDispatch(access, local.id, clock())) {
                HerBehaviorDispatchGate.Started -> {
                    val runtime = receiptRuntime
                    val port = receiptPort
                    if (runtime != null && port != null) {
                        val ticket = coordinator.authorizeLocalReceiptTicket(access, local.id, clock())
                        if (ticket != null) runtime.dispatchLocal(ticket, port)
                    } else {
                        val accepted = publishLocal(
                            snapshot.persona.name.ifBlank { "她" },
                            local.generatedContent
                        )
                        coordinator.completeLocalMotivationNotification(
                            access = access,
                            intentId = local.id,
                            accepted = accepted,
                            detail = if (accepted) "host_accepted" else "host_rejected",
                            now = clock()
                        )
                    }
                }
                else -> Unit
            }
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
}
