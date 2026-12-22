package com.dsh.unzip.ui.her

import java.util.Locale

/**
 * Read-only presentation adapter for the four authoritative layers:
 *  - L3/L2/L1 memories are the authoritative HerMemory rows already stored in HerState.
 *  - L1 also includes authoritative HerEvent experience rows.
 *  - L0 is process-local runtime state only (PrologueHerMemoryReflex + real short-term
 *    context messages from HerState); it is never written as an authoritative memory.
 * No second memory store is created here.
 */
internal const val HER_MEMORY_LAYER_STATUS_CONNECTED = "已接入真实数据"
internal const val HER_MEMORY_LAYER_STATUS_RUNTIME = "运行时接入 · 进程内 TTL"
internal const val HER_MEMORY_LAYER_STATUS_DENIED = "不可访问 · Scope 权限拒绝"
internal const val HER_MEMORY_LAYER_EMPTY_L3 = "暂无核心记忆：还没有通过治理确认晋升到 L3 的记忆。"
internal const val HER_MEMORY_LAYER_EMPTY_L2 = "暂无观察记忆：还没有由独立经历归纳保存到 L2 的观察。"
internal const val HER_MEMORY_LAYER_EMPTY_L1 = "暂无经历记忆或事件记录。"
internal const val HER_MEMORY_LAYER_EMPTY_L0 =
    "暂无即时记忆与短期上下文。L0 仅存在于进程内 TTL 缓冲，不会持久化为长期记忆。"
internal const val HER_MEMORY_RUNTIME_CONTEXT_LIMIT = HER_CHAT_CONTEXT_TURNS

internal enum class HerMemoryLayerEntryKind { MEMORY, EVENT, REFLEX, CONTEXT }

internal data class HerMemoryLayerEntryUi(
    val key: String,
    val id: String,
    val layerId: String,
    val kind: HerMemoryLayerEntryKind,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
    val active: Boolean,
    val statusLabel: String,
    val metaLabel: String,
    val memory: HerMemory? = null,
    val event: HerEvent? = null,
    val reflex: HerReflexEntry? = null,
    val context: HerChatMessage? = null,
    val evidenceSummary: String = ""
)

internal data class HerMemoryLayerCardUi(
    val layer: HerMemoryLayerSpec,
    /** Real currently-effective records for L1-L3; real runtime entries for L0. */
    val count: Int,
    val historyCount: Int,
    val totalCount: Int,
    val statusLabel: String,
    val breakdownLabel: String,
    val empty: Boolean,
    val denied: Boolean,
    val runtimeOnly: Boolean,
    val sourceLabel: String
)

internal data class HerMemoryLayerListUi(
    val layer: HerMemoryLayerSpec,
    val card: HerMemoryLayerCardUi,
    val entries: List<HerMemoryLayerEntryUi>,
    val count: Int,
    val historyCount: Int,
    val denied: Boolean,
    val emptyMessage: String,
    val runtimeRule: String = ""
)

/** Resolves the current local owner's private Scope access from the authoritative State. */
internal fun HerState.localOwnerMemoryAccess(): HerAccessContext? {
    val resolved = resolveScopeInState(
        this,
        characterInstanceId,
        HER_CHANNEL_LOCAL,
        HER_LOCAL_EXTERNAL_ID
    ) as? HerScopeResolution.Granted ?: return null
    val access = resolved.access
    if (validateAccessInState(this, access) !is HerAccessValidation.Valid) return null
    return access
}

private fun readableScopeId(state: HerState, access: HerAccessContext?): String? {
    val candidate = access?.scopeId?.takeIf { it.isNotBlank() } ?: return null
    if (!access.canReadScope(candidate)) return null
    if (state.identity.scopes.none { it.id == candidate }) return null
    return candidate
}

internal fun herMemoryLayerSourceName(layerId: String): String = when (layerId) {
    HER_MEMORY_LAYER_L3 -> "State 权威存储（layer=L3）"
    HER_MEMORY_LAYER_L2 -> "State 权威存储（layer=L2）"
    HER_MEMORY_LAYER_L1 -> "State 权威存储（layer=L1 记忆 + HerEvent 事件）"
    HER_MEMORY_LAYER_L0 -> "进程内 Reflex 缓冲 + 当前会话短期上下文"
    else -> "未知层级"
}

