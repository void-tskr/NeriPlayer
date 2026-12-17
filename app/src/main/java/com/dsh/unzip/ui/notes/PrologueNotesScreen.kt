package com.dsh.unzip.ui.notes

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.unzip.ui.PrologueChrome
import com.dsh.unzip.ui.ProloguePrivateLockScreen
import com.dsh.unzip.ui.PrologueRefresh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 顶部分类筛选状态。 */
private sealed interface NotesFolderFilter {
    object All : NotesFolderFilter
    object Unfiled : NotesFolderFilter
    data class Folder(val id: String) : NotesFolderFilter
}

/** 排序方式。置顶始终排在前面。 */
private enum class NotesSortMode(val label: String) {
    UPDATED("最近编辑"),
    CREATED("最近创建"),
    TITLE("标题 A→Z")
}

/**
 * 笔记首页（dock 的「笔记」tab）。列表、搜索、分类/标签筛选、多选、排序与显示，
 * 以及同样在内部用状态切换的编辑器都在这里。编辑器打开时保留 dock，键盘弹出由
 * 编辑器自己的 imePadding 和 dock 的 IME 让位逻辑处理。
 */
@Composable
internal fun PrologueNotesScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val searchFocusRequester = remember { FocusRequester() }

    var snapshot by remember {
        mutableStateOf(NotesSnapshot(emptyList(), emptyList(), emptyList()))
    }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }

    var folderFilter by remember { mutableStateOf<NotesFolderFilter>(NotesFolderFilter.All) }
    var tagFilters by remember { mutableStateOf<Set<String>>(emptySet()) }
    var sortMode by remember { mutableStateOf(NotesSortMode.UPDATED) }
    var gridMode by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }

    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<NoteMeta>?>(null) }
    var searching by remember { mutableStateOf(false) }

    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var editing by remember { mutableStateOf<Note?>(null) }
    var editingIsNew by remember { mutableStateOf(false) }
    var lockTarget by remember { mutableStateOf<NoteMeta?>(null) }

    var showFolderManage by remember { mutableStateOf(false) }
    var showTagFilter by remember { mutableStateOf(false) }
    var showMoveSheet by remember { mutableStateOf(false) }
    var showTagAssign by remember { mutableStateOf(false) }
    var showZipExportConfirm by remember { mutableStateOf(false) }
    var deleteTargets by remember { mutableStateOf<Set<String>?>(null) }
    var folderRenameTarget by remember { mutableStateOf<NoteFolder?>(null) }
    var folderDeleteTarget by remember { mutableStateOf<NoteFolder?>(null) }
    var zipBusy by remember { mutableStateOf(false) }

    val zipExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            zipBusy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { output ->
                            PrologueNotesStore.exportZip(context, output)
                        } ?: false
                    }.getOrDefault(false)
                }
                zipBusy = false
                Toast.makeText(
                    context,
                    if (ok) "已导出笔记备份" else "导出失败",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    val zipImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            zipBusy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            PrologueNotesStore.importZip(context, input)
                        }
                    }.getOrNull()
                }
                zipBusy = false
                if (result == null) {
                    Toast.makeText(context, "导入失败", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        context,
                        "已导入 ${result.notes} 篇笔记、${result.folders} 个分类、${result.tags} 个标签",
                        Toast.LENGTH_SHORT
                    ).show()
                    refresh++
                    PrologueRefresh.bump()
                }
            }
        }
    }

    fun notifyNotesChanged() {
        refresh++
        PrologueRefresh.bump()
    }

    fun openNewNote() {
        val now = System.currentTimeMillis()
        val folderId = (folderFilter as? NotesFolderFilter.Folder)?.id
        editing = Note(
            meta = NoteMeta(
                id = PrologueNotesStore.newNoteId(),
                title = "",
                createdAt = now,
                updatedAt = now,
                folderId = folderId,
                tagIds = tagFilters.toList()
            ),
            body = ""
        )
        editingIsNew = true
    }

    fun openNote(meta: NoteMeta) {
        focusManager.clearFocus()
        scope.launch {
            val loadedNote = PrologueNotesStore.loadNote(context, meta.id)
            if (loadedNote == null) {
                Toast.makeText(context, "打开失败", Toast.LENGTH_SHORT).show()
            } else {
                editing = loadedNote
                editingIsNew = false
            }
        }
    }

    fun exitSearch() {
        searchOpen = false
        query = ""
        searchResults = null
        searching = false
        focusManager.clearFocus()
    }

    // 读取列表/分类/标签。
    LaunchedEffect(refresh, PrologueRefresh.version) {
        val result = runCatching { PrologueNotesStore.snapshot(context) }
        result.onSuccess {
            snapshot = it
            loaded = true
            loadError = null
        }.onFailure {
            loaded = true
            loadError = it.message ?: "读取失败"
        }
    }

    // 搜索：200ms 防抖，锁定笔记在数据层的 search 里就被排除。
    LaunchedEffect(searchOpen, query, refresh, PrologueRefresh.version) {
        if (!searchOpen) {
            searchResults = null
            searching = false
            return@LaunchedEffect
        }
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            searchResults = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(200)
        searchResults = runCatching { PrologueNotesStore.search(context, keyword) }
            .getOrDefault(emptyList())
        searching = false
    }

    // 搜索框自动聚焦。
    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            delay(120)
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    // 分类被删除后回到「全部」；标签被删除后从筛选中移除。
    LaunchedEffect(loaded, snapshot.folders) {
        if (loaded) {
            val current = folderFilter
            if (current is NotesFolderFilter.Folder &&
                snapshot.folders.none { it.id == current.id }
            ) {
                folderFilter = NotesFolderFilter.All
            }
        }
    }
    LaunchedEffect(loaded, snapshot.tags) {
        if (loaded) {
            val valid = snapshot.tags.map { it.id }.toSet()
            if (tagFilters.any { it !in valid }) {
                tagFilters = tagFilters.filter { it in valid }.toSet()
            }
        }
    }

    val foldersById = remember(snapshot.folders) {
        snapshot.folders.associateBy { it.id }
    }
    val tagsById = remember(snapshot.tags) {
        snapshot.tags.associateBy { it.id }
    }

    fun matchesFolder(meta: NoteMeta): Boolean = when (val filter = folderFilter) {
        NotesFolderFilter.All -> true
        NotesFolderFilter.Unfiled -> meta.folderId == null
        is NotesFolderFilter.Folder -> meta.folderId == filter.id
    }

    fun matchesTags(meta: NoteMeta): Boolean =
        tagFilters.isEmpty() || meta.tagIds.any { it in tagFilters }

    val searchActive = searchOpen && query.isNotBlank()
    val visibleNotes = remember(
        snapshot.notes,
        folderFilter,
        tagFilters,
        searchActive,
        query,
        searchResults,
        sortMode
    ) {
        val base = if (searchActive) {
            searchResults.orEmpty().filter { matchesFolder(it) && matchesTags(it) }
        } else {
            snapshot.notes.filter {
                it.deletedAt == null && matchesFolder(it) && matchesTags(it)
            }
        }
        sortNotes(base, sortMode)
    }

    val activeNoteCount = remember(snapshot.notes) {
        snapshot.notes.count { it.deletedAt == null }
    }

    val noteActions = listOf(
        "置顶" to Icons.Outlined.PushPin,
        "分类" to Icons.Outlined.Folder,
        "标签" to Icons.Outlined.Label,
        "分享" to Icons.Outlined.Share,
        "删除" to Icons.Outlined.Delete
    )
    val noteActionHandler: (Int) -> Unit = { index ->
        if (selected.isNotEmpty()) {
            when (index) {
                0 -> {
                    val ids = selected
                    scope.launch {
                        val metas = snapshot.notes.filter { it.id in ids }
                        val allPinned = metas.isNotEmpty() && metas.all { it.pinned }
                        PrologueNotesStore.setPinned(context, ids, !allPinned)
                        selected = emptySet()
                        notifyNotesChanged()
                    }
                }
                1 -> showMoveSheet = true
                2 -> showTagAssign = true
                3 -> {
                    val ids = selected
                    scope.launch {
                        val metas = snapshot.notes.filter { it.id in ids }
                        if (metas.any { it.locked }) {
                            Toast.makeText(
                                context,
                                "私密笔记需要先解锁后再分享",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val parts = buildList {
                                for (meta in metas) {
                                    val note = PrologueNotesStore.loadNote(context, meta.id)
                                    if (note != null) add(notePlainText(note))
                                }
                            }
                            if (parts.isEmpty()) {
                                Toast.makeText(context, "没有可分享的笔记", Toast.LENGTH_SHORT).show()
                            } else {
                                sharePlainText(
                                    context,
                                    parts.joinToString("\n\n---\n\n"),
                                    subject = "笔记"
                                )
                            }
                            selected = emptySet()
                        }
                    }
                }
                else -> {
                    if (selected.isNotEmpty()) deleteTargets = selected
                }
            }
        }
    }

    LaunchedEffect(selected) {
        if (selected.isNotEmpty()) {
            PrologueChrome.enter(noteActions, noteActionHandler)
        } else {
            PrologueChrome.exit()
        }
    }
    DisposableEffect(Unit) {
        onDispose { PrologueChrome.exit() }
    }

    val editor = editing
    if (editor != null) {
        PrologueNotesEditorPane(
            initial = editor,
            initiallyNew = editingIsNew,
            onBack = {
                editing = null
                editingIsNew = false
                notifyNotesChanged()
            },
            onDeleted = {
                editing = null
                editingIsNew = false
                selected = emptySet()
                notifyNotesChanged()
            }
        )
        return
    }

    BackHandler(enabled = selected.isNotEmpty() || searchOpen) {
        if (selected.isNotEmpty()) {
            selected = emptySet()
        } else if (searchOpen) {
            exitSearch()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(18.dp))

        if (selected.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                IconButton(onClick = { selected = emptySet() }) {
                    Icon(Icons.Outlined.Close, contentDescription = "退出多选")
                }
                Text(
                    "已选 ${selected.size} 条",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = visibleNotes.isNotEmpty(),
                    onClick = { selected = visibleNotes.map { it.id }.toSet() }
                ) { Text("全选") }
            }
        } else if (searchOpen) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                IconButton(onClick = { exitSearch() }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "退出搜索")
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp)
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { focusManager.clearFocus() }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(searchFocusRequester),
                            decorationBox = { inner ->
                                Box {
                                    if (query.isEmpty()) {
                                        Text(
                                            "搜索标题和正文",
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                .copy(alpha = 0.65f)
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable { exitSearch() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = "退出搜索",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        Icons.Outlined.Menu,
                        contentDescription = "打开抽屉",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "笔记",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { searchOpen = true }) {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = "搜索笔记",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { showSortSheet = true }) {
                    Icon(
                        Icons.Outlined.Sort,
                        contentDescription = "排序与显示",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { openNewNote() },
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = "新建笔记",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // 分类筛选行 + 固定的标签筛选胶囊
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "all") {
                    NoteChip(
                        label = "全部",
                        selected = folderFilter == NotesFolderFilter.All,
                        onClick = { folderFilter = NotesFolderFilter.All }
                    )
                }
                item(key = "unfiled") {
                    NoteChip(
                        label = "未分类",
                        selected = folderFilter == NotesFolderFilter.Unfiled,
                        onClick = { folderFilter = NotesFolderFilter.Unfiled }
                    )
                }
                items(snapshot.folders, key = { it.id }) { folder ->
                    FolderFilterChip(
                        folder = folder,
                        selected = folderFilter == NotesFolderFilter.Folder(folder.id),
                        onClick = { folderFilter = NotesFolderFilter.Folder(folder.id) },
                        onRename = { folderRenameTarget = folder },
                        onDelete = { folderDeleteTarget = folder }
                    )
                }
                item(key = "manage") {
                    NoteChip(
                        label = "管理分类",
                        selected = false,
                        icon = Icons.Outlined.Tune,
                        onClick = { showFolderManage = true }
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            val tagLabel = when {
                tagFilters.isEmpty() -> "标签"
                tagFilters.size == 1 -> {
                    val name = tagsById[tagFilters.first()]?.name
                    if (name != null) "标签 · $name" else "标签 · 1"
                }
                else -> "标签 · ${tagFilters.size}"
            }
            NoteChip(
                label = tagLabel,
                selected = tagFilters.isNotEmpty(),
                icon = Icons.Outlined.Label,
                onClick = { showTagFilter = true }
            )
        }

        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            when {
                !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                loadError != null -> Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("读取笔记失败", fontSize = 17.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        loadError.orEmpty(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = { refresh++ }) { Text("重试") }
                }

                searchActive && searching && visibleNotes.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }

                visibleNotes.isEmpty() -> NoteListEmptyState(
                    search = searchActive,
                    hasAnyNote = activeNoteCount > 0,
                    hasFilter = folderFilter != NotesFolderFilter.All || tagFilters.isNotEmpty(),
                    tagOnly = tagFilters.isNotEmpty() && folderFilter == NotesFolderFilter.All,
                    onWriteFirst = { openNewNote() },
                    onClearSearch = { exitSearch() },
                    onClearFilter = {
                        folderFilter = NotesFolderFilter.All
                        tagFilters = emptySet()
                    }
                )

                gridMode -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 160.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    gridItems(visibleNotes, key = { it.id }) { meta ->
                        val folderName = meta.folderId?.let { foldersById[it]?.name }
                        val tagNames = meta.tagIds.mapNotNull { tagsById[it]?.name }
                        NoteCard(
                            meta = meta,
                            folderName = folderName,
                            tagNames = tagNames,
                            selected = meta.id in selected,
                            grid = true,
                            onClick = {
                                if (selected.isNotEmpty()) {
                                    selected = if (meta.id in selected) selected - meta.id
                                    else selected + meta.id
                                } else if (meta.locked) {
                                    lockTarget = meta
                                } else {
                                    openNote(meta)
                                }
                            },
                            onLongClick = {
                                selected = if (meta.id in selected) selected - meta.id
                                else selected + meta.id
                            }
                        )
                    }
                }

                else -> LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 160.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(visibleNotes, key = { it.id }) { meta ->
                        val folderName = meta.folderId?.let { foldersById[it]?.name }
                        val tagNames = meta.tagIds.mapNotNull { tagsById[it]?.name }
                        NoteCard(
                            meta = meta,
                            folderName = folderName,
                            tagNames = tagNames,
                            selected = meta.id in selected,
                            grid = false,
                            onClick = {
                                if (selected.isNotEmpty()) {
                                    selected = if (meta.id in selected) selected - meta.id
                                    else selected + meta.id
                                } else if (meta.locked) {
                                    lockTarget = meta
                                } else {
                                    openNote(meta)
                                }
                            },
                            onLongClick = {
                                selected = if (meta.id in selected) selected - meta.id
                                else selected + meta.id
                            }
                        )
                    }
                }
            }
        }
    }

    // ---------------- 弹层与对话框 ----------------

    val targetLock = lockTarget
    if (targetLock != null) {
        ProloguePrivateLockScreen(
            onCancel = { lockTarget = null },
            onUnlocked = {
                lockTarget = null
                openNote(targetLock)
            }
        )
    }

    if (showSortSheet) {
        NotesSheet(
            onDismissRequest = { showSortSheet = false },
            title = "排序与显示"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                NoteListSheetLabel("排序")
                NotesSortMode.entries.forEach { mode ->
                    NotesSheetRow(
                        text = mode.label,
                        selected = sortMode == mode,
                        onClick = { sortMode = mode }
                    )
                }
                NoteListSheetLabel("显示方式")
                CleanSegmentedTabs(
                    labels = listOf("列表", "宫格"),
                    selectedIndex = if (gridMode) 1 else 0,
                    onSelected = { gridMode = it == 1 },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                NoteListSheetLabel("备份与恢复")
                NotesSheetRow(
                    text = "导出全部笔记（zip）",
                    icon = Icons.Outlined.Download,
                    onClick = {
                        showSortSheet = false
                        showZipExportConfirm = true
                    }
                )
                NotesSheetRow(
                    text = "导入笔记（zip）",
                    icon = Icons.Outlined.Upload,
                    onClick = {
                        showSortSheet = false
                        zipImportLauncher.launch(
                            arrayOf("application/zip", "application/octet-stream", "*/*")
                        )
                    }
                )
            }
        }
    }

    if (showFolderManage) {
        PrologueNotesFolderManageSheet(
            onDismiss = { showFolderManage = false },
            onChanged = { notifyNotesChanged() },
            onFolderDeleted = { deletedId ->
                if (folderFilter == NotesFolderFilter.Folder(deletedId)) {
                    folderFilter = NotesFolderFilter.All
                }
            }
        )
    }

    if (showTagFilter) {
        PrologueNotesTagSheet(
            selectedTagIds = tagFilters,
            onDismiss = { showTagFilter = false },
            title = "筛选标签",
            onToggle = { tagId ->
                tagFilters = if (tagId in tagFilters) tagFilters - tagId else tagFilters + tagId
            },
            onChanged = { notifyNotesChanged() },
            onTagDeleted = { tagId -> tagFilters = tagFilters - tagId }
        )
    }

    if (showMoveSheet) {
        val ids = selected
        PrologueNotesFolderPickerSheet(
            selectedFolderId = snapshot.notes
                .filter { it.id in ids }
                .map { it.folderId }
                .distinct()
                .singleOrNull(),
            onDismiss = { showMoveSheet = false },
            onPick = { folderId ->
                showMoveSheet = false
                if (ids.isNotEmpty()) {
                    scope.launch {
                        PrologueNotesStore.moveToFolder(context, ids, folderId)
                        selected = emptySet()
                        notifyNotesChanged()
                    }
                }
            }
        )
    }

    if (showTagAssign) {
        val ids = selected
        val selectedMetas = snapshot.notes.filter { it.id in ids }
        val commonTags = if (selectedMetas.isEmpty()) {
            emptySet()
        } else {
            selectedMetas
                .map { it.tagIds.toSet() }
                .reduce { acc, set -> acc intersect set }
        }
        PrologueNotesTagSheet(
            selectedTagIds = commonTags,
            onDismiss = { showTagAssign = false },
            title = "给 ${ids.size} 条笔记打标签",
            onToggle = { tagId ->
                val present = tagId in commonTags
                if (ids.isNotEmpty()) {
                    scope.launch {
                        PrologueNotesStore.setTagOnNotes(context, ids, tagId, !present)
                        notifyNotesChanged()
                    }
                }
            },
            onChanged = { notifyNotesChanged() }
        )
    }

    if (showZipExportConfirm) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { showZipExportConfirm = false },
            title = { Text("导出全部笔记") },
            text = {
                Text("将导出一个明文 zip，包含笔记正文、图片、分类和标签；私密笔记也会被解密。确定继续？")
            },
            confirmButton = {
                TextButton(onClick = {
                    showZipExportConfirm = false
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    zipExportLauncher.launch("序_笔记备份_$stamp.zip")
                }) { Text("继续") }
            },
            dismissButton = {
                TextButton(onClick = { showZipExportConfirm = false }) { Text("取消") }
            }
        )
    }

    val pendingDelete = deleteTargets
    if (pendingDelete != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { deleteTargets = null },
            title = {
                Text(
                    if (pendingDelete.size <= 1) "删除笔记"
                    else "删除 ${pendingDelete.size} 篇笔记"
                )
            },
            text = { Text("移到回收站？可以在回收站恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTargets = null
                    scope.launch {
                        if (pendingDelete.isNotEmpty()) {
                            PrologueNotesStore.softDelete(context, pendingDelete)
                        }
                        selected = emptySet()
                        notifyNotesChanged()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargets = null }) { Text("取消") }
            }
        )
    }

    val renameTarget = folderRenameTarget
    if (renameTarget != null) {
        var name by remember(renameTarget.id) { mutableStateOf(renameTarget.name) }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { folderRenameTarget = null },
            title = { Text("重命名分类") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val trimmed = name.trim()
                    folderRenameTarget = null
                    scope.launch {
                        val ok = PrologueNotesStore.renameFolder(
                            context,
                            renameTarget.id,
                            trimmed
                        )
                        if (!ok) {
                            Toast.makeText(
                                context,
                                "重命名失败：名称无效或已存在",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            notifyNotesChanged()
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { folderRenameTarget = null }) { Text("取消") }
            }
        )
    }

    val deleteFolder = folderDeleteTarget
    if (deleteFolder != null) {
        val count = snapshot.notes.count {
            it.deletedAt == null && it.folderId == deleteFolder.id
        }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { folderDeleteTarget = null },
            title = { Text("删除分类") },
            text = {
                Text("删除分类「${deleteFolder.name}」？其中 $count 条笔记会移到「未分类」。")
            },
            confirmButton = {
                TextButton(onClick = {
                    folderDeleteTarget = null
                    scope.launch {
                        PrologueNotesStore.deleteFolder(context, deleteFolder.id)
                        if (folderFilter == NotesFolderFilter.Folder(deleteFolder.id)) {
                            folderFilter = NotesFolderFilter.All
                        }
                        notifyNotesChanged()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { folderDeleteTarget = null }) { Text("取消") }
            }
        )
    }

    if (zipBusy) {
        Dialog(onDismissRequest = {}) {
            Surface(shape = RoundedCornerShape(20.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(20.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Text("处理中…")
                }
            }
        }
    }
}

/** 排序与显示弹层里的小分组标题。 */
@Composable
private fun NoteListSheetLabel(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 2.dp)
    )
}

