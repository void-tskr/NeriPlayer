package com.dsh.unzip.ui.her

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PrologueHerScreen(
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    entryToken: Int = 0,
    entryBackdrop: Boolean = false
) {
    val context = LocalContext.current
    val controller = remember { PrologueHerController(context) }
    var tabIndex by rememberSaveable { mutableIntStateOf(HerTab.Chat.ordinal) }
    var subpage by rememberSaveable { mutableStateOf<String?>(null) }
    var input by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val tab = HerTab.entries.getOrElse(tabIndex) { HerTab.Chat }
    val imeVisible = WindowInsets.isImeVisible

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            controller.exportToUri(uri) { ok ->
                Toast.makeText(context, if (ok) "已导出她的资料" else "导出失败", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            controller.importFromUri(uri) { ok, message ->
                Toast.makeText(
                    context,
                    if (ok) "已导入，她的资料回来了" else (message ?: "导入失败"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { controller.dispose() }
    }
    BackHandler(enabled = true) {
        if (subpage != null) subpage = null else onExit()
    }
    // 每次真正进入“她”都回到默认对话；普通切换 tab / 旋转不触发。
    LaunchedEffect(entryToken) {
        tabIndex = HerTab.Chat.ordinal
        subpage = null
        input = ""
        confirmClear = false
    }
    LaunchedEffect(controller.loaded, controller.state.settings.backgroundEnabled) {
        if (!controller.loaded || !controller.state.settings.backgroundEnabled) return@LaunchedEffect
        while (isActive) {
            delay(10_000)
            controller.refreshFromDisk()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        HerRoomBackground(entryBackdrop = entryBackdrop)
        if (subpage != null) {
            HerSubpage(
                page = subpage!!,
                controller = controller,
                onBack = { subpage = null },
                onExport = {
                    exportLauncher.launch("序-她的资料-${java.time.LocalDate.now()}.zip")
                },
                onImport = {
                    importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }
            )
        } else {
            Column(Modifier.fillMaxSize()) {
                HerHeader(
                    controller = controller,
                    name = controller.state.persona.name.ifBlank { "她" },
                    onBack = onExit,
                    showClear = tab == HerTab.Chat && controller.state.messages.isNotEmpty(),
                    onClear = { confirmClear = true },
                    onAvatarClick = {
                        tabIndex = HerTab.Settings.ordinal
                        subpage = "persona"
                    }
                )
                HerErrorBanner(controller)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                        HerTab.Chat -> HerChatTab(
                            controller = controller,
                            input = input,
                            onInputChange = { input = it },
                            onSend = {
                                val text = input
                                if (text.isNotBlank()) {
                                    input = ""
                                    controller.sendMessage(text)
                                }
                            },
                            onStop = { controller.stopStreaming() },
                            onOpenAiSettings = {
                                tabIndex = HerTab.Settings.ordinal
                                subpage = "ai"
                            }
                        )
                        HerTab.Space -> HerSpaceTab(
                            controller = controller,
                            onOpenDiaryArchive = { subpage = "diary" }
                        )
                        HerTab.Memory -> HerMemoryTab(controller)
                        HerTab.Settings -> HerSettingsTab(
                            controller = controller,
                            onOpenSubpage = { subpage = it }
                        )
                    }
                }
                HerBottomChrome(
                    controller = controller,
                    tab = tab,
                    input = input,
                    onInputChange = { input = it },
                    onSend = {
                        val text = input
                        if (text.isNotBlank()) {
                            input = ""
                            controller.sendMessage(text)
                        }
                    },
                    onStop = { controller.stopStreaming() },
                    imeVisible = imeVisible,
                    onSelectTab = { selected ->
                        tabIndex = selected.ordinal
                        subpage = null
                    }
                )
            }
        }
    }

    if (confirmClear) {
        CleanAlertDialog(
            onDismissRequest = { confirmClear = false },
            confirmButton = {
                TextButton(onClick = {
                    controller.clearMessages()
                    confirmClear = false
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
            icon = null,
            title = { Text("清空对话？") },
            text = { Text("只清除聊天记录；她的记忆、日记、人格、设定和 API Key 都会保留。") },
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun HerHeader(
    controller: PrologueHerController,
    name: String,
    onBack: () -> Unit,
    showClear: Boolean,
    onClear: () -> Unit,
    onAvatarClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val configured = PrologueHerAi.isConfigured(controller.state)
    val status = when {
        controller.streaming -> "正在想…"
        controller.busyLabel != null -> controller.busyLabel!!
        !configured -> "未开启"
        else -> "在序里"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .height(64.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "返回",
                tint = colors.onSurfaceVariant
            )
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onAvatarClick),
            contentAlignment = Alignment.Center
        ) {
            HerAvatar(name = name, size = 36.dp, avatarBase64 = controller.state.persona.avatarBase64)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.headlineSmall,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(1.dp))
            Text(status, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        }
        if (showClear) {
            TextButton(onClick = onClear) {
                Text("清空", fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun HerBottomChrome(
    controller: PrologueHerController,
    tab: HerTab,
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    imeVisible: Boolean,
    onSelectTab: (HerTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
    ) {
        if (tab == HerTab.Chat) {
            HerComposer(
                input = input,
                onInputChange = onInputChange,
                onSend = onSend,
                onStop = onStop,
                streaming = controller.streaming,
                enabled = !controller.streaming
            )
        }
        if (!imeVisible) {
            HerDock(
                selected = tab,
                onSelected = onSelectTab,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun HerComposer(
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    streaming: Boolean,
    enabled: Boolean
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(colors.surfaceContainerHigh.copy(alpha = 0.90f))
            .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
            .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = input,
            onValueChange = onInputChange,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            enabled = enabled,
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface, lineHeight = 22.sp),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { inner ->
                Box {
                    if (input.isEmpty()) {
                        Text(
                            "说点什么……",
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                    inner()
                }
            }
        )
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (streaming) colors.surfaceContainerHighest else colors.primary)
                .clickable(
                    enabled = streaming || (enabled && input.isNotBlank()),
                    role = Role.Button,
                    onClick = { if (streaming) onStop() else onSend() }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (streaming) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.Send,
                contentDescription = if (streaming) "停止" else "发送",
                tint = if (streaming) colors.onSurfaceVariant else colors.onPrimary,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun HerChatTab(
    controller: PrologueHerController,
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onOpenAiSettings: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val messages = controller.state.messages
    val configured = PrologueHerAi.isConfigured(controller.state)
    val listState = rememberLazyListState()
    val maxBubbleWidth = (LocalConfiguration.current.screenWidthDp * 0.76f).dp
    val name = controller.state.persona.name.ifBlank { "她" }

    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length, controller.streaming) {
        if (messages.isNotEmpty()) {
            if (controller.streaming) {
                listState.scrollToItem(messages.lastIndex)
            } else {
                listState.animateScrollToItem(messages.lastIndex)
            }
        }
    }

    if (messages.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            HerAvatar(name = name, size = 76.dp, avatarBase64 = controller.state.persona.avatarBase64)
            Spacer(Modifier.height(18.dp))
            Text(
                if (configured) "她还没开口" else "她还没醒来",
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (configured) "说点什么，让她开始认识你"
                else "先在设定里连接一个模型，她才会回应你",
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (!configured) {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onOpenAiSettings) { Text("去设定") }
            }
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                val previous = messages.getOrNull(index - 1)
                val showDay = previous == null || !herSameDay(previous.createdAt, message.createdAt)
                val isMe = message.role == "user"
                Column(Modifier.fillMaxWidth()) {
                    if (showDay) {
                        Text(
                            herDayLabel(message.createdAt),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            fontSize = 11.5.sp,
                            color = colors.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start,
                        verticalAlignment = Alignment.Top
                    ) {
                        if (!isMe) {
                            val showAvatar = previous == null || previous.role != "assistant" || showDay
                            if (showAvatar) {
                                HerAvatar(name = name, size = 26.dp, avatarBase64 = controller.state.persona.avatarBase64)
                            } else {
                                Spacer(Modifier.width(26.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        Column(
                            modifier = Modifier.widthIn(max = maxBubbleWidth),
                            horizontalAlignment = if (isMe) Alignment.End else Alignment.Start
                        ) {
                            val shape = if (isMe) {
                                RoundedCornerShape(
                                    topStart = 20.dp, topEnd = 20.dp,
                                    bottomEnd = 6.dp, bottomStart = 20.dp
                                )
                            } else {
                                RoundedCornerShape(
                                    topStart = 20.dp, topEnd = 20.dp,
                                    bottomEnd = 20.dp, bottomStart = 6.dp
                                )
                            }
                            val bubbleColor = if (isMe) colors.secondaryContainer.copy(alpha = 0.95f)
                            else colors.surfaceContainerHigh.copy(alpha = 0.86f)
                            val content = message.content.ifBlank {
                                if (controller.streaming && index == messages.lastIndex && !isMe) "正在想…" else ""
                            }
                            Box(
                                modifier = Modifier
                                    .clip(shape)
                                    .background(bubbleColor)
                                    .then(
                                        if (!isMe) Modifier.border(
                                            0.5.dp,
                                            colors.outlineVariant.copy(alpha = 0.35f),
                                            shape
                                        ) else Modifier
                                    )
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    content,
                                    fontSize = 15.5.sp,
                                    lineHeight = 22.sp,
                                    color = if (isMe) colors.onSecondaryContainer else colors.onSurface
                                )
                            }
                            if (message.source == "qq" || message.proactive || message.content.isNotBlank()) {
                                Row(
                                    modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (message.source == "qq") {
                                        Text("QQ", fontSize = 10.sp, color = colors.onSurfaceVariant)
                                        Spacer(Modifier.width(5.dp))
                                    }
                                    if (message.proactive) {
                                        Text("她先开口", fontSize = 10.sp, color = colors.primary.copy(alpha = 0.8f))
                                        Spacer(Modifier.width(5.dp))
                                    }
                                    Text(herClock(message.createdAt), fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HerDiaryArchivePage(controller: PrologueHerController) {
    val colors = MaterialTheme.colorScheme
    val diaries = controller.state.diaries
        .filter { it.date.isNotBlank() }
        .sortedByDescending { it.date }
    var query by rememberSaveable { mutableStateOf("") }
    var expandedMonths by rememberSaveable { mutableStateOf("") }
    var expandedDiaries by rememberSaveable { mutableStateOf("") }
    fun toggle(csv: String, key: String): String {
        val set = csv.split('|').filter { it.isNotBlank() }.toMutableSet()
        if (!set.add(key)) set.remove(key)
        return set.joinToString("|")
    }
    fun monthLabel(key: String): String {
        val parts = key.split("-")
        val year = parts.getOrNull(0).orEmpty()
        val month = parts.getOrNull(1)?.toIntOrNull()
        return if (year.isNotBlank() && month != null) "${year}年${month}月" else key
    }

    val trimmedQuery = query.trim()
    val filtered = if (trimmedQuery.isEmpty()) {
        diaries
    } else {
        diaries.filter { it.date.contains(trimmedQuery) }
    }
    val grouped = filtered.groupBy { it.date.take(7) }.toList().sortedByDescending { it.first }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("按日期查找") },
                placeholder = { Text("如 2026-12 或 2026-12-18") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) }
            )
        }
        if (grouped.isEmpty()) {
            item {
                Text(
                    if (trimmedQuery.isEmpty()) "还没有日记" else "没有找到匹配日期的日记",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        }
        grouped.forEach { (month, entries) ->
            val monthSet = expandedMonths.split('|').filter { it.isNotBlank() }.toSet()
            val expanded = month in monthSet
            item(key = "month-$month") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedMonths = toggle(expandedMonths, month) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        monthLabel(month),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface
                    )
                    Spacer(Modifier.weight(1f))
                    Text("${entries.size} 篇", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                        contentDescription = if (expanded) "收起月份" else "展开月份",
                        tint = colors.onSurfaceVariant
                    )
                }
            }
            if (expanded) {
                items(entries, key = { it.id }) { diary ->
                    val openSet = expandedDiaries.split('|').filter { it.isNotBlank() }.toSet()
                    val open = diary.id in openSet
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedDiaries = toggle(expandedDiaries, diary.id) }
                            .padding(vertical = 6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                diary.date,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                if (open) "收起" else "展开",
                                fontSize = 11.5.sp,
                                color = colors.primary
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            diary.content,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = if (open) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HerSpaceTab(
    controller: PrologueHerController,
    onOpenDiaryArchive: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val state = controller.state
    val diaries = state.diaries
    val latestDiary = diaries.firstOrNull()
    val self = state.selfVersions.lastOrNull()
    val busy = controller.busyLabel != null || controller.streaming

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("她的空间", style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { controller.generateDiary() },
                    enabled = !busy
                ) { Text("写今天的日记") }
            }
        }
        item {
            HerGlassCard {
                if (latestDiary == null) {
                    Text("她还没有写日记", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "今晚让她把今天发生的事写下来，第一人称，只保存在这里。",
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = colors.onSurfaceVariant
                    )
                } else {
                    Text(
                        latestDiary.date,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        letterSpacing = (-0.6).sp
                    )
                    Spacer(Modifier.height(2.dp))
                    Text("她的日记", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(
                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                    listOf(colors.primary.copy(alpha = 0.28f), Color.Transparent)
                                )
                            )
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        latestDiary.content,
                        fontSize = 15.5.sp,
                        lineHeight = 26.sp,
                        color = colors.onSurface
                    )
                }
            }
        }
        item {
            HerGlassCard(modifier = Modifier.clickable { onOpenDiaryArchive() }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "日记归档",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface
                        )
                        Text(
                            "共 ${diaries.size} 篇 · 按月份查看",
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Text("查看", color = colors.primary, fontSize = 13.sp)
                }
            }
        }
        item {
            HerGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("她眼中的自己", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Spacer(Modifier.width(8.dp))
                    if (state.selfVersions.isNotEmpty()) {
                        Text(
                            "v${state.selfVersions.size}",
                            fontSize = 10.5.sp,
                            color = colors.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(colors.secondaryContainer.copy(alpha = 0.85f))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { controller.generateSelf() },
                        enabled = !busy
                    ) { Text("更新自述") }
                }
                if (self == null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "她还没有写下对自己的认识。",
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariant
                    )
                } else {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        self.content,
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        color = colors.onSurface
                    )
                }
            }
        }
    }

    val pending = controller.pendingSelfContent
    if (pending != null) {
        val old = self?.content.orEmpty()
        CleanAlertDialog(
            onDismissRequest = { controller.discardPendingSelf() },
            title = { Text("她眼中的自己") },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text("现在的自述", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(old.ifBlank { "（暂无）" }, fontSize = 13.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                    Text("新的自述", fontSize = 11.5.sp, color = colors.primary)
                    Spacer(Modifier.height(4.dp))
                    Text(pending, fontSize = 14.sp, lineHeight = 22.sp, color = colors.onSurface)
                }
            },
            confirmButton = {
                TextButton(onClick = { controller.applyPendingSelf() }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { controller.discardPendingSelf() }) { Text("先不要") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun HerMemoryTab(controller: PrologueHerController) {
    val colors = MaterialTheme.colorScheme
    val state = controller.state
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("all") }
    var memoryDialog by remember { mutableStateOf<HerMemory?>(null) }
    val busy = controller.busyLabel != null || controller.streaming
    val activeMemories = state.memories.filter {
        it.revokedAt == null && it.supersededBy.isNullOrBlank()
    }
    val filtered = activeMemories
        .filter { kind == "all" || it.kind == kind }
        .filter {
            query.isBlank() || it.content.contains(query, ignoreCase = true)
        }
        .sortedByDescending { it.updatedAt }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("她记得的", style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
                    Text(
                        "${activeMemories.size} 件事",
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        "主动消息只引用已确认的记忆",
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant
                    )
                }
                IconButton(onClick = { memoryDialog = HerMemory() }) {
                    Icon(Icons.Outlined.Add, contentDescription = "添加记忆", tint = colors.onSurfaceVariant)
                }
                TextButton(onClick = { controller.extractMemories() }, enabled = !busy) {
                    Text("整理记忆")
                }
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜索记忆") },
                leadingIcon = {
                    Icon(Icons.Outlined.Search, contentDescription = null)
                },
                shape = RoundedCornerShape(18.dp)
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HerChip("全部", kind == "all", { kind = "all" })
                HerKindLabels.forEach { (key, label) ->
                    HerChip(label, kind == key, { kind = key })
                }
            }
        }
        if (filtered.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        if (activeMemories.isEmpty()) "她还没记住什么" else "没有找到相关记忆",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (activeMemories.isEmpty()) "聊几句，或者点“整理记忆”" else "换个关键词或筛选条件",
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { memory ->
                HerMemoryCard(memory = memory, onClick = { memoryDialog = memory })
            }
        }
    }

    memoryDialog?.let { editing ->
        HerMemoryDialog(
            memory = editing,
            isNew = activeMemories.none { it.id == editing.id },
            onDismiss = { memoryDialog = null },
            onSave = { content, dialogKind, importance, confirmed ->
                if (activeMemories.none { it.id == editing.id }) {
                    controller.addMemory(content, dialogKind, importance, confirmed)
                } else {
                    controller.updateMemory(editing.id, content, dialogKind, importance, confirmed)
                }
                memoryDialog = null
            },
            onDelete = {
                controller.deleteMemory(editing.id)
                memoryDialog = null
            }
        )
    }
}

@Composable
private fun HerMemoryCard(memory: HerMemory, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surfaceContainerLow.copy(alpha = 0.58f))
            .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Text(
            "“",
            fontSize = 30.sp,
            lineHeight = 26.sp,
            color = colors.primary.copy(alpha = 0.25f)
        )
        Text(
            memory.content,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            color = colors.onSurface
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                HerKindLabels[memory.kind] ?: "记忆",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(colors.secondaryContainer.copy(alpha = 0.7f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "重要度 ${memory.importance}",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.width(8.dp))
            Text(
                if (memory.userConfirmed) "已确认" else "未确认",
                fontSize = 10.5.sp,
                color = if (memory.userConfirmed) colors.primary else colors.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(herShortDate(memory.updatedAt), fontSize = 10.5.sp, color = colors.onSurfaceVariant)
        }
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
        title = { Text(if (isNew) "添加记忆" else "这件事") },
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
            ) {
                Text("保存")
            }
        },
        neutralButton = if (!isNew) {
            {
                TextButton(onClick = onDelete) { Text("删除", color = colors.error) }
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

@Composable
private fun HerSettingsTab(
    controller: PrologueHerController,
    onOpenSubpage: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val state = controller.state
    val persona = state.persona
    val configured = PrologueHerAi.isConfigured(state)
    val qq = state.settings.qq
    val name = persona.name.ifBlank { "她" }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HerGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HerAvatar(name = name, size = 64.dp, avatarBase64 = controller.state.persona.avatarBase64)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            persona.identity.ifBlank { "她还没有写下自己是谁" },
                            fontSize = 12.5.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        item {
            HerGlassCard {
                HerSettingRow(
                    icon = Icons.Outlined.Cloud,
                    title = "AI 连接",
                    subtitle = if (configured) "已开启 · ${state.settings.cloud.model}" else "未开启 · 先填写 Base URL / Key / 模型",
                    onClick = { onOpenSubpage("ai") }
                )
                HerSettingRow(
                    icon = Icons.Outlined.Person,
                    title = "人格",
                    subtitle = if (persona.identity.isBlank()) "名称、身份、性格、边界" else persona.identity.take(40),
                    onClick = { onOpenSubpage("persona") }
                )
                HerSettingRow(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    title = "风格样本",
                    subtitle = "${state.dialogueSamples.count { it.reviewStatus == "approved" }} 条已通过 · ${state.dialogueSamples.count { it.reviewStatus == "candidate" }} 条候选",
                    onClick = { onOpenSubpage("examples") }
                )
                HerSettingRow(
                    icon = Icons.Outlined.AlternateEmail,
                    title = "QQ 机器人",
                    subtitle = if (qq.enabled && qq.appId.isNotBlank()) "已配置 · 官方机器人" else "未连接 · 可选通道",
                    onClick = { onOpenSubpage("qq") }
                )
                HerSettingRow(
                    icon = Icons.Outlined.Notifications,
                    title = "主动提醒",
                    subtitle = "久未联系时主动找你 · 序内通知 / QQ",
                    onClick = {
                        val enable = !state.settings.activeEnabled
                        controller.saveSettings(
                            state.settings.copy(
                                activeEnabled = enable,
                                backgroundEnabled = if (enable) true else state.settings.backgroundEnabled
                            )
                        )
                    },
                    trailing = {
                        Switch(
                            checked = state.settings.activeEnabled,
                            onCheckedChange = { enable ->
                                controller.saveSettings(
                                    state.settings.copy(
                                        activeEnabled = enable,
                                        backgroundEnabled = if (enable) true else state.settings.backgroundEnabled
                                    )
                                )
                            }
                        )
                    }
                )
                HerSettingRow(
                    icon = Icons.Outlined.Notifications,
                    title = "提醒频率",
                    subtitle = "每 ${if (state.settings.activeIntervalMinutes % 60 == 0) "${state.settings.activeIntervalMinutes / 60} 小时" else "${state.settings.activeIntervalMinutes} 分钟"} · 每日 ${state.settings.activeDailyLimit} 次 · 免打扰 ${state.settings.activeQuietStart}:00–${state.settings.activeQuietEnd}:00",
                    onClick = { onOpenSubpage("active") }
                )
                HerSettingRow(
                    icon = Icons.Outlined.Refresh,
                    title = "保持在线",
                    subtitle = "常驻服务 · QQ / 主动提醒需要",
                    onClick = {
                        controller.saveSettings(
                            state.settings.copy(backgroundEnabled = !state.settings.backgroundEnabled)
                        )
                    },
                    trailing = {
                        Switch(
                            checked = state.settings.backgroundEnabled,
                            onCheckedChange = {
                                controller.saveSettings(
                                    state.settings.copy(backgroundEnabled = it)
                                )
                            }
                        )
                    }
                )
                HerSettingRow(
                    icon = Icons.Outlined.BugReport,
                    title = "调试日志",
                    subtitle = "每轮链路 / 样本注入模式 / 导出",
                    onClick = { onOpenSubpage("debug") }
                )
                HerSettingRow(
                    icon = Icons.Outlined.Save,
                    title = "数据",
                    subtitle = "导出 / 导入全部资料（不含 API Key）",
                    onClick = { onOpenSubpage("data") }
                )
            }
        }
        item {
            Text(
                "她的聊天、记忆和日记只保存在这个手机上。\n导出时不包含 API Key 与 QQ Secret。",
                fontSize = 11.5.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant.copy(alpha = 0.85f),
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}