internal fun buildHerMemoryLayerCards(
    state: HerState,
    access: HerAccessContext?,
    reflexEntries: List<HerReflexEntry> = emptyList(),
    now: Long = System.currentTimeMillis()
): List<HerMemoryLayerCardUi> = HerMemoryLayers.map { layer ->
    buildHerMemoryLayerList(state, access, layer.id, reflexEntries, now).card
}

internal fun buildHerMemoryLayerList(
    state: HerState,
    access: HerAccessContext?,
    layerId: String,
    reflexEntries: List<HerReflexEntry> = emptyList(),
    now: Long = System.currentTimeMillis()
): HerMemoryLayerListUi {
    val layer = herMemoryLayerById(layerId) ?: HerMemoryLayers.first()
    val scopeId = readableScopeId(state, access)
    if (scopeId == null || access == null) {
        val deniedCard = HerMemoryLayerCardUi(
            layer = layer,
            count = 0,
            historyCount = 0,
            totalCount = 0,
            statusLabel = HER_MEMORY_LAYER_STATUS_DENIED,
            breakdownLabel = "无可用读取权限",
            empty = true,
            denied = true,
            runtimeOnly = layer.id == HER_MEMORY_LAYER_L0,
            sourceLabel = layer.sourceDescription
        )
        return HerMemoryLayerListUi(
            layer = layer,
            card = deniedCard,
            entries = emptyList(),
            count = 0,
            historyCount = 0,
            denied = true,
            emptyMessage = "当前 Scope 权限不足，无法读取这一层的记忆。"
        )
    }
    val entries = ArrayList<HerMemoryLayerEntryUi>()
    var historyCount = 0
    var activeCount = 0
    fun addMemoryEntry(memory: HerMemory) {
        val active = memory.isRetrievableMemory(now)
        val evidence = if (layer.id == HER_MEMORY_LAYER_L2 || layer.id == HER_MEMORY_LAYER_L3) {
            val trace = buildHerMemoryEvidenceTrace(state, access, memory, now)
            if (trace.evidenceMemories.isEmpty() && trace.sourceEvents.isEmpty() && trace.evidenceMessages.isEmpty()) {
                "证据追溯：暂无已记录证据"
            } else {
                "证据追溯：经历 ${trace.evidenceMemories.size} · 事件 ${trace.sourceEvents.size} · 证据 ${trace.evidenceMessages.size}"
            }
        } else ""
        entries += HerMemoryLayerEntryUi(
            key = "memory:${memory.id}",
            id = memory.id,
            layerId = layer.id,
            kind = HerMemoryLayerEntryKind.MEMORY,
            content = memory.content,
            createdAt = memory.createdAt,
            updatedAt = memory.updatedAt,
            active = active,
            statusLabel = herMemoryStatusLabel(memory),
            metaLabel = "${herMemoryKindLabel(memory)} · 重要度 ${memory.importance}/5 · 置信度 " +
                String.format(Locale.US, "%.2f", memory.confidence),
            memory = memory,
            evidenceSummary = evidence
        )
        if (active) activeCount++ else historyCount++
    }
    if (layer.id == HER_MEMORY_LAYER_L1 || layer.id == HER_MEMORY_LAYER_L2 || layer.id == HER_MEMORY_LAYER_L3) {
        val memories = state.memories.filter {
            it.scopeId == scopeId && it.layer == layer.id && access.canReadScope(it.scopeId)
        }.sortedByDescending { it.updatedAt }
        memories.forEach(::addMemoryEntry)
    }
    if (layer.id == HER_MEMORY_LAYER_L1) {
        val events = state.events.filter {
            it.scopeId == scopeId && access.canReadScope(it.scopeId)
        }.sortedByDescending { it.updatedAt }
        for (event in events) {
            val active = event.isRetrievableEvent(now)
            entries += HerMemoryLayerEntryUi(
                key = "event:${event.id}",
                id = event.id,
                layerId = layer.id,
                kind = HerMemoryLayerEntryKind.EVENT,
                content = event.summary,
                createdAt = event.createdAt,
                updatedAt = event.updatedAt,
                active = active,
                statusLabel = herEventStatusLabel(event),
                metaLabel = "事件 · 重要度 ${event.importance}/5 · 来源 ${herProvenanceLabels(event.provenanceStatus)}",
                event = event
            )
            if (active) activeCount++ else historyCount++
        }
    }
    var runtimeRule = ""
    if (layer.id == HER_MEMORY_LAYER_L0) {
        val reflex = reflexEntries.filter { entry ->
            if (entry.scopeId != scopeId || now - entry.at > PrologueHerMemoryReflex.TTL_MS) {
                false
            } else when (entry.sourceType) {
                HER_REFLEX_SOURCE_RECALL -> state.memories.any {
                    it.id == entry.sourceId && it.scopeId == scopeId &&
                        it.isRetrievableMemory(now) &&
                        PrologueHerMemoryReflex.sanitizeForRuntime(it.content) == entry.content
                }
                HER_REFLEX_SOURCE_EVENT_RECALL -> state.events.any {
                    it.id == entry.sourceId && it.scopeId == scopeId &&
                        it.isRetrievableEvent(now) &&
                        PrologueHerMemoryReflex.sanitizeForRuntime(it.summary) == entry.content
                }
                else -> true
            }
        }.sortedByDescending { it.at }
        for (entry in reflex) {
            entries += HerMemoryLayerEntryUi(
                key = "reflex:${entry.id}",
                id = entry.id,
                layerId = layer.id,
                kind = HerMemoryLayerEntryKind.REFLEX,
                content = entry.content,
                createdAt = entry.at,
                updatedAt = entry.at,
                active = true,
                statusLabel = "进程内即时缓冲（TTL）",
                metaLabel = reflexSourceLabel(entry.sourceType) +
                    (if (entry.role.isNotBlank()) " · ${roleLabel(entry.role)}" else "") +
                    " · 到期 ${formatHerMemoryTime(entry.expiresAt) ?: "未记录"}",
                reflex = entry
            )
        }
        val context = state.contextMessages(access).takeLast(HER_MEMORY_RUNTIME_CONTEXT_LIMIT)
            .sortedByDescending { it.createdAt }
        for (message in context) {
            entries += HerMemoryLayerEntryUi(
                key = "context:${message.id}",
                id = message.id,
                layerId = layer.id,
                kind = HerMemoryLayerEntryKind.CONTEXT,
                content = message.content,
                createdAt = message.createdAt,
                updatedAt = message.createdAt,
                active = true,
                statusLabel = "短期上下文（非持久记忆）",
                metaLabel = "${roleLabel(message.role)} · ${message.source.ifBlank { "local" }} · " +
                    herMemoryChannelLabel(message.channelId, state)
            )
        }
        activeCount = entries.size
        historyCount = 0
        runtimeRule = PrologueHerMemoryReflex.RUNTIME_RULE_SUMMARY
    }
    val empty = entries.isEmpty()
    val runtimeOnly = layer.id == HER_MEMORY_LAYER_L0
    val breakdown = when {
        runtimeOnly -> {
            val reflexCount = entries.count { it.kind == HerMemoryLayerEntryKind.REFLEX }
            val contextCount = entries.count { it.kind == HerMemoryLayerEntryKind.CONTEXT }
            "即时缓冲 $reflexCount · 短期上下文 $contextCount"
        }
        else -> "有效 $activeCount · 历史/非活动 $historyCount"
    }
    val card = HerMemoryLayerCardUi(
        layer = layer,
        count = activeCount,
        historyCount = historyCount,
        totalCount = entries.size,
        statusLabel = when {
            runtimeOnly -> HER_MEMORY_LAYER_STATUS_RUNTIME
            empty -> "$HER_MEMORY_LAYER_STATUS_CONNECTED · 当前为空"
            else -> HER_MEMORY_LAYER_STATUS_CONNECTED
        },
        breakdownLabel = breakdown,
        empty = empty,
        denied = false,
        runtimeOnly = runtimeOnly,
        sourceLabel = layer.sourceDescription
    )
    return HerMemoryLayerListUi(
        layer = layer,
        card = card,
        entries = entries,
        count = activeCount,
        historyCount = historyCount,
        denied = false,
        emptyMessage = when (layer.id) {
            HER_MEMORY_LAYER_L3 -> HER_MEMORY_LAYER_EMPTY_L3
            HER_MEMORY_LAYER_L2 -> HER_MEMORY_LAYER_EMPTY_L2
            HER_MEMORY_LAYER_L1 -> HER_MEMORY_LAYER_EMPTY_L1
            else -> HER_MEMORY_LAYER_EMPTY_L0
        },
        runtimeRule = runtimeRule
    )
}

