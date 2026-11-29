@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.dsh.unzip.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.dsh.unzip.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PrologueNav {
    var openExplore: (() -> Unit)? = null
}

@Composable
fun HomeSearchEntry(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .clickable { PrologueNav.openExplore?.invoke() },
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp)
        ) {
            Icon(
                Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "搜索歌曲、歌手、专辑",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ---------------- 设置页顶部 ----------------

@Composable
fun PrologueSettingsHero(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .background(
                        Brush.radialGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                                Color.Transparent
                            )
                        )
                    )
            )
            AsyncImage(
                model = moe.ouom.neriplayer.R.mipmap.ic_launcher,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(18.dp))
            )
        }
        Spacer(Modifier.height(12.dp))
        Text("序", fontSize = 26.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(
            "一切由此开始",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        Row {
            Text(
                "开发者",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "void",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
            )
            Spacer(Modifier.width(14.dp))
            Text(
                "参与创作",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "大肥鱼",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
            )
        }
    }
}

// ---------------- 相册 ----------------

private data class AlbumInfo(val dir: File, val name: String, val photos: List<File>)

private fun albumsRoot(ctx: Context): File =
    File(android.os.Environment.getExternalStoragePublicDirectory(
        android.os.Environment.DIRECTORY_PICTURES), "序/albums")

private fun legacyAlbumsRoot(ctx: Context) = File(ctx.filesDir, "albums")

private fun isImageName(name: String): Boolean {
    val n = name.lowercase(Locale.US)
    return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") ||
        n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp") ||
        n.endsWith(".heic") || n.endsWith(".heif")
}

private fun loadAlbums(ctx: Context): List<AlbumInfo> {
    val dirs = albumsRoot(ctx).listFiles { f -> f.isDirectory } ?: emptyArray()
    return dirs.mapNotNull { dir ->
        val photos = (dir.listFiles { f -> f.isFile && isImageName(f.name) } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
        if (photos.isEmpty()) null else AlbumInfo(dir, dir.name, photos)
    }.sortedByDescending { it.photos.first().lastModified() }
}

@Composable
fun PrologueAlbumsScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var albums by remember { mutableStateOf<List<AlbumInfo>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var openAlbum by remember { mutableStateOf<AlbumInfo?>(null) }

    LaunchedEffect(Unit) {
        albums = withContext(Dispatchers.IO) {
            val legacy = legacyAlbumsRoot(ctx)
            if (legacy.isDirectory) {
                legacy.listFiles()?.filter { it.isDirectory }?.forEach { src ->
                    val dir = File(albumsRoot(ctx), src.name)
                    dir.mkdirs()
                    src.listFiles()?.forEach { f ->
                        runCatching { f.copyTo(File(dir, f.name), overwrite = false) }
                    }
                }
            }
            loadAlbums(ctx)
        }
        loaded = true
    }

    val album = openAlbum
    if (album != null) {
        AlbumDetailScreen(album, onBack = { openAlbum = null })
        return
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(18.dp))
            Text("相册", fontSize = 28.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (albums.isEmpty()) "还没有照片"
                else "${albums.size} 个相册 · ${albums.sumOf { it.photos.size }} 张照片",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))

            if (!loaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Column
            }
            if (albums.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有照片", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@Column
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 120.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                gridItems(albums, key = { it.dir.absolutePath }) { info ->
                    AlbumCard(info) { openAlbum = info }
                }
            }
        }
    }
}

@Composable
private fun AlbumCard(info: AlbumInfo, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Box {
            AsyncImage(
                model = info.photos.first(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.92f)
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
            ) {
                Text(
                    info.name,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text("${info.photos.size} 张", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun AlbumDetailScreen(album: AlbumInfo, onBack: () -> Unit) {
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                }
                Text(
                    album.name,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = 120.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                gridItems(album.photos, key = { it.absolutePath }) { photo ->
                    AsyncImage(
                        model = photo,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewerIndex = album.photos.indexOf(photo) }
                    )
                }
            }
        }
    }
    val index = viewerIndex
    if (index != null) {
        PhotoViewerDialog(album.photos, index, onDismiss = { viewerIndex = null })
    }
}

@Composable
private fun PhotoViewerDialog(photos: List<File>, start: Int, onDismiss: () -> Unit) {
    val pagerState = rememberPagerState(initialPage = start) { photos.size }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                AsyncImage(
                    model = photos[page],
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 8.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "关闭",
                        tint = Color.White
                    )
                }
                Spacer(Modifier.weight(1f))
                Text("${pagerState.currentPage + 1} / ${photos.size}", color = Color.White, fontSize = 14.sp)
            }
        }
    }
}

// ---------------- 文件管理 ----------------

private fun workspaceRoot(ctx: Context): File =
    File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "工作区").apply { mkdirs() }

