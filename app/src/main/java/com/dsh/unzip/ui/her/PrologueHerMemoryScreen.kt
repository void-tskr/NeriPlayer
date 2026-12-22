package com.dsh.unzip.ui.her

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface

internal const val HER_MEMORY_FILTER_ALL = "all"
internal const val HER_MEMORY_FILTER_CONFIRMED = "confirmed"
internal const val HER_MEMORY_FILTER_PENDING = "pending"
internal const val HER_MEMORY_LAYER_STATUS = "规划中 · 尚未接入"
internal const val HER_MEMORY_PRIVACY_NOT_RECORDED = "未记录"
internal const val HER_MEMORY_LAYER_ROUTE_PREFIX = "memory-layer:"
internal const val HER_MEMORY_DETAIL_ROUTE_PREFIX = "memory-detail:"

internal data class HerMemoryLayerSpec(
    val id: String,
    val title: String,
    val positioning: String,
    val futureContent: String,
    val tag: String
)

internal val HerMemoryLayers = listOf(
    HerMemoryLayerSpec(
        id = "L3",
        title = "核心记忆",
        positioning = "长期稳定的信息。",
        futureContent = "身份认知、重要关系、长期确定的信息。",
        tag = "长期稳定"
    ),
    HerMemoryLayerSpec(
        id = "L2",
        title = "观察记忆",
        positioning = "从多次经历中总结出的规律。",
        futureContent = "偏好、习惯、行为规律。",
        tag = "规律与认知"
    ),
    HerMemoryLayerSpec(
        id = "L1",
        title = "经历记忆",
        positioning = "具体发生过的事情。",
        futureContent = "重要对话、共同经历、事件记录。",
        tag = "经历与事件"
    ),
    HerMemoryLayerSpec(
        id = "L0",
        title = "即时记忆",
        positioning = "短期上下文和临时状态。",
        futureContent = "当前话题、临时状态、短期信息。",
        tag = "短期上下文"
    )
)

internal fun herMemoryLayerById(id: String): HerMemoryLayerSpec? =
    HerMemoryLayers.firstOrNull { it.id == id }

internal fun herMemoryLayerRoute(layerId: String): String =
    HER_MEMORY_LAYER_ROUTE_PREFIX + layerId

internal fun herMemoryDetailRoute(memoryId: String): String =
    HER_MEMORY_DETAIL_ROUTE_PREFIX + memoryId

internal fun parseHerMemoryLayerRoute(page: String): String? =
    page.takeIf { it.startsWith(HER_MEMORY_LAYER_ROUTE_PREFIX) }
        ?.removePrefix(HER_MEMORY_LAYER_ROUTE_PREFIX)
        ?.takeIf { herMemoryLayerById(it) != null }

internal fun parseHerMemoryDetailRoute(page: String): String? =
    page.takeIf { it.startsWith(HER_MEMORY_DETAIL_ROUTE_PREFIX) }
        ?.removePrefix(HER_MEMORY_DETAIL_ROUTE_PREFIX)
        ?.takeIf { it.isNotBlank() }

internal data class HerMemoryStats(
    val total: Int,
    val confirmed: Int,
    val pending: Int
)

internal fun activeHerMemories(memories: List<HerMemory>): List<HerMemory> =
    memories.filter { it.revokedAt == null && it.supersededBy.isNullOrBlank() }

internal fun herMemoryStats(memories: List<HerMemory>): HerMemoryStats {
    val active = activeHerMemories(memories)
    val confirmed = active.count { it.userConfirmed }
    return HerMemoryStats(
        total = active.size,
        confirmed = confirmed,
        pending = active.size - confirmed
    )
}

internal fun filterHerMemories(
    memories: List<HerMemory>,
    query: String,
    kind: String,
    status: String
): List<HerMemory> = activeHerMemories(memories)
    .filter { kind == HER_MEMORY_FILTER_ALL || it.kind == kind }
    .filter {
        when (status) {
            HER_MEMORY_FILTER_CONFIRMED -> it.userConfirmed
            HER_MEMORY_FILTER_PENDING -> !it.userConfirmed
            else -> true
        }
    }
    .filter { query.isBlank() || it.content.contains(query, ignoreCase = true) }
    .sortedByDescending { it.updatedAt }

