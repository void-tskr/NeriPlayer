package com.dsh.unzip.ui.her

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun HerMemoryDiagnosticsPage(
    controller: PrologueHerController,
    onBack: () -> Unit,
    onOpenMemoryReview: () -> Unit
) {
    val state = controller.state
    val access = state.localOwnerMemoryAccess()
    var traces by remember { mutableStateOf<List<HerDebugTraceMeta>>(emptyList()) }
    var sleepTasks by remember { mutableStateOf<List<HerMemoryTask>>(emptyList()) }
    var selectedTraceId by remember { mutableStateOf<String?>(null) }
    var selectedTraceUi by remember { mutableStateOf<HerMemoryRunTraceUi?>(null) }
    var selectedMemoryId by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var detailLoading by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshKey, state.stateRevision, access?.scopeId) {
        loading = true
        traces = controller.memoryDiagnosticsTraces()
        sleepTasks = controller.memoryDiagnosticsSleepTasks()
        loading = false
        val traceId = selectedTraceId
        if (traceId != null) {
            detailLoading = true
            val trace = controller.memoryDiagnosticsTrace(traceId)
            selectedTraceUi = trace?.let { buildHerMemoryRunTraceUi(it, state, access) }
            detailLoading = false
        }
    }
    LaunchedEffect(selectedTraceId) {
        val traceId = selectedTraceId
        if (traceId == null) {
            selectedTraceUi = null
        } else if (traces.any { it.traceId == traceId }) {
            detailLoading = true
            val trace = controller.memoryDiagnosticsTrace(traceId)
            selectedTraceUi = trace?.let { buildHerMemoryRunTraceUi(it, state, access) }
            detailLoading = false
        } else {
            selectedTraceUi = null
        }
    }
    BackHandler(enabled = selectedMemoryId != null) { selectedMemoryId = null }
    BackHandler(enabled = selectedTraceId != null && selectedMemoryId == null) { selectedTraceId = null }

    if (selectedMemoryId != null) {
        HerMemoryDetailPage(
            controller = controller,
            memoryId = selectedMemoryId!!,
            onBack = { selectedMemoryId = null }
        )
        return
    }
    if (selectedTraceId != null) {
        HerMemoryRunTraceDetailContent(
            ui = selectedTraceUi,
            loading = detailLoading,
            onBack = { selectedTraceId = null },
            onOpenMemory = { id -> selectedMemoryId = id },
            onOpenMemoryReview = onOpenMemoryReview
        )
        return
    }
    val sleepRuns = buildHerMemorySleepRuns(sleepTasks, state, access)
    HerMemoryDiagnosticsOverviewContent(
        state = state,
        access = access,
        traces = traces,
        sleepRuns = sleepRuns,
        loading = loading,
        onRefresh = { refreshKey++ },
        onBack = onBack,
        onOpenTrace = { selectedTraceId = it },
        onOpenMemoryReview = onOpenMemoryReview
    )
}

