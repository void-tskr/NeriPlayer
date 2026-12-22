package com.dsh.unzip.ui.her

import java.util.Locale
import kotlin.math.max

/**
 * Read-only view model built from the existing HerDebugTrace / HerMemoryTraceEvent /
 * sleep task records. It never writes memory, never calls a model and never exposes
 * raw prompts/API keys/secrets. All records are filtered to one authorized Scope.
 */
internal enum class HerDiagnosticState(val label: String) {
    SUCCESS("成功"),
    SKIPPED("跳过"),
    DENIED("拒绝"),
    FAILED("失败"),
    RUNNING("执行中"),
    NOT_EXECUTED("未执行"),
    UNKNOWN("未记录/未知")
}

internal data class HerDiagnosticFilterRowUi(
    val code: String,
    val label: String,
    val count: Int
)

internal data class HerDiagnosticLinkedMemoryUi(
    val memoryId: String,
    val available: Boolean,
    val reason: String = "",
    val contentSummary: String = "",
    val layerId: String = "",
    val layerTitle: String = "",
    val statusLabel: String = "",
    val importance: Int? = null,
    val confidence: Float? = null,
    val score: Float? = null,
    val temporaryRecall: Boolean = false,
    val injected: Boolean = false,
    val participation: String = ""
)

internal data class HerDiagnosticLinkedEventUi(
    val eventId: String,
    val available: Boolean,
    val reason: String = "",
    val summary: String = "",
    val statusLabel: String = "",
    val importance: Int? = null,
    val score: Float? = null,
    val temporaryRecall: Boolean = false,
    val injected: Boolean = false
)

internal data class HerMemoryRunAccessUi(
    val recorded: Boolean,
    val scopeId: String,
    val scopeLabel: String,
    val characterName: String,
    val characterInstanceId: String,
    val channelType: String,
    val channelLabel: String,
    val bindingStatus: String,
    val accessState: HerDiagnosticState,
    val accessLabel: String,
    val failureReason: String
)

internal data class HerMemoryRunRetrievalUi(
    val state: HerDiagnosticState,
    val stateLabel: String,
    val executed: Boolean,
    val durationMs: Long?,
    val vectorUsed: Boolean?,
    val keywordUsed: Boolean?,
    val embeddingRequested: Boolean?,
    val embeddingSuccess: Boolean?,
    val embeddingDurationMs: Long?,
    val embeddingDetail: String,
    val embeddingError: String,
    val scannedMemories: Int?,
    val scannedEvents: Int?,
    val eligibleMemories: Int?,
    val eligibleEvents: Int?,
    val relevantMemories: Int?,
    val relevantEvents: Int?,
    val recalledMemories: Int?,
    val recalledEvents: Int?,
    val error: String
)

internal data class HerMemoryRunRecallUi(
    val rawRecorded: Boolean,
    val rawMemories: List<HerDiagnosticLinkedMemoryUi>,
    val rawEvents: List<HerDiagnosticLinkedEventUi>,
    val decisionRecorded: Boolean,
    val decisionRecall: Boolean?,
    val effectiveMemories: List<HerDiagnosticLinkedMemoryUi>,
    val effectiveEvents: List<HerDiagnosticLinkedEventUi>,
    val state: HerDiagnosticState,
    val stateLabel: String
)

internal data class HerMemoryRunInjectionUi(
    val budgetRecorded: Boolean,
    val injectionGenerated: Boolean,
    val injectedIntoRequest: Boolean,
    val recalledMemoryCount: Int?,
    val recalledEventCount: Int?,
    val injectedMemoryCount: Int?,
    val injectedEventCount: Int?,
    val trimmedMemoryCount: Int?,
    val trimmedEventCount: Int?,
    val omittedSamples: Int?,
    val omittedHistoryMessages: Int?,
    /** Total real prompt-budget trims (memory/event/sample/history), null when budget not recorded. */
    val budgetTrimmedCount: Int?,
    val injectedMemories: List<HerDiagnosticLinkedMemoryUi>,
    val injectedEvents: List<HerDiagnosticLinkedEventUi>,
    val summary: String
)