internal fun herMemoryStatusLabel(memory: HerMemory): String = when {
    memory.revokedAt != null -> "已撤销"
    !memory.supersededBy.isNullOrBlank() -> "已被替代"
    memory.userConfirmed -> "已确认"
    else -> "待确认"
}

internal fun herMemoryProvenanceLabel(memory: HerMemory): String =
    HerProvenanceLabels[memory.provenanceStatus] ?: memory.provenanceStatus.ifBlank { "未知" }

internal fun herMemoryKindLabel(memory: HerMemory): String =
    HerKindLabels[memory.kind] ?: memory.kind.ifBlank { "未知" }

internal fun herMemorySourceMessageCount(memory: HerMemory): Int {
    val ids = LinkedHashSet<String>()
    memory.sourceMessageId?.takeIf { it.isNotBlank() }?.let(ids::add)
    ids += memory.sourceMessageIds.filter { it.isNotBlank() }
    ids += memory.sources.map { it.messageId }.filter { it.isNotBlank() }
    return ids.size
}

internal fun herMemoryChannelLabel(channelId: String, state: HerState): String {
    if (channelId.isBlank()) return "未记录"
    val channel = state.identity.channels.firstOrNull { it.id == channelId } ?: return "未知渠道"
    return when (channel.channelType) {
        HER_CHANNEL_LOCAL -> "本地对话"
        HER_CHANNEL_QQ_PRIVATE -> "QQ 私聊"
        HER_CHANNEL_QQ_GROUP -> "QQ 群聊"
        else -> channel.channelType.ifBlank { "未知渠道" }
    }
}

internal fun herMemoryScopeLabel(scopeId: String, state: HerState): String {
    if (scopeId.isBlank()) return "未知 Scope"
    val scope = state.identity.scopes.firstOrNull { it.id == scopeId } ?: return "未知 Scope"
    return when (scope.type) {
        HER_SCOPE_TYPE_PRIVATE -> "私人空间"
        HER_SCOPE_TYPE_CHARACTER -> "角色空间"
        HER_SCOPE_TYPE_GROUP -> "群聊空间"
        else -> scope.type.ifBlank { "未知 Scope" }
    }
}

internal fun herMemoryConversationLabel(conversationId: String): String =
    conversationId.ifBlank { HER_MEMORY_PRIVACY_NOT_RECORDED }

internal fun formatHerMemoryTime(epochMillis: Long?): String? {
    if (epochMillis == null || epochMillis <= 0L) return null
    return Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", Locale.CHINA))
}

