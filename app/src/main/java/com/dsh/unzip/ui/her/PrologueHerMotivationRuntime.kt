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
        clock: () -> Long = { System.currentTimeMillis() }
    ) {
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
            val begin = coordinator.beginMotivationGeneration(access, scheduled.id, now)
            if (begin is HerStateCommitResult.Committed) {
                val text = try {
                    generate(snapshot, scheduled)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    ""
                }
                val completedAt = clock()
                if (text.isNotBlank()) {
                    val completed = coordinator.completeMotivationGeneration(access, scheduled.id, text, completedAt)
                    if (completed is HerStateCommitResult.Committed) {
                        coordinator.submitMotivationIntent(access, scheduled.id, completedAt)
                    } else {
                        coordinator.failMotivationGeneration(access, scheduled.id, "generation_complete_failed", completedAt)
                    }
                } else {
                    coordinator.failMotivationGeneration(access, scheduled.id, "model_generation_failed", completedAt)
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
