package com.dsh.unzip.ui.notes

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Redo
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StrikethroughS
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.dsh.unzip.ui.ProloguePrivateAuth
import com.dsh.unzip.ui.ProloguePrivateLockScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class NoteSaveState { SAVED, SAVING, FAILED }

private enum class NoteExportKind { MARKDOWN, TXT }

private enum class NoteSecretAction { EXPORT_MD, EXPORT_TXT, COPY, SHARE }

private data class EditorSnapshot(val title: String, val body: String)

private data class NoteDraftKey(
    val title: String,
    val body: String,
    val pinned: Boolean,
    val locked: Boolean,
    val folderId: String?,
    val tagIds: List<String>
)

/**
 * 笔记编辑器（笔记 tab 内的二级页面，由 [PrologueNotesScreen] 以状态切换的方式打开）。
 *
 * - 自动保存：标题/正文/整理状态变化后 600ms 落盘，返回时强制保存；
 * - 预览：在同一张玻璃卡片内渲染 Markdown，点待办会同步回正文；
 * - 撤销/重做：按 700ms 空闲生成快照；
 * - 工具条只在 IME 可见时出现，外层用 imePadding 让它贴在键盘上方。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrologueNotesEditorPane(
    initial: Note,
    initiallyNew: Boolean,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    var meta by remember(initial.meta.id) { mutableStateOf(initial.meta) }
    var title by remember(initial.meta.id) {
        mutableStateOf(TextFieldValue(initial.meta.title, TextRange(initial.meta.title.length)))
    }
    var body by remember(initial.meta.id) {
        mutableStateOf(TextFieldValue(initial.body, TextRange(initial.body.length)))
    }
    var preview by remember { mutableStateOf(false) }
    var isNew by remember { mutableStateOf(initiallyNew) }
    var saveState by remember { mutableStateOf(NoteSaveState.SAVED) }
    var exiting by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var savedKey by remember {
        mutableStateOf(
            NoteDraftKey(
                title = initial.meta.title,
                body = initial.body,
                pinned = initial.meta.pinned,
                locked = initial.meta.locked,
                folderId = initial.meta.folderId,
                tagIds = initial.meta.tagIds
            )
        )
    }

    var showMore by remember { mutableStateOf(false) }
    var showMoveSheet by remember { mutableStateOf(false) }
    var showTagSheet by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showLockSetup by remember { mutableStateOf(false) }
    var showHeadingMenu by remember { mutableStateOf(false) }
    var secretAction by remember { mutableStateOf<NoteSecretAction?>(null) }

    var exportKind by remember { mutableStateOf(NoteExportKind.MARKDOWN) }
    var exportUri by remember { mutableStateOf<Uri?>(null) }
    val markdownExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> if (uri != null) exportUri = uri }
    val txtExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> if (uri != null) exportUri = uri }

    val undoStack = remember { mutableStateListOf<EditorSnapshot>() }
    val redoStack = remember { mutableStateListOf<EditorSnapshot>() }
    var lastCommitted by remember {
        mutableStateOf(EditorSnapshot(initial.meta.title, initial.body))
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val mediaId = PrologueNotesStore.importImage(context, uri)
                if (mediaId == null) {
                    Toast.makeText(context, "图片导入失败", Toast.LENGTH_SHORT).show()
                } else {
                    redoStack.clear()
                    body = insertNoteImage(body, mediaId)
                }
            }
        }
    }

    val draftKey = NoteDraftKey(
        title = title.text,
        body = body.text,
        pinned = meta.pinned,
        locked = meta.locked,
        folderId = meta.folderId,
        tagIds = meta.tagIds
    )

    fun currentNote(): Note {
        val text = body.text
        return Note(
            meta = meta.copy(
                title = title.text,
                wordCount = noteWordCount(text),
                excerpt = noteExcerpt(text),
                mediaIds = noteMediaIds(text)
            ),
            body = text
        )
    }

    suspend fun persistCurrent(): Boolean {
        if (deleting) return false
        val text = body.text
        val newMeta = meta.copy(
            title = title.text,
            updatedAt = System.currentTimeMillis(),
            wordCount = noteWordCount(text),
            excerpt = noteExcerpt(text),
            mediaIds = noteMediaIds(text)
        )
        val ok = PrologueNotesStore.saveNote(context, Note(newMeta, text))
        if (ok) {
            meta = newMeta
            savedKey = NoteDraftKey(
                title = title.text,
                body = text,
                pinned = newMeta.pinned,
                locked = newMeta.locked,
                folderId = newMeta.folderId,
                tagIds = newMeta.tagIds
            )
            isNew = false
            saveState = NoteSaveState.SAVED
        }
        return ok
    }

    fun retrySave() {
        if (saveState == NoteSaveState.SAVING) return
        saveState = NoteSaveState.SAVING
        scope.launch {
            if (!persistCurrent()) saveState = NoteSaveState.FAILED
        }
    }

    fun requestExit() {
        if (preview) {
            preview = false
            return
        }
        if (deleting || exiting) return
        if (isNew && title.text.isBlank() && body.text.isBlank()) {
            onBack()
            return
        }
        val currentKey = NoteDraftKey(
            title = title.text,
            body = body.text,
            pinned = meta.pinned,
            locked = meta.locked,
            folderId = meta.folderId,
            tagIds = meta.tagIds
        )
        if (currentKey == savedKey) {
            onBack()
            return
        }
        exiting = true
        saveState = NoteSaveState.SAVING
        scope.launch {
            if (persistCurrent()) {
                onBack()
            } else {
                exiting = false
                saveState = NoteSaveState.FAILED
            }
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val previous = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(EditorSnapshot(title.text, body.text))
        title = TextFieldValue(previous.title, TextRange(previous.title.length))
        body = TextFieldValue(previous.body, TextRange(previous.body.length))
        lastCommitted = previous
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(EditorSnapshot(title.text, body.text))
        title = TextFieldValue(next.title, TextRange(next.title.length))
        body = TextFieldValue(next.body, TextRange(next.body.length))
        lastCommitted = next
    }

    fun performSecretAction(action: NoteSecretAction) {
        val note = currentNote()
        when (action) {
            NoteSecretAction.EXPORT_MD -> {
                exportKind = NoteExportKind.MARKDOWN
                markdownExportLauncher.launch(noteExportFileName(note.meta.title, "md"))
            }
            NoteSecretAction.EXPORT_TXT -> {
                exportKind = NoteExportKind.TXT
                txtExportLauncher.launch(noteExportFileName(note.meta.title, "txt"))
            }
            NoteSecretAction.COPY -> {
                copyPlainText(context, notePlainText(note))
                Toast.makeText(context, "已复制全文", Toast.LENGTH_SHORT).show()
            }
            NoteSecretAction.SHARE -> sharePlainText(context, notePlainText(note))
        }
    }

    fun requestSecretAwareAction(action: NoteSecretAction) {
        if (meta.locked) {
            secretAction = action
        } else {
            performSecretAction(action)
        }
    }

    fun toggleLock() {
        showMore = false
        if (meta.locked) {
            meta = meta.copy(locked = false)
            return
        }
        if (ProloguePrivateAuth.hasPassword(context)) {
            meta = meta.copy(locked = true)
        } else {
            showLockSetup = true
        }
    }

    BackHandler { requestExit() }

    // 600ms 自动保存；新笔记在完全空白时不落盘。
    LaunchedEffect(draftKey, deleting) {
        if (deleting) return@LaunchedEffect
        if (draftKey == savedKey) return@LaunchedEffect
        if (isNew && title.text.isBlank() && body.text.isBlank()) return@LaunchedEffect
        saveState = NoteSaveState.SAVING
        delay(600)
        if (!persistCurrent()) saveState = NoteSaveState.FAILED
    }

    // 撤销/重做快照：输入停顿 700ms 后记录一次。
    LaunchedEffect(draftKey.title, draftKey.body) {
        if (draftKey.title == lastCommitted.title && draftKey.body == lastCommitted.body) {
            return@LaunchedEffect
        }
        delay(700)
        val now = EditorSnapshot(title.text, body.text)
        if (now.title == lastCommitted.title && now.body == lastCommitted.body) {
            return@LaunchedEffect
        }
        undoStack.add(lastCommitted)
        while (undoStack.size > 100) undoStack.removeAt(0)
        redoStack.clear()
        lastCommitted = now
    }

    LaunchedEffect(exportUri) {
        val uri = exportUri ?: return@LaunchedEffect
        exportUri = null
        val note = currentNote()
        val text = if (exportKind == NoteExportKind.MARKDOWN) noteMarkdown(note) else notePlainText(note)
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(text.toByteArray(Charsets.UTF_8))
                } ?: error("无法打开导出文件")
                true
            }.getOrDefault(false)
        }
        Toast.makeText(
            context,
            if (ok) "已导出" else "导出失败",
            Toast.LENGTH_SHORT
        ).show()
    }

    val imeVisible = WindowInsets.isImeVisible
    DisposableEffect(Unit) {
        com.dsh.unzip.ui.PrologueChrome.hideBottomChrome = true
        onDispose { com.dsh.unzip.ui.PrologueChrome.hideBottomChrome = false }
    }
    val colors = MaterialTheme.colorScheme
    val statusText = when (saveState) {
        NoteSaveState.SAVING -> "保存中…"
        NoteSaveState.FAILED -> "保存失败，点此重试"
        NoteSaveState.SAVED -> "已保存 · ${noteWordCount(body.text)} 字"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .then(if (imeVisible) Modifier else Modifier.navigationBarsPadding())
            .imePadding()
            .padding(bottom = if (imeVisible) 0.dp else 12.dp)
            .padding(horizontal = 20.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        ) {
            IconButton(onClick = { requestExit() }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
            Text(
                statusText,
                fontSize = 12.sp,
                color = if (saveState == NoteSaveState.FAILED) colors.error else colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = saveState == NoteSaveState.FAILED) { retrySave() }
                    .padding(horizontal = 6.dp)
            )
            IconButton(onClick = {
                if (preview) {
                    preview = false
                } else {
                    keyboardController?.hide()
                    preview = true
                }
            }) {
                Icon(
                    if (preview) Icons.Outlined.Edit else Icons.Outlined.Visibility,
                    contentDescription = if (preview) "编辑" else "预览"
                )
            }
            IconButton(onClick = { showMore = true }) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "更多")
            }
        }
        Spacer(Modifier.height(4.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            MiuixSettingsSectionCard(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    if (preview) {
                        if (title.text.isNotBlank()) {
                            Text(
                                title.text,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 30.sp
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        if (body.text.isBlank()) {
                            Text(
                                "还没有内容",
                                fontSize = 16.sp,
                                color = colors.onSurfaceVariant
                            )
                        } else {
                            NoteMarkdownPreview(
                                source = body.text,
                                onSourceChange = { newBody ->
                                    redoStack.clear()
                                    body = TextFieldValue(newBody, TextRange(newBody.length))
                                }
                            )
                        }
                    } else {
                        BasicTextField(
                            value = title,
                            onValueChange = {
                                if (redoStack.isNotEmpty()) redoStack.clear()
                                title = it
                            },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 20.sp,
                                lineHeight = 28.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface
                            ),
                            cursorBrush = SolidColor(colors.primary),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                Box {
                                    if (title.text.isEmpty()) {
                                        Text(
                                            "标题",
                                            fontSize = 20.sp,
                                            lineHeight = 28.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onSurfaceVariant.copy(alpha = 0.55f)
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                        Spacer(Modifier.height(8.dp))
                        BasicTextField(
                            value = body,
                            onValueChange = {
                                if (redoStack.isNotEmpty()) redoStack.clear()
                                body = it
                            },
                            textStyle = TextStyle(
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                                color = colors.onSurface
                            ),
                            cursorBrush = SolidColor(colors.primary),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                Box {
                                    if (body.text.isEmpty()) {
                                        Text(
                                            "开始写…",
                                            fontSize = 16.sp,
                                            lineHeight = 24.sp,
                                            color = colors.onSurfaceVariant.copy(alpha = 0.55f)
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                }
            }
        }

        if (!preview && imeVisible) {
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = colors.surfaceContainerHigh.copy(alpha = 0.92f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp)
                ) {
                    NoteToolbarButton(
                        icon = Icons.Outlined.Undo,
                        description = "撤销",
                        enabled = undoStack.isNotEmpty(),
                        onClick = { undo() }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.Redo,
                        description = "重做",
                        enabled = redoStack.isNotEmpty(),
                        onClick = { redo() }
                    )
                    Box {
                        NoteToolbarButton(
                            icon = Icons.Outlined.Title,
                            description = "标题级别",
                            onClick = { showHeadingMenu = true }
                        )
                        DropdownMenu(
                            expanded = showHeadingMenu,
                            onDismissRequest = { showHeadingMenu = false }
                        ) {
                            for (level in 1..3) {
                                DropdownMenuItem(
                                    text = { Text("标题 $level") },
                                    onClick = {
                                        showHeadingMenu = false
                                        redoStack.clear()
                                        body = setNoteHeading(body, level)
                                    }
                                )
                            }
                        }
                    }
                    NoteToolbarButton(
                        icon = Icons.Outlined.FormatBold,
                        description = "加粗",
                        onClick = {
                            redoStack.clear()
                            body = wrapNoteSelection(body, "**", "**")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.FormatItalic,
                        description = "斜体",
                        onClick = {
                            redoStack.clear()
                            body = wrapNoteSelection(body, "*", "*")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.StrikethroughS,
                        description = "删除线",
                        onClick = {
                            redoStack.clear()
                            body = wrapNoteSelection(body, "~~", "~~")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.FormatListBulleted,
                        description = "无序列表",
                        onClick = {
                            redoStack.clear()
                            body = prefixNoteLine(body, "- ")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.FormatListNumbered,
                        description = "有序列表",
                        onClick = {
                            redoStack.clear()
                            body = prefixNoteLine(body, "1. ")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.CheckBox,
                        description = "待办",
                        onClick = {
                            redoStack.clear()
                            body = prefixNoteLine(body, "- [ ] ")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.FormatQuote,
                        description = "引用",
                        onClick = {
                            redoStack.clear()
                            body = prefixNoteLine(body, "> ")
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.Code,
                        description = "代码块",
                        onClick = {
                            redoStack.clear()
                            body = insertNoteCodeBlock(body)
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.HorizontalRule,
                        description = "分割线",
                        onClick = {
                            redoStack.clear()
                            body = insertNoteDivider(body)
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.Link,
                        description = "链接",
                        onClick = {
                            redoStack.clear()
                            body = insertNoteLink(body)
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.Image,
                        description = "图片",
                        onClick = {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    )
                    NoteToolbarButton(
                        icon = Icons.Outlined.CalendarToday,
                        description = "日期",
                        onClick = {
                            redoStack.clear()
                            body = insertTextAtCursor(
                                body,
                                SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                            )
                        }
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showMore) {
        NotesSheet(
            onDismissRequest = { showMore = false },
            title = "笔记操作"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                NoteSheetSectionLabel("整理")
                NotesSheetRow(
                    text = if (meta.pinned) "取消置顶" else "置顶",
                    icon = Icons.Outlined.PushPin,
                    onClick = {
                        meta = meta.copy(pinned = !meta.pinned)
                        showMore = false
                    }
                )
                NotesSheetRow(
                    text = "移动到分类",
                    icon = Icons.Outlined.Folder,
                    onClick = {
                        showMore = false
                        showMoveSheet = true
                    }
                )
                NotesSheetRow(
                    text = "标签",
                    icon = Icons.Outlined.Label,
                    onClick = {
                        showMore = false
                        showTagSheet = true
                    }
                )
                NotesSheetRow(
                    text = if (meta.locked) "取消私密" else "设为私密",
                    icon = if (meta.locked) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                    onClick = { toggleLock() }
                )
                NoteSheetSectionLabel("导出")
                NotesSheetRow(
                    text = "导出 Markdown",
                    icon = Icons.Outlined.Description,
                    onClick = {
                        showMore = false
                        requestSecretAwareAction(NoteSecretAction.EXPORT_MD)
                    }
                )
                NotesSheetRow(
                    text = "导出 TXT",
                    icon = Icons.Outlined.Description,
                    onClick = {
                        showMore = false
                        requestSecretAwareAction(NoteSecretAction.EXPORT_TXT)
                    }
                )
                NotesSheetRow(
                    text = "复制全文",
                    icon = Icons.Outlined.ContentCopy,
                    onClick = {
                        showMore = false
                        requestSecretAwareAction(NoteSecretAction.COPY)
                    }
                )
                NotesSheetRow(
                    text = "分享",
                    icon = Icons.Outlined.Share,
                    onClick = {
                        showMore = false
                        requestSecretAwareAction(NoteSecretAction.SHARE)
                    }
                )
                Spacer(Modifier.height(8.dp))
                NotesSheetRow(
                    text = "删除",
                    icon = Icons.Outlined.Delete,
                    tint = colors.error,
                    onClick = {
                        showMore = false
                        showDeleteConfirm = true
                    }
                )
            }
        }
    }

    if (showMoveSheet) {
        PrologueNotesFolderPickerSheet(
            selectedFolderId = meta.folderId,
            onDismiss = { showMoveSheet = false },
            onPick = { folderId -> meta = meta.copy(folderId = folderId) }
        )
    }

    if (showTagSheet) {
        PrologueNotesTagSheet(
            selectedTagIds = meta.tagIds.toSet(),
            onDismiss = { showTagSheet = false },
            onToggle = { tagId ->
                meta = meta.copy(
                    tagIds = if (tagId in meta.tagIds) meta.tagIds - tagId
                    else meta.tagIds + tagId
                )
            },
            onTagDeleted = { tagId ->
                meta = meta.copy(tagIds = meta.tagIds.filter { it != tagId })
            }
        )
    }

    if (showLockSetup) {
        ProloguePrivateLockScreen(
            onCancel = { showLockSetup = false },
            onUnlocked = {
                showLockSetup = false
                meta = meta.copy(locked = true)
            }
        )
    }

    if (showDeleteConfirm) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除笔记") },
            text = {
                Text(
                    if (title.text.isBlank()) "把这篇笔记移到回收站？"
                    else "把「${title.text}」移到回收站？可以在回收站恢复。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    if (isNew) {
                        deleting = true
                        onDeleted()
                    } else {
                        deleting = true
                        scope.launch {
                            val count = PrologueNotesStore.softDelete(context, listOf(meta.id))
                            if (count > 0) {
                                Toast.makeText(context, "已移到回收站", Toast.LENGTH_SHORT).show()
                                onDeleted()
                            } else {
                                deleting = false
                                Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }) { Text("删除", color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            }
        )
    }

    val pendingSecret = secretAction
    if (pendingSecret != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { secretAction = null },
            title = { Text("导出私密笔记") },
            text = {
                Text("这篇笔记是私密笔记。继续会把明文内容写入系统文件、剪贴板或分享给其它应用。")
            },
            confirmButton = {
                TextButton(onClick = {
                    secretAction = null
                    performSecretAction(pendingSecret)
                }) { Text("继续") }
            },
            dismissButton = {
                TextButton(onClick = { secretAction = null }) { Text("取消") }
            }
        )
    }
}

/** 工具条上的一个小按钮：44dp 触区、24dp 图标，禁用时降低透明度。 */
@Composable
private fun NoteToolbarButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                alpha = if (enabled) 1f else 0.35f
            ),
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 弹层分组的标题（「整理」「导出」）。 */
@Composable
private fun NoteSheetSectionLabel(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 2.dp)
    )
}