@Composable
internal fun HerMemoryTab(
    controller: PrologueHerController,
    queryState: MutableState<String>,
    kindState: MutableState<String>,
    statusState: MutableState<String>,
    onOpenLayer: (String) -> Unit,
    onOpenMemory: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val query = queryState.value
    val kind = kindState.value
    val status = statusState.value
    val onQueryChange: (String) -> Unit = { queryState.value = it }
    val onKindChange: (String) -> Unit = { kindState.value = it }
    val onStatusChange: (String) -> Unit = { statusState.value = it }
    val state = controller.state
    val busy = controller.busyLabel != null || controller.streaming
    val stats = herMemoryStats(state.memories)
    val filtered = filterHerMemories(state.memories, query, kind, status)
    val localScopeId = state.identity.scopes.firstOrNull {
        it.type == HER_SCOPE_TYPE_PRIVATE &&
            it.ownerUserId == state.identity.ownerUserId &&
            it.characterInstanceId == state.characterInstanceId
    }?.id
    val pendingProposals = state.memoryProposals.filter {
        it.scopeId == localScopeId && it.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_PENDING
    }.sortedByDescending { it.createdAt }
    val recentDecisions = state.memoryProposals.filter {
        it.scopeId == localScopeId && it.governanceStatus != HER_MEMORY_PROPOSAL_STATUS_PENDING
    }.sortedByDescending { it.decidedAt ?: it.createdAt }.take(3)
    val hasActiveMemories = stats.total > 0
    val hasFilters = query.isNotBlank() ||
        kind != HER_MEMORY_FILTER_ALL ||
        status != HER_MEMORY_FILTER_ALL
    var addDialog by remember { mutableStateOf(false) }
    val clearFilters = {
        onQueryChange("")
        onKindChange(HER_MEMORY_FILTER_ALL)
        onStatusChange(HER_MEMORY_FILTER_ALL)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("记忆库", style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
                    Text(
                        "她记得的事",
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariant
                    )
                }
                TextButton(onClick = { controller.extractMemories() }, enabled = !busy) {
                    Text("整理记忆")
                }
                IconButton(onClick = { addDialog = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = "添加记忆", tint = colors.onSurfaceVariant)
                }
            }
        }
        item {
            HerGlassCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    MemoryStatItem(
                        value = stats.total,
                        label = "记忆总数",
                        valueColor = colors.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    MemoryStatItem(
                        value = stats.confirmed,
                        label = "已确认",
                        valueColor = colors.primary,
                        modifier = Modifier.weight(1f)
                    )
                    MemoryStatItem(
                        value = stats.pending,
                        label = "待确认",
                        valueColor = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        if (pendingProposals.isNotEmpty() || recentDecisions.isNotEmpty()) {
            item {
                HerMemoryProposalReviewSection(
                    pending = pendingProposals,
                    recent = recentDecisions,
                    state = state,
                    busy = busy,
                    onDecide = { id, accept -> controller.decideMemoryProposal(id, accept) }
                )
            }
        }
        item {
            Column {
                Text("记忆结构", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(2.dp))
                Text(
                    "四层记忆 · 未来目标结构",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariant
                )
            }
        }
        items(HerMemoryLayers, key = { "layer-${it.id}" }) { layer ->
            MemoryLayerCard(
                layer = layer,
                onClick = { onOpenLayer(layer.id) }
            )
        }
        item {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("全部记忆", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.weight(1f))
                Text(
                    "共 ${stats.total} 条",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariant
                )
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索记忆内容", fontSize = 13.sp) },
                leadingIcon = {
                    Icon(Icons.Outlined.Search, contentDescription = null, tint = colors.onSurfaceVariant)
                },
                singleLine = true,
                shape = RoundedCornerShape(18.dp)
            )
        }
        item {
            MemoryFilterRow(label = "类型") {
                HerChip("全部", kind == HER_MEMORY_FILTER_ALL, { onKindChange(HER_MEMORY_FILTER_ALL) })
                HerKindLabels.forEach { (key, label) ->
                    HerChip(label, kind == key, { onKindChange(key) })
                }
            }
        }
        item {
            MemoryFilterRow(label = "状态") {
                HerChip("全部", status == HER_MEMORY_FILTER_ALL, { onStatusChange(HER_MEMORY_FILTER_ALL) })
                HerChip("已确认", status == HER_MEMORY_FILTER_CONFIRMED, {
                    onStatusChange(HER_MEMORY_FILTER_CONFIRMED)
                })
                HerChip("待确认", status == HER_MEMORY_FILTER_PENDING, {
                    onStatusChange(HER_MEMORY_FILTER_PENDING)
                })
            }
        }
        if (filtered.isEmpty()) {
            item {
                HerGlassCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            if (!hasActiveMemories) "她还没记住什么" else "没有找到匹配的记忆",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (!hasActiveMemories) "聊几句，或者点“整理记忆”" else "换个关键词或筛选条件",
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant
                        )
                        if (hasActiveMemories && hasFilters) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = clearFilters) { Text("清除筛选") }
                        }
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { memory ->
                MemoryItemCard(memory = memory, onClick = { onOpenMemory(memory.id) })
            }
        }
    }

    if (addDialog) {
        HerMemoryDialog(
            memory = HerMemory(),
            isNew = true,
            onDismiss = { addDialog = false },
            onSave = { content, kindValue, importance, confirmed ->
                addDialog = false
                controller.addMemory(content.trim(), kindValue, importance, confirmed)
            },
            onDelete = {}
        )
    }
}