@Composable
internal fun HerMemoryDiagnosticsOverviewContent(
    state: HerState,
    access: HerAccessContext?,
    traces: List<HerDebugTraceMeta>,
    sleepRuns: List<HerSleepRunUi>,
    loading: Boolean,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onOpenTrace: (String) -> Unit,
    onOpenMemoryReview: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val scopeId = access?.scopeId
    val pendingProposals = if (scopeId == null || access == null) emptyList() else state.memoryProposals.filter {
        it.scopeId == scopeId && access.canReadScope(it.scopeId) &&
            it.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_PENDING
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HerGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("记忆运行诊断", style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "复用现有 Trace / 睡眠任务记录；仅当前授权 Scope 可见",
                            fontSize = 11.5.sp,
                            color = colors.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onRefresh) { Text("刷新") }
                    TextButton(onClick = onBack) { Text("返回") }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (access == null) "当前 Scope 权限不可用：诊断内容已全部隐藏，不执行读取。"
                    else "Scope：${herMemoryScopeLabel(access.scopeId.orEmpty(), state)} · 只展示真实记录；" +
                        "不记录 API Key/密钥，不伪造成功。",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = if (access == null) colors.error else colors.onSurfaceVariant
                )
            }
        }
        if (pendingProposals.isNotEmpty()) {
            item {
                HerGlassCard {
                    Text(
                        "待审核 Proposal：${pendingProposals.size} 条",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "睡眠整理/层级晋升产生的提案在此处只显示真实计数；审核仍在现有记忆治理界面完成。",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = onOpenMemoryReview, modifier = Modifier.fillMaxWidth()) {
                        Text("前往记忆治理审核")
                    }
                }
            }
        }
        item {
            Text("对话运行（Trace）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(
                "按 traceId 关联 AccessContext/Scope → 检索 → 候选过滤 → Recall → Prompt 注入 → 模型请求/响应",
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
        }
        if (loading) {
            item {
                HerGlassCard { Text("正在读取当前 Scope 的真实诊断记录…", fontSize = 12.5.sp, color = colors.onSurfaceVariant) }
            }
        } else if (access == null) {
            item {
                HerGlassCard {
                    Text("无权访问当前 Scope，无法列出诊断记录。", fontSize = 12.5.sp, color = colors.error)
                }
            }
        } else if (traces.isEmpty()) {
            item {
                HerGlassCard {
                    Text(
                        "当前 Scope 还没有运行诊断记录。请先在 设定 → 调试日志 中启用调试并保存，" +
                            "再进行一轮对话；本页面不会用示例数据填充空白。",
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        } else {
            items(traces, key = { it.traceId }) { meta ->
                HerGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(role = Role.Button) { onOpenTrace(meta.traceId) }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Trace ${meta.traceId}",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${formatHerMemoryTime(meta.startedAt) ?: "时间未知"} · ${herDiagnosticStatusLabel(meta.status)}",
                                fontSize = 11.5.sp,
                                color = colors.onSurfaceVariant
                            )
                            Text(
                                "模式 ${meta.mode.ifBlank { "未记录" }} · ${PrologueHerDebugStore.formatBytes(meta.sizeBytes)}",
                                fontSize = 11.sp,
                                color = colors.onSurfaceVariant
                            )
                        }
                        Text("查看", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.primary)
                    }
                }
            }
        }

        item {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
            Spacer(Modifier.height(4.dp))
            Text("睡眠整理阶段（Scope 内真实任务）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(
                "预期链路：PLAN → ELIGIBILITY → DEDUPE_CONSOLIDATE → RELATE_GRAPH → LIFECYCLE → REINDEX → FINALIZE；" +
                    "未记录的阶段不会显示为成功。",
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
        }
        if (sleepRuns.isEmpty()) {
            item {
                HerGlassCard {
                    Text(
                        "当前 Scope 暂无睡眠阶段执行记录（未运行，或尚未保存任务记录）。",
                        fontSize = 12.5.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        } else {
            items(sleepRuns, key = { it.sleepId }) { run ->
                HerSleepRunCard(
                    run = run,
                    scopeLabel = herMemoryScopeLabel(run.scopeId, state),
                    onOpenMemoryReview = onOpenMemoryReview
                )
            }
        }
    }
}

@Composable
private fun HerSleepRunCard(
    run: HerSleepRunUi,
    scopeLabel: String,
    onOpenMemoryReview: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("睡眠批次 ${run.sleepId}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text("Trace ${run.traceId} · Scope $scopeLabel", fontSize = 11.sp, color = colors.onSurfaceVariant)
                Text("批次整体：${run.overallLabel}", fontSize = 11.5.sp, color = if (run.overallState == HerDiagnosticState.FAILED) colors.error else colors.primary)
            }
        }
        Spacer(Modifier.height(6.dp))
        run.phases.forEach { phase ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceVariant.copy(alpha = 0.25f))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(phase.title, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, modifier = Modifier.weight(1f))
                    Text(
                        if (phase.recorded) phase.statusLabel else "未执行/未记录",
                        fontSize = 11.sp,
                        color = when (phase.state) {
                            HerDiagnosticState.SUCCESS -> colors.primary
                            HerDiagnosticState.FAILED -> colors.error
                            else -> colors.onSurfaceVariant
                        }
                    )
                }
                if (phase.recorded) {
                    Text(
                        "taskId ${phase.taskId} · 处理 ${phase.processedCount ?: 0} 条",
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant
                    )
                    val start = phase.startedAt ?: phase.createdAt
                    Text(
                        "开始 ${formatHerMemoryTime(start) ?: "未知"} · 结束 ${formatHerMemoryTime(phase.completedAt) ?: "未结束"}" +
                            (phase.durationMs?.let { " · 耗时 ${it}ms" } ?: ""),
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant
                    )
                    if (phase.error.isNotBlank()) {
                        Text("错误：${phase.error.take(160)}", fontSize = 10.5.sp, color = colors.error)
                    }
                }
            }
        }
        if (run.pendingProposalIds.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("当前 Scope 待审核 Proposal：${run.pendingProposalIds.size} 条", fontSize = 11.sp, color = colors.onSurfaceVariant)
            TextButton(onClick = onOpenMemoryReview) { Text("前往记忆治理审核") }
        }
    }
}