internal fun herEventStatusLabel(event: HerEvent): String = when {
    event.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED || event.revokedAt != null -> "已撤销"
    event.lifecycle == HER_MEMORY_LIFECYCLE_SUPERSEDED || !event.supersededBy.isNullOrBlank() -> "已被替代"
    event.lifecycle == HER_MEMORY_LIFECYCLE_EXPIRED -> "已过期"
    event.lifecycle == HER_MEMORY_LIFECYCLE_ARCHIVED -> "已归档"
    event.lifecycle == HER_MEMORY_LIFECYCLE_CANDIDATE -> "候选"
    event.lifecycle == HER_MEMORY_LIFECYCLE_DISPUTED -> "有争议"
    event.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE -> "有效"
    else -> event.lifecycle.ifBlank { "未知" }
}

internal fun herMemoryLifecycleLabel(lifecycle: String): String = when (lifecycle) {
    HER_MEMORY_LIFECYCLE_CANDIDATE -> "候选"
    HER_MEMORY_LIFECYCLE_ACTIVE -> "有效"
    HER_MEMORY_LIFECYCLE_DISPUTED -> "有争议"
    HER_MEMORY_LIFECYCLE_SUPERSEDED -> "已被替代"
    HER_MEMORY_LIFECYCLE_REVOKED -> "已撤销"
    HER_MEMORY_LIFECYCLE_EXPIRED -> "已过期"
    HER_MEMORY_LIFECYCLE_ARCHIVED -> "已归档"
    else -> lifecycle.ifBlank { "未知" }
}

