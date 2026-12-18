package com.dsh.unzip.ui.her

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog

@Composable
internal fun HerSubpage(
    page: String,
    controller: PrologueHerController,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit
) {
    val title = when (page) {
        "ai" -> "AI 连接"
        "persona" -> "人格"
        "examples" -> "风格样本"
        "qq" -> "QQ 机器人"
        "active" -> "主动提醒"
        "data" -> "数据"
        "debug" -> "调试日志"
        "diary" -> "日记归档"
        else -> "设定"
    }
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        HerErrorBanner(controller)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (page) {
                "ai" -> HerAiPage(controller)
                "persona" -> HerPersonaPage(controller)
                "examples" -> HerExamplesPage(controller)
                "qq" -> HerQqPage(controller)
                "active" -> HerActivePage(controller)
                "data" -> HerDataPage(controller, onExport, onImport)
                "debug" -> HerDebugPage(controller)
                "diary" -> HerDiaryArchivePage(controller)
            }
        }
    }
}

@Composable
private fun HerAiPage(controller: PrologueHerController) {
    val context = LocalContext.current
    val initial = controller.state.settings.cloud
    var enabled by rememberSaveable { mutableStateOf(initial.enabled) }
    var baseUrl by rememberSaveable { mutableStateOf(initial.baseUrl) }
    var model by rememberSaveable { mutableStateOf(initial.model) }
    var decisionModel by rememberSaveable { mutableStateOf(initial.decisionModel) }
    var embeddingEnabled by rememberSaveable { mutableStateOf(initial.embeddingEnabled) }
    var embeddingModel by rememberSaveable { mutableStateOf(initial.embeddingModel) }
    var apiKey by rememberSaveable { mutableStateOf("") }
    val keySaved = remember { controller.apiKeySaved() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用 AI", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "关闭时她不会发请求，本地设置保留",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Base URL") },
                placeholder = { Text("https://api.siliconflow.cn/v1") },
                supportingText = { Text("OpenAI 兼容地址，通常以 /v1 结尾；本机 Ollama 可不填 Key") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("回复模型（人格 / 正式回复）") },
                placeholder = { Text("Qwen/Qwen3-14B") }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = decisionModel,
                onValueChange = { decisionModel = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("决策模型（可选）") },
                placeholder = { Text("留空复用回复模型") },
                supportingText = {
                    Text("只负责决策 JSON；想提速可填更快的纯文本模型，如 Qwen3-8B / Qwen2.5-7B-Instruct")
                }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(if (keySaved) "API Key（已保存，留空不修改）" else "API Key") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用向量记忆检索", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "复用上面的 Base URL 和 API Key；失败自动降级关键词",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = embeddingEnabled, onCheckedChange = { embeddingEnabled = it })
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = embeddingModel,
                onValueChange = { embeddingModel = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Embedding 模型") },
                placeholder = { Text("BAAI/bge-m3") },
                supportingText = { Text("更换模型或维度后会自动重建向量缓存") }
            )
        }
        Text(
            "Key 会加密保存在本机 Keystore，不写进导出的资料包。",
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Button(
            onClick = {
                controller.saveCloud(
                    initial.copy(
                        enabled = enabled,
                        baseUrl = baseUrl.trim(),
                        model = model.trim(),
                        decisionModel = decisionModel.trim(),
                        embeddingEnabled = embeddingEnabled,
                        embeddingModel = embeddingModel.trim().ifBlank { "BAAI/bge-m3" }
                    ),
                    apiKey
                )
                Toast.makeText(context, "AI 连接设置已保存", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("保存") }
    }
}

@Composable
private fun HerPersonaPage(controller: PrologueHerController) {
    val context = LocalContext.current
    val persona = controller.state.persona
    val scope = rememberCoroutineScope()
    val avatarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val encoded = withContext(Dispatchers.IO) { encodeAvatarUri(context, uri) }
                if (encoded == null) {
                    Toast.makeText(context, "头像读取失败", Toast.LENGTH_SHORT).show()
                } else {
                    controller.savePersona(controller.state.persona.copy(avatarBase64 = encoded))
                    Toast.makeText(context, "头像已保存", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    var name by rememberSaveable { mutableStateOf(persona.name) }
    var identity by rememberSaveable { mutableStateOf(persona.identity) }
    var personality by rememberSaveable { mutableStateOf(persona.personality) }
    var style by rememberSaveable { mutableStateOf(persona.style) }
    var boundaries by rememberSaveable { mutableStateOf(persona.boundaries) }
    var relationship by rememberSaveable { mutableStateOf(persona.relationship) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("称呼") }
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                HerAvatar(
                    name = name.ifBlank { "她" },
                    size = 56.dp,
                    avatarBase64 = controller.state.persona.avatarBase64
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("自定义头像", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "只保存在本机，会一起加密和导出",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { avatarLauncher.launch("image/*") }) { Text("选择图片") }
                if (controller.state.persona.avatarBase64.isNotBlank()) {
                    TextButton(onClick = {
                        controller.savePersona(controller.state.persona.copy(avatarBase64 = ""))
                    }) { Text("清除") }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = identity,
                onValueChange = { identity = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("身份 / 背景") },
                minLines = 2,
                maxLines = 5
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = personality,
                onValueChange = { personality = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("性格") },
                minLines = 2,
                maxLines = 5
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = style,
                onValueChange = { style = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("说话方式") },
                minLines = 2,
                maxLines = 5
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = boundaries,
                onValueChange = { boundaries = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("边界 / 不要做的事") },
                minLines = 2,
                maxLines = 5
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = relationship,
                onValueChange = { relationship = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("你们的关系") },
                minLines = 1,
                maxLines = 4
            )
        }
        Button(
            onClick = {
                controller.savePersona(
                    HerPersona(
                        name = name.trim().ifBlank { "她" },
                        identity = identity.trim(),
                        personality = personality.trim(),
                        style = style.trim(),
                        boundaries = boundaries.trim(),
                        relationship = relationship.trim(),
                        avatarBase64 = controller.state.persona.avatarBase64
                    )
                )
                Toast.makeText(context, "人格已保存", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("保存") }
    }
}

private fun encodeAvatarUri(context: Context, uri: Uri): String? {
    val bytes = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.getOrNull() ?: return null
    val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        ?: return null
    val maxSide = 512
    val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1))
    val scaled = if (scale < 1f) {
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
    } else bitmap
    val output = ByteArrayOutputStream()
    val ok = runCatching { scaled.compress(Bitmap.CompressFormat.JPEG, 85, output) }.getOrDefault(false)
    if (!ok) return null
    return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
}

@Composable
private fun HerExamplesPage(controller: PrologueHerController) {
    val context = LocalContext.current
    val all = controller.state.dialogueSamples
    var filter by rememberSaveable { mutableStateOf("candidate") }
    var editing by remember { mutableStateOf<HerDialogueSample?>(null) }
    var importDialog by remember { mutableStateOf(false) }
    var importEvaluation by remember { mutableStateOf(false) }
    val sampleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            controller.importSamplesFromUri(uri, evaluation = false) { ok, message ->
                Toast.makeText(
                    context,
                    if (ok) (message ?: "已导入") else (message ?: "导入失败"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    val evaluationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            controller.importSamplesFromUri(uri, evaluation = true) { ok, message ->
                Toast.makeText(
                    context,
                    if (ok) (message ?: "已导入") else (message ?: "导入失败"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    val filtered = all
        .filter { filter == "all" || it.reviewStatus == filter }
        .sortedByDescending { it.createdAt }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "给她看看，你们平时怎么说话",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { importDialog = true; importEvaluation = false }) { Text("导入 JSONL") }
            TextButton(onClick = { editing = HerDialogueSample() }) { Text("添加") }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "只有「已通过」的样本会进入聊天检索；候选和负例都不会被自动启用。",
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("candidate", "approved", "rejected", "all").forEach { key ->
                val label = when (key) {
                    "all" -> "全部"
                    else -> HerReviewLabels[key] ?: key
                }
                val count = if (key == "all") all.size else all.count { it.reviewStatus == key }
                HerChip("$label $count", filter == key, { filter = key })
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { sampleLauncher.launch(arrayOf("*/*")) }) { Text("从文件导入") }
            TextButton(onClick = { evaluationLauncher.launch(arrayOf("*/*")) }) { Text("导入负例") }
        }
        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    if (all.isEmpty()) "还没有风格样本" else "这个分组里没有样本",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "导入 40 条新样本会先成为候选，逐条审核通过后才会生效。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                filtered.forEach { sample ->
                    HerSampleCard(
                        sample = sample,
                        onReview = { status -> controller.setSampleReview(sample.id, status) },
                        onEdit = { editing = sample },
                        onDelete = { controller.deleteSample(sample.id) }
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    editing?.let { sample ->
        var userText by remember(sample.id) { mutableStateOf(sample.userText) }
        var herText by remember(sample.id) { mutableStateOf(sample.herText) }
        var tags by remember(sample.id) { mutableStateOf(sample.tags.joinToString(", ")) }
        var scenario by remember(sample.id) { mutableStateOf(sample.scenario) }
        var mood by remember(sample.id) { mutableStateOf(sample.mood) }
        var behavior by remember(sample.id) { mutableStateOf(sample.behavior) }
        var relationStage by remember(sample.id) { mutableStateOf(sample.relationStage) }
        var intensity by remember(sample.id) { mutableStateOf(sample.intensity.toString()) }
        var status by remember(sample.id) { mutableStateOf(sample.reviewStatus) }
        var starred by remember(sample.id) { mutableStateOf(sample.starred) }
        var containsFact by remember(sample.id) { mutableStateOf(sample.containsFact) }
        val isNew = all.none { it.id == sample.id }
        CleanAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "添加风格样本" else "审核 / 编辑样本") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = userText,
                        onValueChange = { userText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("你") },
                        minLines = 2,
                        maxLines = 4
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = herText,
                        onValueChange = { herText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("她") },
                        minLines = 3,
                        maxLines = 6
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("审核状态", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HerReviewLabels.forEach { (key, label) ->
                            HerChip(label, status == key, { status = key })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = tags,
                        onValueChange = { tags = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("标签（逗号分隔）") }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = scenario,
                        onValueChange = { scenario = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("场景 scenario") }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = mood,
                        onValueChange = { mood = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("情绪 mood") }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = behavior,
                        onValueChange = { behavior = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("行为 behavior") }
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = relationStage,
                            onValueChange = { relationStage = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("关系阶段") }
                        )
                        OutlinedTextField(
                            value = intensity,
                            onValueChange = { intensity = it.filter(Char::isDigit) },
                            modifier = Modifier.width(96.dp),
                            singleLine = true,
                            label = { Text("强度 1-5") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("标星", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(checked = starred, onCheckedChange = { starred = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("包含事实", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(checked = containsFact, onCheckedChange = { containsFact = it })
                    }
                    Text(
                        "ID：${sample.id}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "来源：${sample.source}" + if (isNew) "" else " · 修改不会自动改变通过状态，请在保存前确认。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = userText.isNotBlank() && herText.isNotBlank(),
                    onClick = {
                        val updated = sample.copy(
                            userText = userText.trim(),
                            herText = herText.trim(),
                            tags = tags.split(',', '，').map { it.trim() }.filter { it.isNotBlank() },
                            scenario = scenario.trim(),
                            mood = mood.trim(),
                            behavior = behavior.trim(),
                            relationStage = relationStage.trim(),
                            intensity = intensity.toIntOrNull()?.coerceIn(1, 5) ?: sample.intensity,
                            starred = starred,
                            containsFact = containsFact,
                            reviewStatus = status,
                            source = if (isNew) "manual" else sample.source
                        )
                        if (isNew) controller.addSample(updated) else controller.updateSample(updated)
                        editing = null
                    }
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }

    if (importDialog) {
        var text by remember { mutableStateOf("") }
        var errorText by remember { mutableStateOf<String?>(null) }
        CleanAlertDialog(
            onDismissRequest = { importDialog = false },
            title = { Text(if (importEvaluation) "导入负例评估样本" else "导入 JSONL 样本") },
            text = {
                Column {
                    Text(
                        if (importEvaluation) {
                            "负例只用于评估，独立保存，不进入正常检索，也绝不会变成记忆。"
                        } else {
                            "支持旧格式 user/assistant 与新格式 userText/herText；缺失状态默认候选，旧格式强制候选。"
                        },
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it; errorText = null },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 5,
                        maxLines = 10,
                        placeholder = {
                            Text("每行一个 JSON：\n{\"userText\":\"…\",\"herText\":\"…\",\"scenario\":\"日常\",\"reviewStatus\":\"candidate\"}")
                        }
                    )
                    if (errorText != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(errorText!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = {
                        if (importEvaluation) {
                            evaluationLauncher.launch(arrayOf("*/*"))
                        } else {
                            sampleLauncher.launch(arrayOf("*/*"))
                        }
                        importDialog = false
                    }) { Text("改为从文件选择") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (text.lines().none { it.isNotBlank() }) {
                        errorText = "没有可导入的行"
                        return@TextButton
                    }
                    controller.importSamplesText(text, evaluation = importEvaluation) { ok, message ->
                        if (ok) {
                            Toast.makeText(context, message ?: "已导入", Toast.LENGTH_SHORT).show()
                            importDialog = false
                        } else {
                            errorText = message ?: "导入失败"
                        }
                    }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { importDialog = false }) { Text("取消") } },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun HerSampleCard(
    sample: HerDialogueSample,
    onReview: (String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("你", fontSize = 11.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(
                HerReviewLabels[sample.reviewStatus] ?: sample.reviewStatus,
                fontSize = 10.5.sp,
                color = if (sample.reviewStatus == "approved") colors.primary else colors.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(colors.secondaryContainer.copy(alpha = 0.65f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
        Text(
            sample.userText,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = colors.onSurface
        )
        Spacer(Modifier.height(8.dp))
        Text("她", fontSize = 11.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(3.dp))
        Text(
            sample.herText,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = colors.onSurface
        )
        val meta = listOf(sample.scenario, sample.mood, sample.behavior, sample.relationStage)
            .filter { it.isNotBlank() }
        if (meta.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                meta.joinToString(" · "),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
        }
        if (sample.tags.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                sample.tags.take(4).forEach { tag ->
                    Text(
                        "#$tag",
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(colors.secondaryContainer.copy(alpha = 0.65f))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (sample.reviewStatus) {
                "candidate" -> {
                    TextButton(onClick = { onReview("approved") }) { Text("通过") }
                    TextButton(onClick = { onReview("rejected") }) { Text("拒绝") }
                }
                "rejected" -> {
                    TextButton(onClick = { onReview("approved") }) { Text("通过") }
                    TextButton(onClick = { onReview("candidate") }) { Text("回到候选") }
                }
                "approved" -> {
                    TextButton(onClick = { onReview("rejected") }) { Text("拒绝") }
                    TextButton(onClick = { onReview("candidate") }) { Text("撤回") }
                }
            }
            TextButton(onClick = onEdit) { Text("编辑") }
            TextButton(onClick = onDelete) { Text("删除") }
        }
    }
}

@Composable
private fun HerQqPage(controller: PrologueHerController) {
    val context = LocalContext.current
    val qq = controller.state.settings.qq
    var enabled by rememberSaveable { mutableStateOf(qq.enabled) }
    var appId by rememberSaveable { mutableStateOf(qq.appId) }
    var secret by rememberSaveable { mutableStateOf("") }
    var owner by rememberSaveable { mutableStateOf(qq.ownerOpenId) }
    var active by rememberSaveable { mutableStateOf(qq.activeEnabled) }
    var groupEnabled by rememberSaveable { mutableStateOf(qq.groupEnabled) }
    var groupWhitelist by rememberSaveable { mutableStateOf(qq.groupWhitelist) }
    var groupAllMessages by rememberSaveable { mutableStateOf(qq.groupAllMessages) }
    var groupActiveEnabled by rememberSaveable { mutableStateOf(qq.groupActiveEnabled) }
    var groupActiveInterval by rememberSaveable { mutableIntStateOf(qq.groupActiveIntervalMinutes) }
    var groupActiveDailyLimit by rememberSaveable { mutableIntStateOf(qq.groupActiveDailyLimit) }
    var groupContextSize by rememberSaveable { mutableIntStateOf(qq.groupContextSize) }
    val secretSaved = remember { controller.qqSecretSaved() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用 QQ 机器人", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "官方机器人身份，不是你的个人 QQ",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("允许 QQ 主动消息", fontSize = 13.sp)
                    Text(
                        "需要 QQ 端也允许她主动发消息",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = active, onCheckedChange = { active = it })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用群聊", fontSize = 13.sp)
                    Text(
                        "群聊有独立临时状态和上下文；不写私聊记录、记忆、事件和日记",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = groupEnabled, onCheckedChange = { groupEnabled = it })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("接收群全量消息", fontSize = 13.sp)
                    Text(
                        "QQ 平台群消息范围需设为「获取全部消息」；否则只处理 @",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = groupAllMessages, onCheckedChange = { groupAllMessages = it })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("未 @ 时允许主动接话", fontSize = 13.sp)
                    Text(
                        "按下面的间隔和每日上限控制，只发送群消息",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = groupActiveEnabled, onCheckedChange = { groupActiveEnabled = it })
            }
        }
        HerGlassCard {
            OutlinedTextField(
                value = appId,
                onValueChange = { appId = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("AppID") }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = secret,
                onValueChange = { secret = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(if (secretSaved) "AppSecret（已保存，留空不修改）" else "AppSecret") },
                visualTransformation = PasswordVisualTransformation()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = owner,
                onValueChange = { owner = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("主人 OpenID（可选）") },
                supportingText = { Text("只响应这个用户的 QQ 消息；首次可从好友/消息事件获取") }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = groupWhitelist,
                onValueChange = { groupWhitelist = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                label = { Text("允许群 OpenID（逗号分隔）") },
                supportingText = {
                    Text("留空会自动记下第一个 @她的群；群上下文只在内存，服务重启即清空")
                }
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = groupActiveInterval.toString(),
                    onValueChange = { groupActiveInterval = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("主动接话间隔（分钟）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                OutlinedTextField(
                    value = groupActiveDailyLimit.toString(),
                    onValueChange = { groupActiveDailyLimit = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("每群每日上限") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = groupContextSize.toString(),
                onValueChange = { groupContextSize = it.filter(Char::isDigit).toIntOrNull() ?: 4 },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("每群临时上下文条数（4-60）") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
        }
        Text(
            "QQ 官方接口需要 q.qq.com 的 AppID/AppSecret 并完成平台配置。主动消息受平台频率与用户开关限制。群聊使用独立临时上下文和临时状态：不读、不写私聊的记忆、事件、日记与聊天记录；全量消息和未 @ 主动接话需 QQ 平台允许。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Button(
            onClick = {
                controller.saveQQConfig(
                    qq.copy(
                        enabled = enabled,
                        appId = appId.trim(),
                        ownerOpenId = owner.trim(),
                        activeEnabled = active,
                        groupEnabled = groupEnabled,
                        groupWhitelist = groupWhitelist.trim(),
                        groupAllMessages = groupAllMessages,
                        groupActiveEnabled = groupActiveEnabled,
                        groupActiveIntervalMinutes = groupActiveInterval.coerceIn(1, 24 * 60),
                        groupActiveDailyLimit = groupActiveDailyLimit.coerceIn(1, 100),
                        groupContextSize = groupContextSize.coerceIn(4, 60)
                    ),
                    secret
                )
                Toast.makeText(context, "QQ 配置已保存", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("保存") }
    }
}

@Composable
private fun HerActivePage(controller: PrologueHerController) {
    val context = LocalContext.current
    val settings = controller.state.settings
    var intervalMinutes by rememberSaveable {
        mutableIntStateOf(settings.activeIntervalMinutes.coerceAtLeast(15))
    }
    var dailyLimit by rememberSaveable { mutableIntStateOf(settings.activeDailyLimit) }
    var quietStart by rememberSaveable { mutableIntStateOf(settings.activeQuietStart) }
    var quietEnd by rememberSaveable { mutableIntStateOf(settings.activeQuietEnd) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Text("主动提醒节奏", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "只有「主动提醒」和「保持在线」都开着时才会生效。",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = intervalMinutes.toString(),
                onValueChange = { intervalMinutes = it.filter(Char::isDigit).toIntOrNull() ?: 15 },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("主动间隔（分钟，15–1440）") },
                supportingText = { Text("距上次聊天和上次主动消息都超过这个时间；最短 15 分钟") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = dailyLimit.toString(),
                onValueChange = { dailyLimit = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("每日上限（次，1–50）") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = quietStart.toString(),
                    onValueChange = { quietStart = it.filter(Char::isDigit).toIntOrNull()?.coerceIn(0, 23) ?: 0 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("免打扰开始") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                OutlinedTextField(
                    value = quietEnd.toString(),
                    onValueChange = { quietEnd = it.filter(Char::isDigit).toIntOrNull()?.coerceIn(0, 23) ?: 0 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("免打扰结束") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = {
                    controller.saveSettings(
                        controller.state.settings.copy(
                            activeIntervalMinutes = intervalMinutes.coerceIn(15, 24 * 60),
                            activeDailyLimit = dailyLimit.coerceIn(1, 50),
                            activeQuietStart = quietStart.coerceIn(0, 23),
                            activeQuietEnd = quietEnd.coerceIn(0, 23)
                        )
                    )
                    Toast.makeText(context, "主动提醒设置已保存", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) { Text("保存") }
        }
        Text(
            "免打扰按小时计算，例如 23 到 8 表示 23:00–08:00。",
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun HerDataPage(
    controller: PrologueHerController,
    onExport: () -> Unit,
    onImport: () -> Unit
) {
    val state = controller.state
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HerGlassCard {
            Text("她的资料", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("对话 ${state.messages.size} 条 · 记忆 ${state.memories.size} 条 · 事件 ${state.events.size} 条 · 日记 ${state.diaries.size} 篇", fontSize = 13.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "样本 ${state.dialogueSamples.size} 条（已通过 ${state.dialogueSamples.count { it.reviewStatus == "approved" }}） · 负例 ${state.evaluationSamples.size} 条 · 反思 ${state.reflections.size} 条 · 自述 ${state.selfVersions.size} 版 · 人格 1 份",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(
            onClick = onExport,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("导出全部资料（ZIP）") }
        Text(
            "导出包包含人格、头像、样本、聊天、记忆、事件、反思、日记和自述；不包含 API Key、QQ Secret、本机密钥和可重建的向量缓存。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        TextButton(
            onClick = onImport,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("导入资料包") }
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = { controller.rebuildVectors() },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("重建向量缓存") }
        Text(
            "向量缓存可以随时重建；重建会按当前 Embedding 模型重新计算记忆、事件和已通过样本。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Text(
            "导入前会自动保留当前数据备份；导入不会覆盖你的模型 Key。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Spacer(Modifier.height(20.dp))
    }
}
