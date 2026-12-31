package com.dsh.unzip.ui.her

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog

@Composable
internal fun HerMemoryLayerPageReal(
    layerId: String,
    controller: PrologueHerController,
    onBack: () -> Unit
) {
    val state = controller.state
    val access = state.localOwnerMemoryAccess()
    val scopeId = access?.scopeId.orEmpty()
    var reflexEntries by remember { mutableStateOf(controller.reflexEntries) }
    var selectedMemoryId by remember { mutableStateOf<String?>(null) }
    var selectedEventId by remember { mutableStateOf<String?>(null) }
    var selectedRuntime by remember { mutableStateOf<HerMemoryLayerEntryUi?>(null) }

    LaunchedEffect(state.stateRevision, state.messages.size, scopeId, layerId) {
        reflexEntries = controller.memoryReflexSnapshot()
    }

    when {
        selectedMemoryId != null -> {
            HerMemoryDetailPage(
                controller = controller,
                memoryId = selectedMemoryId!!,
                onBack = { selectedMemoryId = null }
            )
        }
        selectedEventId != null -> {
            HerMemoryEventDetailPage(
                controller = controller,
                eventId = selectedEventId!!,
                onBack = { selectedEventId = null }
            )
        }
        else -> {
            val listUi = buildHerMemoryLayerList(state, access, layerId, reflexEntries)
            HerMemoryLayerPageContent(
                ui = listUi,
                onBack = onBack,
                onOpenMemory = { selectedMemoryId = it },
                onOpenEvent = { selectedEventId = it },
                onOpenRuntime = { selectedRuntime = it }
            )
        }
    }
    selectedRuntime?.let { entry ->
        HerMemoryRuntimeDetailDialog(entry = entry, onDismiss = { selectedRuntime = null })
    }
}

@Composable
internal fun HerMemoryLayerPageContent(
    ui: HerMemoryLayerListUi,
    onBack: () -> Unit,
    onOpenMemory: (String) -> Unit,
    onOpenEvent: (String) -> Unit,
    onOpenRuntime: (HerMemoryLayerEntryUi) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            MemoryLayerCard(layer = ui.layer, card = ui.card, onClick = null)
        }
        if (ui.denied) {
            item {
                HerMessageCard(ui.emptyMessage, colors.error)
            }
        } else if (ui.runtimeRule.isNotBlank()) {
            item {
                HerMessageCard("运行时规则：${ui.runtimeRule}", colors.onSurfaceVariant)
            }
        }
        if (!ui.denied && ui.entries.isEmpty()) {
            item {
                HerMessageCard(ui.emptyMessage, colors.onSurfaceVariant)
            }
        }
        val active = ui.entries.filter { it.active }
        val history = ui.entries.filterNot { it.active }
        if (active.isNotEmpty()) {
            item {
                Text(
                    if (ui.layer.id == HER_MEMORY_LAYER_L0) "当前运行时条目" else "当前有效（${active.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface
                )
            }
            items(active, key = { it.key }) { entry ->
                HerMemoryLayerEntryCard(
                    entry = entry,
                    onClick = {
                        when (entry.kind) {
                            HerMemoryLayerEntryKind.MEMORY -> onOpenMemory(entry.id)
                            HerMemoryLayerEntryKind.EVENT -> onOpenEvent(entry.id)
                            HerMemoryLayerEntryKind.REFLEX,
                            HerMemoryLayerEntryKind.CONTEXT -> onOpenRuntime(entry)
                        }
                    }
                )
            }
        }
        if (history.isNotEmpty()) {
            item {
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
                Spacer(Modifier.height(4.dp))
                Text(
                    "历史 / 非活动（${history.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurfaceVariant
                )
            }
            items(history, key = { it.key }) { entry ->
                HerMemoryLayerEntryCard(
                    entry = entry,
                    onClick = {
                        when (entry.kind) {
                            HerMemoryLayerEntryKind.MEMORY -> onOpenMemory(entry.id)
                            HerMemoryLayerEntryKind.EVENT -> onOpenEvent(entry.id)
                            else -> onOpenRuntime(entry)
                        }
                    }
                )
            }
        }
        item {
            Text(
                "逻辑关联：\"${ui.layer.id}\" · ${herMemoryLayerSourceName(ui.layer.id)}",
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text("返回全部记忆")
            }
        }
    }
}