internal fun herMemorySourceNatureLabel(value: String): String = when (value) {
    HER_MEMORY_SOURCE_USER_STATEMENT -> "用户陈述"
    HER_MEMORY_SOURCE_SOURCE_SUPPORTED -> "有来源支持"
    HER_MEMORY_SOURCE_SYSTEM_OBSERVATION -> "系统观察归纳"
    HER_MEMORY_SOURCE_MODEL_INFERENCE -> "模型推断"
    HER_MEMORY_SOURCE_LEGACY_UNVERIFIED -> "旧数据未验证"
    else -> value.ifBlank { "未知" }
}

internal fun herMemoryProposalStatusLabel(value: String): String = when (value) {
    HER_MEMORY_PROPOSAL_STATUS_PENDING -> "待审核"
    HER_MEMORY_PROPOSAL_STATUS_ACCEPTED -> "已接受"
    HER_MEMORY_PROPOSAL_STATUS_REJECTED -> "已拒绝"
    HER_MEMORY_PROPOSAL_STATUS_CANCELLED -> "已取消"
    else -> value.ifBlank { "未知" }
}

internal fun herMemoryProposalOperationLabel(operation: String): String = when (operation) {
    HER_MEMORY_PROPOSAL_OP_CREATE -> "新建记忆"
    HER_MEMORY_PROPOSAL_OP_UPDATE -> "更新记忆"
    HER_MEMORY_PROPOSAL_OP_MERGE -> "合并记忆"
    HER_MEMORY_PROPOSAL_OP_SUPERSEDE -> "替代记忆"
    HER_MEMORY_PROPOSAL_OP_DISPUTE -> "冲突争议"
    HER_MEMORY_PROPOSAL_OP_EXPIRE -> "过期归档"
    HER_MEMORY_PROPOSAL_OP_ARCHIVE -> "归档"
    HER_MEMORY_PROPOSAL_OP_TIER -> "层级晋升"
    HER_MEMORY_PROPOSAL_OP_ERASE -> "彻底删除"
    HER_MEMORY_PROPOSAL_OP_REVOKE_EVENT -> "撤销事件"
    else -> operation.ifBlank { "提案" }
}