internal data class HerMemoryRunModelCallUi(
    val key: String,
    val title: String,
    val model: String,
    val state: HerDiagnosticState,
    val attempted: Boolean,
    val success: Boolean?,
    val responseReceived: Boolean?,
    val responseComplete: Boolean?,
    val durationMs: Long?,
    val firstTokenMs: Long?,
    val error: String,
    val errorLabel: String,
    val degraded: Boolean
)

internal data class HerMemoryRunTraceUi(
    val traceId: String,
    val statusLabel: String,
    val startedAt: Long,
    val finishedAt: Long?,
    val totalDurationMs: Long?,
    val failureStage: String,
    val error: String,
    val access: HerMemoryRunAccessUi,
    val retrieval: HerMemoryRunRetrievalUi,
    val filters: List<HerDiagnosticFilterRowUi>,
    val filtersRecorded: Boolean,
    val recall: HerMemoryRunRecallUi,
    val injection: HerMemoryRunInjectionUi,
    val modelCalls: List<HerMemoryRunModelCallUi>,
    val linkedMemoryIds: List<String>,
    val linkedEventIds: List<String>,
    val pendingProposalCount: Int,
    /** Model context injection can never prove actual model understanding/use. */
    val modelUseClaimed: Boolean = false
)

internal data class HerSleepPhaseUi(
    val phase: String,
    val title: String,
    val state: HerDiagnosticState,
    val statusLabel: String,
    val recorded: Boolean,
    val taskId: String,
    val startedAt: Long?,
    val completedAt: Long?,
    val createdAt: Long,
    val durationMs: Long?,
    val processedCount: Int?,
    val error: String,
    val traceId: String
)

internal data class HerSleepRunUi(
    val sleepId: String,
    val scopeId: String,
    val traceId: String,
    val overallState: HerDiagnosticState,
    val overallLabel: String,
    val phases: List<HerSleepPhaseUi>,
    val pendingProposalIds: List<String>
)

internal fun herRecallFilterReasonLabel(code: String): String = when (code) {
    HER_RECALL_FILTER_SCOPE_MISMATCH -> "Scope 不匹配/未授权（不读取内容，仅计数）"
    HER_RECALL_FILTER_BLANK -> "内容为空"
    HER_RECALL_FILTER_NOT_RETRIEVABLE -> "生命周期不可检索（撤销/替代/过期/归档等）"
    HER_RECALL_FILTER_BELOW_RELEVANCE -> "相关度低于阈值"
    HER_RECALL_FILTER_INHIBITED -> "Scope 内短期召回抑制（较弱重复项）"
    HER_RECALL_FILTER_DUPLICATE_CLAIM -> "同一规范化声明的重复弱项"
    HER_RECALL_FILTER_OVER_LIMIT -> "超过召回上限（记忆 6 / 事件 3）"
    else -> code
}

internal fun herDiagnosticStatusLabel(status: String): String = when (status) {
    "running" -> "执行中"
    "completed" -> "完成"
    "failed" -> "失败"
    "cancelled" -> "取消"
    else -> status.ifBlank { "未知" }
}

internal fun herDiagnosticChannelLabel(trace: HerDebugTrace): String = when {
    trace.accessChannelType == HER_CHANNEL_QQ_PRIVATE || trace.channel == "qq" -> "QQ 私聊"
    trace.accessChannelType == HER_CHANNEL_QQ_GROUP || trace.channel == "group" -> "QQ 群聊"
    trace.channel == "local" || trace.accessChannelType == HER_CHANNEL_LOCAL -> "本地对话"
    else -> trace.channel.ifBlank { "未记录" }
}

internal fun herDiagnosticErrorLabel(error: String): String {
    val lower = error.lowercase(Locale.US)
    return when {
        error.isBlank() -> ""
        "timeout" in lower || "超时" in error || "timed out" in lower -> "超时"
        "cancel" in lower || "取消" in error -> "取消"
        "429" in error || "rate" in lower || "限流" in error -> "限流"
        "json" in lower || "parse" in lower || "格式" in error -> "响应解析失败"
        "network" in lower || "connect" in lower || "socket" in lower || "unreachable" in lower ||
            "网络" in error -> "网络错误"
        "没有返回内容" in error || "empty" in lower -> "空响应"
        else -> "失败"
    }
}