// ---------------- Markdown 插入工具（纯函数） ----------------

private fun insertTextAtCursor(
    field: TextFieldValue,
    insert: String,
    cursorOffset: Int = insert.length
): TextFieldValue {
    val start = field.selection.min.coerceIn(0, field.text.length)
    val end = field.selection.max.coerceIn(0, field.text.length)
    val newText = field.text.replaceRange(start, end, insert)
    val cursor = (start + cursorOffset).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(cursor))
}

private fun wrapNoteSelection(field: TextFieldValue, prefix: String, suffix: String): TextFieldValue {
    val start = field.selection.min.coerceIn(0, field.text.length)
    val end = field.selection.max.coerceIn(0, field.text.length)
    val selected = field.text.substring(start, end)
    val insert = if (selected.isEmpty()) {
        prefix + suffix
    } else {
        prefix + selected + suffix
    }
    val cursor = if (selected.isEmpty()) {
        start + prefix.length
    } else {
        start + insert.length
    }
    val newText = field.text.replaceRange(start, end, insert)
    return TextFieldValue(newText, TextRange(cursor.coerceIn(0, newText.length)))
}

private fun prefixNoteLine(field: TextFieldValue, prefix: String): TextFieldValue {
    val text = field.text
    val position = field.selection.min.coerceIn(0, text.length)
    val lineStart = if (position == 0) 0 else text.lastIndexOf('\n', position - 1) + 1
    val newText = text.substring(0, lineStart) + prefix + text.substring(lineStart)
    val cursor = (position + prefix.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(cursor))
}