/**
 * 筛选行里的胶囊：复用 SortChip 的配色，但整块 44dp 可点，视觉仍保持 32dp 左右。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick ?: {}),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = if (selected) colors.secondaryContainer.copy(alpha = 0.9f)
            else colors.surface.copy(alpha = 0.45f),
            border = BorderStroke(
                1.dp,
                if (selected) colors.primary.copy(alpha = 0.55f)
                else colors.outlineVariant.copy(alpha = 0.45f)
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                if (icon != null) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (selected) colors.onSecondaryContainer
                        else colors.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    label,
                    fontSize = 13.sp,
                    color = if (selected) colors.onSecondaryContainer
                    else colors.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

/** 分类胶囊：点击筛选，长按弹快捷菜单（重命名 / 删除）。 */
@Composable
private fun FolderFilterChip(
    folder: NoteFolder,
    selected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        NoteChip(
            label = folder.name,
            selected = selected,
            onClick = onClick,
            onLongClick = { menuOpen = true }
        )
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false }
        ) {
            DropdownMenuItem(
                text = { Text("重命名") },
                onClick = {
                    menuOpen = false
                    onRename()
                }
            )
            DropdownMenuItem(
                text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                onClick = {
                    menuOpen = false
                    onDelete()
                }
            )
        }
    }
}

