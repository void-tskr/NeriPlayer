package com.dsh.unzip.ui.her

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
        "examples" -> "对话实例"
        "qq" -> "QQ 机器人"
        "active" -> "主动提醒"
        "data" -> "数据"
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
                label = { Text("模型") },
                placeholder = { Text("Qwen/Qwen3-14B") }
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
                        model = model.trim()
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
                        relationship = relationship.trim()
                    )
                )
                Toast.makeText(context, "人格已保存", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("保存") }
    }
}

@Composable
private fun HerExamplesPage(controller: PrologueHerController) {
    val context = LocalContext.current
    val examples = controller.state.examples
    var editing by remember { mutableStateOf<HerExample?>(null) }
    var importDialog by remember { mutableStateOf(false) }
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
            TextButton(onClick = { importDialog = true }) { Text("导入 JSONL") }
            TextButton(onClick = { editing = HerExample() }) { Text("添加") }
        }
        if (examples.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("还没有对话实例", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "选几段能代表她口吻的对白，聊天时会抽 2–4 组给她参考。",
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
                examples.forEach { example ->
                    HerExampleCard(
                        example = example,
                        onStar = { controller.toggleExampleStar(example.id) },
                        onEdit = { editing = example },
                        onDelete = { controller.deleteExample(example.id) }
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    editing?.let { example ->
        var userText by remember(example.id) { mutableStateOf(example.userText) }
        var assistantText by remember(example.id) { mutableStateOf(example.assistantText) }
        var tags by remember(example.id) { mutableStateOf(example.tags.joinToString(", ")) }
        var starred by remember(example.id) { mutableStateOf(example.starred) }
        val isNew = examples.none { it.id == example.id }
        CleanAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "添加对话实例" else "编辑对话实例") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = userText,
                        onValueChange = { userText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("你") },
                        minLines = 2,
                        maxLines = 5
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = assistantText,
                        onValueChange = { assistantText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("她") },
                        minLines = 3,
                        maxLines = 8
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = tags,
                        onValueChange = { tags = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("标签（逗号分隔）") }
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("标星", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(checked = starred, onCheckedChange = { starred = it })
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = userText.isNotBlank() && assistantText.isNotBlank(),
                    onClick = {
                        val updated = example.copy(
                            userText = userText.trim(),
                            assistantText = assistantText.trim(),
                            tags = tags.split(',', '，').map { it.trim() }.filter { it.isNotBlank() },
                            starred = starred
                        )
                        if (isNew) controller.addExample(updated) else controller.replaceExample(updated)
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
            title = { Text("导入 JSONL") },
            text = {
                Column {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it; errorText = null },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 5,
                        maxLines = 10,
                        placeholder = { Text("每行一个 JSON：\n{\"user\":\"…\",\"assistant\":\"…\",\"tags\":[\"日常\"],\"star\":true}") }
                    )
                    if (errorText != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(errorText!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    if (lines.isEmpty()) {
                        errorText = "没有可导入的行"
                        return@TextButton
                    }
                    val added = ArrayList<HerExample>()
                    for ((idx, line) in lines.withIndex()) {
                        val obj = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull()
                        if (obj == null) {
                            errorText = "第 ${idx + 1} 行不是 JSON 对象"
                            return@TextButton
                        }
                        val user = obj.get("user")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        val assistant = obj.get("assistant")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        if (user.isBlank() || assistant.isBlank()) {
                            errorText = "第 ${idx + 1} 行缺少 user 或 assistant"
                            return@TextButton
                        }
                        val tags = runCatching {
                            obj.getAsJsonArray("tags")?.mapNotNull {
                                it.takeIf { e -> !e.isJsonNull }?.asString
                            }.orEmpty()
                        }.getOrDefault(emptyList())
                        val star = obj.get("star")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
                        added += HerExample(
                            userText = user,
                            assistantText = assistant,
                            tags = tags,
                            starred = star
                        )
                    }
                    added.forEach(controller::addExample)
                    Toast.makeText(context, "已导入 ${added.size} 组实例", Toast.LENGTH_SHORT).show()
                    importDialog = false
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
private fun HerExampleCard(
    example: HerExample,
    onStar: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("你", fontSize = 11.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onStar, modifier = Modifier.size(36.dp)) {
                Icon(
                    if (example.starred) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (example.starred) "取消标星" else "标星",
                    tint = if (example.starred) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.Edit, contentDescription = "编辑", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除", modifier = Modifier.size(18.dp))
            }
        }
        Text(
            example.userText,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = colors.onSurface
        )
        Spacer(Modifier.height(8.dp))
        Text("她", fontSize = 11.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(3.dp))
        Text(
            example.assistantText,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = colors.onSurface
        )
        if (example.tags.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                example.tags.take(4).forEach { tag ->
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
                    Text("群聊：只回 @她", fontSize = 13.sp)
                    Text(
                        "群消息只留内存上下文，不写私聊记录、记忆和日记",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = groupEnabled, onCheckedChange = { groupEnabled = it })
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
        }
        Text(
            "QQ 官方接口需要 q.qq.com 的 AppID/AppSecret 并完成平台配置。主动消息受平台频率与用户开关限制；群聊只响应 @她，群消息不进入私聊数据库、记忆或日记。",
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
                        groupWhitelist = groupWhitelist.trim()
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
    var intervalHours by rememberSaveable {
        mutableIntStateOf((settings.activeIntervalMinutes / 60).coerceAtLeast(1))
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
                value = intervalHours.toString(),
                onValueChange = { intervalHours = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("主动间隔（小时，1–24）") },
                supportingText = { Text("距上次聊天和上次主动消息都超过这个时间") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = dailyLimit.toString(),
                onValueChange = { dailyLimit = it.filter(Char::isDigit).toIntOrNull() ?: 1 },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("每日上限（次，1–10）") },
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
                            activeIntervalMinutes = intervalHours.coerceIn(1, 24) * 60,
                            activeDailyLimit = dailyLimit.coerceIn(1, 10),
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
            Text("对话 ${state.messages.size} 条 · 记忆 ${state.memories.size} 条 · 日记 ${state.diaries.size} 篇 · 自述 ${state.selfVersions.size} 版", fontSize = 13.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "示例 ${state.examples.size} 组 · 人格 1 份",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(
            onClick = onExport,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("导出全部资料（ZIP）") }
        Text(
            "导出包包含人格、示例、聊天、记忆、日记和自述；不包含 API Key、QQ Secret 和本机密钥。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        TextButton(
            onClick = onImport,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("导入资料包") }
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