private fun isArchiveName(name: String): Boolean {
    val n = name.lowercase(Locale.US)
    return n.endsWith(".zip") || n.endsWith(".7z") || n.endsWith(".rar") ||
        n.endsWith(".tar") || n.endsWith(".gz") || n.endsWith(".tgz") ||
        n.endsWith(".bz2") || n.endsWith(".xz") || n.endsWith(".zipx")
}

private fun humanSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

private fun fileIcon(f: File): ImageVector = when {
    f.isDirectory -> Icons.Outlined.Folder
    isArchiveName(f.name) -> Icons.Outlined.Archive
    isImageName(f.name) -> Icons.Outlined.Image
    f.name.lowercase(Locale.US).let {
        it.endsWith(".mp3") || it.endsWith(".flac") || it.endsWith(".wav") ||
            it.endsWith(".m4a") || it.endsWith(".ogg") || it.endsWith(".aac")
    } -> Icons.Outlined.MusicNote
    f.name.lowercase(Locale.US).let { it.endsWith(".txt") || it.endsWith(".lrc") || it.endsWith(".md") } ->
        Icons.Outlined.Description
    else -> Icons.Outlined.InsertDriveFile
}

private enum class SortMode(val label: String) {
    Default("默认↑"), Name("名称"), Date("日期"), Type("类型"), Size("大小")
}

