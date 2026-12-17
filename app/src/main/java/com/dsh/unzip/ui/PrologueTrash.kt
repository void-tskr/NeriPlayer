package com.dsh.unzip.ui

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * 序的回收站，按来源分三份：相册、文件管理、私密相册。
 * 每个桶放在 `externalFilesDir/回收站/<桶>/`，名字为 `<时间>_<原名>`，
 * 同名 `.meta` 记录原路径、原名与删除时间，用于恢复。
 */
internal object PrologueTrash {
    enum class Bucket(val dirName: String, val title: String) {
        ALBUM("相册", "相册回收站"),
        FILES("文件", "文件回收站"),
        PRIVATE("私密", "私密相册回收站")
    }

    private const val DIR_NAME = "回收站"
    private const val META_SUFFIX = ".meta"
    private const val KEY_PATH = "originalPath"
    private const val KEY_NAME = "originalName"
    private const val KEY_TIME = "deletedAt"

    /** 回收站中的一条记录。 */
    data class Entry(
        val file: File,
        val originalPath: String,
        val originalName: String,
        val deletedAt: Long
    ) {
        val displayName: String get() = originalName.ifBlank { file.name }
    }

    private fun baseRoot(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, DIR_NAME)

    fun root(context: Context, bucket: Bucket): File = when (bucket) {
        Bucket.PRIVATE -> ProloguePrivateVault.sessionTrashRoot(context).apply { mkdirs() }
        else -> File(baseRoot(context), bucket.dirName).apply { mkdirs() }
    }

    fun list(context: Context, bucket: Bucket): List<Entry> {
        migrateLegacy(context)
        val dir = root(context, bucket)
        val files = dir.listFiles()?.filter { !isMetaSidecar(it) } ?: emptyList()
        return files.map { file ->
            val meta = readMeta(metaFile(file))
            val originalPath = meta[KEY_PATH].orEmpty()
            val originalName = meta[KEY_NAME]?.takeIf { it.isNotBlank() }
                ?: originalPath.takeIf { it.isNotBlank() }?.let { File(it).name }
                ?: fallbackName(file)
            Entry(
                file = file,
                originalPath = originalPath,
                originalName = originalName,
                deletedAt = meta[KEY_TIME]?.toLongOrNull() ?: file.lastModified()
            )
        }.sortedByDescending { it.deletedAt }
    }

    /** 把文件或目录移入指定桶，并写入原路径记录。 */
    fun moveToTrash(context: Context, source: File, bucket: Bucket): Boolean {
        if (!source.exists()) return false
        migrateLegacy(context)
        val dir = root(context, bucket)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        var target = File(dir, "${stamp}_${source.name}")
        var index = 1
        while (target.exists() || metaFile(target).exists()) {
            target = File(dir, "${stamp}_${index++}_${source.name}")
        }
        if (!moveFile(source, target)) return false
        return try {
            writeMeta(metaFile(target), source.absolutePath, source.name, System.currentTimeMillis())
            true
        } catch (_: Exception) {
            // 元数据写不进去就无法恢复原位置，把文件退回去，避免留下无主条目
            runCatching { moveFile(target, source) }
            runCatching { metaFile(target).delete() }
            false
        }
    }

    /** 恢复一条记录，返回恢复后的文件；失败返回 null。 */
    fun restore(context: Context, entry: Entry): File? {
        if (!entry.file.exists()) return null
        val target = resolveRestoreTarget(context, entry)
        if (!moveFile(entry.file, target)) return null
        runCatching { metaFile(entry.file).delete() }
        return target
    }

    fun deleteForever(entry: Entry): Boolean {
        val ok = if (entry.file.isDirectory) entry.file.deleteRecursively() else entry.file.delete()
        runCatching { metaFile(entry.file).delete() }
        return ok || !entry.file.exists()
    }