internal fun herMemoryRevisionLabel(action: String): String = when (action) {
    HER_MEMORY_REVISION_ACTION_CREATE -> "创建"
    HER_MEMORY_REVISION_ACTION_UPDATE -> "修订"
    HER_MEMORY_REVISION_ACTION_CONFIRM -> "确认/取消确认"
    HER_MEMORY_REVISION_ACTION_REVOKE -> "撤销"
    HER_MEMORY_REVISION_ACTION_MIGRATION_BASELINE -> "迁移基线"
    HER_MEMORY_REVISION_ACTION_IMPORT_BASELINE -> "导入基线"
    HER_MEMORY_REVISION_ACTION_ACCEPT -> "批准"
    HER_MEMORY_REVISION_ACTION_REJECT -> "拒绝"
    HER_MEMORY_REVISION_ACTION_MERGE -> "合并"
    HER_MEMORY_REVISION_ACTION_DISPUTE -> "争议"
    HER_MEMORY_REVISION_ACTION_SUPERSEDE -> "替代"
    HER_MEMORY_REVISION_ACTION_EXPIRE -> "过期"
    HER_MEMORY_REVISION_ACTION_ARCHIVE -> "归档"
    HER_MEMORY_REVISION_ACTION_TIER -> "层级变更"
    HER_MEMORY_REVISION_ACTION_ERASE -> "彻底删除"
    HER_MEMORY_REVISION_ACTION_PROPOSE -> "提出提案"
    HER_MEMORY_REVISION_ACTION_EVENT_CREATE -> "创建事件"
    HER_MEMORY_REVISION_ACTION_EVENT_UPDATE -> "修订事件"
    HER_MEMORY_REVISION_ACTION_EVENT_REVOKE -> "撤销事件"
    else -> action.ifBlank { "未知动作" }
}

private fun herProvenanceLabels(status: String): String =
    HerProvenanceLabels[status] ?: status.ifBlank { "未知" }

private fun reflexSourceLabel(source: String): String = when (source) {
    HER_REFLEX_SOURCE_RECALL -> "召回即时记忆"
    HER_REFLEX_SOURCE_EVENT_RECALL -> "召回事件经历"
    HER_REFLEX_SOURCE_SYSTEM -> "系统即时规则"
    else -> "短期上下文"
}

internal fun roleLabel(role: String): String = when (role) {
    "user" -> "用户"
    "assistant" -> "她"
    else -> role.ifBlank { "未知角色" }
}

// ---- L2 / L3 evidence trace (strictly same Scope + authorized) ----

internal data class HerMemoryEvidenceProposalUi(
    val id: String,
    val layer: String,
    val operation: String,
    val statusLabel: String,
    val createdAt: Long,
    val decidedAt: Long?,
    val reason: String,
    val evidenceSummary: String,
    val taskId: String
)

internal data class HerMemoryEvidenceMemoryUi(
    val id: String,
    val content: String,
    val layerId: String,
    val statusLabel: String,
    val importance: Int,
    val confidence: Float,
    val sourceMessageCount: Int
)

internal data class HerMemoryEvidenceEventUi(
    val id: String,
    val summary: String,
    val statusLabel: String,
    val importance: Int
)

internal data class HerMemoryEvidenceMessageUi(
    val id: String,
    val sourceId: String,
    val excerpt: String,
    val role: String,
    val channelId: String,
    val conversationId: String,
    val occurredAt: Long,
    val memoryIds: List<String>,
    val eventIds: List<String>
)

internal data class HerMemoryEvidenceTraceUi(
    val memoryId: String,
    val layerId: String,
    val available: Boolean,
    val reason: String,
    val proposals: List<HerMemoryEvidenceProposalUi> = emptyList(),
    val evidenceMemories: List<HerMemoryEvidenceMemoryUi> = emptyList(),
    val sourceEvents: List<HerMemoryEvidenceEventUi> = emptyList(),
    val evidenceMessages: List<HerMemoryEvidenceMessageUi> = emptyList(),
    val supportMessageIds: List<String> = emptyList(),
    val missingEvidenceMemoryCount: Int = 0,
    val missingEventCount: Int = 0
)