private fun safeSummary(content: String, max: Int = 60): String {
    val normalized = content.trim().replace(Regex("\\s+"), " ")
    if (normalized.isEmpty()) return ""
    return if (normalized.length <= max) normalized else normalized.take(max) + "…"
}

private fun resolveLinkedMemory(
    state: HerState,
    access: HerAccessContext,
    scopeId: String,
    memoryId: String,
    score: Float? = null,
    temporaryRecall: Boolean = false,
    injected: Boolean = false,
    participation: String
): HerDiagnosticLinkedMemoryUi {
    val memory = state.memories.firstOrNull {
        it.id == memoryId && it.scopeId == scopeId && access.canReadScope(it.scopeId)
    }
    if (memory == null) {
        return HerDiagnosticLinkedMemoryUi(
            memoryId = memoryId,
            available = false,
            reason = "记忆已删除、不存在或无权访问",
            score = score,
            temporaryRecall = temporaryRecall,
            injected = injected,
            participation = participation
        )
    }
    return HerDiagnosticLinkedMemoryUi(
        memoryId = memoryId,
        available = true,
        contentSummary = safeSummary(memory.content),
        layerId = memory.layer,
        layerTitle = herMemoryLayerById(memory.layer)?.title ?: memory.layer,
        statusLabel = herMemoryStatusLabel(memory),
        importance = memory.importance,
        confidence = memory.confidence,
        score = score,
        temporaryRecall = temporaryRecall,
        injected = injected,
        participation = participation
    )
}

private fun resolveLinkedEvent(
    state: HerState,
    access: HerAccessContext,
    scopeId: String,
    eventId: String,
    score: Float? = null,
    temporaryRecall: Boolean = false,
    injected: Boolean = false
): HerDiagnosticLinkedEventUi {
    val event = state.events.firstOrNull {
        it.id == eventId && it.scopeId == scopeId && access.canReadScope(it.scopeId)
    }
    if (event == null) {
        return HerDiagnosticLinkedEventUi(
            eventId = eventId,
            available = false,
            reason = "事件已删除、不存在或无权访问",
            score = score,
            temporaryRecall = temporaryRecall,
            injected = injected
        )
    }
    return HerDiagnosticLinkedEventUi(
        eventId = eventId,
        available = true,
        summary = safeSummary(event.summary),
        statusLabel = herEventStatusLabel(event),
        importance = event.importance,
        score = score,
        temporaryRecall = temporaryRecall,
        injected = injected
    )
}

/**
 * Returns null when the trace is outside the authorized Scope. Legacy traces without
 * scopeId are intentionally denied rather than leaking into a Scope.
 */
