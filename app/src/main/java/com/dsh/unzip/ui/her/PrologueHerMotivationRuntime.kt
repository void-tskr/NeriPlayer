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
        localHostContext: android.content.Context? = null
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
                    it.status == HER_ACTION_STATUS_SCHEDULED &&
                    (it.dueAt == 0L || it.dueAt <= now)
            }
            .sortedBy { it.createdAt }
            .firstOrNull()
        if (scheduled != null &&
            (scheduled.generatedContent.isNotBlank() || aiConfigured) &&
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
                    val generated = latestAction.generatedContent
                    val text = if (generated.isNotBlank()) generated else try {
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
        // AI decision replaces only the programmatic OUTREACH_PRIVATE decision.
        // Existing action generation/submission/transport below remains authoritative.
        if (decideOutreach != null && aiConfigured) {
            val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            if (latest != null) {
                val scopeId = access.scopeId.orEmpty()
                val activeId = latest.behavior.scopes[scopeId]?.scheduler?.activeIntentId
                val terminal = setOf(
                    HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
                    HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
                )
                val hasOutstanding = latest.behavior.intents.values.any {
                    it.scopeId == scopeId &&
                        it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                        it.status !in terminal
                }
                if (activeId == null && !hasOutstanding && scopeId.isNotBlank()) {
                    val raw = try {
                        decideOutreach(latest)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    val decision = raw?.let { parseAiOutreachDecision(it) }
                    if (decision != null && decision.send && decision.content.isNotBlank()) {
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
                            val action = actionId?.let { afterCreate.behavior.intents[it] }
                            if (action != null && action.status == HER_ACTION_STATUS_SCHEDULED && action.dueAt <= now) {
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
                                        coordinator.submitMotivationIntent(access, completed.actionId, now)
                                    }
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
            when (coordinator.beginLocalMotivationDispatch(access, local.id, clock())) {
                HerBehaviorDispatchGate.Started -> {
                    coordinator.dispatchLocalNotification(
                        access = access,
                        intentId = local.id,
                        now = clock(),
                        hostContext = localHostContext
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
        val memories = state.memories
            .filter { it.scopeId == scopeId && it.userConfirmed && it.content.isNotBlank() }
            .sortedByDescending { it.updatedAt }
            .take(6)
            .joinToString("\n") { "- " + it.content.take(200) }
            .ifBlank { "（暂无已确认记忆）" }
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
            appendLine("已确认记忆：\n$memories")
            appendLine("最近对话：\n$recent")
            appendLine("行为规则：你可以决定主动联系，也可以决定暂时不联系；不要编造未提供的经历；只在自然、合适时联系。主动联系不得违反安静时段、主动开关、隐私 Scope 或预算限制。")
            appendLine("只输出一个 JSON 对象，格式：{\"send\": true 或 false, \"reason\": \"联系或不联系的原因\", \"delayMinutes\": 0 到 1440 的整数, \"content\": \"要发的自然消息，若不联系则为空\"}")
        }
    }

}