@Composable
fun PrologueFilesScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val root = remember { workspaceRoot(ctx) }
    var cwd by remember { mutableStateOf(root) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var sort by remember { mutableStateOf(SortMode.Default) }
    var busy by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<File?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var compressFor by remember { mutableStateOf<List<File>?>(null) }
    var pendingExtract by remember { mutableStateOf<File?>(null) }
    var pendingAlbumDir by remember { mutableStateOf<File?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val scope = rememberCoroutineScope()

    fun reload() {
        val list = cwd.listFiles()?.toMutableList() ?: mutableListOf()
        list.sortWith(
            when (sort) {
                SortMode.Name -> compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) }
                SortMode.Date -> compareBy<File> { !it.isDirectory }.thenByDescending { it.lastModified() }
                SortMode.Type -> compareBy<File> { !it.isDirectory }.thenBy { it.extension.lowercase(Locale.US) }
                SortMode.Size -> compareBy<File> { !it.isDirectory }.thenByDescending { it.length() }
                SortMode.Default -> compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) }
            }
        )
        entries = list
    }

    LaunchedEffect(cwd, sort) { reload() }

    fun runTask(label: String, block: suspend () -> Unit) {
        busy = label
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                Toast.makeText(ctx, "失败：${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                busy = null
                reload()
            }
        }
    }

    fun importToAlbum(dir: File, albumName: String) {
        runTask("正在导入相册…") {
            withContext(Dispatchers.IO) {
                val target = File(albumsRoot(ctx), albumName).apply { mkdirs() }
                dir.walkTopDown().filter { it.isFile && isImageName(it.name) }.forEach { f ->
                    var out = File(target, f.name)
                    var i = 1
                    while (out.exists()) {
                        out = File(target, "${f.nameWithoutExtension}_${i++}.${f.extension}")
                    }
                    f.copyTo(out, overwrite = false)
                }
            }
            Toast.makeText(ctx, "已导入到相册「$albumName」", Toast.LENGTH_SHORT).show()
        }
    }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        runTask("正在导入…") {
            withContext(Dispatchers.IO) {
                uris.forEach { uri ->
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "文件"
                    val out = File(cwd, name)
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("文件管理", fontSize = 28.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${entries.size} 项 · ${humanSize(entries.sumOf { if (it.isDirectory) 0L else it.length() })}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (cwd != root) {
                    IconButton(onClick = { cwd = cwd.parentFile ?: root }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回上级")
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SortMode.values().take(4).forEach { mode ->
                        SortChip(mode.label, mode == sort) { sort = mode }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.clickable { showCreate = true }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新建", fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            LazyColumn(
                contentPadding = PaddingValues(bottom = 140.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(entries, key = { it.absolutePath }) { f ->
                    val isSelected = selected.contains(f.absolutePath)
                    FileRow(
                        file = f,
                        selected = isSelected,
                        onClick = {
                            if (selected.isNotEmpty()) {
                                selected = if (isSelected) selected - f.absolutePath else selected + f.absolutePath
                            } else if (f.isDirectory) {
                                cwd = f
                            } else if (isArchiveName(f.name)) {
                                pendingExtract = f
                            } else {
                                Toast.makeText(ctx, "暂不支持打开这个文件", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onLongClick = {
                            selected = if (isSelected) selected - f.absolutePath else selected + f.absolutePath
                        },
                        onMore = { menuFor = f }
                    )
                }
            }
        }
    }

    if (selected.isNotEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = 100.dp, start = 20.dp, end = 20.dp)
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    TextButton(onClick = {
                        compressFor = entries.filter { selected.contains(it.absolutePath) }
                    }) { Text("压缩") }
                    TextButton(onClick = { selected = emptySet() }) { Text("取消") }
                }
            }
        }
    }

    if (showCreate) {
        Dialog(onDismissRequest = { showCreate = false }) {
            Surface(shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(vertical = 10.dp)) {
                    Text(
                        "新建",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                    )
                    CreateRow("新建文件夹") {
                        showCreate = false
                        runTask("创建中…") {
                            withContext(Dispatchers.IO) {
                                var d = File(cwd, "新建文件夹")
                                var i = 1
                                while (d.exists()) d = File(cwd, "新建文件夹 ${i++}")
                                d.mkdirs()
                            }
                        }
                    }
                    CreateRow("从手机导入文件") {
                        showCreate = false
                        importPicker.launch(arrayOf("*/*"))
                    }
                    CreateRow("导入图片到相册") {
                        showCreate = false
                        pendingAlbumDir = cwd
                    }
                }
            }
        }
    }

    val extractTarget = pendingExtract
    if (extractTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingExtract = null },
            title = { Text("解压") },
            text = { Text(extractTarget.name) },
            confirmButton = {
                TextButton(onClick = {
                    pendingExtract = null
                    val dest = File(cwd, extractTarget.nameWithoutExtension)
                    runTask("正在解压…") {
                        withContext(Dispatchers.IO) {
                            Engine.extract(extractTarget, dest, null, null, null)
                        }
                        pendingAlbumDir = dest
                    }
                }) { Text("解压") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val f = extractTarget
                    pendingExtract = null
                    menuFor = f
                }) { Text("更多") }
            }
        )
    }

    val albumDir = pendingAlbumDir
    if (albumDir != null) {
        var name by remember(albumDir) { mutableStateOf(albumDir.name) }
        AlertDialog(
            onDismissRequest = { pendingAlbumDir = null },
            title = { Text("导入到相册") },
            text = {
                Column {
                    Text("相册名称", fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingAlbumDir = null
                    importToAlbum(albumDir, name.ifBlank { "相册" })
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { pendingAlbumDir = null }) { Text("取消") } }
        )
    }

    val compressList = compressFor
    if (compressList != null) {
        var format by remember { mutableStateOf(0) }
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { compressFor = null },
            title = { Text("新建压缩") },
            text = {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("ZIP", "7Z", "TAR").forEachIndexed { i, label ->
                            SortChip(label, format == i) { format = i }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码（可空）") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    compressFor = null
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val ext = listOf("zip", "7z", "tar")[format]
                    val out = File(cwd, "压缩_$stamp.$ext")
                    runTask("正在压缩…") {
                        withContext(Dispatchers.IO) {
                            Engine.compress(compressList, out, format, 5, null)
                        }
                        Toast.makeText(ctx, "已生成 ${out.name}", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("开始") }
            },
            dismissButton = { TextButton(onClick = { compressFor = null }) { Text("取消") } }
        )
    }

    val menuFile = menuFor
    if (menuFile != null) {
        Dialog(onDismissRequest = { menuFor = null }) {
            Surface(shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(vertical = 10.dp)) {
                    Text(
                        menuFile.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                    CreateRow("压缩") {
                        menuFor = null
                        compressFor = listOf(menuFile)
                    }
                    if (isArchiveName(menuFile.name)) {
                        CreateRow("解压") {
                            menuFor = null
                            pendingExtract = menuFile
                        }
                    }
                    if (menuFile.isDirectory) {
                        CreateRow("导入到相册") {
                            menuFor = null
                            pendingAlbumDir = menuFile
                        }
                    }
                    CreateRow("重命名") { menuFor = null }
                    CreateRow("删除") {
                        menuFor = null
                        menuFile.delete()
                        reload()
                    }
                }
            }
        }
    }

    val message = busy
    if (message != null) {
        Dialog(onDismissRequest = {}) {
            Surface(shape = RoundedCornerShape(20.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(20.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(message)
                }
            }
        }
    }
}

@Composable
private fun SortChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = if (selected) RoundedCornerShape(50) else RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable { onClick() }
    ) {
        Text(
            label,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CreateRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Text(label, fontSize = 15.sp)
    }
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        modifier = Modifier.padding(start = 20.dp)
    )
}

@Composable
private fun FileRow(
    file: File,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMore: () -> Unit
) {
    val icon = fileIcon(file)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                else Color.Transparent
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 10.dp, horizontal = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                file.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (file.isDirectory) "${file.listFiles()?.size ?: 0} 项"
                else "${humanSize(file.length())} · ${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(file.lastModified()))}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        IconButton(onClick = onMore) {
            Icon(Icons.Outlined.MoreVert, contentDescription = "更多")
        }
    }
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        modifier = Modifier.padding(start = 60.dp)
    )
}