@Composable
internal fun HerMemoryLayerEntryCard(
    entry: HerMemoryLayerEntryUi,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Text(
            entry.content.ifBlank { "（无文本内容）" },
            fontSize = 14.5.sp,
            lineHeight = 21.sp,
            color = colors.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.statusLabel,
                fontSize = 10.5.sp,
                color = if (entry.active) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (entry.active) colors.primary.copy(alpha = 0.12f)
                        else colors.secondaryContainer.copy(alpha = 0.65f)
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "层级 ${entry.layerId}",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text("更新 ${formatHerMemoryTime(entry.updatedAt) ?: "未知"}", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(4.dp))
        Text(entry.metaLabel, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
        if (entry.evidenceSummary.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(entry.evidenceSummary, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.primary)
        }
    }
}

@Composable
private fun HerMessageCard(text: String, color: Color) {
    HerGlassCard {
        Text(text, fontSize = 12.5.sp, lineHeight = 19.sp, color = color)
    }
}

@Composable
private fun HerMemoryRuntimeDetailDialog(
    entry: HerMemoryLayerEntryUi,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    CleanAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (entry.kind == HerMemoryLayerEntryKind.REFLEX) "L0 · 即时反射缓冲" else "L0 · 短期上下文") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.content.ifBlank { "（无文本内容）" }, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurface)
                Text(
                    "性质：运行时会话状态，不是持久化长期记忆；不写入权威 State、导出包或备份。",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = colors.onSurfaceVariant
                )
                entry.metaLabel.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
                }
                Text("创建/记录时间：${formatHerMemoryTime(entry.createdAt) ?: "未知"}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                entry.reflex?.let { reflex ->
                    Text("来源类型：${reflex.sourceType}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    if (reflex.sourceId.isNotBlank()) {
                        Text("来源 ID：${reflex.sourceId}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                    Text("到期时间：${formatHerMemoryTime(reflex.expiresAt) ?: "未知"}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
                entry.context?.let { message ->
                    Text("消息 ID：${message.id}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    Text("角色：${roleLabel(message.role)} · 来源：${message.source.ifBlank { "local" }}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
                Text("状态：${entry.statusLabel}", fontSize = 11.5.sp, color = colors.primary)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
        dismissButton = null,
        icon = null,
        properties = DialogProperties(),
        modifier = Modifier
    )
}

@Composable
internal fun HerMemoryEventDetailPage(
    controller: PrologueHerController,
    eventId: String,
    onBack: () -> Unit
) {
    val state = controller.state
    val access = state.localOwnerMemoryAccess()
    val detail = buildHerEventDetailUi(state, access, eventId)
    val colors = MaterialTheme.colorScheme
    if (detail == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("事件不存在或无权访问", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            Text("该事件可能已被撤销/删除，或不属于当前 Scope。", fontSize = 12.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onBack) { Text("返回") }
        }
        return
    }
    val event = detail.event
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Text(event.summary.ifBlank { "（无摘要）" }, fontSize = 15.5.sp, lineHeight = 23.sp, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "L1 · 经历事件",
                    fontSize = 11.sp,
                    color = colors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(colors.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(detail.statusLabel, fontSize = 11.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text("重要度 ${event.importance} / 5", fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
        }
        HerGlassCard {
            Text("事件信息", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            MemoryMetaRow("创建时间", formatHerMemoryTime(event.createdAt) ?: "未知")
            MemoryMetaRow("更新时间", formatHerMemoryTime(event.updatedAt) ?: "未知")
            event.occurredAt?.let { MemoryMetaRow("发生时间", formatHerMemoryTime(it) ?: "未知") }
            MemoryMetaRow("生命周期", herMemoryLifecycleLabel(event.lifecycle))
            MemoryMetaRow("确认状态", if (event.isEffectivelyConfirmed()) (if (event.userConfirmed) "用户确认" else "自动确认（可靠来源）") else "未确认")
            MemoryMetaRow("来源性质", herMemorySourceNatureLabel(event.sourceNature))
            MemoryMetaRow("来源追溯", herProvenanceLabelsForUi(event.provenanceStatus))
            val sourceCount = herEventSourceMessageCount(event)
            MemoryMetaRow("来源消息", if (sourceCount > 0) "$sourceCount 条" else "未记录")
            MemoryMetaRow("来源渠道", herMemoryChannelLabel(event.sourceChannelId, state))
            MemoryMetaRow("来源会话", herMemoryConversationLabel(event.sourceConversationId))
            MemoryMetaRow("Scope", herMemoryScopeLabel(event.scopeId, state))
            event.proposalId?.takeIf { it.isNotBlank() }?.let { MemoryMetaRow("来源 Proposal", it) }
            MemoryMetaRow("事件修订记录", "${detail.revisions.size} 条")
        }
        if (detail.evidenceMessages.isNotEmpty()) {
            HerGlassCard {
                Text("来源证据（已记录摘录）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(8.dp))
                detail.evidenceMessages.forEach { evidence ->
                    Text(
                        "• ${evidence.excerpt.ifBlank { "（无摘录）" }}",
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = colors.onSurface
                    )
                    Text(
                        "${roleLabel(evidence.role)} · ${herMemoryChannelLabel(evidence.channelId, state)} · " +
                            (formatHerMemoryTime(evidence.occurredAt) ?: "时间未知"),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
        HerGlassCard {
            Text("事件修订历史", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            if (detail.revisions.isEmpty()) {
                Text("暂无事件修订记录", fontSize = 12.sp, color = colors.onSurfaceVariant)
            } else {
                detail.revisions.forEach { revision ->
                    Text(
                        "${herMemoryRevisionLabel(revision.action)} · ${formatHerMemoryTime(revision.createdAt) ?: "时间未知"}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface
                    )
                    if (revision.reason.isNotBlank()) {
                        Text("原因：${revision.reason}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                    Text(
                        revision.summary.take(180),
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("返回经历记忆列表") }
    }
}

private fun herProvenanceLabelsForUi(status: String): String =
    HerProvenanceLabels[status] ?: status.ifBlank { "未知" }

private fun herEventSourceMessageCount(event: HerEvent): Int {
    val ids = LinkedHashSet<String>()
    event.sourceMessageId?.takeIf { it.isNotBlank() }?.let(ids::add)
    ids += event.sourceMessageIds.filter { it.isNotBlank() }
    ids += event.sources.map { it.messageId }.filter { it.isNotBlank() }
    return ids.size
}

/**
 * Pure detail body shared by the controller wrapper and UI tests. All values come
 * from the read-only HerMemoryDetailUi / real State; no demo content is generated.
 */
@Composable
internal fun HerMemoryDetailContent(
    detail: HerMemoryDetailUi,
    state: HerState,
    access: HerAccessContext?,
    relatedTraceIds: List<String>,
    canModify: Boolean,
    canErase: Boolean,
    onEdit: () -> Unit,
    onConfirm: () -> Unit,
    onRevoke: () -> Unit,
    onErase: () -> Unit,
    onBack: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val memory = detail.memory
    val layer = detail.layer
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Text(memory.content.ifBlank { "（无文本内容）" }, fontSize = 15.5.sp, lineHeight = 23.sp, color = colors.onSurface)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "层级 ${memory.layer} · ${layer?.title ?: memory.layer}",
                    fontSize = 11.sp,
                    color = colors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(colors.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    detail.statusLabel,
                    fontSize = 11.sp,
                    color = if (detail.active) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (detail.active) colors.primary.copy(alpha = 0.12f)
                            else colors.secondaryContainer.copy(alpha = 0.65f)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Spacer(Modifier.weight(1f))
                Text("重要度 ${memory.importance} / 5", fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
        }

        HerGlassCard {
            Text("记忆信息", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            MemoryMetaRow("创建时间", formatHerMemoryTime(memory.createdAt) ?: "未知")
            MemoryMetaRow("更新时间", formatHerMemoryTime(memory.updatedAt) ?: "未知")
            memory.occurredAt?.let { MemoryMetaRow("发生时间", formatHerMemoryTime(it) ?: "未知") }
            memory.lastUsedAt?.let { MemoryMetaRow("最近使用", formatHerMemoryTime(it) ?: "未知") }
            memory.extractedAt?.let { MemoryMetaRow("提取时间", formatHerMemoryTime(it) ?: "未知") }
            MemoryMetaRow("记忆类型", herMemoryKindLabel(memory))
            MemoryMetaRow("当前层级", "${memory.layer} · ${layer?.title ?: "未知"}（来源：${herMemoryLayerSourceName(memory.layer)}）")
            MemoryMetaRow("层级来源", memory.layerOrigin.ifBlank { "未记录" })
            MemoryMetaRow("生命周期/治理", "${herMemoryLifecycleLabel(memory.lifecycle)}（${memory.lifecycle}）")
            MemoryMetaRow("确认状态", memory.confirmationSourceLabel())
            MemoryMetaRow("来源性质", herMemorySourceNatureLabel(memory.sourceNature))
            MemoryMetaRow("来源追溯", herMemoryProvenanceLabel(memory))
            val sourceCount = detail.sourceMessageCount
            MemoryMetaRow("来源消息", if (sourceCount > 0) "$sourceCount 条" else "未记录")
            MemoryMetaRow("来源渠道", herMemoryChannelLabel(memory.sourceChannelId, state))
            MemoryMetaRow("来源会话", herMemoryConversationLabel(memory.sourceConversationId))
            MemoryMetaRow("Scope", herMemoryScopeLabel(memory.scopeId, state))
            MemoryMetaRow("Confidence", String.format(Locale.US, "%.2f", memory.confidence))
            MemoryMetaRow("记忆版本", memory.memoryVersion.toString())
            memory.proposalId?.takeIf { it.isNotBlank() }?.let { MemoryMetaRow("来源 Proposal", it) }
            if (memory.mergedFromIds.isNotEmpty()) {
                MemoryMetaRow("合并来源", "${memory.mergedFromIds.size} 条：${memory.mergedFromIds.joinToString("、")}")
            }
            memory.conflictGroupId?.takeIf { it.isNotBlank() }?.let { MemoryMetaRow("冲突组", it) }
            memory.validUntil?.let { MemoryMetaRow("有效期至", formatHerMemoryTime(it) ?: "未知") }
            memory.archivedAt?.let { MemoryMetaRow("归档时间", formatHerMemoryTime(it) ?: "未知") }
            MemoryMetaRow("隐私状态", HER_MEMORY_PRIVACY_NOT_RECORDED)
        }

        if (memory.layer == HER_MEMORY_LAYER_L2 || memory.layer == HER_MEMORY_LAYER_L3 ||
            detail.evidence.proposals.isNotEmpty() || detail.evidence.evidenceMessages.isNotEmpty() ||
            detail.evidence.evidenceMemories.isNotEmpty()
        ) {
            HerMemoryEvidenceTraceCard(detail = detail, state = state)
        }

        HerGlassCard {
            Text("治理与审核状态", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            MemoryMetaRow("当前状态", "${detail.statusLabel} · ${herMemoryLifecycleLabel(memory.lifecycle)}")
            MemoryMetaRow("确认状态", memory.confirmationSourceLabel())
            if (detail.relatedProposals.isEmpty()) {
                Text("暂无与该记忆直接关联的 Proposal 记录", fontSize = 12.sp, color = colors.onSurfaceVariant)
            } else {
                detail.relatedProposals.forEach { proposal ->
                    Text(
                        "Proposal ${proposal.id} · ${herMemoryProposalOperationLabel(proposal.operation)} → ${proposal.layer} · " +
                            herMemoryProposalStatusLabel(proposal.governanceStatus),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface
                    )
                    if (proposal.evidenceSummary.isNotBlank()) {
                        Text("依据：${proposal.evidenceSummary}", fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
                    }
                    if (proposal.rejectionReason.isNotBlank()) {
                        Text("原因：${proposal.rejectionReason}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                    Text(
                        "创建 ${formatHerMemoryTime(proposal.createdAt) ?: "未知"} / 决策 " +
                            (formatHerMemoryTime(proposal.decidedAt) ?: "未决策"),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }

        HerGlassCard {
            Text("修订历史（${detail.revisions.size} 条）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            if (detail.revisions.isEmpty()) {
                Text("暂无修订记录", fontSize = 12.sp, color = colors.onSurfaceVariant)
            } else {
                detail.revisions.forEach { revision ->
                    Text(
                        "${herMemoryRevisionLabel(revision.action)} · ${formatHerMemoryTime(revision.createdAt) ?: "时间未知"} · ${revision.actor}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface
                    )
                    if (revision.reason.isNotBlank()) {
                        Text("原因：${revision.reason}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                    revision.proposalId?.takeIf { it.isNotBlank() }?.let {
                        Text("Proposal：$it", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                    Text(
                        "快照：${revision.content.take(160)} · 重要度 ${revision.importance}/5 · 置信度 " +
                            String.format(Locale.US, "%.2f", revision.confidence),
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
            Text(
                "说明：修订记录按实际保存的动作/快照/原因展示；若旧记录未保存层级变更前后值，界面不会推测生成。",
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                color = colors.onSurfaceVariant
            )
        }

        HerGlassCard {
            Text("关联运行诊断", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            if (relatedTraceIds.isEmpty()) {
                Text("暂无与该记忆真实 ID 关联的运行诊断记录。", fontSize = 12.sp, color = colors.onSurfaceVariant)
            } else {
                Text("存在 ${relatedTraceIds.size} 条关联运行记录（Trace ID）：", fontSize = 12.sp, color = colors.onSurface)
                relatedTraceIds.forEach { id ->
                    Text("• $id", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
                Text(
                    "可在记忆管理的「运行诊断」页面按相同 Trace ID / memoryId 查看检索、召回与注入过程。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.onSurfaceVariant
                )
            }
        }

        if (!canModify) {
            Text(
                "当前记忆已撤销/已被替代/已过期/已归档，或当前 Scope 没有写权限；不能在这里直接编辑或确认。",
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariant
            )
        }
        if (canModify) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Edit, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("编辑")
                }
                Button(onClick = onConfirm, modifier = Modifier.weight(1f)) {
                    Text(
                        when {
                            memory.userConfirmed -> "取消确认"
                            memory.isAutoConfirmedReliable() -> "手动确认"
                            else -> "确认"
                        }
                    )
                }
            }
            OutlinedButton(
                onClick = onRevoke,
                enabled = canModify,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("撤销记忆（保留历史修订）", color = colors.error)
            }
        }
        if (canErase) {
            OutlinedButton(onClick = onErase, modifier = Modifier.fillMaxWidth()) {
                Text("彻底删除（不可恢复）", color = colors.error)
            }
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("返回全部记忆") }
    }
}

@Composable
internal fun HerMemoryEvidenceTraceCard(
    detail: HerMemoryDetailUi,
    state: HerState
) {
    val colors = MaterialTheme.colorScheme
    val evidence = detail.evidence
    HerGlassCard {
        Text(
            if (memoryLayerIsL2OrL3(detail.memory.layer)) "证据追溯（${detail.memory.layer}）" else "来源与证据",
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface
        )
        Spacer(Modifier.height(8.dp))
        if (!evidence.available) {
            Text(evidence.reason.ifBlank { "无权访问该证据" }, fontSize = 12.sp, color = colors.error)
        } else {
            if (evidence.proposals.isEmpty() && evidence.evidenceMemories.isEmpty() &&
                evidence.sourceEvents.isEmpty() && evidence.evidenceMessages.isEmpty() &&
                evidence.supportMessageIds.isEmpty()
            ) {
                Text(
                    "暂无已记录的治理依据或证据来源（不会推测生成证据）。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.onSurfaceVariant
                )
            }
            if (evidence.proposals.isNotEmpty()) {
                Text("治理依据 / Proposal", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                evidence.proposals.forEach { proposal ->
                    Text(
                        "• ${herMemoryProposalOperationLabel(proposal.operation)} → ${proposal.layer} · ${proposal.statusLabel}" +
                            (if (proposal.taskId.isNotBlank()) " · task ${proposal.taskId}" else ""),
                        fontSize = 11.5.sp,
                        color = colors.onSurface
                    )
                    if (proposal.evidenceSummary.isNotBlank()) {
                        Text("  ${proposal.evidenceSummary}", fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
                    }
                    if (proposal.reason.isNotBlank()) {
                        Text("  原因：${proposal.reason}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            Text("支持的经历 / 记忆来源（${evidence.evidenceMemories.size}）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (evidence.evidenceMemories.isEmpty()) {
                Text("暂无已记录的独立经历证据", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                evidence.evidenceMemories.forEach { ref ->
                    Text(
                        "• [${ref.layerId}] ${ref.content.ifBlank { "（无文本）" }}",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurface
                    )
                    Text(
                        "  状态 ${ref.statusLabel} · 重要度 ${ref.importance}/5 · 置信度 " +
                            String.format(Locale.US, "%.2f", ref.confidence) +
                            " · 来源消息 ${ref.sourceMessageCount} 条",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            if (evidence.missingEvidenceMemoryCount > 0) {
                Text(
                    "有 ${evidence.missingEvidenceMemoryCount} 条引用证据在当前 Scope 不可见/已删除（不展示内容）。",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Text("关联经历事件（${evidence.sourceEvents.size}）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (evidence.sourceEvents.isEmpty()) {
                Text("暂无已记录的关联事件", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                evidence.sourceEvents.forEach { event ->
                    Text(
                        "• ${event.summary.ifBlank { "（无摘要）" }} · ${event.statusLabel} · 重要度 ${event.importance}/5",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurface
                    )
                }
            }
            if (evidence.missingEventCount > 0) {
                Text(
                    "有 ${evidence.missingEventCount} 条引用事件在当前 Scope 不可见/已删除。",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Text("来源消息证据（${evidence.evidenceMessages.size}）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (evidence.evidenceMessages.isEmpty()) {
                Text("暂无已记录的来源消息摘录", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                evidence.evidenceMessages.forEach { message ->
                    Text(
                        "• ${message.excerpt.ifBlank { "（无摘录）" }}",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurface
                    )
                    Text(
                        "  ${roleLabel(message.role)} · ${herMemoryChannelLabel(message.channelId, state)} · " +
                            (formatHerMemoryTime(message.occurredAt) ?: "时间未知"),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            if (evidence.supportMessageIds.isNotEmpty()) {
                Text(
                    "已记录来源消息 ID 数量：${evidence.supportMessageIds.size}",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
            }
            Text(
                "以上只展示当前 Scope 内、已记录并可访问的真实关联；不会把无关或跨 Scope 记录当作证据。",
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                color = colors.onSurfaceVariant
            )
        }
    }
}

private fun memoryLayerIsL2OrL3(layer: String): Boolean =
    layer == HER_MEMORY_LAYER_L2 || layer == HER_MEMORY_LAYER_L3