internal fun buildHerMemoryRunTraceUi(
    trace: HerDebugTrace,
    state: HerState,
    access: HerAccessContext?,
    now: Long = System.currentTimeMillis()
): HerMemoryRunTraceUi? {
    if (access == null) return null
    val scopeId = access.scopeId?.takeIf { it.isNotBlank() } ?: return null
    if (!access.canReadScope(scopeId) || trace.scopeId != scopeId) return null
    if (state.identity.scopes.none { it.id == scopeId }) return null
    val audit = trace.recallAudit
    val embeddingPhase = trace.phases.lastOrNull { it.name == "embedding" }
    val retrievalPhase = trace.phases.lastOrNull { it.name == "retrieval" }
    val decisionPhase = trace.phases.lastOrNull { it.name == "decision_llm" }
    val generationPhase = trace.phases.lastOrNull { it.name == "generation_llm" }
    val accessRecorded = trace.scopeId.isNotBlank() || trace.accessGranted != null
    val accessState = when (trace.accessGranted) {
        true -> HerDiagnosticState.SUCCESS
        false -> HerDiagnosticState.DENIED
        null -> HerDiagnosticState.UNKNOWN
    }
    val accessUi = HerMemoryRunAccessUi(
        recorded = accessRecorded,
        scopeId = trace.scopeId,
        scopeLabel = herMemoryScopeLabel(trace.scopeId, state),
        characterName = state.persona.name.ifBlank { "她" },
        characterInstanceId = trace.characterInstanceId,
        channelType = trace.accessChannelType.ifBlank { trace.channel },
        channelLabel = herDiagnosticChannelLabel(trace),
        bindingStatus = trace.accessBindingStatus,
        accessState = accessState,
        accessLabel = when (trace.accessGranted) {
            true -> "通过（读取/写入 Scope 授权有效）"
            false -> "拒绝：${trace.accessFailureReason.ifBlank { "未授权" }}"
            else -> "未记录（旧版日志）"
        },
        failureReason = trace.accessFailureReason
    )
    val retrievalState = when {
        audit == null -> if (retrievalPhase?.success == true) HerDiagnosticState.UNKNOWN else HerDiagnosticState.UNKNOWN
        !audit.retrievalExecuted && audit.queryBlank -> HerDiagnosticState.SKIPPED
        !audit.retrievalExecuted && !audit.accessValid -> HerDiagnosticState.DENIED
        !audit.retrievalExecuted -> HerDiagnosticState.NOT_EXECUTED
        retrievalPhase?.success == true -> HerDiagnosticState.SUCCESS
        retrievalPhase?.success == false -> HerDiagnosticState.FAILED
        else -> HerDiagnosticState.SUCCESS
    }
    val retrievalLabel = when {
        audit == null -> "未记录结构化检索审计（旧版日志；不视为成功）"
        audit.queryBlank -> "跳过：查询为空"
        !audit.accessValid -> "拒绝：AccessContext 校验失败"
        !audit.retrievalExecuted -> "未执行"
        else -> "已执行检索"
    }
    val retrieval = HerMemoryRunRetrievalUi(
        state = retrievalState,
        stateLabel = retrievalLabel,
        executed = audit?.retrievalExecuted == true,
        durationMs = retrievalPhase?.durationMs,
        vectorUsed = audit?.vectorUsed,
        keywordUsed = audit?.keywordUsed,
        embeddingRequested = embeddingPhase?.detail?.let { it != "未请求" },
        embeddingSuccess = embeddingPhase?.success,
        embeddingDurationMs = embeddingPhase?.durationMs,
        embeddingDetail = embeddingPhase?.detail.orEmpty(),
        embeddingError = embeddingPhase?.error.orEmpty(),
        scannedMemories = audit?.scannedMemories,
        scannedEvents = audit?.scannedEvents,
        eligibleMemories = audit?.eligibleMemories,
        eligibleEvents = audit?.eligibleEvents,
        relevantMemories = audit?.relevantMemories,
        relevantEvents = audit?.relevantEvents,
        recalledMemories = audit?.recalledMemories,
        recalledEvents = audit?.recalledEvents,
        error = retrievalPhase?.error.orEmpty()
    )
    val filters = audit?.filterCounts.orEmpty().entries
        .filter { it.value > 0 }
        .sortedByDescending { it.value }
        .map { HerDiagnosticFilterRowUi(it.key, herRecallFilterReasonLabel(it.key), it.value) }
    val rawMemories = audit?.memoryHits.orEmpty().map {
        resolveLinkedMemory(
            state, access, scopeId, it.memoryId, score = it.score,
            temporaryRecall = true, injected = false, participation = "原始临时召回"
        )
    }
    val rawEvents = audit?.eventHits.orEmpty().map {
        resolveLinkedEvent(
            state, access, scopeId, it.eventId, score = it.score,
            temporaryRecall = true, injected = false
        )
    }
    val decisionRecall = trace.decision?.recall
    val effectiveMemoryIds = trace.recall.memories.map { it.id }.distinct()
    val effectiveEventIds = trace.recall.events.map { it.id }.distinct()
    val injectedBudget = trace.promptBudget
    val injectedMemoryLimit = if (trace.generationRequest != null) injectedBudget?.memoryCount else null
    val injectedEventLimit = if (trace.generationRequest != null) injectedBudget?.eventCount else null
    val effectiveMemories = effectiveMemoryIds.map {
        resolveLinkedMemory(
            state, access, scopeId, it,
            score = audit?.memoryHits?.firstOrNull { hit -> hit.memoryId == it }?.score,
            temporaryRecall = false,
            injected = injectedMemoryLimit != null && it in effectiveMemoryIds.take(injectedMemoryLimit),
            participation = "决策后有效召回"
        )
    }
    val effectiveEvents = effectiveEventIds.map {
        resolveLinkedEvent(
            state, access, scopeId, it,
            score = audit?.eventHits?.firstOrNull { hit -> hit.eventId == it }?.score,
            temporaryRecall = false,
            injected = injectedEventLimit != null && it in effectiveEventIds.take(injectedEventLimit)
        )
    }
    val rawRecorded = audit != null
    val recallState = when {
        !rawRecorded -> HerDiagnosticState.UNKNOWN
        rawMemories.isEmpty() && rawEvents.isEmpty() -> HerDiagnosticState.SKIPPED
        else -> HerDiagnosticState.SUCCESS
    }
    val recall = HerMemoryRunRecallUi(
        rawRecorded = rawRecorded,
        rawMemories = rawMemories,
        rawEvents = rawEvents,
        decisionRecorded = trace.decision != null,
        decisionRecall = decisionRecall,
        effectiveMemories = effectiveMemories,
        effectiveEvents = effectiveEvents,
        state = recallState,
        stateLabel = when {
            !rawRecorded -> "未记录结构化召回（旧版日志；不视为成功）"
            rawMemories.isEmpty() && rawEvents.isEmpty() -> "没有召回有效记忆或事件"
            else -> "结构化召回 ${rawMemories.size} 条记忆 / ${rawEvents.size} 事件"
        }
    )
    val injectionGenerated = injectedBudget != null &&
        (injectedBudget.memoryCount > 0 || injectedBudget.eventCount > 0)
    val injectedIntoRequest = trace.generationRequest != null &&
        ((injectedBudget?.memoryCount ?: 0) > 0 || (injectedBudget?.eventCount ?: 0) > 0)
    val injectedMemories = if (injectedIntoRequest && injectedBudget != null) {
        effectiveMemoryIds.take(injectedBudget.memoryCount).map { id ->
            val base = resolveLinkedMemory(
                state, access, scopeId, id,
                score = audit?.memoryHits?.firstOrNull { it.memoryId == id }?.score,
                temporaryRecall = false, injected = true, participation = "已注入模型请求"
            )
            base
        }
    } else emptyList()
    val injectedEvents = if (injectedIntoRequest && injectedBudget != null) {
        effectiveEventIds.take(injectedBudget.eventCount).map { id ->
            resolveLinkedEvent(
                state, access, scopeId, id,
                score = audit?.eventHits?.firstOrNull { it.eventId == id }?.score,
                temporaryRecall = false, injected = true
            )
        }
    } else emptyList()
    val trimmedMemories = if (injectedBudget != null) {
        max(0, effectiveMemoryIds.size - injectedBudget.memoryCount)
    } else null
    val trimmedEvents = if (injectedBudget != null) {
        max(0, effectiveEventIds.size - injectedBudget.eventCount)
    } else null
    val omittedSamplesCount = injectedBudget?.omittedSamples
    val omittedHistoryCount = injectedBudget?.omittedHistoryMessages
    val budgetTrimmedCount = injectedBudget?.let { budget ->
        (trimmedMemories ?: 0) + (trimmedEvents ?: 0) +
            budget.omittedSamples.coerceAtLeast(0) + budget.omittedHistoryMessages.coerceAtLeast(0)
    }
    val injectionSummary = when {
        !injectionGenerated && trace.generationRequest == null ->
            if (trace.failureStage.isNullOrBlank()) "尚未生成模型请求上下文" else
                "模型请求前阶段失败（失败阶段：${trace.failureStage}）"
        !injectionGenerated -> "未生成记忆上下文：有效召回为空"
        injectedIntoRequest && (budgetTrimmedCount ?: 0) > 0 ->
            "已注入请求上下文；Prompt 预算裁剪：记忆 ${trimmedMemories ?: 0} 条 / 事件 ${trimmedEvents ?: 0} 条" +
                " / 样本 ${omittedSamplesCount ?: 0} 个 / 历史消息 ${omittedHistoryCount ?: 0} 条"
        injectedIntoRequest -> "有效召回内容已进入模型请求上下文（不能证明模型实际使用）"
        else -> "已生成记忆上下文，但未构建/发送模型请求"
    }
    val injection = HerMemoryRunInjectionUi(
        budgetRecorded = injectedBudget != null,
        injectionGenerated = injectionGenerated,
        injectedIntoRequest = injectedIntoRequest,
        recalledMemoryCount = if (effectiveMemoryIds.isNotEmpty() || trace.recall.memories.isNotEmpty()) {
            effectiveMemoryIds.size
        } else if (trace.decision != null) 0 else null,
        recalledEventCount = if (effectiveEventIds.isNotEmpty() || trace.recall.events.isNotEmpty()) {
            effectiveEventIds.size
        } else if (trace.decision != null) 0 else null,
        injectedMemoryCount = injectedBudget?.memoryCount,
        injectedEventCount = injectedBudget?.eventCount,
        trimmedMemoryCount = trimmedMemories,
        trimmedEventCount = trimmedEvents,
        omittedSamples = omittedSamplesCount,
        omittedHistoryMessages = omittedHistoryCount,
        budgetTrimmedCount = budgetTrimmedCount,
        injectedMemories = injectedMemories,
        injectedEvents = injectedEvents,
        summary = injectionSummary
    )
    val totalDuration = trace.finishedAt?.let { (it - trace.startedAt).coerceAtLeast(0) }
    val decisionCall = modelCallUi(
        key = "decision_llm",
        title = "决策模型请求",
        model = trace.decisionModel ?: trace.chatModel,
        phase = decisionPhase,
        attempted = decisionPhase != null,
        success = decisionPhase?.success,
        responseReceived = when {
            decisionPhase == null -> null
            trace.decisionRaw != null -> trace.decisionRaw!!.isNotBlank()
            decisionPhase.success -> true
            else -> false
        },
        responseComplete = if (decisionPhase?.success == true) {
            !trace.decisionFallback
        } else if (decisionPhase != null) false else null,
        error = decisionPhase?.error.orEmpty(),
        degraded = trace.decisionFallback
    )
    val generationCall = modelCallUi(
        key = "generation_llm",
        title = "正式回复生成请求",
        model = trace.chatModel,
        phase = generationPhase,
        attempted = generationPhase != null,
        success = generationPhase?.success,
        responseReceived = when {
            generationPhase == null -> null
            trace.reply.isNotBlank() -> true
            generationPhase.success -> false
            else -> false
        },
        responseComplete = when {
            generationPhase == null -> null
            generationPhase.success && trace.status == "completed" -> true
            else -> false
        },
        error = generationPhase?.error?.ifBlank { trace.error.orEmpty() }.orEmpty(),
        degraded = false
    )
    val linkedMemoryIds = (trace.usedMemoryIds + rawMemories.map { it.memoryId } +
        effectiveMemories.map { it.memoryId } + injectedMemories.map { it.memoryId }).distinct()
    val linkedEventIds = (trace.usedEventIds + rawEvents.map { it.eventId } +
        effectiveEvents.map { it.eventId } + injectedEvents.map { it.eventId }).distinct()
    val pendingProposals = state.memoryProposals.count {
        it.scopeId == scopeId && it.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_PENDING
    }
    return HerMemoryRunTraceUi(
        traceId = trace.traceId,
        statusLabel = herDiagnosticStatusLabel(trace.status),
        startedAt = trace.startedAt,
        finishedAt = trace.finishedAt,
        totalDurationMs = totalDuration,
        failureStage = trace.failureStage.orEmpty(),
        error = trace.error.orEmpty(),
        access = accessUi,
        retrieval = retrieval,
        filters = filters,
        filtersRecorded = audit != null,
        recall = recall,
        injection = injection,
        modelCalls = listOf(decisionCall, generationCall),
        linkedMemoryIds = linkedMemoryIds,
        linkedEventIds = linkedEventIds,
        pendingProposalCount = pendingProposals
    )
}