@Composable
private fun MemoryStatItem(
    value: Int,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value.toString(),
            fontSize = 26.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor
        )
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun MemoryFilterRow(
    label: String,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.width(34.dp)
        )
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            content()
        }
    }
}

@Composable
internal fun MemoryLayerCard(
    layer: HerMemoryLayerSpec,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val accent = memoryLayerAccent(layer.id)
    val interactionModifier = if (onClick != null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        shape = RoundedCornerShape(20.dp),
        fallbackColor = colors.surfaceContainerLow.copy(alpha = 0.88f),
        tintColor = colors.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).then(interactionModifier)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(accent.copy(alpha = 0.08f))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    layer.id,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    layer.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    layer.tag,
                    fontSize = 10.5.sp,
                    color = accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                layer.positioning,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.onSurface
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "未来内容：${layer.futureContent}",
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    HER_MEMORY_LAYER_STATUS,
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
                if (onClick != null) {
                    Spacer(Modifier.weight(1f))
                    Text("查看", fontSize = 11.5.sp, color = accent)
                }
            }
        }
    }
}

@Composable
private fun memoryLayerAccent(layerId: String): Color {
    val colors = MaterialTheme.colorScheme
    return when (layerId) {
        "L3" -> colors.primary
        "L2" -> colors.tertiary
        "L1" -> colors.secondary
        else -> colors.onSurfaceVariant
    }
}

@Composable
private fun MemoryItemCard(memory: HerMemory, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Text(
            memory.content,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                herMemoryKindLabel(memory),
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(colors.secondaryContainer.copy(alpha = 0.65f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                herMemoryStatusLabel(memory),
                fontSize = 10.5.sp,
                color = if (memory.userConfirmed) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (memory.userConfirmed) colors.primary.copy(alpha = 0.12f)
                        else colors.secondaryContainer.copy(alpha = 0.65f)
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "最近更新：${herShortDate(memory.updatedAt)}",
            fontSize = 10.5.sp,
            color = colors.onSurfaceVariant
        )
    }
}

@Composable
internal fun HerMemoryLayerPage(
    layerId: String,
    controller: PrologueHerController,
    onBack: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val layer = herMemoryLayerById(layerId)
    if (layer == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("未知记忆层级", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onBack) { Text("返回全部记忆") }
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        MemoryLayerCard(layer = layer, onClick = null)
        HerGlassCard {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "${layer.id} · ${layer.title}",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "这一层尚未接入实际记忆。",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "当前只展示四层记忆的规划结构，不会用事实、偏好等其他类型填充这一层。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    HER_MEMORY_LAYER_STATUS,
                    fontSize = 11.5.sp,
                    color = colors.primary
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(onClick = onBack) { Text("返回全部记忆") }
            }
        }
    }
}

