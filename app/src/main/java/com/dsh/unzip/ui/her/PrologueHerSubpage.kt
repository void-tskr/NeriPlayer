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
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    onImport: () -> Unit,
    onOpenMemoryReview: () -> Unit = {}
) {
    val memoryLayerId = parseHerMemoryLayerRoute(page)
    val memoryId = parseHerMemoryDetailRoute(page)
    val memoryEventId = parseHerMemoryEventDetailRoute(page)
    val title = when {
        memoryLayerId != null ->
            herMemoryLayerById(memoryLayerId)?.let { "${it.id} · ${it.title}" } ?: "记忆层级"
        memoryId != null -> "记忆详情"
        memoryEventId != null -> "事件详情"
        page == HER_MEMORY_DIAGNOSTICS_ROUTE -> "运行诊断"
        page == "ai" -> "AI 连接"
        page == "persona" -> "人格"
        page == "examples" -> "风格样本"
        page == "qq" -> "QQ 机器人"
        page == "active" -> "主动提醒"
        page == "data" -> "数据"
        page == "debug" -> "调试日志"
        page == "diary" -> "日记归档"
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
            if (memoryLayerId != null) {
                HerMemoryLayerPage(layerId = memoryLayerId, controller = controller, onBack = onBack)
            } else if (memoryId != null) {
                HerMemoryDetailPage(controller = controller, memoryId = memoryId, onBack = onBack)
            } else if (memoryEventId != null) {
                HerMemoryEventDetailPage(controller = controller, eventId = memoryEventId, onBack = onBack)
            } else {
                when (page) {
                    HER_MEMORY_DIAGNOSTICS_ROUTE -> HerMemoryDiagnosticsPage(
                        controller = controller,
                        onBack = onBack,
                        onOpenMemoryReview = onOpenMemoryReview
                    )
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
                        avatarBase64 = controller.state.persona.avatarBase64,
                        portraitBase64 = controller.state.persona.portraitBase64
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
    var reviewTarget by remember { mutableStateOf<HerDialogueSample?>(null) }
    var reviewStatus by remember { mutableStateOf(HER_SAMPLE_REVIEW_APPROVED) }
    var classifyTarget by remember { mutableStateOf<HerDialogueSample?>(null) }
    val samplePolicy = remember(controller.state) { PrologueHerSamplePolicy() }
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
            "只有已通过、分类明确、本地证据有效且 Scope 授权的样本会进入检索；候选、未分类和负例不会启用。",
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
                        provenanceStatus = samplePolicy.effectiveProvenanceStatus(controller.state, sample),
                        onReview = { status ->
                            reviewStatus = status
                            reviewTarget = sample
                        },
                        onClassify = { classifyTarget = sample },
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
        var starred by remember(sample.id) { mutableStateOf(sample.starred) }
        var containsFact by remember(sample.id) { mutableStateOf(sample.containsFact) }
        val isNew = all.none { it.id == sample.id }
        var sampleClass by remember(sample.id) { mutableStateOf(sample.sampleClass) }
        var privacyStatus by remember(sample.id) { mutableStateOf(sample.privacyStatus) }
        CleanAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "添加风格样本" else "编辑样本") },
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
                    if (isNew) {
                        Text(
                            "分类由本地业主创建的证据绑定；保存后仍是候选，需要另行审核。",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text("样本分类", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                HER_SAMPLE_CLASS_UNKNOWN,
                                HER_SAMPLE_CLASS_CHARACTER,
                                HER_SAMPLE_CLASS_PRIVATE
                            ).forEach { key ->
                                HerChip(
                                    HerSampleClassLabels[key] ?: key,
                                    sampleClass == key,
                                    {
                                        sampleClass = key
                                        privacyStatus = when (key) {
                                            HER_SAMPLE_CLASS_CHARACTER -> HER_PRIVACY_NO_PRIVATE_FACTS
                                            HER_SAMPLE_CLASS_UNKNOWN -> HER_PRIVACY_UNKNOWN
                                            else -> if (privacyStatus == HER_PRIVACY_UNKNOWN) {
                                                HER_PRIVACY_NO_PRIVATE_FACTS
                                            } else privacyStatus
                                        }
                                    }
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        if (sampleClass != HER_SAMPLE_CLASS_UNKNOWN) {
                            Text("隐私状态", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val options = if (sampleClass == HER_SAMPLE_CLASS_CHARACTER) {
                                    listOf(HER_PRIVACY_NO_PRIVATE_FACTS)
                                } else {
                                    listOf(
                                        HER_PRIVACY_NO_PRIVATE_FACTS,
                                        HER_PRIVACY_CONTAINS_PRIVATE_FACTS
                                    )
                                }
                                options.forEach { key ->
                                    HerChip(
                                        HerPrivacyLabels[key] ?: key,
                                        privacyStatus == key,
                                        { privacyStatus = key }
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    } else {
                        Text(
                            "修改文本会撤销现有分类与本地证据，之后需要重新分类和审核。",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                    }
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
                        "来源：${HerSampleSourceLabels[sample.source] ?: sample.source}" +
                            if (isNew) "" else " · 修改不会自动改变通过状态，请在保存前确认。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = userText.isNotBlank() && herText.isNotBlank() && (
                        !isNew || sampleClass == HER_SAMPLE_CLASS_UNKNOWN ||
                            (sampleClass == HER_SAMPLE_CLASS_CHARACTER &&
                                privacyStatus == HER_PRIVACY_NO_PRIVATE_FACTS) ||
                            (sampleClass == HER_SAMPLE_CLASS_PRIVATE &&
                                privacyStatus != HER_PRIVACY_UNKNOWN)
                        ),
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
                            sampleClass = if (isNew) sampleClass else sample.sampleClass,
                            privacyStatus = if (isNew) privacyStatus else sample.privacyStatus,
                            reviewStatus = if (isNew) HER_SAMPLE_REVIEW_CANDIDATE else sample.reviewStatus,
                            source = if (isNew) HER_SAMPLE_SOURCE_LOCAL_MANUAL else sample.source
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

    reviewTarget?.let { sample ->
        val targetStatus = reviewStatus
        var basis by remember(sample.id, targetStatus) { mutableStateOf("") }
        CleanAlertDialog(
            onDismissRequest = { reviewTarget = null },
            title = { Text("审核样本") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "审核结果：${HerReviewLabels[targetStatus] ?: targetStatus}",
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "分类：${HerSampleClassLabels[sample.sampleClass] ?: sample.sampleClass} · " +
                            "隐私：${HerPrivacyLabels[sample.privacyStatus] ?: sample.privacyStatus}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "来源：${HerSampleSourceLabels[sample.source] ?: sample.source} · 本地证据：${
                            HerProvenanceLabels[
                                samplePolicy.effectiveProvenanceStatus(controller.state, sample)
                            ] ?: sample.provenanceStatus
                        }",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(sample.userText, fontSize = 13.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(sample.herText, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "审核只记录本地依据，不会创建或修改来源证据。",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = basis,
                        onValueChange = { basis = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("审核依据") },
                        minLines = 2,
                        maxLines = 4
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = basis.isNotBlank(),
                    onClick = {
                        controller.setSampleReview(sample.id, targetStatus, basis.trim())
                        reviewTarget = null
                    }
                ) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = { reviewTarget = null }) { Text("取消") } },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }

    classifyTarget?.let { sample ->
        var targetClass by remember(sample.id) { mutableStateOf(HER_SAMPLE_CLASS_CHARACTER) }
        var targetPrivacy by remember(sample.id) { mutableStateOf(HER_PRIVACY_NO_PRIVATE_FACTS) }
        CleanAlertDialog(
            onDismissRequest = { classifyTarget = null },
            title = { Text("分类样本") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "为未分类样本选择来源分类。分类会创建当前设备本地 Owner 分类证据，并保留原始来源，仍需审核。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE).forEach { key ->
                            HerChip(
                                HerSampleClassLabels[key] ?: key,
                                targetClass == key,
                                {
                                    targetClass = key
                                    targetPrivacy = if (key == HER_SAMPLE_CLASS_CHARACTER) {
                                        HER_PRIVACY_NO_PRIVATE_FACTS
                                    } else targetPrivacy
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("隐私状态", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val options = if (targetClass == HER_SAMPLE_CLASS_CHARACTER) {
                            listOf(HER_PRIVACY_NO_PRIVATE_FACTS)
                        } else {
                            listOf(
                                HER_PRIVACY_NO_PRIVATE_FACTS,
                                HER_PRIVACY_CONTAINS_PRIVATE_FACTS
                            )
                        }
                        options.forEach { key ->
                            HerChip(
                                HerPrivacyLabels[key] ?: key,
                                targetPrivacy == key,
                                { targetPrivacy = key }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "证据只证明本次本地分类和记录完整性，不证明外部事实；审核通过前不会进入聊天。",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = (targetClass == HER_SAMPLE_CLASS_CHARACTER &&
                        targetPrivacy == HER_PRIVACY_NO_PRIVATE_FACTS) ||
                        (targetClass == HER_SAMPLE_CLASS_PRIVATE &&
                            targetPrivacy != HER_PRIVACY_UNKNOWN),
                    onClick = {
                        controller.classifySample(sample.id, targetClass, targetPrivacy)
                        classifyTarget = null
                    }
                ) { Text("分类") }
            },
            dismissButton = { TextButton(onClick = { classifyTarget = null }) { Text("取消") } },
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
                            "支持旧格式 user/assistant 与新格式 userText/herText；导入来源保留为 JSONL 导入/旧 JSONL，初始为候选，需人工分类和审核。"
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
    provenanceStatus: String,
    onReview: (String) -> Unit,
    onClassify: () -> Unit,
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
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                HerSampleSourceLabels[sample.source] ?: sample.source,
                HerSampleClassLabels[sample.sampleClass] ?: sample.sampleClass,
                HerPrivacyLabels[sample.privacyStatus] ?: sample.privacyStatus,
                HerProvenanceLabels[provenanceStatus] ?: provenanceStatus
            ).forEach { label ->
                Text(
                    label,
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(colors.secondaryContainer.copy(alpha = 0.65f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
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
        if (!sample.reviewBasis.isNullOrBlank() || !sample.reviewedBy.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "审核：" + sample.reviewBasis.orEmpty() +
                    if (sample.reviewedBy.isNullOrBlank()) "" else " · ${sample.reviewedBy}",
                fontSize = 10.5.sp,
                lineHeight = 16.sp,
                color = colors.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val canApprove = sample.sampleClass in setOf(
                HER_SAMPLE_CLASS_CHARACTER,
                HER_SAMPLE_CLASS_PRIVATE,
                HER_SAMPLE_CLASS_GROUP
            ) && provenanceStatus == HER_PROVENANCE_VERIFIED
            if (sample.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) {
                TextButton(onClick = onClassify) { Text("分类") }
            }
            when (sample.reviewStatus) {
                "candidate" -> {
                    if (canApprove) {
                        TextButton(onClick = { onReview("approved") }) { Text("通过") }
                    }
                    TextButton(onClick = { onReview("rejected") }) { Text("拒绝") }
                }
                "rejected" -> {
                    if (canApprove) {
                        TextButton(onClick = { onReview("approved") }) { Text("通过") }
                    }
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
    val clipboard = LocalClipboardManager.current
    var pairingCommand by remember { mutableStateOf<String?>(null) }
    var pairingFeedback by remember { mutableStateOf<String?>(null) }
    var pairingBusy by remember { mutableStateOf(false) }
    var confirmReissue by remember { mutableStateOf(false) }
    var pairingNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val openSession = validOpenPairingSession(controller.state, pairingNow)
    LaunchedEffect(openSession?.id, openSession?.expiresAt) {
        if (openSession != null) {
            while (true) {
                pairingNow = System.currentTimeMillis()
                if (pairingNow >= openSession.expiresAt) break
                delay(1_000L)
            }
        }
    }
    fun requestPairingCommand() {
        if (pairingBusy) return
        pairingBusy = true
        pairingFeedback = null
        controller.createQqPairingSession { outcome ->
            pairingBusy = false
            when (outcome) {
                is HerPairingCreateOutcome.Created -> {
                    pairingNow = System.currentTimeMillis()
                    pairingCommand = outcome.command
                    pairingFeedback = if (outcome.reissued) {
                        "已重新签发配对命令：旧命令立即失效；原会话过期时间和错误尝试次数保持不变。"
                    } else {
                        "配对命令已生成：10 分钟内有效，只能使用一次；不会保存在设置里。"
                    }
                }
                is HerPairingCreateOutcome.Rejected -> {
                    pairingNow = System.currentTimeMillis()
                    // Keep any still-valid command/session visible when a new request is rejected.
                    pairingFeedback = "生成失败：" +
                        herPairingFailureMessage(outcome.reason, outcome.retryAfterMs)
                }
            }
        }
    }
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
                label = { Text("主人 OpenID（旧版，可选）") },
                supportingText = { Text("旧版填写不会直接授权；必须通过下方生成配对命令并由该 QQ 账号发送、本地确认") }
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
        HerGlassCard {
            val colors = MaterialTheme.colorScheme
            Text("QQ 主人配对", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                "旧版“主人 OpenID”不会直接放行私聊。请先生成一次性配对命令，用你的 QQ 账号在私聊中发送 PAIR 命令，再回到这里核对脱敏账号标识并本地确认；确认前 QQ 私聊不能访问私人空间/记忆。",
                fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant
            )
            openSession?.let { session ->
                Spacer(Modifier.height(6.dp))
                val remaining = (session.expiresAt - pairingNow).coerceAtLeast(0L)
                Text(
                    "当前有有效配对会话：剩余有效期约 ${herPairingWaitText(remaining)}" +
                        "（错误尝试 ${session.attempts}/${session.maxAttempts}）。",
                    fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurface
                )
                Text(
                    "页面重建后旧命令明文不会恢复；可重新签发新命令（旧命令立即失效，过期时间和失败次数不变）。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (openSession != null) confirmReissue = true else requestPairingCommand()
                },
                enabled = !pairingBusy,
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text(
                    when {
                        pairingBusy -> "处理中…"
                        openSession != null -> "重新签发配对命令"
                        else -> "生成 QQ 配对命令"
                    }
                )
            }
            pairingCommand?.let { command ->
                Spacer(Modifier.height(8.dp))
                Text("在 QQ 私聊中发送：", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Text(command, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                }
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(command))
                    Toast.makeText(context, "已复制配对命令", Toast.LENGTH_SHORT).show()
                }) { Text("复制配对命令") }
            }
            if (openSession != null && pairingCommand == null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "当前会话仍有效，但旧命令明文未保存在页面/状态中；重新签发后即可复制新命令。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant
                )
            }
            pairingFeedback?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("待确认的 QQ 身份", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
                TextButton(onClick = { controller.refreshFromDisk() }) { Text("刷新") }
            }
            val pendingBindings = controller.state.identity.bindings.filter {
                it.characterInstanceId == controller.state.characterInstanceId &&
                    it.bindingStatus == HER_BINDING_PENDING_ACTIVATION &&
                    controller.state.identity.channels.any { channel ->
                        channel.id == it.channelId && channel.channelType == HER_CHANNEL_QQ_PRIVATE
                    }
            }
            if (pendingBindings.isEmpty()) {
                Text("没有待确认的 QQ 绑定。", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                pendingBindings.forEach { binding ->
                    val channel = controller.state.identity.channels.firstOrNull { it.id == binding.channelId }
                    val masked = maskHerOpenId(channel?.externalAccountId.orEmpty())
                    Column(
                        Modifier.fillMaxWidth().padding(top = 6.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerLow.copy(alpha = 0.55f))
                            .padding(10.dp)
                    ) {
                        Text("QQ 私聊身份（平台账号标识，已脱敏）", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                        Text(masked, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        Text(
                            "目标：当前私人空间；配对码已验证（${binding.codeVerifiedAt ?: 0L}），等待本地业主确认。确认后才会授权私聊。",
                            fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { controller.confirmQqPendingBinding(binding.id) },
                                modifier = Modifier.weight(1f)
                            ) { Text("确认绑定") }
                            TextButton(
                                onClick = { controller.rejectQqPendingBinding(binding.id) },
                                modifier = Modifier.weight(1f)
                            ) { Text("拒绝") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "只确认你本人刚用配对码验证的那个 QQ 账号。确认后，该 QQ 私聊才会进入同一私人空间并出现在聊天里；其他 QQ 账号仍被拒绝。",
                fontSize = 11.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant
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
    if (confirmReissue) {
        CleanAlertDialog(
            onDismissRequest = { confirmReissue = false },
            title = { Text("重新签发配对命令") },
            text = {
                Text(
                    "旧配对命令会立即失效；已经发送但尚未确认的旧命令将无法完成配对。" +
                        "当前会话的过期时间和错误尝试次数不会重置。是否继续？"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReissue = false
                    requestPairingCommand()
                }) { Text("继续重新签发") }
            },
            dismissButton = { TextButton(onClick = { confirmReissue = false }) { Text("取消") } },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun HerActivePage(controller: PrologueHerController) {
    val context = LocalContext.current
    val settings = controller.state.settings
    var intervalMinutes by rememberSaveable {
        mutableIntStateOf(settings.activeIntervalMinutes.coerceAtLeast(15))
    }
    var globalLimit by rememberSaveable { mutableIntStateOf(settings.globalDailyLimit) }
    var localLimit by rememberSaveable { mutableIntStateOf(settings.localNotificationDailyLimit) }
    var qqLimit by rememberSaveable { mutableIntStateOf(settings.qqPrivateDailyLimit) }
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
                "「自主行为」是安全总开关；本地通知/QQ 通道仍需各自权限、窗口与预算。",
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
                value = globalLimit.toString(),
                onValueChange = { globalLimit = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("角色级每日上限（次，1–50，所有 Scope/通道共用）") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = localLimit.toString(),
                    onValueChange = { localLimit = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("本地通道上限") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                OutlinedTextField(
                    value = qqLimit.toString(),
                    onValueChange = { qqLimit = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("QQ 通道上限") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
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
                            globalDailyLimit = globalLimit.coerceIn(1, 50),
                            localNotificationDailyLimit = localLimit.coerceIn(1, 50),
                            qqPrivateDailyLimit = qqLimit.coerceIn(1, 50),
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
    val report = controller.migrationReport
    val activeQuarantine = state.quarantine
        .filter {
            it.status == HER_QUARANTINE_STATUS_QUARANTINED ||
                it.status == HER_QUARANTINE_STATUS_REVIEWED
        }
        .sortedByDescending { it.createdAt }
    var restoreTarget by remember { mutableStateOf<HerQuarantineRecord?>(null) }
    var removeTarget by remember { mutableStateOf<HerQuarantineRecord?>(null) }
    var removePurge by remember { mutableStateOf(false) }
    var revealedQuarantineId by remember { mutableStateOf<String?>(null) }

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
            Text("对话 ${state.messages.size} 条 · 记忆 ${state.memories.count { it.revokedAt == null && it.supersededBy.isNullOrBlank() }} 条 · 事件 ${state.events.size} 条 · 日记 ${state.diaries.size} 篇", fontSize = 13.sp, lineHeight = 21.sp)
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
            "导出包包含人格、头像、样本、聊天、记忆、事件、反思、日记和自述；不包含 API Key、QQ Secret、本机密钥、迁移审计和可重建的向量缓存。",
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

        HerGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("迁移报告", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (report.current?.status == HER_MIGRATION_STATUS_FAILED) {
                    TextButton(onClick = { controller.reload() }) { Text("重新读取") }
                }
            }
            val current = report.current
            if (current == null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "暂无迁移审计。新迁移完成后，这里会显示当前状态、备份和隔离区统计。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Spacer(Modifier.height(6.dp))
                Text(
                    "${migrationKindLabel(current.kind)} · ${migrationStatusLabel(current.status)}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Schema ${current.fromSchema} → ${current.toSchema} · legacy ${current.fromLegacyVersion} → ${current.toLegacyVersion}",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "开始 ${formatHerTime(current.startedAt)}" +
                        current.completedAt?.let { " · 完成 ${formatHerTime(it)}" }.orEmpty(),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val backupRef = current.backupRef
                if (!backupRef.isNullOrBlank()) {
                    Text(
                        "备份：${backupRef.substringAfterLast('/')}",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (current.counts.isNotBlank()) {
                    Text(
                        "计数：${current.counts}",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!current.error.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "失败原因：${current.error}",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "隔离区待处理 ${activeQuarantine.size} 条 · 总隔离记录 ${state.quarantine.size} 条 · 排除记录 ${report.exclusions.size} 条",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                activeQuarantine.minOfOrNull { it.createdAt }?.let { oldest ->
                    Text(
                        "最旧隔离记录：${formatHerTime(oldest)}",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (activeQuarantine.isNotEmpty()) {
                    val reasons = activeQuarantine
                        .groupingBy { it.reason }
                        .eachCount()
                        .entries
                        .sortedByDescending { it.value }
                        .take(3)
                        .joinToString(" · ") { "${it.key}×${it.value}" }
                    Text(
                        "主要原因：$reasons",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            val history = report.history
                .filter { it.id != report.current?.id }
                .takeLast(5)
                .reversed()
            if (history.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("历史", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                history.forEach { audit ->
                    Text(
                        "· ${migrationKindLabel(audit.kind)} ${audit.fromSchema}→${audit.toSchema} · " +
                            "${migrationStatusLabel(audit.status)} · ${formatHerTime(audit.startedAt)}",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        HerGlassCard {
            Text("隔离区", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "隔离记录仅本地业主可查看，不进入聊天、向量或导出。内容默认遮罩；恢复失败或删除失败会保留原记录。",
                fontSize = 11.5.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (activeQuarantine.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("没有待处理的隔离记录。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Spacer(Modifier.height(8.dp))
                Text(
                    "待处理 ${activeQuarantine.size} 条 · 原始数据 ${activeQuarantine.sumOf { it.originalJsonBytes }} bytes",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                activeQuarantine.take(50).forEach { record ->
                    Spacer(Modifier.height(10.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f))
                            .padding(12.dp)
                    ) {
                        Text(
                            "${quarantineTypeLabel(record.originalType)} · ${record.originalId}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "状态 ${quarantineStatusLabel(record.status)} · ${formatHerTime(record.createdAt)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "原因：${record.reason}",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (record.kind == HER_QUARANTINE_KIND_LEGACY_QQ) {
                            Text(
                                "旧 QQ 来源未验证，不能直接恢复到私人空间。",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        if (revealedQuarantineId == record.id) {
                            Text(
                                record.preview.ifBlank { record.originalJson.take(1000) },
                                fontSize = 12.sp,
                                lineHeight = 18.sp
                            )
                        } else {
                            Text(
                                "内容已遮罩",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
                                revealedQuarantineId = if (revealedQuarantineId == record.id) null else record.id
                            }) { Text(if (revealedQuarantineId == record.id) "遮罩" else "显示内容") }
                            TextButton(onClick = { restoreTarget = record }) { Text("恢复") }
                            TextButton(onClick = {
                                removePurge = false
                                removeTarget = record
                            }) { Text("逻辑删除") }
                            TextButton(onClick = {
                                removePurge = true
                                removeTarget = record
                            }) { Text("物理清除") }
                        }
                    }
                }
                if (activeQuarantine.size > 50) {
                    Text(
                        "仅显示最近 50 条；其余记录仍保留在隔离区。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }

    restoreTarget?.let { record ->
        val scopes = quarantineTargetScopes(state, record)
        var targetScopeId by remember(record.id) {
            mutableStateOf(scopes.firstOrNull()?.id.orEmpty())
        }
        var reason by remember(record.id) { mutableStateOf("") }
        var privateConfirmed by remember(record.id) { mutableStateOf(false) }
        val target = state.identity.scopes.firstOrNull { it.id == targetScopeId }
        CleanAlertDialog(
            onDismissRequest = { restoreTarget = null },
            title = { Text("恢复隔离记录") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text("${quarantineTypeLabel(record.originalType)} · ${record.originalId}", fontWeight = FontWeight.SemiBold)
                    Text(
                        "记录不会自动合并；恢复会写入所选 Scope，并将此隔离记录保留为无内容墓碑。",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    if (scopes.isEmpty()) {
                        Text("没有可用目标 Scope。", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    } else {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            scopes.forEach { scope ->
                                HerChip(
                                    herScopeLabel(scope),
                                    targetScopeId == scope.id,
                                    { targetScopeId = scope.id; privateConfirmed = false }
                                )
                            }
                        }
                    }
                    if (target?.type == HER_SCOPE_TYPE_PRIVATE) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "确认此记录属于当前用户私人空间；这不会创建新的来源证据。",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("确认私人空间", fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Switch(checked = privateConfirmed, onCheckedChange = { privateConfirmed = it })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("恢复原因") },
                        minLines = 2,
                        maxLines = 3
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = targetScopeId.isNotBlank() && reason.isNotBlank() &&
                        (target?.type != HER_SCOPE_TYPE_PRIVATE || privateConfirmed),
                    onClick = {
                        controller.restoreQuarantine(record.id, targetScopeId, reason.trim())
                        restoreTarget = null
                    }
                ) { Text("恢复") }
            },
            dismissButton = { TextButton(onClick = { restoreTarget = null }) { Text("取消") } },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }

    removeTarget?.let { record ->
        var reason by remember(record.id, removePurge) { mutableStateOf("") }
        CleanAlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text(if (removePurge) "物理清除隔离记录" else "逻辑删除隔离记录") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text("${quarantineTypeLabel(record.originalType)} · ${record.originalId}", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (removePurge) {
                            "物理清除会释放记录内容，之后不可恢复；本地加密备份可能仍保留旧副本。"
                        } else {
                            "逻辑删除会隐藏内容并标记不可恢复，但仍保留加密数据用于审计；不会释放空间。"
                        },
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("操作原因") },
                        minLines = 2,
                        maxLines = 3
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = reason.isNotBlank(),
                    onClick = {
                        if (removePurge) {
                            controller.purgeQuarantine(record.id, reason.trim())
                        } else {
                            controller.softDeleteQuarantine(record.id, reason.trim())
                        }
                        removeTarget = null
                    }
                ) { Text(if (removePurge) "确认清除" else "确认删除") }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text("取消") } },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

internal fun quarantineTargetScopes(state: HerState, record: HerQuarantineRecord): List<HerScope> =
    state.identity.scopes.filter { scope ->
        if (scope.characterInstanceId != state.characterInstanceId) return@filter false
        if (record.kind == HER_QUARANTINE_KIND_LEGACY_QQ &&
            scope.type == HER_SCOPE_TYPE_PRIVATE
        ) return@filter false
        when (record.originalType) {
            "message", "memory", "event" ->
                scope.type == HER_SCOPE_TYPE_PRIVATE || scope.type == HER_SCOPE_TYPE_GROUP
            "diary", "reflection", "selfVersion" -> scope.type == HER_SCOPE_TYPE_PRIVATE
            "sample" -> scope.type in setOf(
                HER_SCOPE_TYPE_PRIVATE,
                HER_SCOPE_TYPE_CHARACTER,
                HER_SCOPE_TYPE_GROUP
            )
            else -> false
        }
    }

private fun herScopeLabel(scope: HerScope): String = when (scope.type) {
    HER_SCOPE_TYPE_PRIVATE -> "私人空间"
    HER_SCOPE_TYPE_CHARACTER -> "角色口吻"
    HER_SCOPE_TYPE_GROUP -> "群聊 " + scope.externalGroupId.orEmpty().take(12)
    else -> scope.type
}

private fun quarantineTypeLabel(type: String): String = when (type) {
    "message" -> "消息"
    "memory" -> "记忆"
    "event" -> "事件"
    "diary" -> "日记"
    "reflection" -> "反思"
    "selfVersion" -> "自述"
    "sample" -> "样本"
    else -> type
}

private fun quarantineStatusLabel(status: String): String = when (status) {
    HER_QUARANTINE_STATUS_QUARANTINED -> "待审查"
    HER_QUARANTINE_STATUS_REVIEWED -> "已审查"
    HER_QUARANTINE_STATUS_RESTORED -> "已恢复"
    HER_QUARANTINE_STATUS_DELETED -> "已逻辑删除"
    HER_QUARANTINE_STATUS_PURGED -> "已清除"
    else -> status
}

private fun migrationKindLabel(kind: String): String = when (kind) {
    HER_MIGRATION_KIND_LEGACY -> "旧记录迁移"
    HER_MIGRATION_KIND_SAMPLE_SECURITY -> "样本安全迁移"
    HER_MIGRATION_KIND_QQ_RELIABILITY -> "QQ 可靠性迁移"
    HER_MIGRATION_KIND_COGNITION -> "情绪与自我认知迁移"
    HER_MIGRATION_KIND_COGNITION_PROVENANCE -> "认知来源证据迁移"
    else -> kind
}

private fun migrationStatusLabel(status: String): String = when (status) {
    HER_MIGRATION_STATUS_STARTED -> "已开始"
    HER_MIGRATION_STATUS_STATE_COMMITTED -> "状态已提交"
    HER_MIGRATION_STATUS_AUDIT_PENDING -> "等待完成审计"
    HER_MIGRATION_STATUS_COMPLETED -> "已完成"
    HER_MIGRATION_STATUS_FAILED -> "失败"
    HER_MIGRATION_STATUS_DEGRADED -> "降级"
    else -> status
}

private fun formatHerTime(at: Long): String =
    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(at))