private fun modelCallUi(
    key: String,
    title: String,
    model: String,
    phase: HerDebugPhase?,
    attempted: Boolean,
    success: Boolean?,
    responseReceived: Boolean?,
    responseComplete: Boolean?,
    error: String,
    degraded: Boolean
): HerMemoryRunModelCallUi {
    val state = when {
        !attempted -> HerDiagnosticState.NOT_EXECUTED
        success == true -> HerDiagnosticState.SUCCESS
        success == false -> if (herDiagnosticErrorLabel(error) == "取消") {
            HerDiagnosticState.DENIED
        } else HerDiagnosticState.FAILED
        else -> HerDiagnosticState.UNKNOWN
    }
    return HerMemoryRunModelCallUi(
        key = key,
        title = title,
        model = model,
        state = state,
        attempted = attempted,
        success = success,
        responseReceived = responseReceived,
        responseComplete = responseComplete,
        durationMs = phase?.durationMs,
        firstTokenMs = phase?.firstTokenMs,
        error = error,
        errorLabel = herDiagnosticErrorLabel(error),
        degraded = degraded
    )
}

private fun sleepStatusLabel(status: String): String = when (status) {
    HER_MEMORY_TASK_STATUS_PENDING -> "待执行"
    HER_MEMORY_TASK_STATUS_RUNNING -> "执行中"
    HER_MEMORY_TASK_STATUS_COMPLETED -> "完成"
    HER_MEMORY_TASK_STATUS_FAILED -> "失败"
    HER_MEMORY_TASK_STATUS_CANCELLED -> "已取消"
    HER_MEMORY_TASK_STATUS_EXPIRED -> "已过期"
    HER_MEMORY_TASK_STATUS_SKIPPED -> "已跳过"
    else -> status.ifBlank { "未知" }
}

