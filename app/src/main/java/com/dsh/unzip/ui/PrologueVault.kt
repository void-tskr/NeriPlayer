package com.dsh.unzip.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import org.json.JSONObject
import java.io.File
import java.util.UUID

private data class PrologueVaultNote(
    val id: String,
    val title: String = "",
    val body: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * 保险库：相册 / 文件 / 笔记三段入口。整个保险库共用现有的 PIN 锁和
 * AES-GCM 容器；退出时统一压回加密容器。
 */
@Composable
internal fun PrologueVaultScreen(
    onClose: () -> Unit,
    onOpenPrivateAlbum: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var unlocked by remember { mutableStateOf(ProloguePrivateVault.isSessionActive()) }
    var lease by remember { mutableStateOf<ProloguePrivateVault.Lease?>(null) }
    var ready by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var notes by remember { mutableStateOf<List<PrologueVaultNote>>(emptyList()) }
    var albumFolders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var pendingDeleteFile by remember { mutableStateOf<File?>(null) }
    var pendingExport by remember { mutableStateOf<File?>(null) }
    var editingNote by remember { mutableStateOf<PrologueVaultNote?>(null) }
    var pendingDeleteNote by remember { mutableStateOf<PrologueVaultNote?>(null) }

    fun releaseAndThen(action: () -> Unit) {
        scope.launch {
            val current = lease
            lease = null
            if (current != null) {
                withContext(Dispatchers.IO) { runCatching { current.release() } }
            }
            action()
        }
    }

    fun close() = releaseAndThen(onClose)

    val importFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val added = withContext(Dispatchers.IO) {
                    val root = ProloguePrivateVault.sessionFilesRoot(ctx).apply { mkdirs() }
                    var count = 0
                    uris.forEach { uri ->
                        runCatching {
                            val name = displayName(ctx, uri)
                            val target = uniqueFile(root, name)
                            ctx.contentResolver.openInputStream(uri)?.use { input ->
                                target.outputStream().use { output -> input.copyTo(output) }
                            } ?: error("无法读取")
                            count++
                        }
                    }
                    count
                }
                Toast.makeText(ctx, "已导入 $added 个文件", Toast.LENGTH_SHORT).show()
                refresh++
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val source = pendingExport
        pendingExport = null
        if (uri != null && source != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.openOutputStream(uri)?.use { output ->
                            source.inputStream().use { input -> input.copyTo(output) }
                        } ?: error("无法写入")
                        true
                    }.getOrDefault(false)
                }
                Toast.makeText(ctx, if (ok) "已导出 ${source.name}" else "导出失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    if (!unlocked) {
        ProloguePrivateLockScreen(
            onCancel = onClose,
            onUnlocked = { unlocked = true }
        )
        return
    }

    BackHandler(enabled = true) { close() }

    LaunchedEffect(unlocked) {
        if (unlocked) {
            lease = withContext(Dispatchers.IO) { ProloguePrivateVault.acquireLease(ctx) }
            ready = true
            refresh++
        }
    }
    DisposableEffect(Unit) {
        onDispose { /* 正常关闭会释放；异常退出由保险库 marker 下次恢复。 */ }
    }

    LaunchedEffect(refresh, ready) {
        if (!ready) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val fileRoot = ProloguePrivateVault.sessionFilesRoot(ctx).apply { mkdirs() }
            val noteRoot = ProloguePrivateVault.sessionNotesRoot(ctx).apply { mkdirs() }
            val albumRoot = ProloguePrivateVault.sessionAlbumRoot(ctx)
            val fileList = fileRoot.listFiles()?.filter { it.isFile }?.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            ) ?: emptyList()
            val noteList = noteRoot.listFiles()?.filter {
                it.isFile && it.name.endsWith(".json")
            }?.mapNotNull { file -> runCatching { readVaultNote(file) }.getOrNull() }
                ?: emptyList()
            val folders = albumRoot.listFiles()?.filter { it.isDirectory }?.map { dir ->
                dir.name to (dir.listFiles()?.count { it.isFile } ?: 0)
            }?.sortedBy { it.first } ?: emptyList()
            Triple(fileList, noteList.sortedByDescending { it.updatedAt }, folders)
        }
        files = loaded.first
        notes = loaded.second
        albumFolders = loaded.third
    }

    Box(Modifier.fillMaxSize()) {
        ProloguePrivateBackdrop(Modifier.fillMaxSize())
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(56.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { close() }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "保险库",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.weight(1f))
                if (!ready) {
                    Text("解锁中…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(4.dp))
            CleanSegmentedTabs(
                labels = listOf("相册", "文件", "笔记"),
                selectedIndex = tab,
                onSelected = { tab = it },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            if (!ready) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在打开保险库…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                when (tab) {
                    0 -> VaultAlbumTab(
                        folders = albumFolders,
                        onOpenAlbum = {
                            releaseAndThen(onOpenPrivateAlbum)
                        }
                    )
                    1 -> VaultFilesTab(
                        files = files,
                        onImport = { importFilesLauncher.launch(arrayOf("*/*")) },
                        onExport = { file ->
                            pendingExport = file
                            exportLauncher.launch(file.name)
                        },
                        onDelete = { pendingDeleteFile = it }
                    )
                    else -> VaultNotesTab(
                        notes = notes,
                        onNew = {
                            editingNote = PrologueVaultNote(id = UUID.randomUUID().toString())
                        },
                        onOpen = { editingNote = it }
                    )
                }
            }
        }
    }

    editingNote?.let { note ->
        VaultNoteDialog(
            note = note,
            isNew = !vaultNoteFile(ctx, note.id).exists(),
            onDismiss = { editingNote = null },
            onDeleteRequest = {
                editingNote = null
                pendingDeleteNote = note
            },
            onSave = { updated ->
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { writeVaultNote(ctx, updated) } }
                    editingNote = null
                    refresh++
                }
            }
        )
    }

    pendingDeleteFile?.let { file ->
        CleanAlertDialog(
            onDismissRequest = { pendingDeleteFile = null },
            title = { Text("删除文件？") },
            text = { Text("「${file.name}」会从保险库删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { file.delete() } }
                        pendingDeleteFile = null
                        refresh++
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteFile = null }) { Text("取消") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }

    pendingDeleteNote?.let { note ->
        CleanAlertDialog(
            onDismissRequest = { pendingDeleteNote = null },
            title = { Text("删除笔记？") },
            text = { Text("「${note.title.ifBlank { "无标题" }}」会从保险库删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { vaultNoteFile(ctx, note.id).delete() }
                        }
                        pendingDeleteNote = null
                        refresh++
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteNote = null }) { Text("取消") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun VaultAlbumTab(
    folders: List<Pair<String, Int>>,
    onOpenAlbum: () -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "私密相册与保险库共用同一把锁和同一个加密容器。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        if (folders.isEmpty()) {
            Text(
                "相册里还没有私密内容",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        } else {
            folders.forEach { (name, count) ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(name, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "$count 个文件",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onOpenAlbum,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("打开私密相册") }
        Spacer(Modifier.height(8.dp))
        Text(
            "相册的看图、视频播放、导入和回收站仍在私密相册页面里。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun VaultFilesTab(
    files: List<File>,
    onImport: () -> Unit,
    onExport: (File) -> Unit,
    onDelete: (File) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${files.size} 个文件",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onImport) { Text("导入文件") }
        }
        if (files.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("保险库里还没有文件", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "支持导入任意文件；退出保险库后统一加密保存。",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(files, key = { it.absolutePath }) { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surfaceContainerLow.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                file.name,
                                fontSize = 14.sp,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                formatFileSize(file.length()),
                                fontSize = 11.5.sp,
                                color = colors.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { onExport(file) }) { Text("导出") }
                        IconButton(onClick = { onDelete(file) }) {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription = "删除",
                                tint = colors.onSurfaceVariant
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun VaultNotesTab(
    notes: List<PrologueVaultNote>,
    onNew: () -> Unit,
    onOpen: (PrologueVaultNote) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${notes.size} 条笔记",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onNew) { Text("新建笔记") }
        }
        if (notes.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("保险库里还没有笔记", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "笔记与相册、文件共用同一把锁；退出即加密。",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(notes, key = { it.id }) { note ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surfaceContainerLow.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                            .clickable { onOpen(note) }
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        Text(
                            note.title.ifBlank { "无标题" },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (note.body.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                note.body,
                                fontSize = 12.5.sp,
                                lineHeight = 19.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun VaultNoteDialog(
    note: PrologueVaultNote,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onDeleteRequest: () -> Unit,
    onSave: (PrologueVaultNote) -> Unit
) {
    var title by remember(note.id) { mutableStateOf(note.title) }
    var body by remember(note.id) { mutableStateOf(note.body) }
    CleanAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "新建笔记" else "编辑笔记") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("标题") }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("正文") },
                    minLines = 6,
                    maxLines = 14
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank() || body.isNotBlank(),
                onClick = {
                    onSave(
                        note.copy(
                            title = title.trim(),
                            body = body.trim(),
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            ) { Text("保存") }
        },
        neutralButton = if (!isNew) {
            {
                TextButton(onClick = onDeleteRequest) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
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

private fun vaultNoteFile(ctx: Context, id: String): File =
    File(ProloguePrivateVault.sessionNotesRoot(ctx), "$id.json")

private fun readVaultNote(file: File): PrologueVaultNote? {
    val json = JSONObject(file.readText())
    return PrologueVaultNote(
        id = json.optString("id").ifBlank { file.nameWithoutExtension },
        title = json.optString("title"),
        body = json.optString("body"),
        createdAt = json.optLong("createdAt", file.lastModified()),
        updatedAt = json.optLong("updatedAt", file.lastModified())
    )
}

private fun writeVaultNote(ctx: Context, note: PrologueVaultNote) {
    val root = ProloguePrivateVault.sessionNotesRoot(ctx).apply { mkdirs() }
    val json = JSONObject().apply {
        put("id", note.id)
        put("title", note.title)
        put("body", note.body)
        put("createdAt", note.createdAt)
        put("updatedAt", note.updatedAt)
    }
    val temp = File(root, note.id + ".json.tmp")
    temp.writeText(json.toString())
    val target = File(root, note.id + ".json")
    if (target.exists()) target.delete()
    if (!temp.renameTo(target)) {
        temp.copyTo(target, overwrite = true)
        temp.delete()
    }
}

private fun displayName(ctx: Context, uri: Uri): String {
    var name: String? = null
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) name = cursor.getString(index)
            }
        }
    }
    return name?.takeIf { it.isNotBlank() } ?: "file"
}

private fun uniqueFile(root: File, name: String): File {
    val safe = name.replace('/', '_').replace('\\', '_').ifBlank { "file" }
    var target = File(root, safe)
    if (!target.exists()) return target
    val dot = safe.lastIndexOf('.')
    val base = if (dot > 0) safe.substring(0, dot) else safe
    val ext = if (dot > 0) safe.substring(dot) else ""
    var index = 1
    while (target.exists()) {
        target = File(root, "${base}_$index$ext")
        index++
    }
    return target
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    else -> "%.2f GB".format(bytes / 1024.0 / 1024.0 / 1024.0)
}
