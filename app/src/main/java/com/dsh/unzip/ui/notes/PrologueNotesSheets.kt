package com.dsh.unzip.ui.notes

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.component.common.NeriSheetDragHandle
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.FrostedCardBackground
import moe.ouom.neriplayer.ui.component.overlay.rememberFrostedSnapshot
import moe.ouom.neriplayer.ui.theme.NeriDesign

/**
 * 笔记模块统一的底部弹层外壳：沿用 AddPhotos 的磨砂处理与干净的 30dp 圆角，
 * 标题和拖拽条由这里提供，内容区自己控制滚动。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotesSheet(
    onDismissRequest: () -> Unit,
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val enhanced = NeriDesign.tokens.enhancedEffects
    val frostedSnapshot = rememberFrostedSnapshot(enabled = enhanced)
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismissRequest,
        containerColor = if (enhanced) Color.Transparent else colors.surfaceContainerHigh,
        dragHandle = null
    ) {
        Box(Modifier.fillMaxWidth()) {
            if (enhanced) {
                FrostedCardBackground(
                    snapshot = frostedSnapshot,
                    shape = NeriDesign.tokens.sheetShape,
                    solidColor = colors.surfaceContainerHigh,
                    frostTint = colors.surfaceContainerHigh.copy(
                        alpha = if (dark) 0.84f else 0.8f
                    ),
                    blurRadius = 32.dp
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(bottom = 16.dp)
            ) {
                NeriSheetDragHandle(Modifier.align(Alignment.CenterHorizontally))
                Text(
                    title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
                content()
            }
        }
    }
}

/** 弹层里的一行菜单：统一 48dp 触区和圆角按压反馈。 */
@Composable
internal fun NotesSheetRow(
    text: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    tint: Color? = null,
    selected: Boolean = false,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val contentTint = tint ?: colors.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text,
            fontSize = 15.sp,
            color = contentTint,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (selected) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = "已选择",
                tint = colors.primary,
                modifier = Modifier.size(20.dp)
            )
            if (trailing != null) Spacer(Modifier.width(8.dp))
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/** 标签胶囊：主色 10% 底 + 主色文字，选中时再加深并描边。 */
@Composable
internal fun NotesTagChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: String? = null
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = colors.primary.copy(alpha = if (selected) 0.18f else 0.10f),
            border = BorderStroke(
                1.dp,
                if (selected) colors.primary.copy(alpha = 0.55f) else Color.Transparent
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                if (selected) {
                    Icon(
                        Icons.Outlined.Check,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    label,
                    fontSize = 13.sp,
                    color = colors.primary,
                    maxLines = 1
                )
                if (!trailing.isNullOrBlank()) {
                    Text(
                        " · $trailing",
                        fontSize = 11.sp,
                        color = colors.primary.copy(alpha = 0.7f),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

// ---------------- 分类 ----------------

/**
 * 移动到分类：列出「未分类」和所有分类，点选后由调用方移动；支持就地新建分类。
 * [selectedFolderId] 为当前选中的分类（null 表示未分类）。
 */
@Composable
internal fun PrologueNotesFolderPickerSheet(
    selectedFolderId: String?,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
    onChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var folders by remember { mutableStateOf<List<NoteFolder>>(emptyList()) }
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var refresh by remember { mutableStateOf(0) }
    var showCreate by remember { mutableStateOf(false) }

    LaunchedEffect(refresh) {
        val snapshot = runCatching { PrologueNotesStore.snapshot(context) }.getOrNull()
        if (snapshot != null) {
            folders = snapshot.folders
            counts = snapshot.notes
                .filter { it.deletedAt == null && it.folderId != null }
                .groupingBy { it.folderId!! }
                .eachCount()
        }
    }

    NotesSheet(onDismissRequest = onDismiss, title = "移动到分类") {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
        ) {
            item(key = "unfiled") {
                NotesSheetRow(
                    text = "未分类",
                    selected = selectedFolderId == null,
                    onClick = {
                        onPick(null)
                        onDismiss()
                    }
                )
            }
            items(folders, key = { it.id }) { folder ->
                NotesSheetRow(
                    text = folder.name,
                    selected = selectedFolderId == folder.id,
                    onClick = {
                        onPick(folder.id)
                        onDismiss()
                    },
                    trailing = {
                        val count = counts[folder.id] ?: 0
                        Text(
                            count.toString(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                )
            }
        }
        NotesSheetRow(
            text = "新建分类",
            icon = Icons.Outlined.Add,
            tint = MaterialTheme.colorScheme.primary,
            onClick = { showCreate = true }
        )
    }

    if (showCreate) {
        var name by remember { mutableStateOf("") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { showCreate = false },
            title = { Text("新建分类") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text("分类名") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val trimmed = name.trim()
                    showCreate = false
                    scope.launch {
                        val created = PrologueNotesStore.createFolder(context, trimmed)
                        if (created == null) {
                            Toast.makeText(context, "分类已存在或名称无效", Toast.LENGTH_SHORT).show()
                        } else {
                            refresh++
                            onChanged()
                        }
                    }
                }) { Text("新建") }
            },
            dismissButton = {
                TextButton(onClick = { showCreate = false }) { Text("取消") }
            }
        )
    }
}

/**
 * 分类管理：列表显示分类和条数，右侧可重命名/删除，底部新建。
 * 删除分类只把笔记移到「未分类」，不删笔记。
 */
@Composable
internal fun PrologueNotesFolderManageSheet(
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
    onFolderDeleted: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var folders by remember { mutableStateOf<List<NoteFolder>>(emptyList()) }
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var refresh by remember { mutableStateOf(0) }
    var editingFolder by remember { mutableStateOf<NoteFolder?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<NoteFolder?>(null) }

    LaunchedEffect(refresh) {
        val snapshot = runCatching { PrologueNotesStore.snapshot(context) }.getOrNull()
        if (snapshot != null) {
            folders = snapshot.folders
            counts = snapshot.notes
                .filter { it.deletedAt == null && it.folderId != null }
                .groupingBy { it.folderId!! }
                .eachCount()
        }
    }

    NotesSheet(onDismissRequest = onDismiss, title = "管理分类") {
        if (folders.isEmpty()) {
            Text(
                "还没有分类",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
            )
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
        ) {
            items(folders, key = { it.id }) { folder ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp)
                        .heightIn(min = 48.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            folder.name,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${counts[folder.id] ?: 0} 条笔记",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { editingFolder = folder }) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = "重命名分类",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { deleteTarget = folder }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "删除分类",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.padding(horizontal = 20.dp)) {
            com.dsh.unzip.ui.ProloguePillButton(
                text = "新建分类",
                primary = true,
                onClick = { showCreate = true }
            )
        }
        Spacer(Modifier.height(4.dp))
    }

    if (showCreate) {
        var name by remember { mutableStateOf("") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { showCreate = false },
            title = { Text("新建分类") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text("分类名") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val trimmed = name.trim()
                    showCreate = false
                    scope.launch {
                        val created = PrologueNotesStore.createFolder(context, trimmed)
                        if (created == null) {
                            Toast.makeText(context, "分类已存在或名称无效", Toast.LENGTH_SHORT).show()
                        } else {
                            refresh++
                            onChanged()
                        }
                    }
                }) { Text("新建") }
            },
            dismissButton = {
                TextButton(onClick = { showCreate = false }) { Text("取消") }
            }
        )
    }

    val editing = editingFolder
    if (editing != null) {
        var name by remember(editing.id) { mutableStateOf(editing.name) }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { editingFolder = null },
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
                    editingFolder = null
                    scope.launch {
                        val ok = PrologueNotesStore.renameFolder(context, editing.id, trimmed)
                        if (!ok) {
                            Toast.makeText(context, "重命名失败：名称无效或已存在", Toast.LENGTH_SHORT).show()
                        } else {
                            refresh++
                            onChanged()
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingFolder = null }) { Text("取消") }
            }
        )
    }

    val deleting = deleteTarget
    if (deleting != null) {
        val count = counts[deleting.id] ?: 0
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除分类") },
            text = {
                Text("删除分类「${deleting.name}」？其中 $count 条笔记会移到「未分类」。")
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        val ok = PrologueNotesStore.deleteFolder(context, deleting.id)
                        if (!ok) {
                            Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                        } else {
                            onFolderDeleted(deleting.id)
                            refresh++
                            onChanged()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }
}

// ---------------- 标签 ----------------

/**
 * 标签弹层。列表筛选和编辑器打标签共用：
 * - 点标签胶囊由 [onToggle] 处理（父级决定是筛选还是改笔记标签）；
 * - 支持就地新建标签；
 * - 「管理标签」里可删除标签，删除会从所有笔记上移除。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrologueNotesTagSheet(
    selectedTagIds: Set<String>,
    onDismiss: () -> Unit,
    onToggle: (String) -> Unit,
    onChanged: () -> Unit = {},
    onTagDeleted: (String) -> Unit = {},
    title: String = "标签"
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tags by remember { mutableStateOf<List<NoteTag>>(emptyList()) }
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var refresh by remember { mutableStateOf(0) }
    var manage by remember { mutableStateOf(false) }
    var newTag by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<NoteTag?>(null) }

    LaunchedEffect(refresh) {
        val snapshot = runCatching { PrologueNotesStore.snapshot(context) }.getOrNull()
        if (snapshot != null) {
            tags = snapshot.tags
            counts = snapshot.notes
                .filter { it.deletedAt == null }
                .flatMap { it.tagIds }
                .groupingBy { it }
                .eachCount()
        }
    }

    NotesSheet(onDismissRequest = onDismiss, title = title) {
        if (!manage) {
            if (tags.isEmpty()) {
                Text(
                    "还没有标签，先在下面新建一个",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    tags.forEach { tag ->
                        NotesTagChip(
                            label = tag.name,
                            selected = tag.id in selectedTagIds,
                            trailing = (counts[tag.id] ?: 0).toString(),
                            onClick = { onToggle(tag.id) }
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                OutlinedTextField(
                    value = newTag,
                    onValueChange = { newTag = it },
                    singleLine = true,
                    placeholder = { Text("新建标签") },
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    enabled = newTag.isNotBlank(),
                    onClick = {
                        val name = newTag.trim()
                        newTag = ""
                        scope.launch {
                            val created = PrologueNotesStore.createTag(context, name)
                            if (created == null) {
                                Toast.makeText(context, "标签已存在或名称无效", Toast.LENGTH_SHORT).show()
                            } else {
                                refresh++
                                onChanged()
                            }
                        }
                    }
                ) { Text("新建") }
            }
            TextButton(
                onClick = { manage = true },
                modifier = Modifier.padding(horizontal = 12.dp)
            ) { Text("管理标签") }
        } else {
            if (tags.isEmpty()) {
                Text(
                    "还没有标签",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
            ) {
                items(tags, key = { it.id }) { tag ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 2.dp)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            "#${tag.name}",
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${counts[tag.id] ?: 0} 条笔记",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(6.dp))
                        IconButton(onClick = { deleteTarget = tag }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = "删除标签",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
            TextButton(
                onClick = { manage = false },
                modifier = Modifier.padding(horizontal = 12.dp)
            ) { Text("返回标签") }
        }
    }

    val deleting = deleteTarget
    if (deleting != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除标签") },
            text = { Text("删除标签「${deleting.name}」？它会从所有笔记上移除。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        val ok = PrologueNotesStore.deleteTag(context, deleting.id)
                        if (!ok) {
                            Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
                        } else {
                            onTagDeleted(deleting.id)
                            refresh++
                            onChanged()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }
}