/**
 * 笔记卡片：玻璃卡片 + 三层信息。锁定笔记不展示标题/摘要/字数/分类/标签。
 * [grid] 为 true 时只显示时间，不显示完整的元信息行。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    meta: NoteMeta,
    folderName: String?,
    tagNames: List<String>,
    selected: Boolean,
    grid: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val titleText = when {
        meta.locked -> "已锁定笔记"
        meta.title.isBlank() -> "未命名笔记"
        else -> meta.title
    }
    val previewText = if (meta.locked) {
        "解锁后查看内容"
    } else {
        meta.excerpt.ifBlank { "还没有内容" }
    }
    val fullMeta = buildList {
        add(noteTimeLabel(meta.updatedAt))
        if (!meta.locked) {
            add("${meta.wordCount} 字")
            if (!folderName.isNullOrBlank()) add(folderName)
            addAll(tagNames.take(2).map { "#$it" })
            if (tagNames.size > 2) add("+${tagNames.size - 2}")
        }
    }.joinToString(" · ")
    val metaText = if (grid) noteTimeLabel(meta.updatedAt) else fullMeta

    MiuixSettingsSectionCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, colors.primary, shape)
                } else {
                    Modifier
                }
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (selected) colors.primary.copy(alpha = 0.08f) else Color.Transparent)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    titleText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (selected) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = "已选择",
                        tint = colors.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (meta.pinned) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Outlined.PushPin,
                        contentDescription = "已置顶",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (meta.locked) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Outlined.Lock,
                        contentDescription = "已锁定",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                previewText,
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(8.dp))
            Text(
                metaText,
                fontSize = 11.5f.sp,
                color = colors.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 列表空状态：无笔记、搜索无结果、筛选无结果三种出口。 */