    fun clear(context: Context, bucket: Bucket): Int {
        val dir = root(context, bucket)
        var count = 0
        list(context, bucket).forEach { entry -> if (deleteForever(entry)) count++ }
        // 清理没有对应文件的残余 .meta
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(META_SUFFIX) }?.forEach { it.delete() }
        return count
    }

    private fun metaFile(file: File): File = File(file.parentFile, file.name + META_SUFFIX)

    /** 只把「旁边存在对应条目」的 `.meta` 当作元数据，避免误吞用户自己的 .meta 文件。 */
    private fun isMetaSidecar(file: File): Boolean =
        file.name.endsWith(META_SUFFIX) &&
            File(file.parentFile, file.name.removeSuffix(META_SUFFIX)).exists()

    private fun fallbackName(file: File): String =
        file.name.replaceFirst(Regex("^\\d{8}_\\d{6}(?:_\\d{3})?(?:_\\d+)?_"), "")

    private fun resolveRestoreTarget(context: Context, entry: Entry): File {
        val original = entry.originalPath.takeIf { it.isNotBlank() }?.let(::File)
        val baseDir = original?.parentFile
            ?: File(context.getExternalFilesDir(null) ?: context.filesDir, "工作区")
        if (!baseDir.exists()) baseDir.mkdirs()
        val name = entry.displayName.takeIf { it.isNotBlank() } ?: entry.file.name
        return uniqueTarget(baseDir, name)
    }

    private fun uniqueTarget(dir: File, name: String): File {
        var target = File(dir, name)
        if (!target.exists()) return target
        val extension = name.substringAfterLast('.', "")
        val base = if (extension.isBlank()) name else name.substringBeforeLast('.')
        var index = 1
        while (target.exists()) {
            target = File(dir, if (extension.isBlank()) "${base}_$index" else "${base}_$index.$extension")
            index++
        }
        return target
    }

    private fun moveFile(source: File, target: File): Boolean {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        if (source.renameTo(target)) return true
        return try {
            if (source.isDirectory) {
                source.copyRecursively(target, overwrite = false)
                source.deleteRecursively()
            } else {
                source.copyTo(target, overwrite = false)
                source.delete()
            }
            !source.exists()
        } catch (_: Exception) {
            runCatching { target.deleteRecursively() }
            false
        }
    }

    /** 旧版本把条目都堆在 `回收站/` 根下；升级后按原路径归到各自的桶，不丢记录。 */
    private fun migrateLegacy(context: Context) {
        val base = baseRoot(context)
        val children = base.listFiles() ?: return
        if (children.none { it.isFile && !it.name.endsWith(META_SUFFIX) }) {
            // 只剩残余 meta 或空目录，清理掉
            children.filter { it.isFile && it.name.endsWith(META_SUFFIX) }.forEach { it.delete() }
            return
        }
        val dirs = Bucket.entries.associateWith { root(context, it) }
        children.forEach { child ->
            if (!child.isFile || child.name.endsWith(META_SUFFIX)) return@forEach
            val meta = readMeta(metaFile(child))
            val bucket = bucketForPath(meta[KEY_PATH].orEmpty())
            val target = uniqueInDir(dirs.getValue(bucket), child.name)
            if (!moveFile(child, target)) return@forEach
            val oldMeta = metaFile(child)
            if (oldMeta.exists()) {
                runCatching { moveFile(oldMeta, metaFile(target)) }
            }
        }
    }

    private fun bucketForPath(path: String): Bucket = when {
        path.contains("/私密相册/") || path.endsWith("/私密相册") -> Bucket.PRIVATE
        path.contains("/albums/") -> Bucket.ALBUM
        else -> Bucket.FILES
    }

    private fun uniqueInDir(dir: File, name: String): File {
        var target = File(dir, name)
        var index = 1
        while (target.exists() || metaFile(target).exists()) {
            target = File(dir, "${name}_${index++}")
        }
        return target
    }

    private fun writeMeta(meta: File, path: String, name: String, deletedAt: Long) {
        val properties = Properties()
        properties[KEY_PATH] = path
        properties[KEY_NAME] = name
        properties[KEY_TIME] = deletedAt.toString()
        OutputStreamWriter(meta.outputStream(), Charsets.UTF_8).use { writer ->
            properties.store(writer, null)
        }
    }

    private fun readMeta(meta: File): Map<String, String> {
        if (!meta.isFile) return emptyMap()
        return runCatching {
            val properties = Properties()
            InputStreamReader(meta.inputStream(), Charsets.UTF_8).use { reader -> properties.load(reader) }
            properties.stringPropertyNames().associateWith { properties.getProperty(it) }
        }.getOrDefault(emptyMap())
    }
}