private fun setNoteHeading(field: TextFieldValue, level: Int): TextFieldValue {
    val text = field.text
    val position = field.selection.min.coerceIn(0, text.length)
    val lineStart = if (position == 0) 0 else text.lastIndexOf('\n', position - 1) + 1
    val lineEnd = text.indexOf('\n', position).let { if (it < 0) text.length else it }
    val line = text.substring(lineStart, lineEnd)
    val stripped = line.replace(Regex("^#{1,6}\\s+"), "")
    val newLine = "#".repeat(level.coerceIn(1, 6)) + " " + stripped
    val newText = text.replaceRange(lineStart, lineEnd, newLine)
    val cursor = (position + newLine.length - line.length).coerceIn(
        lineStart,
        lineStart + newLine.length
    )
    return TextFieldValue(newText, TextRange(cursor))
}

private fun insertNoteLink(field: TextFieldValue): TextFieldValue {
    val start = field.selection.min.coerceIn(0, field.text.length)
    val end = field.selection.max.coerceIn(0, field.text.length)
    val selected = field.text.substring(start, end)
    val insert = if (selected.isEmpty()) "[]()" else "[$selected]()"
    val cursor = if (selected.isEmpty()) {
        start + 1
    } else {
        start + 1 + selected.length + 2
    }
    val newText = field.text.replaceRange(start, end, insert)
    return TextFieldValue(newText, TextRange(cursor.coerceIn(0, newText.length)))
}