internal fun buildHerMemoryEvidenceTrace(
    state: HerState,
    access: HerAccessContext?,
    memory: HerMemory,
    now: Long = System.currentTimeMillis()
): HerMemoryEvidenceTraceUi {
    val scopeId = readableScopeId(state, access)
    if (access == null || scopeId == null || memory.scopeId != scopeId || !access.canReadScope(memory.scopeId)) {
        return HerMemoryEvidenceTraceUi(
            memoryId = memory.id,
            layerId = memory.layer,
            available = false,
            reason = "无权访问该记忆所属 Scope 的证据"
        )
    }
    val sameScope = { candidateScope: String -> candidateScope == scopeId }
    val relatedProposals = state.memoryProposals.filter {
        sameScope(it.scopeId) && (it.id == memory.proposalId || it.targetMemoryId == memory.id)
    }.sortedByDescending { it.createdAt }
    val accepted = relatedProposals.filter {
        it.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_ACCEPTED
    }
    val evidenceMemoryIds = (accepted.flatMap { it.evidenceMemoryIds } + memory.mergedFromIds)
        .filter { it.isNotBlank() && it != memory.id }
        .distinct()
    val evidenceEventIds = accepted.flatMap { it.sourceEventIds }
        .filter { it.isNotBlank() }.distinct()
    val supportMessageIds = (
        accepted.flatMap {
            it.sourceMessageIds + listOfNotNull(it.sourceMessageId) + it.sources.map { ref -> ref.messageId }
        } +
            memory.sourceMessageIds +
            listOfNotNull(memory.sourceMessageId) +
            memory.sources.map { ref -> ref.messageId }
        ).filter { it.isNotBlank() }.distinct()
    val evidenceMemories = ArrayList<HerMemoryEvidenceMemoryUi>()
    var missingMemories = 0
    for (id in evidenceMemoryIds) {
        val found = state.memories.firstOrNull {
            it.id == id && sameScope(it.scopeId) && access.canReadScope(it.scopeId)
        }
        if (found == null) {
            missingMemories++
        } else {
            evidenceMemories += HerMemoryEvidenceMemoryUi(
                id = found.id,
                content = found.content,
                layerId = found.layer,
                statusLabel = herMemoryStatusLabel(found),
                importance = found.importance,
                confidence = found.confidence,
                sourceMessageCount = herMemorySourceMessageCount(found)
            )
        }
    }
    val sourceEvents = ArrayList<HerMemoryEvidenceEventUi>()
    var missingEvents = 0
    for (id in evidenceEventIds) {
        val found = state.events.firstOrNull {
            it.id == id && sameScope(it.scopeId) && access.canReadScope(it.scopeId)
        }
        if (found == null) {
            missingEvents++
        } else {
            sourceEvents += HerMemoryEvidenceEventUi(
                id = found.id,
                summary = found.summary,
                statusLabel = herEventStatusLabel(found),
                importance = found.importance
            )
        }
    }
    val evidenceMessages = state.memoryEvidences.filter {
        sameScope(it.scopeId) && access.canReadScope(it.scopeId) && (
            memory.id in it.memoryIds ||
                it.sourceId in supportMessageIds ||
                evidenceEventIds.any { eventId -> eventId in it.eventIds }
            )
    }.sortedByDescending { it.createdAt }.map {
        HerMemoryEvidenceMessageUi(
            id = it.id,
            sourceId = it.sourceId,
            excerpt = it.excerpt,
            role = it.role,
            channelId = it.channelId,
            conversationId = it.conversationId,
            occurredAt = it.occurredAt,
            memoryIds = it.memoryIds,
            eventIds = it.eventIds
        )
    }
    val hasEvidence = relatedProposals.isNotEmpty() || evidenceMemories.isNotEmpty() ||
        sourceEvents.isNotEmpty() || evidenceMessages.isNotEmpty() || supportMessageIds.isNotEmpty()
    return HerMemoryEvidenceTraceUi(
        memoryId = memory.id,
        layerId = memory.layer,
        available = true,
        reason = if (hasEvidence) "" else "未记录可追溯的证据来源",
        proposals = relatedProposals.map {
            HerMemoryEvidenceProposalUi(
                id = it.id,
                layer = it.layer,
                operation = it.operation,
                statusLabel = herMemoryProposalStatusLabel(it.governanceStatus),
                createdAt = it.createdAt,
                decidedAt = it.decidedAt,
                reason = it.rejectionReason,
                evidenceSummary = it.evidenceSummary,
                taskId = it.taskId.orEmpty()
            )
        },
        evidenceMemories = evidenceMemories,
        sourceEvents = sourceEvents,
        evidenceMessages = evidenceMessages,
        supportMessageIds = supportMessageIds,
        missingEvidenceMemoryCount = missingMemories,
        missingEventCount = missingEvents
    )
}