/** 回收站全屏页，每个来源有自己的一份。 */
@Composable
internal fun PrologueTrashScreen(
    bucket: PrologueTrash.Bucket,
    onBack: () -> Unit,
    animateSelf: Boolean = true
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember(bucket) { mutableStateOf<List<PrologueTrash.Entry>>(emptyList()) }
    var loaded by remember(bucket) { mutableStateOf(false) }
    var refresh by remember(bucket) { mutableStateOf(0) }
    var clearConfirm by remember(bucket) { mutableStateOf(false) }
    var deleteForeverEntry by remember(bucket) { mutableStateOf<PrologueTrash.Entry?>(null) }
    val enter = remember(bucket) { Animatable(if (animateSelf) 1f else 0f) }
    LaunchedEffect(bucket) {
        if (animateSelf) enter.animateTo(0f, tween(260))
    }
    fun goBack() {
        if (!animateSelf) {
            onBack()
            return
        }
        scope.launch {
            enter.animateTo(1f, tween(180))
            onBack()
        }
    }

    LaunchedEffect(refresh, bucket) {
        entries = withContext(Dispatchers.IO) { PrologueTrash.list(ctx, bucket) }
        loaded = true
    }

    BackHandler { goBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .graphicsLayer {
                translationX = enter.value * 72.dp.toPx()
                alpha = 1f - enter.value * 0.85f
            }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            IconButton(onClick = { goBack() }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
            Text(
                bucket.title,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = { clearConfirm = true },
                enabled = entries.isNotEmpty()
            ) {
                Text(
                    "清空",
                    color = if (entries.isEmpty()) {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }
        }
        if (entries.isNotEmpty()) {
            Text(
                "${entries.size} 项",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
            )
        }

        when {
            !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            entries.isEmpty() -> Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
            ) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(40.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("回收站是空的", fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(6.dp))
                Text(
                    "删除的照片和文件会暂存在这里，可以恢复或永久删除",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 140.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(entries, key = { it.file.absolutePath }) { entry ->
                    TrashRow(
                        entry = entry,
                        onRestore = {
                            scope.launch {
                                val target = withContext(Dispatchers.IO) { PrologueTrash.restore(ctx, entry) }
                                Toast.makeText(
                                    ctx,
                                    if (target != null) "已恢复到：${trashLocationLabel(target.absolutePath)}"
                                    else "恢复失败",
                                    Toast.LENGTH_SHORT
                                ).show()
                                refresh++
                            }
                        },
                        onDeleteForever = { deleteForeverEntry = entry }
                    )
                }
            }
        }
    }

    val pendingDelete = deleteForeverEntry
    if (pendingDelete != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { deleteForeverEntry = null },
            title = { Text("永久删除") },
            text = { Text("永久删除「${pendingDelete.displayName}」后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteForeverEntry = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { PrologueTrash.deleteForever(pendingDelete) }
                        Toast.makeText(
                            ctx,
                            if (ok) "已永久删除" else "删除失败",
                            Toast.LENGTH_SHORT
                        ).show()
                        refresh++
                    }
                }) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteForeverEntry = null }) { Text("取消") } }
        )
    }

    if (clearConfirm) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            textBottomPadding = 0.dp,
            onDismissRequest = { clearConfirm = false },
            title = { Text("清空${bucket.title}") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("回收站里的 ${entries.size} 项会被永久删除，清空后无法恢复。")
                    Spacer(Modifier.height(18.dp))
                    ProloguePillButton("清空回收站", danger = true) {
                        clearConfirm = false
                        scope.launch {
                            withContext(Dispatchers.IO) { PrologueTrash.clear(ctx, bucket) }
                            Toast.makeText(ctx, "已清空回收站", Toast.LENGTH_SHORT).show()
                            refresh++
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    ProloguePillButton("取消") { clearConfirm = false }
                }
            },
            confirmButton = {},
            dismissButton = null
        )
    }
}

@Composable
internal fun TrashRow(
    entry: PrologueTrash.Entry,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center
            ) {
                if (isTrashImage(entry)) {
                    AsyncImage(
                        model = entry.file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        trashIcon(entry),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.displayName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "删除于 ${SimpleDateFormat("M月d日 HH:mm", Locale.US).format(Date(entry.deletedAt))} · ${trashLocationLabel(entry.originalPath)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = onRestore,
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("恢复", fontSize = 13.sp)
                }
                TextButton(
                    onClick = onDeleteForever,
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("永久删除", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

private fun isTrashImage(entry: PrologueTrash.Entry): Boolean {
    if (entry.file.isDirectory) return false
    val name = entry.displayName.lowercase(Locale.US)
    return listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif")
        .any { name.endsWith(it) }
}

private fun trashIcon(entry: PrologueTrash.Entry): ImageVector {
    if (entry.file.isDirectory) return Icons.Outlined.Folder
    val name = entry.displayName.lowercase(Locale.US)
    return when {
        listOf(".mp4", ".mkv", ".mov", ".avi", ".webm", ".3gp", ".m4v", ".flv", ".ts", ".wmv")
            .any { name.endsWith(it) } -> Icons.Outlined.VideoLibrary
        listOf(".mp3", ".flac", ".wav", ".m4a", ".aac", ".ogg", ".opus", ".ape").any { name.endsWith(it) } ->
            Icons.Outlined.MusicNote
        listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif").any { name.endsWith(it) } ->
            Icons.Outlined.Image
        else -> Icons.Outlined.InsertDriveFile
    }
}

/** 列表里展示的原位置：只保留末尾两级目录，避免整条沙盒路径把关键位置截掉。 */
private fun trashLocationLabel(path: String): String {
    if (path.isBlank()) return "未知位置"
    val parent = File(path).parent ?: return "未知位置"
    val parts = parent.split(File.separatorChar).filter { it.isNotBlank() }
    return if (parts.size <= 2) parent else "…/" + parts.takeLast(2).joinToString("/")
}