@Composable
internal fun HerMemoryDetailPage(
    controller: PrologueHerController,
    memoryId: String,
    onBack: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val state = controller.state
    val memory = state.memories.firstOrNull { it.id == memoryId }
    var editing by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf(false) }
    var eraseConfirm by remember { mutableStateOf(false) }

    if (memory == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("记忆不存在", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            Text("这条记忆可能已被移除或尚未同步。", fontSize = 12.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onBack) { Text("返回全部记忆") }
        }
        return
    }

    val canModify = memory.revokedAt == null && memory.supersededBy.isNullOrBlank()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Text(
                memory.content,
                fontSize = 15.5.sp,
                lineHeight = 23.sp,
                color = colors.onSurface
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    herMemoryKindLabel(memory),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(colors.secondaryContainer.copy(alpha = 0.65f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    herMemoryStatusLabel(memory),
                    fontSize = 11.sp,
                    color = if (memory.userConfirmed) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (memory.userConfirmed) colors.primary.copy(alpha = 0.12f)
                            else colors.secondaryContainer.copy(alpha = 0.65f)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "重要度 ${memory.importance} / 5",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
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
            MemoryMetaRow("来源追溯", herMemoryProvenanceLabel(memory))
            val sourceCount = herMemorySourceMessageCount(memory)
            MemoryMetaRow("来源消息", if (sourceCount > 0) "$sourceCount 条" else "未记录")
            MemoryMetaRow("来源渠道", herMemoryChannelLabel(memory.sourceChannelId, state))
            MemoryMetaRow("来源会话", herMemoryConversationLabel(memory.sourceConversationId))
            MemoryMetaRow("Scope", herMemoryScopeLabel(memory.scopeId, state))
            MemoryMetaRow("隐私状态", HER_MEMORY_PRIVACY_NOT_RECORDED)
            MemoryMetaRow("Confidence", String.format(Locale.US, "%.2f", memory.confidence))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { editing = true },
                enabled = canModify,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("编辑")
            }
            Button(
                onClick = { controller.confirmMemory(memory.id, !memory.userConfirmed) },
                enabled = canModify,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (memory.userConfirmed) "取消确认" else "确认")
            }
        }
        OutlinedButton(
            onClick = { deleteConfirm = true },
            enabled = canModify,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("撤销记忆（保留历史修订）", color = colors.error)
        }
        OutlinedButton(
            onClick = { eraseConfirm = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("彻底删除（不可恢复）", color = colors.error)
        }
    }

    if (editing) {
        HerMemoryDialog(
            memory = memory,
            isNew = false,
            onDismiss = { editing = false },
            onSave = { content, kindValue, importance, confirmed ->
                editing = false
                controller.updateMemory(memory.id, content.trim(), kindValue, importance, confirmed)
            },
            onDelete = {
                editing = false
                deleteConfirm = true
            }
        )
    }

    if (deleteConfirm) {
        CleanAlertDialog(
            onDismissRequest = { deleteConfirm = false },
            title = { Text("撤销记忆？") },
            text = {
                Text(
                    "撤销后，她不会再在对话中主动引用这条记忆；历史修订仍会保留，可在需要时审计。若要把原文、派生记录、向量、图谱和备份一并清除，请使用“彻底删除”。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = colors.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirm = false
                        controller.deleteMemory(memory.id)
                        onBack()
                    }
                ) { Text("撤销", color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirm = false }) { Text("取消") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }

    if (eraseConfirm) {
        CleanAlertDialog(
            onDismissRequest = { eraseConfirm = false },
            title = { Text("彻底删除这条记忆？") },
            text = {
                Text(
                    "此操作不可恢复：将删除这条记忆本身、相关修订与提案、来源证据、派生事件/日记/自述、向量、关联图谱，并重写备份文件，确保恢复时不会复活。其他 Scope 的合法数据不受影响。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = colors.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        eraseConfirm = false
                        controller.eraseMemoryPermanently(memory.id)
                        onBack()
                    }
                ) { Text("彻底删除", color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { eraseConfirm = false }) { Text("取消") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun HerMemoryProposalReviewSection(
    pending: List<HerMemoryProposal>,
    recent: List<HerMemoryProposal>,
    state: HerState,
    busy: Boolean,
    onDecide: (String, Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("提案审核", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Text(
                "睡眠整理与记忆合并产生的提案需要通过治理审核后才会生效；模型不能直接改写 L2/L3 记忆。",
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
            if (pending.isEmpty()) {
                Text("暂无待审核提案", fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
            pending.forEach { proposal ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceVariant.copy(alpha = 0.35f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            herMemoryProposalOperationLabel(proposal.operation),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.5.sp,
                            color = colors.onSurface
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${proposal.layer} · ${herMemoryProposalStatusLabel(proposal.governanceStatus)}",
                            fontSize = 11.sp,
                            color = colors.primary
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            herMemoryScopeLabel(proposal.scopeId, state),
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Text(
                        proposal.content.ifBlank { proposal.evidenceSummary }.take(180),
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "来源证据：${(proposal.sourceMessageIds + listOfNotNull(proposal.sourceMessageId)).distinct().size} 条消息" +
                            (if (proposal.evidenceSummary.isNotBlank()) " · ${proposal.evidenceSummary}" else ""),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        "关联目标：${proposal.targetMemoryId?.take(12) ?: "无（新建）"} · 冲突对象：" +
                            (proposal.conflictWithIds.take(3).joinToString(", ") { it.take(12) }.ifBlank { "无" }) +
                            " · 证据记忆：${proposal.evidenceMemoryIds.size}",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        "当前状态：${herMemoryProposalStatusLabel(proposal.governanceStatus)}" +
                            (proposal.expiresAt?.let { " · 截止 ${formatHerMemoryTime(it) ?: "未知"}" } ?: ""),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onDecide(proposal.id, true) },
                            enabled = !busy
                        ) { Text("接受") }
                        OutlinedButton(
                            onClick = { onDecide(proposal.id, false) },
                            enabled = !busy
                        ) { Text("拒绝") }
                    }
                }
            }
            if (recent.isNotEmpty()) {
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.30f))
                Text("最近决策", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                recent.forEach { proposal ->
                    Text(
                        "${herMemoryProposalOperationLabel(proposal.operation)} · " +
                            "${herMemoryProposalStatusLabel(proposal.governanceStatus)} · " +
                            herMemoryScopeLabel(proposal.scopeId, state) +
                            (proposal.rejectionReason.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                        fontSize = 11.sp,
                        color = if (proposal.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_REJECTED) {
                            colors.error
                        } else colors.onSurfaceVariant
                    )
                }
            }
        }
    }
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
    else -> operation.ifBlank { "提案" }
}

internal fun herMemoryProposalStatusLabel(status: String): String = when (status) {
    HER_MEMORY_PROPOSAL_STATUS_PENDING -> "待审核"
    HER_MEMORY_PROPOSAL_STATUS_ACCEPTED -> "已接受"
    HER_MEMORY_PROPOSAL_STATUS_REJECTED -> "已拒绝"
    HER_MEMORY_PROPOSAL_STATUS_CANCELLED -> "已取消"
    else -> status.ifBlank { "未知" }
}

@Composable
private fun MemoryMetaRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.width(76.dp)
        )
        Text(
            value,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            color = colors.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HerMemoryDialog(
    memory: HerMemory,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, Int, Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var content by remember(memory.id) { mutableStateOf(memory.content) }
    var kind by remember(memory.id) { mutableStateOf(memory.kind) }
    var importance by remember(memory.id) { mutableIntStateOf(memory.importance) }
    var confirmed by remember(memory.id) {
        mutableStateOf(if (isNew) true else memory.userConfirmed)
    }
    CleanAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "添加记忆" else "编辑记忆") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("她记得什么") },
                    minLines = 2,
                    maxLines = 5
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HerKindLabels.forEach { (key, label) ->
                        HerChip(label, kind == key, { kind = key })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("重要度", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    for (i in 1..5) {
                        val active = i <= importance
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable { importance = i },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (active) colors.primary else colors.outlineVariant.copy(alpha = 0.6f))
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("我确认这是真的", fontSize = 13.sp, color = colors.onSurface)
                        Text(
                            "只有确认过的记忆，主动消息才会引用",
                            fontSize = 10.5.sp,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Switch(checked = confirmed, onCheckedChange = { confirmed = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(content, kind, importance, confirmed) },
                enabled = content.isNotBlank()
            ) { Text("保存") }
        },
        neutralButton = if (!isNew) {
            {
                TextButton(onClick = onDelete) { Text("撤销记忆", color = colors.error) }
            }
        } else null,
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        icon = null,
        properties = DialogProperties(),
        modifier = Modifier
    )
}