internal data class HerMemoryDetailUi(
    val memory: HerMemory,
    val layer: HerMemoryLayerSpec?,
    val active: Boolean,
    val statusLabel: String,
    val evidence: HerMemoryEvidenceTraceUi,
    val revisions: List<HerMemoryRevision>,
    val relatedProposals: List<HerMemoryProposal>,
    val sourceMessageCount: Int
)

internal fun buildHerMemoryDetailUi(
    state: HerState,
    access: HerAccessContext?,
    memoryId: String,
    now: Long = System.currentTimeMillis()
): HerMemoryDetailUi? {
    val scopeId = readableScopeId(state, access) ?: return null
    val memory = state.memories.firstOrNull {
        it.id == memoryId && it.scopeId == scopeId && access!!.canReadScope(it.scopeId)
    } ?: return null
    val revisions = state.memoryRevisions.filter {
        it.memoryId == memory.id && it.scopeId == scopeId
    }.sortedByDescending { it.createdAt }
    val proposals = state.memoryProposals.filter {
        it.scopeId == scopeId && (it.id == memory.proposalId || it.targetMemoryId == memory.id)
    }.sortedByDescending { it.createdAt }
    return HerMemoryDetailUi(
        memory = memory,
        layer = herMemoryLayerById(memory.layer),
        active = memory.isRetrievableMemory(now),
        statusLabel = herMemoryStatusLabel(memory),
        evidence = buildHerMemoryEvidenceTrace(state, access, memory, now),
        revisions = revisions,
        relatedProposals = proposals,
        sourceMessageCount = herMemorySourceMessageCount(memory)
    )
}

internal data class HerEventDetailUi(
    val event: HerEvent,
    val active: Boolean,
    val statusLabel: String,
    val revisions: List<HerEventRevision>,
    val evidenceMessages: List<HerMemoryEvidenceMessageUi>
)

internal fun buildHerEventDetailUi(
    state: HerState,
    access: HerAccessContext?,
    eventId: String,
    now: Long = System.currentTimeMillis()
): HerEventDetailUi? {
    val scopeId = readableScopeId(state, access) ?: return null
    val event = state.events.firstOrNull {
        it.id == eventId && it.scopeId == scopeId && access!!.canReadScope(it.scopeId)
    } ?: return null
    val revisions = state.eventRevisions.filter {
        it.eventId == event.id && it.scopeId == scopeId
    }.sortedByDescending { it.createdAt }
    val evidence = state.memoryEvidences.filter {
        it.scopeId == scopeId && access!!.canReadScope(it.scopeId) &&
            (event.id in it.eventIds || it.sourceId in (
                event.sourceMessageIds + listOfNotNull(event.sourceMessageId) + event.sources.map { ref -> ref.messageId }
                ))
    }.sortedByDescending { it.createdAt }.map {
        HerMemoryEvidenceMessageUi(
            id = it.id,
            sourceId = it.sourceId,
            excerpt = it.excerpt,
            role = it.role,
            channelId = it.channelId,
            conversationId = it.conversationId,
            occurredAt = it.occurredAt,
            memoryIds = it.memoryIds,
            eventIds = it.eventIds
        )
    }
    return HerEventDetailUi(
        event = event,
        active = event.isRetrievableEvent(now),
        statusLabel = herEventStatusLabel(event),
        revisions = revisions,
        evidenceMessages = evidence
    )
}