private fun insertNoteCodeBlock(field: TextFieldValue): TextFieldValue {
    val start = field.selection.min.coerceIn(0, field.text.length)
    val end = field.selection.max.coerceIn(0, field.text.length)
    val selected = field.text.substring(start, end)
    val insert = if (selected.isBlank()) {
        "```\n\n```"
    } else {
        "```\n$selected\n```"
    }
    val cursor = if (selected.isBlank()) start + 4 else start + insert.length
    val newText = field.text.replaceRange(start, end, insert)
    return TextFieldValue(newText, TextRange(cursor.coerceIn(0, newText.length)))
}

private fun insertNoteDivider(field: TextFieldValue): TextFieldValue {
    val position = field.selection.min.coerceIn(0, field.text.length)
    val needLeadingNewline = position > 0 && field.text[position - 1] != '\n'
    val insert = (if (needLeadingNewline) "\n" else "") + "---\n"
    val newText = field.text.replaceRange(position, position, insert)
    val cursor = (position + insert.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(cursor))
}

private fun insertNoteImage(field: TextFieldValue, mediaId: String): TextFieldValue {
    val position = field.selection.min.coerceIn(0, field.text.length)
    val needLeadingNewline = position > 0 && field.text[position - 1] != '\n'
    val insert = (if (needLeadingNewline) "\n" else "") +
        "![图片](${noteMediaTarget(mediaId)})\n"
    val newText = field.text.replaceRange(position, position, insert)
    val cursor = (position + insert.length).coerceIn(0, newText.length)
    return TextFieldValue(newText, TextRange(cursor))
}

/** 导出文件名：清掉路径/非法字符，空标题回退成「笔记」。 */
private fun noteExportFileName(title: String, extension: String): String {
    val base = title.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_")
        .take(60)
        .ifBlank { "笔记" }
    return "$base.$extension"
}