@Composable
private fun NoteListEmptyState(
    search: Boolean,
    hasAnyNote: Boolean,
    hasFilter: Boolean,
    tagOnly: Boolean,
    onWriteFirst: () -> Unit,
    onClearSearch: () -> Unit,
    onClearFilter: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        when {
            search -> {
                Icon(
                    Icons.Outlined.SearchOff,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("没有找到相关笔记", fontSize = 17.sp, color = colors.onSurface)
                Spacer(Modifier.height(6.dp))
                Text(
                    "换个关键词，或清除搜索",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = onClearSearch) { Text("清除搜索") }
            }
            !hasAnyNote -> {
                Icon(
                    Icons.Outlined.EditNote,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("还没有笔记", fontSize = 17.sp, color = colors.onSurface)
                Spacer(Modifier.height(6.dp))
                Text(
                    "写点东西，序会把它加密保存在本机",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onWriteFirst) { Text("写第一条笔记") }
            }
            hasFilter -> {
                Icon(
                    if (tagOnly) Icons.Outlined.Label else Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    if (tagOnly) "这个标签还没有笔记" else "这个分类还没有笔记",
                    fontSize = 17.sp,
                    color = colors.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (tagOnly) "换个标签，或查看全部笔记" else "换个分类，或查看全部笔记",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = onClearFilter) { Text("查看全部") }
            }
            else -> {
                Icon(
                    Icons.Outlined.EditNote,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("还没有笔记", fontSize = 17.sp, color = colors.onSurface)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onWriteFirst) { Text("写第一条笔记") }
            }
        }
    }
}

private fun sortNotes(list: List<NoteMeta>, mode: NotesSortMode): List<NoteMeta> {
    val comparator = when (mode) {
        NotesSortMode.UPDATED -> compareByDescending<NoteMeta> { it.updatedAt }
        NotesSortMode.CREATED -> compareByDescending<NoteMeta> { it.createdAt }
        NotesSortMode.TITLE -> compareBy<NoteMeta> {
            it.title.ifBlank { "未命名" }.lowercase(Locale.ROOT)
        }
    }
    return list.sortedWith(compareByDescending<NoteMeta> { it.pinned }.then(comparator))
}

/** 列表时间：「今天 14:32」「昨天 09:10」「12月3日 18:00」「2025年12月3日」。 */
private fun noteTimeLabel(timestamp: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = timestamp }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val sameDay = sameYear &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val yesterday = sameYear &&
        now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) == 1
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
    return when {
        sameDay -> "今天 $time"
        yesterday -> "昨天 $time"
        sameYear -> SimpleDateFormat(
            "M月d日 HH:mm",
            Locale.getDefault()
        ).format(Date(timestamp))
        else -> SimpleDateFormat(
            "yyyy年M月d日",
            Locale.getDefault()
        ).format(Date(timestamp))
    }
}