@Composable
internal fun HerMemoryRunTraceDetailContent(
    ui: HerMemoryRunTraceUi?,
    loading: Boolean,
    onBack: () -> Unit,
    onOpenMemory: (String) -> Unit,
    onOpenMemoryReview: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    if (loading) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.Center) {
            Text("正在读取 Trace 记录…", fontSize = 13.sp, color = colors.onSurfaceVariant)
        }
        return
    }
    if (ui == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("诊断记录不存在或当前 Scope 无权访问", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            Text("记录可能已被清理，或不属于当前授权 Scope。", fontSize = 12.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onBack) { Text("返回诊断列表") }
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
        HerGlassCard {
            Text("Trace ${ui.traceId}", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                "结果：${ui.statusLabel} · 失败阶段：${ui.failureStage.ifBlank { "无" }}",
                fontSize = 12.sp,
                color = if (ui.statusLabel == "失败") colors.error else colors.onSurfaceVariant
            )
            if (ui.error.isNotBlank()) {
                Text("错误：${ui.error.take(220)}", fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.error)
            }
            Text(
                "开始 ${formatHerMemoryTime(ui.startedAt) ?: "未知"} · 结束 ${formatHerMemoryTime(ui.finishedAt) ?: "未结束"}" +
                    (ui.totalDurationMs?.let { " · 总耗时 ${it}ms" } ?: ""),
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariant
            )
        }

        HerGlassCard {
            Text("1. AccessContext / Scope", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            DiagRow("授权记录", if (ui.access.recorded) "有" else "未记录")
            DiagRow("授权决定", ui.access.accessLabel)
            DiagRow("Scope", "${ui.access.scopeLabel}（${ui.access.scopeId.ifBlank { "未记录" }}）")
            DiagRow("角色实例", "${ui.access.characterName} · ${ui.access.characterInstanceId.ifBlank { "未记录" }}")
            DiagRow("渠道/绑定", "${ui.access.channelLabel} · ${ui.access.bindingStatus.ifBlank { "未记录" }}")
            if (ui.access.failureReason.isNotBlank()) {
                DiagRow("权限失败原因", ui.access.failureReason)
            }
        }

        HerGlassCard {
            Text("2. 检索（Embedding / Vector / Keyword）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            DiagRow("状态", ui.retrieval.stateLabel)
            DiagRow("执行检索", if (ui.retrieval.executed) "是" else "否/未记录")
            DiagRow("耗时", ui.retrieval.durationMs?.let { "${it}ms" } ?: "未记录")
            DiagRow("Embedding 请求", when (ui.retrieval.embeddingRequested) {
                true -> "已请求（${ui.retrieval.embeddingDetail.ifBlank { "模型未记录" }}）"
                false -> "未请求"
                null -> "未记录"
            })
            DiagRow("Embedding 成功", when (ui.retrieval.embeddingSuccess) {
                true -> "是"
                false -> "否"
                null -> "未记录"
            })
            ui.retrieval.embeddingDurationMs?.let { DiagRow("Embedding 耗时", "${it}ms") }
            if (ui.retrieval.embeddingError.isNotBlank()) DiagRow("Embedding 错误", ui.retrieval.embeddingError.take(160))
            DiagRow("向量检索执行", when (ui.retrieval.vectorUsed) {
                true -> "是"
                false -> "否"
                null -> "未记录"
            })
            DiagRow("关键词检索执行", when (ui.retrieval.keywordUsed) {
                true -> "是"
                false -> "否"
                null -> "未记录"
            })
            DiagRow("扫描候选", "记忆 ${ui.retrieval.scannedMemories ?: "未记录"} · 事件 ${ui.retrieval.scannedEvents ?: "未记录"}")
            DiagRow("通过内容/生命周期", "记忆 ${ui.retrieval.eligibleMemories ?: "未记录"} · 事件 ${ui.retrieval.eligibleEvents ?: "未记录"}")
            DiagRow("达到相关度阈值", "记忆 ${ui.retrieval.relevantMemories ?: "未记录"} · 事件 ${ui.retrieval.relevantEvents ?: "未记录"}")
            if (ui.retrieval.error.isNotBlank()) DiagRow("错误", ui.retrieval.error.take(160))
        }

        HerGlassCard {
            Text("3. 候选过滤（真实计数/原因）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            if (!ui.filtersRecorded) {
                Text("旧版日志未记录结构化候选过滤明细；不把缺失数据解释为 0 或成功。", fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
            } else {
                DiagRow("进入相关度计算", "记忆 ${ui.retrieval.eligibleMemories ?: 0} · 事件 ${ui.retrieval.eligibleEvents ?: 0}")
                DiagRow("相关度通过", "记忆 ${ui.retrieval.relevantMemories ?: 0} · 事件 ${ui.retrieval.relevantEvents ?: 0}")
                if (ui.filters.isEmpty()) {
                    Text("没有被过滤的候选（计数为实际审计结果）。", fontSize = 12.sp, color = colors.onSurfaceVariant)
                } else {
                    ui.filters.forEach { row ->
                        DiagRow(row.label, "${row.count} 条")
                    }
                }
                Text(
                    "过滤计数仅统计当前授权 Scope 内候选；跨 Scope 内容从不进入相关性计算或结果列表。",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant
                )
            }
        }

        HerGlassCard {
            Text("4. Recall（原始召回 vs 决策后有效召回）", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            DiagRow("原始召回记录", if (ui.recall.rawRecorded) ui.recall.stateLabel else "未记录结构化召回（旧版日志）")
            Text("原始临时召回的记忆（${ui.recall.rawMemories.size}）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            if (ui.recall.rawMemories.isEmpty()) {
                Text("无", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                ui.recall.rawMemories.forEach { linked ->
                    HerDiagnosticMemoryLinkedRow(
                        linked = linked,
                        temporaryLabel = "原始临时召回",
                        onOpenMemory = onOpenMemory
                    )
                }
            }
            if (ui.recall.rawEvents.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("原始临时召回的事件（${ui.recall.rawEvents.size}）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                ui.recall.rawEvents.forEach { event ->
                    HerDiagnosticEventLinkedRow(event)
                }
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.30f))
            Spacer(Modifier.height(4.dp))
            DiagRow(
                "决策结果",
                if (!ui.recall.decisionRecorded) "决策未记录"
                else "recall=${ui.recall.decisionRecall ?: "未记录"}"
            )
            Text("决策允许后的有效召回记忆（${ui.recall.effectiveMemories.size}）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            if (ui.recall.effectiveMemories.isEmpty()) {
                Text("无", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                ui.recall.effectiveMemories.forEach { linked ->
                    HerDiagnosticMemoryLinkedRow(
                        linked = linked,
                        temporaryLabel = "决策后有效召回",
                        onOpenMemory = onOpenMemory
                    )
                }
            }
            if (ui.recall.effectiveEvents.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("决策允许后的事件（${ui.recall.effectiveEvents.size}）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                ui.recall.effectiveEvents.forEach { event -> HerDiagnosticEventLinkedRow(event) }
            }
        }

        HerGlassCard {
            Text("5. Prompt 注入与预算裁剪", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            DiagRow("Prompt 预算记录", if (ui.injection.budgetRecorded) "有" else "未记录（请求前失败或旧版日志）")
            DiagRow("有效召回数量", "记忆 ${ui.injection.recalledMemoryCount ?: "未记录"} · 事件 ${ui.injection.recalledEventCount ?: "未记录"}")
            DiagRow("成功生成记忆上下文", if (ui.injection.injectionGenerated) "是" else "否")
            DiagRow("是否注入模型请求", if (ui.injection.injectedIntoRequest) "是" else "否")
            DiagRow("注入数量（预算）", "记忆 ${ui.injection.injectedMemoryCount ?: "未记录"} · 事件 ${ui.injection.injectedEventCount ?: "未记录"}")
            DiagRow("预算裁剪", "记忆 ${ui.injection.trimmedMemoryCount ?: "未记录"} 条 · 事件 ${ui.injection.trimmedEventCount ?: "未记录"} 条")
            ui.injection.omittedSamples?.let { DiagRow("预算裁剪样本数", "$it") }
            ui.injection.omittedHistoryMessages?.let { DiagRow("预算裁剪历史消息数", "$it") }
            DiagRow("预算裁剪总数", "${ui.injection.budgetTrimmedCount ?: "未记录"}")
            Text(ui.injection.summary, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
            if (ui.injection.injectedMemories.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("实际进入请求上下文的记忆（${ui.injection.injectedMemories.size}）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                ui.injection.injectedMemories.forEach { linked ->
                    HerDiagnosticMemoryLinkedRow(
                        linked = linked,
                        temporaryLabel = "已注入模型请求",
                        onOpenMemory = onOpenMemory
                    )
                }
            }
            if (ui.injection.injectedEvents.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("实际进入请求上下文的事件（${ui.injection.injectedEvents.size}）", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                ui.injection.injectedEvents.forEach { event -> HerDiagnosticEventLinkedRow(event) }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "召回成功不等于 Prompt 注入成功；注入也不代表模型实际使用或理解了记忆。本页只记录请求上下文事实。",
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                color = colors.onSurfaceVariant
            )
        }

        HerGlassCard {
            Text("6. 模型请求 / 响应", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            ui.modelCalls.forEach { call ->
                Text(call.title, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                DiagRow("模型", call.model.ifBlank { "未记录" })
                DiagRow("状态", when {
                    !call.attempted -> "未执行"
                    call.success == true -> "成功"
                    call.success == false -> "失败（${call.errorLabel.ifBlank { "未知错误" }}）"
                    else -> "未记录"
                })
                DiagRow("是否发起请求", if (call.attempted) "是（阶段记录存在）" else "否（无阶段记录）")
                DiagRow("是否收到响应", when (call.responseReceived) {
                    true -> "是"
                    false -> "否"
                    null -> "未记录"
                })
                DiagRow("响应是否完成", when (call.responseComplete) {
                    true -> "是"
                    false -> "否"
                    null -> "未记录"
                })
                DiagRow("耗时 / 首 Token", "${call.durationMs?.let { "${it}ms" } ?: "未记录"} / ${call.firstTokenMs?.let { "${it}ms" } ?: "未记录"}")
                if (call.error.isNotBlank()) DiagRow("错误", call.error.take(180))
                if (call.degraded) DiagRow("降级/回退", "是（使用默认决策或解析降级）")
                Spacer(Modifier.height(6.dp))
            }
            Text(
                "说明：以上是真实调用阶段记录；不将模型请求记录当作“模型使用了记忆”的证明，也不显示 Prompt/回复原文与密钥。",
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                color = colors.onSurfaceVariant
            )
        }

        HerGlassCard {
            Text("7. ID 关联与后续操作", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            DiagRow("memoryId", if (ui.linkedMemoryIds.isEmpty()) "无" else ui.linkedMemoryIds.joinToString("、"))
            DiagRow("eventId", if (ui.linkedEventIds.isEmpty()) "无" else ui.linkedEventIds.joinToString("、"))
            DiagRow("traceId", ui.traceId)
            if (ui.linkedMemoryIds.isNotEmpty()) {
                Text("按真实 memoryId 跳转记忆详情（不存在/已删除会显示不可访问）：", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                ui.linkedMemoryIds.forEach { id ->
                    TextButton(onClick = { onOpenMemory(id) }) { Text("查看记忆 ${id.take(24)}") }
                }
            }
            if (ui.pendingProposalCount > 0) {
                Text("当前 Scope 待审核 Proposal：${ui.pendingProposalCount} 条", fontSize = 12.sp, color = colors.onSurface)
                OutlinedButton(onClick = onOpenMemoryReview, modifier = Modifier.fillMaxWidth()) {
                    Text("前往现有记忆审核界面")
                }
            }
        }

        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("返回诊断列表") }
    }
}

@Composable
private fun HerDiagnosticMemoryLinkedRow(
    linked: HerDiagnosticLinkedMemoryUi,
    temporaryLabel: String,
    onOpenMemory: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceVariant.copy(alpha = 0.25f))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            "memoryId ${linked.memoryId} · $temporaryLabel" +
                (linked.score?.let { " · 评分 ${String.format(java.util.Locale.US, "%.3f", it)}" } ?: ""),
            fontSize = 10.5.sp,
            color = colors.onSurfaceVariant
        )
        if (!linked.available) {
            Text(
                "记忆已删除/不存在或当前 Scope 无权访问：${linked.reason.ifBlank { "不可用" }}",
                fontSize = 11.5.sp,
                color = colors.error
            )
        } else {
            Text(
                "[${linked.layerId} · ${linked.layerTitle}] ${linked.contentSummary}",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.onSurface
            )
            Text(
                "状态 ${linked.statusLabel} · 重要度 ${linked.importance ?: "未记录"}/5 · 置信度 " +
                    (linked.confidence?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "未记录") +
                    " · ${linked.participation}",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant
            )
            if (linked.participation == "已注入模型请求" || linked.temporaryRecall) {
                TextButton(onClick = { onOpenMemory(linked.memoryId) }) {
                    Text(
                        if (linked.participation == "已注入模型请求") "查看已注入记忆详情"
                        else "查看真实记忆详情"
                    )
                }
            }
        }
    }
}

@Composable
private fun HerDiagnosticEventLinkedRow(event: HerDiagnosticLinkedEventUi) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceVariant.copy(alpha = 0.25f))
            .padding(8.dp)
    ) {
        Text(
            "eventId ${event.eventId} · 临时召回/事件",
            fontSize = 10.5.sp,
            color = colors.onSurfaceVariant
        )
        if (!event.available) {
            Text(
                "事件已删除/不存在或当前 Scope 无权访问：${event.reason.ifBlank { "不可用" }}",
                fontSize = 11.5.sp,
                color = colors.error
            )
        } else {
            Text(event.summary, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurface)
            Text(
                "状态 ${event.statusLabel} · 重要度 ${event.importance ?: "未记录"}/5",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            label,
            fontSize = 11.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.width(112.dp)
        )
        Text(
            value,
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
            color = colors.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}
