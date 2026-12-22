package com.dsh.unzip.ui.her

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog

private val debugPrettyGson = GsonBuilder()
    .disableHtmlEscaping()
    .setPrettyPrinting()
    .create()

private fun debugJson(value: Any?): String =
    if (value == null) "null" else debugPrettyGson.toJson(value)

private fun debugStatusLabel(status: String): String = when (status) {
    "completed" -> "完成"
    "failed" -> "失败"
    "cancelled" -> "取消"
    "running" -> "进行中"
    else -> status
}

@Composable
internal fun HerDebugPage(controller: PrologueHerController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current = controller.state.settings.debug
    var enabled by remember { mutableStateOf(current.enabled) }
    var mode by remember { mutableStateOf(current.mode) }
    var fixedIds by remember { mutableStateOf(current.fixedSampleIds) }
    var traces by remember { mutableStateOf<List<HerDebugTraceMeta>>(emptyList()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var loadingTrace by remember { mutableStateOf(false) }
    var selectedTrace by remember { mutableStateOf<HerDebugTrace?>(null) }
    var pendingExportTrace by remember { mutableStateOf<HerDebugTrace?>(null) }
    var pendingExportRedact by remember { mutableStateOf(true) }
    var confirmClear by remember { mutableStateOf(false) }
    var traceQuery by remember { mutableStateOf("") }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val trace = pendingExportTrace
        val redact = pendingExportRedact
        pendingExportTrace = null
        if (uri != null && trace != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { output ->
                            output.write(PrologueHerDebugStore.toJson(trace, redact).toByteArray(Charsets.UTF_8))
                        } ?: error("无法写入")
                        true
                    }.getOrDefault(false)
                }
                Toast.makeText(context, if (ok) "已导出单轮日志" else "导出失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(refreshKey, controller.state.stateRevision) {
        traces = controller.debugTracesForCurrentAccess()
        selectedTrace = selectedTrace?.let { current -> controller.debugTraceForCurrentAccess(current.traceId) }
    }
    BackHandler(enabled = selectedTrace != null) { selectedTrace = null }

    if (selectedTrace != null) {
        HerDebugTraceDetail(
            trace = selectedTrace!!,
            onBack = { selectedTrace = null },
            onExport = { trace, redact ->
                pendingExportTrace = trace
                pendingExportRedact = redact
                exportLauncher.launch("trace-${trace.traceId}.json")
            }
        )
        return
    }

    val fixedIdList = fixedIds.split(',', '，', ' ', '\n')
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
    val fixedFound = fixedIdList.mapNotNull { id ->
        controller.state.dialogueSamples.firstOrNull { it.id == id }
    }
    val fixedMissing = fixedIdList.filter { id ->
        controller.state.dialogueSamples.none { it.id == id }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 20.dp,
            vertical = 8.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HerGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("启用调试日志", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "默认关闭；打开并保存后，下一轮聊天开始记录完整链路",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Spacer(Modifier.height(10.dp))
                Text("样本注入测试模式", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HER_DEBUG_MODES.forEach { value ->
                        HerChip(value, mode == value, { mode = value })
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "NORMAL：正常检索；DISABLED：不注入 JSONL 样本；FIXED：按样本 ID 注入。开关关闭时所有模式都不生效。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (mode == HER_DEBUG_MODE_FIXED) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = fixedIds,
                        onValueChange = { fixedIds = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("固定样本 ID（逗号/空格分隔）") },
                        supportingText = { Text("样本 ID 可在「风格样本 → 编辑」里查看") },
                        minLines = 2,
                        maxLines = 4
                    )
                    if (fixedIdList.isNotEmpty()) {
                        Text(
                            "已找到 ${fixedFound.size} 条" +
                                if (fixedMissing.isNotEmpty()) "，未找到 ${fixedMissing.size} 条：${fixedMissing.joinToString(", ")}" else "",
                            fontSize = 11.sp,
                            color = if (fixedMissing.isEmpty()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                        fixedFound.take(3).forEach { sample ->
                            Text(
                                "· ${sample.userText.take(32)}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "日志只写入独立的调试目录，不写进人格记忆、样本或导出资料包。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        controller.saveDebug(
                            HerDebugConfig(
                                enabled = enabled,
                                mode = mode,
                                fixedSampleIds = fixedIds.trim()
                            )
                        )
                        Toast.makeText(context, "调试设置已保存", Toast.LENGTH_SHORT).show()
                    }
                ) { Text("保存调试设置") }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("最近日志", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "最多保留 80 条 / 约 4MB，超限自动清理最旧；点击查看完整链路",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { refreshKey++ }) { Text("刷新") }
                TextButton(onClick = { confirmClear = true }) { Text("清空") }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = traceQuery,
                    onValueChange = { traceQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("按 traceId 查找") }
                )
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    val id = traceQuery.trim()
                    if (id.isNotEmpty()) {
                        scope.launch {
                            val loaded = controller.debugTraceForCurrentAccess(id)
                            if (loaded == null) {
                                Toast.makeText(context, "未找到这个 traceId 或当前 Scope 无权访问", Toast.LENGTH_SHORT).show()
                            } else {
                                selectedTrace = loaded
                            }
                        }
                    }
                }) { Text("查看") }
            }
        }
        if (traces.isEmpty()) {
            item {
                Text(
                    "还没有调试日志。启用并保存后，发送一条消息就会生成一条 traceId 记录。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp)
                )
            }
        } else {
            items(traces, key = { it.traceId }) { meta ->
                DebugTraceRow(meta = meta, onClick = {
                    scope.launch {
                        loadingTrace = true
                        val loaded = controller.debugTraceForCurrentAccess(meta.traceId)
                        loadingTrace = false
                        if (loaded == null) {
                            Toast.makeText(context, "读取日志失败、记录已清理或当前 Scope 无权访问", Toast.LENGTH_SHORT).show()
                        } else {
                            selectedTrace = loaded
                        }
                    }
                })
            }
        }
    }

    if (loadingTrace) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("正在读取…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (confirmClear) {
        CleanAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空调试日志？") },
            text = { Text("只删除调试目录中的单轮日志，不会影响人格、记忆、样本或聊天。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        val result = controller.clearDebugForCurrentAccess()
                        if (result.isFailure) {
                            Toast.makeText(
                                context,
                                "清空调试日志失败：${result.exceptionOrNull()?.message ?: "删除失败"}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        refreshKey++
                    }
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun DebugTraceRow(
    meta: HerDebugTraceMeta,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerLow.copy(alpha = 0.58f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                meta.traceId,
                fontSize = 12.5.sp,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                debugStatusLabel(meta.status),
                fontSize = 11.sp,
                color = when (meta.status) {
                    "failed" -> colors.error
                    "completed" -> colors.primary
                    else -> colors.onSurfaceVariant
                }
            )
        }
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${herShortDate(meta.startedAt)} ${herClock(meta.startedAt)}",
                fontSize = 11.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(
                "${meta.mode} · ${PrologueHerDebugStore.formatBytes(meta.sizeBytes)}",
                fontSize = 11.sp,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HerDebugTraceDetail(
    trace: HerDebugTrace,
    onBack: () -> Unit,
    onExport: (HerDebugTrace, Boolean) -> Unit
) {
    var exportRedact by remember(trace.traceId) { mutableStateOf(true) }
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回日志列表",
                    tint = colors.onSurfaceVariant
                )
            }
            Column(Modifier.weight(1f)) {
                Text("单轮链路", style = MaterialTheme.typography.titleMedium)
                Text(
                    trace.traceId,
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HerGlassCard {
            Text(
                buildString {
                    append("时间：").append(herShortDate(trace.startedAt)).append(" ").append(herClock(trace.startedAt))
                    trace.finishedAt?.let {
                        append(" → ").append(herClock(it))
                    }
                    append("\n模式：").append(trace.mode)
                    append("  状态：").append(debugStatusLabel(trace.status))
                    append("  通道：").append(trace.channel)
                    append("\n提示词版本：").append(trace.promptVersion)
                    append("  对话模型：").append(trace.chatModel)
                    append("\n决策模型：").append(
                        trace.decisionModel?.takeIf { it.isNotBlank() } ?: trace.chatModel
                    )
                    append("\nEmbedding：").append(trace.embeddingModel)
                    if (trace.failureStage != null) append("\n失败阶段：").append(trace.failureStage)
                    if (!trace.error.isNullOrBlank()) append("\n错误：").append(trace.error)
                    append("\n候选样本：").append(trace.sampleCandidates.size)
                    append("  实际注入：").append(trace.injectedSamples.size)
                    append("  注入记忆/事件：").append(trace.recall.memories.size)
                        .append("/").append(trace.recall.events.size)
                    if (trace.decisionFallback) append("\n决策：使用了默认/降级决策")
                    if (!trace.decisionWarnings.isNullOrEmpty()) {
                        append("\n决策 warning：").append(trace.decisionWarnings.orEmpty().joinToString("；"))
                    }
                    if (trace.replyPartial) append("\n回复：仅保留部分内容")
                    if (trace.truncated) append("\n日志：超限字段已截断")
                },
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = colors.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("导出时脱敏", fontSize = 13.sp, color = colors.onSurface)
                    Text(
                        "隐藏用户输入、回复、记忆、样本和上下文原文；保留 traceId、ID、分数、决策、状态与耗时",
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = colors.onSurfaceVariant
                    )
                }
                Switch(checked = exportRedact, onCheckedChange = { exportRedact = it })
            }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { onExport(trace, exportRedact) }) { Text("导出这条日志") }
        }
        DebugSection("用户输入", trace.userInput)
        DebugSection("用户输入时的动态状态", debugJson(trace.dynamicStateBefore))
        DebugSection(
            "样本候选检索结果（按评分排名；实际注入见下一节）",
            debugJson(trace.sampleCandidates)
        )
        DebugSection(
            "实际注入模型的对话样本",
            debugJson(trace.injectedSamples)
        )
        if (trace.fixedSampleRequested.isNotEmpty()) {
            DebugSection(
                "FIXED 模式请求的样本 ID",
                debugJson(
                    mapOf(
                        "requested" to trace.fixedSampleRequested,
                        "missing" to trace.fixedSampleMissing
                    )
                )
            )
        }
        DebugSection("HerDecision 完整结果", debugJson(trace.decision))
        DebugSection("决策原始输出", trace.decisionRaw ?: "（空）")
        DebugSection("决策请求 messages", debugJson(trace.decisionRequest))
        DebugSection(
            "实际注入的记忆与事件（受 decision.recall 控制）",
            debugJson(trace.recall)
        )
        DebugSection(
            "最近上下文（实际注入）",
            debugJson(trace.generationRequest?.context)
        )
        DebugSection(
            "原始生成请求 messages（system + 历史 + 当前消息）",
            debugJson(trace.generationRequest?.messages)
        )
        DebugSection(
            "最终生成请求的结构化字段",
            debugJson(
                trace.generationRequest?.let { request ->
                    mapOf(
                        "promptVersion" to request.promptVersion,
                        "persona" to request.persona,
                        "dynamicState" to request.dynamicState,
                        "memories" to request.memories,
                        "events" to request.events,
                        "samples" to request.samples,
                        "context" to request.context,
                        "decision" to request.decision,
                        "imageCount" to request.imageCount
                    )
                }
            )
        )
        DebugSection("最终生成回复", trace.reply.ifBlank { "（空）" })
        DebugSection(
            "状态变化与提交结果",
            debugJson(
                mapOf(
                    "committed" to trace.stateCommitted,
                    "before" to trace.dynamicStateBefore,
                    "projected" to trace.stateProjected,
                    "afterCommit" to trace.stateAfterCommit,
                    "usedMemoryIds" to trace.usedMemoryIds,
                    "usedEventIds" to trace.usedEventIds,
                    "usedSampleIds" to trace.usedSampleIds
                )
            )
        )
        DebugSection(
            "Embedding / LLM 耗时、降级与异常",
            debugJson(trace.phases)
        )
        Text(
            "说明：候选检索结果与实际注入样本分开展示；日志保存在独立调试目录，导出时默认脱敏。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun DebugSection(title: String, content: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerLow.copy(alpha = 0.58f))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        Spacer(Modifier.height(4.dp))
        Text(
            content,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = colors.onSurface
        )
    }
}