private fun sleepDiagnosticState(status: String): HerDiagnosticState = when (status) {
    HER_MEMORY_TASK_STATUS_PENDING -> HerDiagnosticState.NOT_EXECUTED
    HER_MEMORY_TASK_STATUS_RUNNING -> HerDiagnosticState.RUNNING
    HER_MEMORY_TASK_STATUS_COMPLETED -> HerDiagnosticState.SUCCESS
    HER_MEMORY_TASK_STATUS_FAILED -> HerDiagnosticState.FAILED
    HER_MEMORY_TASK_STATUS_CANCELLED -> HerDiagnosticState.DENIED
    HER_MEMORY_TASK_STATUS_EXPIRED -> HerDiagnosticState.FAILED
    HER_MEMORY_TASK_STATUS_SKIPPED -> HerDiagnosticState.SKIPPED
    else -> HerDiagnosticState.UNKNOWN
}

private val HER_SLEEP_PHASE_LABELS: Set<String> =
    HerSleepPhase.entries.mapTo(LinkedHashSet()) { it.label }

/** True only for the seven persisted Sleep stage tasks; EXTRACT/other memory tasks never qualify. */
internal fun isHerSleepBatchTask(task: HerMemoryTask): Boolean =
    task.phase in HER_SLEEP_PHASE_LABELS ||
        (task.taskId.contains(':') && task.taskId.substringAfterLast(':') in HER_SLEEP_PHASE_LABELS)

