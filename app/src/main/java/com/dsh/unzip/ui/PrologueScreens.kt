@file:Suppress("UnusedMaterial3ScaffoldPaddingParameter")

package com.dsh.unzip.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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

/** 跨模块的导航钩子，由主界面注入。 */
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
                Icons.Outlined.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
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

// ---------------- 相册 ----------------

private data class AlbumInfo(val dir: File, val name: String, val photos: List<File>)

private fun albumsRoot(ctx: Context) = File(ctx.filesDir, "albums")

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
        albums = withContext(Dispatchers.IO) { loadAlbums(ctx) }
        loaded = true
    }

    val album = openAlbum
    if (album != null) {
        AlbumDetailScreen(album, onBack = { openAlbum = null })
        return
    }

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
            text = if (albums.isEmpty()) "还没有照片" else "${albums.size} 个相册 · ${albums.sumOf { it.photos.size }} 张照片",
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
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Outlined.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("还没有照片", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@Column
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 120.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            gridItems(albums, key = { it.dir.absolutePath }) { info ->
                AlbumCard(info) { openAlbum = info }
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
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xCC000000))
                        )
                    )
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
                Text(
                    "${info.photos.size} 张",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun AlbumDetailScreen(album: AlbumInfo, onBack: () -> Unit) {
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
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
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 120.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            gridItems(album.photos, key = { it.absolutePath }) { photo ->
                val index = album.photos.indexOf(photo)
                AsyncImage(
                    model = photo,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { viewerIndex = index }
                )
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
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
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
                Text(
                    "${pagerState.currentPage + 1} / ${photos.size}",
                    color = Color.White,
                    fontSize = 14.sp
                )
            }
        }
    }
}

// ---------------- 文件管理 ----------------

private fun filesRoot(ctx: Context): File =
    ctx.getExternalFilesDir(null) ?: File(ctx.filesDir, "library")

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

@Composable
fun PrologueFilesScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val root = remember { filesRoot(ctx) }
    var cwd by remember { mutableStateOf(root) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var pendingExtract by remember { mutableStateOf<File?>(null) }
    val scope = rememberCoroutineScope()

    fun reload() {
        entries = (cwd.listFiles() ?: emptyArray())
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
    }

    LaunchedEffect(cwd) { reload() }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = "正在压缩…"
        scope.launch {
            try {
                val inputs = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                        val tmp = File(ctx.cacheDir, "pick_${System.currentTimeMillis()}_$name")
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        }
                        tmp.takeIf { it.exists() }
                    }
                }
                if (inputs.isEmpty()) {
                    Toast.makeText(ctx, "没有读到文件", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val out = File(cwd, "压缩_$stamp.zip")
                withContext(Dispatchers.IO) {
                    Engine.compress(inputs, out, Engine.FMT_ZIP, 5, null)
                }
                Toast.makeText(ctx, "已生成 ${out.name}", Toast.LENGTH_SHORT).show()
                reload()
            } catch (e: Exception) {
                Toast.makeText(ctx, "压缩失败：${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                busy = null
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(18.dp))
        Text("文件管理", fontSize = 28.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(
            text = cwd.absolutePath.removePrefix(root.absolutePath).ifEmpty { "/" },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(12.dp))

        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 140.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (cwd != root) {
                item {
                    FileRow(
                        icon = Icons.Outlined.Folder,
                        title = "..",
                        subtitle = "返回上级",
                        onClick = { cwd = cwd.parentFile ?: root }
                    )
                }
            }
            items(entries, key = { it.absolutePath }) { f ->
                val subtitle = when {
                    f.isDirectory -> "${f.listFiles()?.size ?: 0} 项"
                    else -> humanSize(f.length())
                }
                FileRow(
                    icon = if (f.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
                    title = f.name,
                    subtitle = subtitle,
                    onClick = {
                        if (f.isDirectory) {
                            cwd = f
                        } else if (isArchiveName(f.name)) {
                            pendingExtract = f
                        } else {
                            Toast.makeText(ctx, "暂不支持打开这个文件", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
        FloatingActionButton(
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(end = 20.dp, bottom = 120.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ) {
            Icon(Icons.Outlined.Add, contentDescription = "新建压缩")
        }
    }

    val target = pendingExtract
    if (target != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingExtract = null },
            title = { Text("解压") },
            text = { Text("解压到当前目录？\n${target.name}") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pendingExtract = null
                    busy = "正在解压…"
                    scope.launch {
                        try {
                            val dest = File(cwd, target.name.substringBeforeLast('.'))
                            withContext(Dispatchers.IO) {
                                Engine.extract(target, dest, null, null, null)
                            }
                            Toast.makeText(ctx, "已解压到 ${dest.name}", Toast.LENGTH_SHORT).show()
                            reload()
                        } catch (e: Exception) {
                            Toast.makeText(ctx, "解压失败：${e.message}", Toast.LENGTH_LONG).show()
                        } finally {
                            busy = null
                        }
                    }
                }) { Text("解压") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingExtract = null }) {
                    Text("取消")
                }
            }
        )
    }

    val message = busy
    if (message != null) {
        Dialog(onDismissRequest = {}) {
            Surface(shape = RoundedCornerShape(20.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(20.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.width(22.dp).height(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(message)
                }
            }
        }
    }
}

@Composable
private fun FileRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp, horizontal = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .width(44.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}