internal fun buildHerMemorySleepRuns(
    tasks: List<HerMemoryTask>,
    state: HerState,
    access: HerAccessContext?
): List<HerSleepRunUi> {
    val authorizedAccess = access ?: return emptyList()
    val scopeId = authorizedAccess.scopeId?.takeIf { it.isNotBlank() } ?: return emptyList()
    if (!authorizedAccess.canReadScope(scopeId)) return emptyList()
    val authorizedTasks = tasks.filter {
        it.scopeId == scopeId && authorizedAccess.canReadScope(it.scopeId) &&
            isHerSleepBatchTask(it)
    }
    if (authorizedTasks.isEmpty()) return emptyList()
    val pendingProposals = state.memoryProposals.filter {
        it.scopeId == scopeId && authorizedAccess.canReadScope(it.scopeId) &&
            it.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_PENDING
    }.sortedByDescending { it.createdAt }
    val groups = authorizedTasks.groupBy { task ->
        task.sleepId.ifBlank {
            task.taskId.substringBeforeLast(':', missingDelimiterValue = task.taskId)
        }
    }
    return groups.map { (sleepId, group) ->
        val sortedTasks = group.sortedBy { it.createdAt }
        val traceId = sortedTasks.firstNotNullOfOrNull { it.traceId.takeIf { value -> value.isNotBlank() } }
            ?: sleepId
        var blockedByEarlierPhase = false
        val phases = HerSleepPhase.entries.map { phase ->
            val task = group.firstOrNull { it.phase == phase.label } ?: group.firstOrNull {
                it.taskId.substringAfterLast(':') == phase.label
            }
            if (task == null) {
                // A missing record after a failed/running/waiting phase is a phase that
                // never started. A gap after successful phases is a missing record, not
                // proof of successful or merely unexecuted work.
                val missingAfterBlocked = blockedByEarlierPhase
                HerSleepPhaseUi(
                    phase = phase.label,
                    title = herSleepPhaseTitle(phase.label),
                    state = if (missingAfterBlocked) {
                        HerDiagnosticState.NOT_EXECUTED
                    } else {
                        HerDiagnosticState.UNKNOWN
                    },
                    statusLabel = if (missingAfterBlocked) "未执行" else "记录缺失",
                    recorded = false,
                    taskId = "$sleepId:${phase.label}",
                    startedAt = null,
                    completedAt = null,
                    createdAt = 0L,
                    durationMs = null,
                    processedCount = null,
                    error = "",
                    traceId = traceId
                )
            } else {
                val started = task.startedAt
                val completed = task.completedAt
                val state = sleepDiagnosticState(task.status)
                if (state != HerDiagnosticState.SUCCESS && state != HerDiagnosticState.SKIPPED) {
                    blockedByEarlierPhase = true
                }
                HerSleepPhaseUi(
                    phase = phase.label,
                    title = herSleepPhaseTitle(phase.label),
                    state = state,
                    statusLabel = sleepStatusLabel(task.status),
                    recorded = true,
                    taskId = task.taskId,
                    startedAt = started,
                    completedAt = completed,
                    createdAt = task.createdAt,
                    durationMs = if (started != null && completed != null) {
                        (completed - started).coerceAtLeast(0)
                    } else null,
                    processedCount = task.processedCount,
                    error = task.lastError,
                    traceId = task.traceId.ifBlank { traceId }
                )
            }
        }
        val overallState = when {
            phases.any { it.state == HerDiagnosticState.FAILED } -> HerDiagnosticState.FAILED
            phases.any { it.state == HerDiagnosticState.DENIED } -> HerDiagnosticState.DENIED
            phases.any { it.state == HerDiagnosticState.RUNNING } -> HerDiagnosticState.RUNNING
            // Unknown status must never be collapsed into an overall SUCCESS.
            phases.any { it.state == HerDiagnosticState.UNKNOWN } -> HerDiagnosticState.UNKNOWN
            phases.any { !it.recorded || it.state == HerDiagnosticState.NOT_EXECUTED } ->
                HerDiagnosticState.NOT_EXECUTED
            phases.any { it.state == HerDiagnosticState.SKIPPED } -> HerDiagnosticState.SKIPPED
            else -> HerDiagnosticState.SUCCESS
        }
        HerSleepRunUi(
            sleepId = sleepId,
            scopeId = scopeId,
            traceId = traceId,
            overallState = overallState,
            overallLabel = overallState.label,
            phases = phases,
            pendingProposalIds = pendingProposals.map { it.id }
        )
    }.sortedByDescending { it.phases.maxOfOrNull { phase -> phase.createdAt } ?: 0L }
}

internal fun herSleepPhaseTitle(phase: String): String = when (phase) {
    "PLAN" -> "PLAN · 计划"
    "ELIGIBILITY" -> "ELIGIBILITY · 资格筛选"
    "DEDUPE_CONSOLIDATE" -> "DEDUPE_CONSOLIDATE · 去重归纳"
    "RELATE_GRAPH" -> "RELATE_GRAPH · 关系图谱"
    "LIFECYCLE" -> "LIFECYCLE · 生命周期"
    "REINDEX" -> "REINDEX · 重建索引"
    "FINALIZE" -> "FINALIZE · 完成"
    else -> phase
}
