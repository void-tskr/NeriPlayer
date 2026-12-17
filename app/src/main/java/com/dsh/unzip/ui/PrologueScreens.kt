@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.dsh.unzip.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.dsh.unzip.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object PrologueNav {
    var openExplore: (() -> Unit)? = null
    var requestExit: (() -> Unit)? = null
}

/** 应用内部剪贴板（复制/剪切）。 */
private object FileClip {
    var file: File? = null
    var files: List<File> = emptyList()
    var cut: Boolean = false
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
                "搜索歌曲、歌手、专辑",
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
        Text("一切由此开始", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Row {
            Text("开发者", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
            Spacer(Modifier.width(6.dp))
            Text("void", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f))
            Spacer(Modifier.width(14.dp))
            Text("参与创作", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
            Spacer(Modifier.width(6.dp))
            Text("大肥鱼", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f))
        }
    }
}

// ---------------- 路径工具 ----------------

private fun albumsRoot(ctx: Context): File =
    File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "albums").apply { mkdirs() }

private fun legacyAlbumsRoot(ctx: Context) = File(ctx.filesDir, "albums")

private fun workspaceRoot(ctx: Context): File =
    File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "工作区").apply { mkdirs() }


private fun displayNameOf(ctx: Context, uri: Uri): String {
    try {
        ctx.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = c.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
    } catch (_: Exception) {
    }
    return "image_" + System.currentTimeMillis() + ".jpg"
}

private fun isImageName(name: String): Boolean {
    val n = name.lowercase(Locale.US)
    return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") ||
        n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp") ||
        n.endsWith(".heic") || n.endsWith(".heif")
}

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

private fun copyInto(file: File, dir: File, cut: Boolean) {
    var target = File(dir, file.name)
    var i = 1
    while (target.exists()) {
        target = File(dir, "${file.nameWithoutExtension}_${i++}.${file.extension}")
    }
    if (file.isDirectory) {
        file.copyRecursively(target, overwrite = false)
    } else {
        file.copyTo(target, overwrite = false)
    }
    if (cut) {
        file.deleteRecursively()
    }
}

private fun shareFile(ctx: Context, file: File) {
    try {
        val dir = File(ctx.cacheDir, "shared_media_exports").apply { mkdirs() }
        val out = File(dir, file.name)
        if (file.isDirectory) return
        file.copyTo(out, overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            ctx, ctx.packageName + ".fileprovider", out
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "分享"))
    } catch (e: Exception) {
        Toast.makeText(ctx, "分享失败：${e.message}", Toast.LENGTH_SHORT).show()
    }
}

// ---------------- 相册 ----------------

data class AlbumInfo(
    val dir: File,
    val name: String,
    val photos: List<File>,
    val builtin: Boolean = false
)

fun loadAlbums(
    ctx: Context,
    imageRoot: File = albumsRoot(ctx),
    videoRoot: File = workspaceRoot(ctx)
): List<AlbumInfo> {
    val dirs = imageRoot.listFiles { f -> f.isDirectory } ?: emptyArray()
    val albums = dirs.map { dir ->
        val photos = (dir.listFiles { f -> f.isFile && isImageName(f.name) } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
            .toList()
        AlbumInfo(dir, dir.name, photos)
    }.filter { it.photos.isNotEmpty() }.sortedByDescending { it.photos.first().lastModified() }
    val rootPhotos = (imageRoot.listFiles { f -> f.isFile && isImageName(f.name) } ?: emptyArray())
        .sortedByDescending { it.lastModified() }
    val all = (rootPhotos + albums.flatMap { it.photos }).sortedByDescending { it.lastModified() }
    val videos = (videoRoot.listFiles() ?: emptyArray())
        .filter { it.isFile && kindOf(it) == FileKind.Video }
        .sortedByDescending { it.lastModified() }
    val builtin = listOf(
        AlbumInfo(imageRoot, "全部照片", all, builtin = true),
        AlbumInfo(imageRoot, "视频", videos, builtin = true)
    )
    return builtin + albums
}

@Composable
fun PrologueAlbumsScreen(
    modifier: Modifier = Modifier,
    privateMode: Boolean = false,
    onExitPrivate: (() -> Unit)? = null
) {
    val ctx = LocalContext.current
    val imageRoot = remember { if (privateMode) prologuePrivateRoot(ctx) else albumsRoot(ctx) }
    val videoRoot = remember { if (privateMode) imageRoot else workspaceRoot(ctx) }
    val trashBucket = if (privateMode) PrologueTrash.Bucket.PRIVATE else PrologueTrash.Bucket.ALBUM
    var albums by remember { mutableStateOf<List<AlbumInfo>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var openAlbum by remember { mutableStateOf<AlbumInfo?>(null) }
    var showTrash by remember { mutableStateOf(false) }
    var pendingUris by remember { mutableStateOf<List<Uri>?>(null) }
    val scope = rememberCoroutineScope()
    var showAddSheet by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var pickerBucket by remember { mutableStateOf<String?>(null) }
    var pendingImportUris by remember { mutableStateOf<List<Uri>?>(null) }
    var pickerVideo by remember { mutableStateOf(false) }
    var importVideo by remember { mutableStateOf(false) }
    var showPrivateLock by remember { mutableStateOf(false) }
    var privateOpen by remember { mutableStateOf(false) }
    var showPrivateSettings by remember { mutableStateOf(false) }
    var vaultLease by remember { mutableStateOf<ProloguePrivateVault.Lease?>(null) }
    var vaultReady by remember { mutableStateOf(!privateMode) }
    var leavingPrivate by remember { mutableStateOf(false) }
    LaunchedEffect(privateMode) {
        if (privateMode) {
            vaultLease = ProloguePrivateVault.acquireLease(ctx)
            vaultReady = true
        }
    }
    fun leavePrivate() {
        if (leavingPrivate) return
        leavingPrivate = true
        scope.launch {
            val lease = vaultLease
            vaultLease = null
            if (lease != null) {
                withContext(Dispatchers.IO) { lease.release() }
            }
            onExitPrivate?.invoke()
        }
    }
    val openPrivateRequest = PrologueDrawer.openPrivateAlbum
    LaunchedEffect(openPrivateRequest) {
        if (openPrivateRequest && !privateMode) {
            PrologueDrawer.openPrivateAlbum = false
            showPrivateLock = true
        }
    }
    if (!privateMode && showPrivateLock) {
        ProloguePrivateLockScreen(
            onCancel = { showPrivateLock = false },
            onUnlocked = { showPrivateLock = false; privateOpen = true }
        )
        return
    }
    if (!privateMode && privateOpen) {
        PrologueAlbumsScreen(
            modifier = modifier,
            privateMode = true,
            onExitPrivate = { privateOpen = false }
        )
        return
    }
    if (privateMode && showPrivateSettings) {
        ProloguePrivateSettingsScreen(onBack = { showPrivateSettings = false })
        return
    }
    if (showAddSheet) {
        PrologueAddPhotosSheet(
            onDismiss = { showAddSheet = false },
            onPick = { name, videos ->
                pickerBucket = name
                pickerVideo = videos
                showAddSheet = false
                showPicker = true
            }
        )
    }

    if (showPicker) {
        Dialog(
            onDismissRequest = { showPicker = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                ProloguePhotoPicker(
                    initialBucket = pickerBucket,
                    videoMode = pickerVideo,
                    onClose = { showPicker = false },
                    onPicked = { uris ->
                        showPicker = false
                        importVideo = pickerVideo
                        pendingImportUris = uris
                    }
                )
            }
        }
    }
    var menuAlbum by remember { mutableStateOf<AlbumInfo?>(null) }
    var renameAlbum by remember { mutableStateOf<AlbumInfo?>(null) }
    var deleteAlbum by remember { mutableStateOf<AlbumInfo?>(null) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) pendingUris = uris }

    LaunchedEffect(PrologueRefresh.version, vaultReady) {
        if (privateMode && !vaultReady) return@LaunchedEffect
        albums = withContext(Dispatchers.IO) {
            if (!privateMode) {
                val legacy = legacyAlbumsRoot(ctx)
                if (legacy.isDirectory) {
                    legacy.listFiles()?.filter { it.isDirectory }?.forEach { src ->
                        val dir = File(imageRoot, src.name).apply { mkdirs() }
                        src.listFiles()?.forEach { f -> runCatching { f.copyTo(File(dir, f.name), false) } }
                    }
                }
            }
            loadAlbums(ctx, imageRoot, videoRoot)
        }
        loaded = true
    }

    BackHandler(enabled = !showPicker && pendingUris == null) {
        if (privateMode) leavePrivate() else PrologueNav.requestExit?.invoke()
    }
    if (leavingPrivate) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            )
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("正在锁定私密相册…", fontSize = 14.sp)
                }
            }
        }
    }

    val album = openAlbum
    val screenKey = when {
        album != null -> "album"
        showTrash -> "trash"
        else -> "list"
    }
    AnimatedContent(
        targetState = screenKey,
        transitionSpec = {
            // 整页推入推出，不做半透明交叉，避免两张内容叠在一起出残影
            if (targetState == "list") {
                slideInHorizontally(androidx.compose.animation.core.tween(280)) { -it } togetherWith
                    slideOutHorizontally(androidx.compose.animation.core.tween(280)) { it }
            } else {
                slideInHorizontally(androidx.compose.animation.core.tween(280)) { it } togetherWith
                    slideOutHorizontally(androidx.compose.animation.core.tween(280)) { -it }
            }
        },
        label = "prologue_albums_screen"
    ) { key ->
        when (key) {
            "album" -> {
                val selectedAlbum = openAlbum
                if (selectedAlbum != null) {
                    AlbumDetailScreen(
                        album = selectedAlbum,
                        imageRoot = imageRoot,
                        trashBucket = trashBucket,
                        onBack = {
                            openAlbum = null
                            scope.launch { albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) } }
                        },
                        onAlbumsChanged = {
                            scope.launch { albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) } }
                        }
                    )
                }
            }
            "trash" -> {
                PrologueTrashScreen(
                    bucket = trashBucket,
                    animateSelf = false,
                    onBack = {
                        showTrash = false
                        scope.launch { albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) } }
                    }
                )
            }
            else -> {
        val renameTarget = renameAlbum
        if (renameTarget != null) {
            var name by remember(renameTarget) { mutableStateOf(renameTarget.name) }
            CleanAlertDialog(
                modifier = Modifier,
                icon = null,
                properties = DialogProperties(),
                onDismissRequest = { renameAlbum = null },
                title = { Text("重命名相册") },
                text = {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val target = File(imageRoot, name.ifBlank { renameTarget.name })
                        if (!target.exists()) {
                            renameTarget.dir.renameTo(target)
                        }
                        renameAlbum = null
                        scope.launch { albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) } }
                    }) { Text("确定") }
                },
                dismissButton = { TextButton(onClick = { renameAlbum = null }) { Text("取消") } }
            )
        }

        val deleteTarget = deleteAlbum?.takeIf { !it.builtin }
        if (deleteTarget != null) {
            CleanAlertDialog(
                modifier = Modifier,
                icon = null,
                properties = DialogProperties(),
                textBottomPadding = 0.dp,
                onDismissRequest = { deleteAlbum = null },
                title = { Text("删除相册") },
                text = {
                    Column(Modifier.fillMaxWidth()) {
                        Text("删除「${deleteTarget.name}」？\n\n仅删相册：照片移回全部照片\n连照片删除：照片会移到回收站")
                        Spacer(Modifier.height(18.dp))
                        ProloguePillButton("仅删相册", primary = true) {
                            runCatching {
                                deleteTarget.dir.listFiles()?.forEach { f ->
                                    val same = File(imageRoot, f.name)
                                    if (same.exists() && same.length() == f.length()) {
                                        f.delete()
                                    } else {
                                        var out = same
                                        var i = 1
                                        while (out.exists()) {
                                            out = File(imageRoot, "${f.nameWithoutExtension}_${i++}.${f.extension}")
                                        }
                                        if (!f.renameTo(out)) {
                                            runCatching { f.copyTo(out, overwrite = false); f.delete() }
                                        }
                                    }
                                }
                            }
                            deleteTarget.dir.deleteRecursively()
                            deleteAlbum = null
                            scope.launch { albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) } }
                        }
                        Spacer(Modifier.height(10.dp))
                        ProloguePillButton("连照片删除", danger = true) {
                            deleteAlbum = null
                            scope.launch {
                                val files = deleteTarget.dir.listFiles()?.toList().orEmpty()
                                val moved = withContext(Dispatchers.IO) {
                                    files.count { PrologueTrash.moveToTrash(ctx, it, trashBucket) }
                                }
                                val remaining = deleteTarget.dir.listFiles()?.size ?: 0
                                if (remaining == 0) {
                                    deleteTarget.dir.deleteRecursively()
                                }
                                albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) }
                                Toast.makeText(
                                    ctx,
                                    if (remaining == 0) "已移入回收站 $moved 张"
                                    else "有 $remaining 项未能移入回收站",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = null
            )
        }

        val importUris = pendingImportUris
        if (importUris != null && importVideo) {
            CleanAlertDialog(
                modifier = Modifier,
                icon = null,
                properties = DialogProperties(),
                onDismissRequest = { pendingImportUris = null },
                title = { Text("导入视频（${importUris.size} 个）") },
                text = { Text("导入到「视频」相册") },
                confirmButton = {
                    TextButton(onClick = {
                        val uris2 = importUris
                        pendingImportUris = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val dir = videoRoot
                                    uris2.forEach { uri ->
                                        val n = displayNameOf(ctx, uri)
                                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                                            var out = File(dir, n)
                                            var i = 1
                                            while (out.exists()) {
                                                out = File(dir, "${n.substringBeforeLast('.')}_${i++}.${n.substringAfterLast('.', "mp4")}")
                                            }
                                            out.outputStream().use { o -> input.copyTo(o) }
                                        }
                                    }
                                }
                                albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) }
                                Toast.makeText(ctx, "已导入到「视频」", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                Toast.makeText(ctx, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text("导入") }
                },
                dismissButton = { TextButton(onClick = { pendingImportUris = null }) { Text("取消") } }
            )
        }
        if (importUris != null && !importVideo) {
            val targets = remember(albums) {
                listOf("全部照片") + albums.filter { !it.builtin }.map { it.name }
            }
            var chosen by remember(importUris) { mutableStateOf("全部照片") }
            var newName by remember(importUris) { mutableStateOf("") }
            var newAlbumMode by remember(importUris) { mutableStateOf(false) }
            CleanAlertDialog(
                modifier = Modifier,
                icon = null,
                properties = DialogProperties(),
                textBottomPadding = 0.dp,
                onDismissRequest = { pendingImportUris = null },
                title = { Text("导入到（${importUris.size} 张）") },
                text = {
                    Column(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier
                                .heightIn(max = 150.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            targets.forEach { name ->
                                val selected = !newAlbumMode && chosen == name
                                Surface(
                                    shape = CircleShape,
                                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(CircleShape)
                                        .clickable {
                                            chosen = name
                                            newAlbumMode = false
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            name,
                                            fontSize = 14.sp,
                                            color = if (selected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (selected) {
                                            Text("✓", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (newAlbumMode) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(CircleShape)
                                    .clickable { newAlbumMode = true }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "＋ 新建相册",
                                        fontSize = 14.sp,
                                        color = if (newAlbumMode) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (newAlbumMode) {
                                        Text("✓", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                        if (newAlbumMode) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = newName,
                                onValueChange = { newName = it },
                                label = { Text("相册名称", fontSize = 13.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        ProloguePillButton("导入", primary = true) {
                            val target = if (newAlbumMode) newName.trim().ifBlank { "新相册" } else chosen
                            val uris2 = importUris
                            pendingImportUris = null
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        val dir = if (target == "全部照片") imageRoot
                                        else File(imageRoot, target).apply { mkdirs() }
                                        uris2.forEach { uri ->
                                            val n = displayNameOf(ctx, uri)
                                            ctx.contentResolver.openInputStream(uri)?.use { input ->
                                                var out = File(dir, n)
                                                var i = 1
                                                while (out.exists()) {
                                                    out = File(dir, "${n.substringBeforeLast('.')}_${i++}.${n.substringAfterLast('.', "jpg")}")
                                                }
                                                out.outputStream().use { o -> input.copyTo(o) }
                                            }
                                        }
                                    }
                                    albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) }
                                    Toast.makeText(ctx, "已导入到「$target」", Toast.LENGTH_SHORT).show()
                                } catch (e: Exception) {
                                    Toast.makeText(ctx, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        ProloguePillButton("取消") { pendingImportUris = null }
                    }
                },
                confirmButton = {},
                dismissButton = null
            )
        }

        val uris = pendingUris
        if (uris != null) {
            var albumName by remember(uris) {
                mutableStateOf("相册 " + SimpleDateFormat("MM-dd", Locale.US).format(Date()))
            }
            CleanAlertDialog(
                modifier = Modifier,
                icon = null,
                properties = DialogProperties(),
                onDismissRequest = { pendingUris = null },
                title = { Text("导入到相册") },
                text = {
                    Column {
                        Text(
                            "将导入 ${uris.size} 张图片",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = albumName,
                            onValueChange = { albumName = it },
                            label = { Text("相册名称") },
                            singleLine = true
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val name = albumName.ifBlank { "相册" }
                        pendingUris = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val dir = File(imageRoot, name).apply { mkdirs() }
                                    uris.forEachIndexed { index, uri ->
                                        val n = displayNameOf(ctx, uri)
                                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                                            File(dir, n).outputStream().use { out -> input.copyTo(out) }
                                        }
                                    }
                                }
                                albums = withContext(Dispatchers.IO) { loadAlbums(ctx, imageRoot, videoRoot) }
                                Toast.makeText(ctx, "已导入「$name」", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                Toast.makeText(ctx, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text("导入") }
                },
                dismissButton = { TextButton(onClick = { pendingUris = null }) { Text("取消") } }
            )
        }

        Column(
            modifier = modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (privateMode) {
                    IconButton(onClick = { leavePrivate() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                } else {
                    IconButton(onClick = { PrologueDrawer.open() }) {
                        Icon(
                            Icons.Outlined.Menu,
                            contentDescription = "打开菜单",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        if (privateMode) "私密相册" else "相册",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    if (privateMode) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                if (privateMode) {
                    IconButton(onClick = { showPrivateSettings = true }) {
                        Icon(
                            Icons.Outlined.Settings,
                            contentDescription = "私密相册设置",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { showTrash = true }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "回收站",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { showAddSheet = true },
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
                            contentDescription = "导入图片",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
            val photoTotal = albums.firstOrNull { it.builtin && it.name == "全部照片" }?.photos?.size ?: 0
            Text(
                if (albums.isEmpty()) "还没有照片" else "${albums.size} 个相册 · $photoTotal 张照片",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))

            if (!loaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                return@Column
            }
            if (albums.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("还没有照片", fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "导入几张照片就能开始整理",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { showAddSheet = true }) { Text("导入照片") }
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
                gridItems(albums, key = { it.name + "|" + it.dir.absolutePath }) { info ->
                    Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) {
                        AlbumCard(
                            info = info,
                            onClick = { openAlbum = info },
                            onRename = { if (!info.builtin) renameAlbum = info },
                            onDelete = { if (!info.builtin) deleteAlbum = info }
                        )
                    }
                }
            }
        }
            }
        }
    }
}

@Composable
private fun AlbumCard(
    info: AlbumInfo,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .combinedClickable(onClick = onClick, onLongClick = { if (!info.builtin) menuOpen = true })
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.92f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center
                ) {
                    val cover = info.photos.firstOrNull()
                    if (cover != null && kindOf(cover) == FileKind.Video) {
                        val videoThumb = rememberVideoThumbInfo(cover)
                        val coverBitmap = videoThumb.bitmap
                        if (coverBitmap != null) {
                            Image(
                                bitmap = coverBitmap,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                Icons.Outlined.Movie,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    } else if (cover != null) {
                        AsyncImage(
                            model = cover,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            Icons.Outlined.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(32.dp)
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.88f)
                    ) {
                        Text(
                            text = if (info.builtin) "内置" else "本地",
                            color = Color(0xFF1F1F1F),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = info.name,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = albumSubtitle(info),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
            }
        }
        if (!info.builtin) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("重命名") },
                    onClick = { menuOpen = false; onRename() }
                )
                DropdownMenuItem(
                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                    onClick = { menuOpen = false; onDelete() }
                )
            }
        }
    }
}

/** 卡片副标题：「24 张 · 今天」 */
private fun albumSubtitle(info: AlbumInfo): String {
    val cover = info.photos.firstOrNull() ?: return "0 张"
    return "${info.photos.size} 张 · ${relativeDayLabel(cover.lastModified())}"
}

/** 按自然日算相对时间：今天 / 昨天 / N 天前 / 日期 */
private fun relativeDayLabel(ts: Long): String {
    val dayMs = 24L * 60 * 60 * 1000
    val todayStart = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = Math.floorDiv(ts - todayStart, dayMs).toInt()
    return when {
        days == 0 -> "今天"
        days == -1 -> "昨天"
        days > -7 -> "${-days} 天前"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ts))
    }
}

@Composable
private fun AlbumDetailScreen(
    album: AlbumInfo,
    imageRoot: File,
    trashBucket: PrologueTrash.Bucket,
    onBack: () -> Unit,
    onAlbumsChanged: () -> Unit = {}
) {
    val photos = remember(album) {
        androidx.compose.runtime.mutableStateListOf<File>().apply { addAll(album.photos) }
    }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    var videoToPlay by remember { mutableStateOf<File?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var createAlbumFromSelection by remember { mutableStateOf(false) }
    var moveDialog by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val goBack: () -> Unit = { onBack() }
    BackHandler(enabled = selecting) {
        selecting = false
        selected = emptySet()
    }
    BackHandler(enabled = !selecting) { goBack() }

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
            IconButton(onClick = {
                if (selecting) {
                    selecting = false
                    selected = emptySet()
                } else {
                    goBack()
                }
            }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
            Text(
                if (selecting) "已选 ${selected.size} 项" else album.name,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (selecting) {
                TextButton(onClick = {
                    selected = if (selected.size == photos.size) emptySet()
                    else photos.map { it.absolutePath }.toSet()
                }) { Text("全选") }
            } else {
                TextButton(onClick = {
                    selecting = true
                    selected = emptySet()
                }) { Text("选择") }
            }
        }

        if (photos.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    if (album.name == "视频") "还没有视频" else "还没有照片",
                    fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "回相册页，用右上角的 + 导入",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = goBack) { Text("返回相册") }
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = PaddingValues(bottom = 140.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            gridItems(photos, key = { it.absolutePath }) { photo ->
                val isVideo = kindOf(photo) == FileKind.Video
                val isSelected = selected.contains(photo.absolutePath)
                Box(
                    Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = {
                                if (selecting) {
                                    selected = if (isSelected) selected - photo.absolutePath
                                    else selected + photo.absolutePath
                                } else if (isVideo) {
                                    videoToPlay = photo
                                } else {
                                    viewerIndex = photos.indexOf(photo)
                                }
                            },
                            onLongClick = {
                                selecting = true
                                selected = selected + photo.absolutePath
                            }
                        )
                ) {
                    if (isVideo) {
                        val videoThumb = rememberVideoThumbInfo(photo)
                        val videoBitmap = videoThumb.bitmap
                        if (videoBitmap != null) {
                            Image(
                                bitmap = videoBitmap,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.Movie,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (videoThumb.durationMs > 0) {
                            Text(
                                formatVideoDuration(videoThumb.durationMs),
                                color = Color.White,
                                fontSize = 10.sp,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(4.dp)
                                    .background(
                                        Color(0x99000000),
                                        RoundedCornerShape(4.dp)
                                    )
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    } else {
                        AsyncImage(
                            model = photo,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (selecting) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                    else Color.Transparent
                                )
                        )
                        if (isSelected) {
                            Icon(
                                Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    val albumActions = listOf(
        "删除" to Icons.Outlined.Delete,
        "压缩" to Icons.Outlined.Archive,
        "分享" to Icons.Outlined.Share,
        "新建相册" to Icons.Outlined.Add,
        "移动" to Icons.Outlined.Folder,
        "导出" to Icons.Outlined.InsertDriveFile
    )
    val albumActionHandler: (Int) -> Unit = { index ->
        val picked = photos.filter { selected.contains(it.absolutePath) }
        when (index) {
            0 -> {
                if (picked.isNotEmpty()) {
                    scope.launch {
                        val moved = withContext(Dispatchers.IO) {
                            picked.filter { PrologueTrash.moveToTrash(ctx, it, trashBucket) }
                        }
                        moved.forEach { photos.remove(it) }
                        selected = emptySet()
                        selecting = false
                        onAlbumsChanged()
                        val failed = picked.size - moved.size
                        Toast.makeText(
                            ctx,
                            when {
                                moved.isEmpty() -> "移入回收站失败"
                                failed > 0 -> "已移入回收站 ${moved.size} 张，$failed 张失败"
                                else -> "已移入回收站 ${moved.size} 张"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                        if (photos.isEmpty()) onBack()
                    }
                }
            }
            1 -> {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                scope.launch {
                    try {
                        val out = File(workspaceRoot(ctx), "相册_${album.name}_$stamp.zip")
                        withContext(Dispatchers.IO) {
                            Engine.compress(picked, out, Engine.FMT_ZIP, 5, null)
                        }
                        Toast.makeText(ctx, "已压缩：${out.name}", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "压缩失败：${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            2 -> picked.forEach { shareFile(ctx, it) }
            3 -> createAlbumFromSelection = true
            4 -> moveDialog = true
            else -> {
                val stamp = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
                scope.launch {
                    try {
                        val dir = withContext(Dispatchers.IO) {
                            var d = File(workspaceRoot(ctx), "相册导出 $stamp")
                            var i = 1
                            while (d.exists()) d = File(workspaceRoot(ctx), "相册导出 $stamp-$i")
                            d.mkdirs()
                            picked.forEach { f ->
                                var out = File(d, f.name)
                                var n = 1
                                while (out.exists()) {
                                    out = File(d, "${f.nameWithoutExtension}_$n.${f.extension}")
                                    n++
                                }
                                runCatching { f.copyTo(out, overwrite = false) }
                            }
                            d
                        }
                        Toast.makeText(ctx, "已导出到：${dir.name}", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    LaunchedEffect(selecting, selected.size) {
        if (selecting && selected.isNotEmpty()) {
            PrologueChrome.enter(albumActions, albumActionHandler)
        } else {
            PrologueChrome.exit()
        }
    }
    DisposableEffect(Unit) {
        onDispose { PrologueChrome.exit() }
    }

    if (moveDialog) {
        val targets = remember(album.dir, trashBucket) {
            buildList {
                addAll(
                    (imageRoot.listFiles { f -> f.isDirectory } ?: emptyArray())
                        .map { it.name }
                        .filter { it != album.name }
                )
                // 普通相册里可以把选中的照片移到私密相册
                if (trashBucket == PrologueTrash.Bucket.ALBUM) add("私密相册")
            }
        }
        var target by remember { mutableStateOf(targets.firstOrNull() ?: "") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { moveDialog = false },
            title = { Text("移动到相册") },
            text = {
                Column {
                    if (targets.isEmpty()) {
                        Text("没有其他相册，请先新建", fontSize = 13.sp)
                    } else {
                        targets.take(6).forEach { name ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { target = name }
                                    .padding(vertical = 8.dp)
                            ) {
                                Text(
                                    if (target == name) "● $name" else "○ $name",
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = target.isNotBlank(), onClick = {
                    val picked = album.photos.filter { selected.contains(it.absolutePath) }
                    moveDialog = false
                    scope.launch {
                        val moveInto: (File) -> Unit = { destDir ->
                            picked.forEach { f ->
                                var out = File(destDir, f.name)
                                var i = 1
                                while (out.exists()) {
                                    out = File(destDir, "${f.nameWithoutExtension}_${i++}.${f.extension}")
                                }
                                f.copyTo(out, overwrite = false)
                                f.delete()
                            }
                        }
                        withContext(Dispatchers.IO) {
                            if (target == "私密相册") {
                                ProloguePrivateVault.withSession(ctx) { privateRoot ->
                                    moveInto(privateRoot)
                                }
                            } else {
                                moveInto(File(imageRoot, target).apply { mkdirs() })
                            }
                        }
                        selected = emptySet()
                        selecting = false
                        onAlbumsChanged()
                    }
                }) { Text("移动") }
            },
            dismissButton = { TextButton(onClick = { moveDialog = false }) { Text("取消") } }
        )
    }

    if (createAlbumFromSelection) {
        var name by remember { mutableStateOf("新相册") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { createAlbumFromSelection = false },
            title = { Text("新建相册") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    var target = name.ifBlank { "新相册" }
                    if (target == "全部照片" || target == "视频" || target == "全部") target = "新相册"
                    val picked = photos.filter { selected.contains(it.absolutePath) }
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val dir = File(imageRoot, target).apply { mkdirs() }
                            picked.forEach { f ->
                                var out = File(dir, f.name)
                                var i = 1
                                while (out.exists()) {
                                    out = File(dir, "${f.nameWithoutExtension}_${i++}.${f.extension}")
                                }
                                if (!f.renameTo(out)) {
                                    runCatching {
                                        f.copyTo(out, overwrite = false)
                                        f.delete()
                                    }
                                }
                            }
                        }
                        createAlbumFromSelection = false
                        selecting = false
                        selected = emptySet()
                        onAlbumsChanged()
                    }
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { createAlbumFromSelection = false }) { Text("取消") } }
        )
    }

    val playingVideo = videoToPlay
    if (playingVideo != null) {
        PrologueVideoPlayerDialog(
            file = playingVideo,
            onClose = { videoToPlay = null }
        )
    }

    val index = viewerIndex
    if (index != null) {
        PhotoViewerDialog(
            photos = photos,
            start = index,
            trashBucket = trashBucket,
            imageRoot = imageRoot,
            onDismiss = { viewerIndex = null },
            onDeleted = { f ->
                photos.remove(f)
                if (photos.isEmpty()) {
                    onAlbumsChanged()
                    onBack()
                }
            }
        )
    }
}

@Composable
private fun PhotoViewerDialog(
    photos: List<File>,
    start: Int,
    onDismiss: () -> Unit,
    onDeleted: (File) -> Unit = {},
    trashBucket: PrologueTrash.Bucket = PrologueTrash.Bucket.ALBUM,
    imageRoot: File? = null
) {
    val pagerState = rememberPagerState(initialPage = start) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    var showChrome by remember { mutableStateOf(true) }
    var showMore by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<File?>(null) }
    var addToAlbumFor by remember { mutableStateOf<File?>(null) }
    var renameFor by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    var infoFor by remember { mutableStateOf<File?>(null) }
    val ctx = LocalContext.current
    val current = photos.getOrNull(pagerState.currentPage)
    val scope = rememberCoroutineScope()
    var pendingGallerySave by remember { mutableStateOf<File?>(null) }
    val savePhotoToPhone: (File) -> Unit = { file ->
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { saveMediaToGallery(ctx, file) }
            }
            result.onSuccess { saved ->
                Toast.makeText(
                    ctx,
                    "已保存到 ${saved.folder}/${saved.displayName}",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { error ->
                Toast.makeText(
                    ctx,
                    "保存失败：${error.message ?: "未知错误"}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    val galleryPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingGallerySave
        pendingGallerySave = null
        if (granted && pending != null) {
            savePhotoToPhone(pending)
        } else if (!granted) {
            Toast.makeText(ctx, "没有存储权限，无法保存到相册", Toast.LENGTH_SHORT).show()
        }
    }
    val density = LocalDensity.current
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 看图 dock：宽 = 屏宽 - 2×16dp，5 等分，项内左右各 6dp 内边距；锚到最后一格中心、dock 上沿
            val anchorX = with(density) { 16.dp.roundToPx() } +
                (((constraints.maxWidth - with(density) { 32.dp.roundToPx() }) * 0.9f).roundToInt())
            val anchorY = constraints.maxHeight - navBottomPx - with(density) { 80.dp.roundToPx() }
            Box(Modifier.fillMaxSize()) {
            current?.let { f ->
                AsyncImage(
                    model = f,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(32.dp)
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                )
            }
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomed,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                ZoomableImage(photos[page], { zoomed = it }, onTap = { showChrome = !showChrome })
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(96.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.55f),
                                androidx.compose.ui.graphics.Color.Transparent
                            )
                        )
                    )
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(
                                androidx.compose.ui.graphics.Color.Transparent,
                                Color.Black.copy(alpha = 0.55f)
                            )
                        )
                    )
            )

            androidx.compose.animation.AnimatedVisibility(
                visible = showChrome,
                enter = androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut()
            ) {
                Column(Modifier.fillMaxSize()) {
                    moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface(
                        role = moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole.BottomNavigation,
                        shape = RoundedCornerShape(18.dp),
                        fallbackColor = Color.Black.copy(alpha = 0.45f),
                        modifier = Modifier
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                    ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", tint = Color.White)
                        }
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(current?.lastModified() ?: System.currentTimeMillis())),
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 15.sp
                            )
                            Text(
                                SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(current?.lastModified() ?: System.currentTimeMillis())),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        }
                        IconButton(onClick = { current?.let { shareFile(ctx, it) } }) {
                            Icon(Icons.Outlined.Share, contentDescription = "分享", tint = Color.White)
                        }
                    }
                    }
                    Spacer(Modifier.weight(1f))
                    moe.ouom.neriplayer.ui.component.navigation.CleanFloatingTabBar(
                        items = listOf(
                            moe.ouom.neriplayer.navigation.Destinations.PrologueViewer0 to Icons.Outlined.Share,
                            moe.ouom.neriplayer.navigation.Destinations.PrologueViewer1 to Icons.Outlined.Edit,
                            moe.ouom.neriplayer.navigation.Destinations.PrologueViewer2 to Icons.Outlined.Star,
                            moe.ouom.neriplayer.navigation.Destinations.PrologueViewer3 to Icons.Outlined.Delete,
                            moe.ouom.neriplayer.navigation.Destinations.PrologueViewer4 to Icons.Outlined.MoreVert
                        ),
                        currentDestination = null,
                        onItemSelected = { dest ->
                            when (dest) {
                                moe.ouom.neriplayer.navigation.Destinations.PrologueViewer0 ->
                                    current?.let { shareFile(ctx, it) }
                                moe.ouom.neriplayer.navigation.Destinations.PrologueViewer1 ->
                                    editing = current
                                moe.ouom.neriplayer.navigation.Destinations.PrologueViewer2 ->
                                    current?.let { f ->
                                        val prefs = ctx.getSharedPreferences("prologue_fav_files", Context.MODE_PRIVATE)
                                        val set = (prefs.getStringSet("set", emptySet()) ?: emptySet()).toMutableSet()
                                        if (!set.remove(f.absolutePath)) set.add(f.absolutePath)
                                        prefs.edit().putStringSet("set", set).apply()
                                    }
                                moe.ouom.neriplayer.navigation.Destinations.PrologueViewer3 ->
                                    current?.let { f ->
                                        scope.launch {
                                            val moved = withContext(Dispatchers.IO) {
                                                PrologueTrash.moveToTrash(ctx, f, trashBucket)
                                            }
                                            Toast.makeText(
                                                ctx,
                                                if (moved) "已移入回收站" else "删除失败",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            if (moved) {
                                                onDeleted(f)
                                                if (photos.size <= 1) onDismiss()
                                            }
                                        }
                                    }
                                else -> showMore = true
                            }
                        }
                    )
                }
            }
            }
            // BUG-14：锚点按 dock 布局放在最后一格（「更多」）上方，菜单向上弹出，不遮住按钮
            Box(
                Modifier
                    .offset { IntOffset(anchorX, anchorY) }
                    .size(1.dp)
            ) {
                DropdownMenu(
                    expanded = showMore,
                    onDismissRequest = { showMore = false }
                ) {
                    val f = current
                    if (f != null) {
                        MoreItem("添加到相册", Icons.Outlined.Image) { showMore = false; addToAlbumFor = f }
                        MoreItem("下载到手机", Icons.Outlined.Download) {
                            showMore = false
                            val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                                ContextCompat.checkSelfPermission(
                                    ctx,
                                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                                ) != PackageManager.PERMISSION_GRANTED
                            if (needsPermission) {
                                pendingGallerySave = f
                                galleryPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else {
                                savePhotoToPhone(f)
                            }
                        }
                        MoreItem("详情", Icons.Outlined.Info) { showMore = false; infoFor = f }
                        MoreItem("复制到剪贴板", Icons.Outlined.ContentCopy) {
                            showMore = false
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("path", f.absolutePath))
                            Toast.makeText(ctx, "路径已复制", Toast.LENGTH_SHORT).show()
                        }
                        MoreItem("重命名", Icons.Outlined.Edit) {
                            showMore = false
                            renameFor = f
                            renameText = f.nameWithoutExtension
                        }
                    }
                }
            }
        }
    }

    val addTarget = addToAlbumFor
    if (addTarget != null) {
        val albumRoot = imageRoot ?: albumsRoot(ctx)
        val albumsForAdd = remember(addTarget, albumRoot) {
            loadAlbums(ctx, albumRoot, albumRoot).filter { !it.builtin }
        }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { addToAlbumFor = null },
            title = { Text("添加到相册") },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (albumsForAdd.isEmpty()) {
                        Text(
                            "请先在相册页新建相册",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        albumsForAdd.forEach { al ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        runCatching {
                                            var out = File(al.dir, addTarget.name)
                                            var i = 1
                                            while (out.exists()) {
                                                out = File(al.dir, "${addTarget.nameWithoutExtension}_${i++}.${addTarget.extension}")
                                            }
                                            addTarget.copyTo(out, overwrite = false)
                                        }
                                        Toast.makeText(ctx, "已添加到「${al.name}」", Toast.LENGTH_SHORT).show()
                                        addToAlbumFor = null
                                    }
                                    .padding(horizontal = 4.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    al.name,
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "${al.photos.size} 张",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (trashBucket == PrologueTrash.Bucket.ALBUM) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    addToAlbumFor = null
                                    scope.launch {
                                        val ok = runCatching {
                                            ProloguePrivateVault.withSession(ctx) { privateRoot ->
                                                var out = File(privateRoot, addTarget.name)
                                                var i = 1
                                                while (out.exists()) {
                                                    out = File(privateRoot, "${addTarget.nameWithoutExtension}_${i++}.${addTarget.extension}")
                                                }
                                                addTarget.copyTo(out, overwrite = false)
                                            }
                                        }.isSuccess
                                        Toast.makeText(
                                            ctx,
                                            if (ok) "已添加到「私密相册」" else "添加失败",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "私密相册",
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addToAlbumFor = null }) { Text("关闭") } },
            dismissButton = null
        )
    }

    val ren = renameFor
    if (ren != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { renameFor = null },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val ext = ren.extension
                    val name = renameText.ifBlank { ren.nameWithoutExtension }
                    val target = File(ren.parentFile, if (ext.isBlank()) name else "$name.$ext")
                    if (target.absolutePath != ren.absolutePath && !target.exists()) {
                        ren.renameTo(target)
                        Toast.makeText(ctx, "已重命名", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "名称无效或已存在", Toast.LENGTH_SHORT).show()
                    }
                    renameFor = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameFor = null }) { Text("取消") } }
        )
    }

    val info = infoFor
    if (info != null) {
        val size = if (info.length() > 1024 * 1024) "${info.length() / 1024 / 1024} MB"
        else "${info.length() / 1024} KB"
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(info.absolutePath, opts)
        val dims = if (opts.outWidth > 0) "${opts.outWidth} × ${opts.outHeight}" else "未知"
        CleanAlertDialog(
            onDismissRequest = { infoFor = null },
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            title = { Text(info.name, fontSize = 15.sp) },
            text = {
                Text(
                    "尺寸：$dims\n大小：$size\n时间：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(info.lastModified()))}\n路径：${info.parentFile?.name}"
                )
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { infoFor = null }) { Text("关闭") } }
        )
    }

    val editFile = editing
    if (editFile != null) {
        ImageEditorDialog(
            file = editFile,
            onClose = { editing = null },
            onSaved = {}
        )
    }
}

@Composable
private fun ViewerAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}

@Composable
private fun MoreItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, fontSize = 15.sp) },
        onClick = onClick,
        trailingIcon = {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    )
}

private fun showPhotoInfo(ctx: Context, f: File) {
    val size = if (f.length() > 1024 * 1024) "${f.length() / 1024 / 1024} MB" else "${f.length() / 1024} KB"
    android.app.AlertDialog.Builder(ctx)
        .setTitle(f.name)
        .setMessage("大小：$size\n时间：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(f.lastModified()))}\n路径：${f.parentFile?.name}")
        .setPositiveButton("关闭", null)
        .show()
}

@Composable
private fun ZoomableImage(file: File, onZoomChange: (Boolean) -> Unit, onTap: () -> Unit = {}) {
    var scale by remember(file) { mutableStateOf(1f) }
    var offsetX by remember(file) { mutableStateOf(0f) }
    var offsetY by remember(file) { mutableStateOf(0f) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(file) {
                    detectTapGestures(
                        onTap = { onTap() },
                        onDoubleTap = {
                            if (scale > 1.5f) {
                                scale = 1f
                            } else {
                                scale = 2.5f
                            }
                            offsetX = 0f
                            offsetY = 0f
                        }
                    )
                }
                .pointerInput(file) {
                    // 手势分流：单指且未放大时不消费拖动，让外层 HorizontalPager 正常翻页；
                    // 双指捏合或已经放大（scale > 1）时才消费事件做缩放 / 平移。
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) break
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2 || scale > 1.01f) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (zoomChange != 1f || panChange.x != 0f || panChange.y != 0f) {
                                    val next = (scale * zoomChange).coerceIn(1f, 6f)
                                    scale = next
                                    if (next <= 1.01f) {
                                        offsetX = 0f
                                        offsetY = 0f
                                    } else {
                                        val maxX = w * (next - 1f) / 2f
                                        val maxY = h * (next - 1f) / 2f
                                        offsetX = (offsetX + panChange.x).coerceIn(-maxX, maxX)
                                        offsetY = (offsetY + panChange.y).coerceIn(-maxY, maxY)
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            AsyncImage(
                model = file,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    }
            )
        }
        LaunchedEffect(scale) { onZoomChange(scale > 1.01f) }
    }
}

// ---------------- 文件管理 ----------------


private fun actionIcon(label: String): ImageVector = when {
    label.contains("压缩") -> Icons.Outlined.Archive
    label.contains("解压") -> Icons.Outlined.Folder
    label.contains("查看内容") -> Icons.Outlined.Description
    label.contains("预览") -> Icons.Outlined.Visibility
    label.contains("导入到相册") -> Icons.Outlined.Image
    label.contains("重命名") -> Icons.Outlined.Edit
    label.contains("复制") -> Icons.Outlined.ContentCopy
    label.contains("剪切") -> Icons.Outlined.ContentCut
    label.contains("属性") -> Icons.Outlined.Info
    label.contains("收藏") -> Icons.Outlined.Star
    label.contains("分享") -> Icons.Outlined.Share
    label.contains("删除") -> Icons.Outlined.Delete
    else -> Icons.Outlined.InsertDriveFile
}

private enum class FileKind(val label: String) {
    All("全部"), Image("图片"), Video("视频"), Audio("音频"),
    Apk("安装包"), Archive("压缩包"), Doc("文档"), Other("其他")
}

private fun kindOf(f: File): FileKind {
    if (f.isDirectory) return FileKind.Other
    val n = f.name.lowercase(Locale.US)
    fun has(vararg exts: String) = exts.any { n.endsWith(it) }
    return when {
        has(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif", ".tiff", ".tif", ".dng", ".raw", ".svg") -> FileKind.Image
        has(".mp4", ".mkv", ".mov", ".avi", ".webm", ".flv", ".wmv", ".3gp", ".m4v", ".ts", ".rmvb", ".rm", ".mpg", ".mpeg") -> FileKind.Video
        has(".mp3", ".flac", ".wav", ".m4a", ".aac", ".ogg", ".opus", ".oga", ".wma", ".amr", ".ape", ".alac", ".aiff", ".aif", ".m4b", ".mid", ".midi", ".caf", ".ac3", ".dts") -> FileKind.Audio
        has(".apk", ".apks", ".apkm", ".xapk", ".aab", ".apk.1") -> FileKind.Apk
        has(".zip", ".7z", ".rar", ".tar", ".gz", ".tgz", ".bz2", ".xz", ".zst", ".iso", ".zipx", ".001", ".002") -> FileKind.Archive
        has(".txt", ".md", ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".epub", ".lrc", ".ini", ".json", ".xml", ".csv", ".log", ".html", ".htm") -> FileKind.Doc
        else -> FileKind.Other
    }
}

private enum class SortMode(val label: String) {
    Default("默认↑"), Name("名称"), Date("日期"), Type("类型")
}

private enum class Fmt(val label: String) {
    ZIP("ZIP"), SEVEN_Z("7Z"), TAR("TAR")
}

@Composable
fun PrologueFilesScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val workspace = remember { workspaceRoot(ctx) }
    // BUG-10：导入音频落在 LocalMediaSupport.downloadDirectory(ctx)/Imports，这里直接连到那个目录（不复制）
    val musicRoot = remember {
        runCatching {
            File(
                moe.ouom.neriplayer.data.local.media.LocalMediaSupport.downloadDirectory(ctx),
                "Imports"
            )
        }.getOrDefault(File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "Imports"))
    }
    var inMusic by remember { mutableStateOf(false) }
    val root = if (inMusic) musicRoot else workspace
    var cwd by remember { mutableStateOf(workspace) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var rawFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var sort by remember { mutableStateOf(SortMode.Default) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(FileKind.All) }
    var busy by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showKind by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    var deleteTargets by remember { mutableStateOf<List<File>?>(null) }
    var videoToPlay by remember { mutableStateOf<File?>(null) }
    var confirmDirectDelete by remember { mutableStateOf<List<File>?>(null) }
    var showCompressSettings by remember { mutableStateOf(false) }
    var showAlbumImport by remember { mutableStateOf(false) }
    var compressFor by remember { mutableStateOf<List<File>?>(null) }
    var extractTarget by remember { mutableStateOf<File?>(null) }
    var pendingAlbumSource by remember { mutableStateOf<File?>(null) }
    var renameFile by remember { mutableStateOf<File?>(null) }
    var propsFile by remember { mutableStateOf<File?>(null) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var archivePreview by remember { mutableStateOf<File?>(null) }
    var folderPreview by remember { mutableStateOf<File?>(null) }
    var archiveEntries by remember { mutableStateOf<List<String>?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val favPrefs = remember { ctx.getSharedPreferences("prologue_fav_files", Context.MODE_PRIVATE) }
    var favs by remember {
        mutableStateOf(favPrefs.getStringSet("set", emptySet()) ?: emptySet())
    }

    LaunchedEffect(cwd, refresh, PrologueRefresh.version) {
        rawFiles = withContext(Dispatchers.IO) { cwd.listFiles()?.toList().orEmpty() }
    }
    LaunchedEffect(rawFiles, sort, favoritesOnly, kind, favs) {
        entries = withContext(Dispatchers.IO) {
            val list = rawFiles.toMutableList()
            list.sortWith(
                when (sort) {
                    SortMode.Name -> compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) }
                    SortMode.Date -> compareBy<File> { !it.isDirectory }.thenByDescending { it.lastModified() }
                    SortMode.Type -> compareBy<File> { !it.isDirectory }.thenBy { it.extension.lowercase(Locale.US) }
                    SortMode.Default -> compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) }
                }
            )
            var filtered = if (favoritesOnly) list.filter { favs.contains(it.absolutePath) } else list
            if (kind != FileKind.All) {
                filtered = filtered.filter { kindOf(it) == kind }
            }
            filtered
        }
    }

    fun runTask(label: String, block: suspend () -> Unit) {
        busy = label
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                Toast.makeText(ctx, "失败：${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                busy = null
                refresh++
            }
        }
    }

    fun importToAlbum(source: File, albumName: String) {
        runTask("正在导入相册…") {
            withContext(Dispatchers.IO) {
                val target = File(albumsRoot(ctx), albumName).apply { mkdirs() }
                val images = if (source.isDirectory) {
                    source.walkTopDown().filter { it.isFile && isImageName(it.name) }.toList()
                } else {
                    listOf(source)
                }
                images.forEach { f ->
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
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        runTask("正在导入…") {
            withContext(Dispatchers.IO) {
                uris.forEach { uri ->
                    val name = displayNameOf(ctx, uri)
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        File(cwd, name).outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }
        }
    }

    fun switchLocation(toMusic: Boolean) {
        if (inMusic == toMusic) return
        if (toMusic) runCatching { musicRoot.mkdirs() }
        inMusic = toMusic
        cwd = if (toMusic) musicRoot else workspace
        selected = emptySet()
        favoritesOnly = false
        kind = FileKind.All
    }

    BackHandler(enabled = selected.isNotEmpty()) {
        selected = emptySet()
    }
    BackHandler(enabled = selected.isEmpty() && cwd != root) {
        cwd = cwd.parentFile ?: root
    }
    BackHandler(enabled = selected.isEmpty() && cwd == root && inMusic) {
        switchLocation(false)
    }
    BackHandler(enabled = selected.isEmpty() && cwd == root && !inMusic) {
        PrologueNav.requestExit?.invoke()
    }

    val navAnim = remember { androidx.compose.animation.core.Animatable(0f) }
    var lastDepth by remember { mutableStateOf(cwd.absolutePath.count { it == '/' }) }
    LaunchedEffect(cwd) {
        val depth = cwd.absolutePath.count { it == '/' }
        navAnim.snapTo(if (depth >= lastDepth) 1f else -1f)
        lastDepth = depth
        navAnim.animateTo(0f, androidx.compose.animation.core.tween(260))
    }

    if (showTrash) {
        PrologueTrashScreen(bucket = PrologueTrash.Bucket.FILES, onBack = {
            showTrash = false
            refresh++
        })
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .graphicsLayer {
                translationX = navAnim.value * 72.dp.toPx()
                alpha = 1f - kotlin.math.abs(navAnim.value) * 0.85f
            }
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { PrologueDrawer.open() }) {
                Icon(
                    Icons.Outlined.Menu,
                    contentDescription = "打开菜单",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(Modifier.weight(1f)) {
                Text("文件管理", style = MaterialTheme.typography.headlineSmall)
                Text(
                    (if (favoritesOnly) "收藏 · ${entries.size} 项" else "${entries.size} 项 · ${humanSize(entries.sumOf { if (it.isDirectory) 0L else it.length() })}"),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(onClick = { showSort = true }) {
                    Icon(
                        Icons.Outlined.Sort,
                        contentDescription = "排序：${sort.label}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
                    SortMode.values().forEach { mode ->
                        MenuRow(mode.label + if (mode == sort) "  ✓" else "") {
                            sort = mode
                            showSort = false
                        }
                    }
                }
            }
            IconButton(onClick = {
                favoritesOnly = !favoritesOnly
                Toast.makeText(
                    ctx,
                    if (favoritesOnly) "仅显示收藏" else "显示全部文件",
                    Toast.LENGTH_SHORT
                ).show()
            }) {
                Icon(
                    if (favoritesOnly) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                    contentDescription = "收藏",
                    tint = if (favoritesOnly) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(
                    onClick = { showCreate = true },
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
                            contentDescription = "新建",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                DropdownMenu(expanded = showCreate, onDismissRequest = { showCreate = false }) {
                    if (FileClip.file != null || FileClip.files.isNotEmpty()) {
                        MenuRow(if (FileClip.cut) "粘贴（移动）" else "粘贴（复制）") {
                            showCreate = false
                            val srcs = FileClip.files.ifEmpty { listOfNotNull(FileClip.file) }
                            runTask("粘贴中…") {
                                withContext(Dispatchers.IO) {
                                    srcs.forEach { copyInto(it, cwd, FileClip.cut) }
                                }
                                if (FileClip.cut) {
                                    FileClip.files = emptyList()
                                    FileClip.file = null
                                }
                            }
                        }
                    }
                    MenuRow("新建文件夹") {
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
                    MenuRow("新建文本文件") {
                        showCreate = false
                        runTask("创建中…") {
                            withContext(Dispatchers.IO) {
                                var f = File(cwd, "新建文本.txt")
                                var i = 1
                                while (f.exists()) f = File(cwd, "新建文本 ${i++}.txt")
                                f.writeText("")
                            }
                        }
                    }
                    MenuRow("从手机导入文件") {
                        showCreate = false
                        importPicker.launch(arrayOf("*/*"))
                    }
                    MenuRow("从文件导入压缩包") {
                        showCreate = false
                        importPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    }
                    MenuRow("从相册导入") {
                        showCreate = false
                        showAlbumImport = true
                    }
                    MenuRow("压缩 / 解压设置") {
                        showCreate = false
                        showCompressSettings = true
                    }
                }
                DropdownMenu(expanded = showAlbumImport, onDismissRequest = { showAlbumImport = false }) {
                    val list = remember(showAlbumImport) { loadAlbums(ctx).filter { !it.builtin } }
                    if (list.isEmpty()) {
                        MenuRow("还没有相册") { showAlbumImport = false }
                    } else {
                        list.forEach { al ->
                            MenuRow(al.name + "（${al.photos.size}）") {
                                showAlbumImport = false
                                scope.launch {
                                    val n = withContext(Dispatchers.IO) {
                                        al.photos.forEach { f ->
                                            var out = File(cwd, f.name)
                                            var i = 1
                                            while (out.exists()) {
                                                out = File(cwd, "${f.nameWithoutExtension}_${i++}.${f.extension}")
                                            }
                                            runCatching { f.copyTo(out, overwrite = false) }
                                        }
                                        al.photos.size
                                    }
                                    refresh++
                                    Toast.makeText(ctx, "已从「${al.name}」导入 $n 张", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }
        }

        // 位置入口：文件管理默认看工作区，「音乐」直接连到导入音频的 Imports 目录
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SortChip("我的空间", selected = !inMusic) { switchLocation(false) }
            SortChip("音乐", selected = inMusic) { switchLocation(true) }
        }
        Spacer(Modifier.height(8.dp))

        // 根目录时位置 chips 已经标出，不再重复面包屑
        if (cwd != root) {
            // 面包屑
            Row(verticalAlignment = Alignment.CenterVertically) {
                val crumbs = remember(cwd, root) {
                    val list = mutableListOf<File>()
                    var cur: File? = cwd
                    while (cur != null && cur.absolutePath.startsWith(root.absolutePath)) {
                        list.add(0, cur)
                        if (cur == root) break
                        cur = cur.parentFile
                    }
                    list
                }
                crumbs.forEachIndexed { index, dir ->
                    val label = if (dir == root) (if (inMusic) "音乐" else "我的空间") else dir.name
                    Text(
                        label,
                        fontSize = 13.sp,
                        color = if (index == crumbs.lastIndex) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clickable { cwd = dir }
                            .padding(vertical = 4.dp)
                    )
                    if (index != crumbs.lastIndex) {
                        Text(
                            " › ",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (selected.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${selected.size} 项", fontSize = 14.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    selected = entries.map { it.absolutePath }.toSet()
                }) { Text("全选") }
                TextButton(onClick = { selected = emptySet() }) { Text("取消") }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { showKind = true }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("类型：${kind.label}", fontSize = 12.sp)
                    }
                }
                DropdownMenu(expanded = showKind, onDismissRequest = { showKind = false }) {
                    FileKind.entries.take(6).forEach { k ->
                        MenuRow(k.label + if (k == kind) "  ✓" else "") {
                            kind = k
                            showKind = false
                        }
                    }
                }
            }
            SortChip("排序：${sort.label}", selected = false) { showSort = true }
        }
        Spacer(Modifier.height(10.dp))
        if (entries.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    if (inMusic) "这里还没有导入的音频" else "这里还没有文件",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                if (inMusic) {
                    Text(
                        "从其他应用导入的音频会出现在这里",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    TextButton(onClick = { showCreate = true }) { Text("＋ 新建") }
                }
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(bottom = 160.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(entries, key = { it.absolutePath }) { f ->
                Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) {
                FileRow(
                    file = f,
                    selected = selected.contains(f.absolutePath),
                    favorite = favs.contains(f.absolutePath),
                    actions = buildList {
                        add("压缩" to { compressFor = listOf(f) })
                        if (isArchiveName(f.name)) {
                            add("查看内容" to { archivePreview = f })
                            add("解压" to { extractTarget = f })
                        }
                        if (f.isDirectory) add("预览" to { folderPreview = f })
                        if (f.isDirectory || isImageName(f.name)) {
                            add("导入到相册" to { pendingAlbumSource = f })
                        }
                        if (isImageName(f.name)) add("预览" to { previewFile = f })
                        add("重命名" to { renameFile = f })
                        add("复制" to {
                            FileClip.file = f
                            FileClip.cut = false
                            Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                        })
                        add("剪切" to {
                            FileClip.file = f
                            FileClip.cut = true
                            Toast.makeText(ctx, "已剪切", Toast.LENGTH_SHORT).show()
                        })
                        add("属性" to { propsFile = f })
                        add(
                            (if (favs.contains(f.absolutePath)) "取消收藏" else "添加到收藏") to {
                                val set = favs.toMutableSet()
                                if (!set.remove(f.absolutePath)) set.add(f.absolutePath)
                                favs = set
                                favPrefs.edit().putStringSet("set", set).apply()
                            }
                        )
                        add("分享" to { shareFile(ctx, f) })
                        add("删除" to { deleteTargets = listOf(f) })
                    },
                    onClick = {
                        when {
                            selected.isNotEmpty() -> selected =
                                if (selected.contains(f.absolutePath)) selected - f.absolutePath
                                else selected + f.absolutePath
                            f.isDirectory -> cwd = f
                            kindOf(f) == FileKind.Video -> videoToPlay = f
                            isArchiveName(f.name) -> extractTarget = f
                            else -> Toast.makeText(ctx, "暂不支持打开这个文件", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onLongClick = {
                        selected = if (selected.contains(f.absolutePath)) selected - f.absolutePath
                        else selected + f.absolutePath
                    }
                )
                }
            }
        }
    }

    val fileActions = listOf(
        "压缩" to Icons.Outlined.Archive,
        "复制" to Icons.Outlined.ContentCopy,
        "剪切" to Icons.Outlined.ContentCut,
        "分享" to Icons.Outlined.Share,
        "导入相册" to Icons.Outlined.Image,
        "删除" to Icons.Outlined.Delete
    )
    val fileActionHandler: (Int) -> Unit = { index ->
        when (index) {
            0 -> compressFor = entries.filter { selected.contains(it.absolutePath) }
            1 -> {
                FileClip.files = entries.filter { selected.contains(it.absolutePath) }
                FileClip.cut = false
                Toast.makeText(ctx, "已复制 ${FileClip.files.size} 项", Toast.LENGTH_SHORT).show()
                selected = emptySet()
            }
            2 -> {
                FileClip.files = entries.filter { selected.contains(it.absolutePath) }
                FileClip.cut = true
                Toast.makeText(ctx, "已剪切 ${FileClip.files.size} 项", Toast.LENGTH_SHORT).show()
                selected = emptySet()
            }
            3 -> {
                entries.filter { selected.contains(it.absolutePath) }.take(1)
                    .forEach { shareFile(ctx, it) }
                selected = emptySet()
            }
            4 -> {
                val items = entries.filter { selected.contains(it.absolutePath) }
                if (items.isNotEmpty()) importToAlbum(items.first().parentFile ?: cwd, "相册 " + items.size)
                selected = emptySet()
            }
            else -> {
                val targets = entries.filter { selected.contains(it.absolutePath) }
                if (targets.isNotEmpty()) deleteTargets = targets
            }
        }
    }
    LaunchedEffect(selected.size) {
        if (selected.isNotEmpty()) PrologueChrome.enter(fileActions, fileActionHandler)
        else PrologueChrome.exit()
    }
    DisposableEffect(Unit) {
        onDispose { PrologueChrome.exit() }
    }

    val playingVideo = videoToPlay
    if (playingVideo != null) {
        PrologueVideoPlayerDialog(
            file = playingVideo,
            onClose = { videoToPlay = null }
        )
    }

    val deleteList = deleteTargets
    if (deleteList != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            textBottomPadding = 0.dp,
            onDismissRequest = { deleteTargets = null },
            title = {
                Text(
                    if (deleteList.size == 1) "删除「${deleteList.first().name}」"
                    else "删除 ${deleteList.size} 项"
                )
            },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "放入回收站：之后可在回收站恢复\n直接删除：删除后无法恢复",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(18.dp))
                    ProloguePillButton("放入回收站", primary = true) {
                        deleteTargets = null
                        selected = emptySet()
                        runTask("正在移入回收站…") {
                            val moved = withContext(Dispatchers.IO) {
                                deleteList.filter { PrologueTrash.moveToTrash(ctx, it, PrologueTrash.Bucket.FILES) }
                            }
                            val failed = deleteList.size - moved.size
                            Toast.makeText(
                                ctx,
                                when {
                                    moved.isEmpty() -> "移入回收站失败"
                                    failed > 0 -> "已移入回收站 ${moved.size} 项，$failed 项失败"
                                    else -> "已移入回收站 ${moved.size} 项"
                                },
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    ProloguePillButton("直接删除", danger = true) {
                        deleteTargets = null
                        confirmDirectDelete = deleteList
                    }
                    Spacer(Modifier.height(10.dp))
                    ProloguePillButton("取消") { deleteTargets = null }
                }
            },
            confirmButton = {},
            dismissButton = null
        )
    }

    val directList = confirmDirectDelete
    if (directList != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { confirmDirectDelete = null },
            title = { Text("直接删除") },
            text = {
                Text("删除后无法恢复，确定删除 ${directList.size} 项吗？")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDirectDelete = null
                    selected = emptySet()
                    runTask("正在删除…") {
                        withContext(Dispatchers.IO) {
                            directList.forEach { it.deleteRecursively() }
                        }
                        Toast.makeText(ctx, "已删除 ${directList.size} 项", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDirectDelete = null }) { Text("取消") } }
        )
    }

    if (showCompressSettings) {
        val pPrefs = remember { ctx.getSharedPreferences("prologue_compress", Context.MODE_PRIVATE) }
        var fmt by remember { mutableStateOf(Fmt.values()[pPrefs.getInt("fmt", 0)]) }
        var level by remember { mutableStateOf(pPrefs.getInt("level", 5)) }
        var encoding by remember { mutableStateOf(pPrefs.getString("encoding", "UTF-8") ?: "UTF-8") }
        var extractEnc by remember { mutableStateOf(pPrefs.getString("extract_encoding", "GBK") ?: "GBK") }
        var deleteAfter by remember { mutableStateOf(pPrefs.getBoolean("delete", false)) }
        var splitMb by remember { mutableStateOf(pPrefs.getString("split", "") ?: "") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { showCompressSettings = false },
            title = { Text("压缩 / 解压设置") },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text("默认格式", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Fmt.values().forEach { f -> SortChip(f.label, fmt == f) { fmt = f } }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("压缩级别", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChip("存储", level == 0) { level = 0 }
                        SortChip("标准", level == 5) { level = 5 }
                        SortChip("最大", level == 9) { level = 9 }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("压缩编码", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChip("UTF-8", encoding == "UTF-8") { encoding = "UTF-8" }
                        SortChip("GBK", encoding == "GBK") { encoding = "GBK" }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("解压编码", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChip("GBK", extractEnc == "GBK") { extractEnc = "GBK" }
                        SortChip("UTF-8", extractEnc == "UTF-8") { extractEnc = "UTF-8" }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = splitMb,
                        onValueChange = { splitMb = it.filter { c -> c.isDigit() } },
                        label = { Text("默认分卷 MB（仅 ZIP，可空）", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(
                            checked = deleteAfter,
                            onCheckedChange = { deleteAfter = it }
                        )
                        Text("压缩后删除源文件", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pPrefs.edit()
                        .putInt("fmt", fmt.ordinal)
                        .putInt("level", level)
                        .putString("encoding", encoding)
                        .putString("extract_encoding", extractEnc)
                        .putString("split", splitMb)
                        .putBoolean("delete", deleteAfter)
                        .apply()
                    showCompressSettings = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showCompressSettings = false }) { Text("取消") } }
        )
    }

    val albumSource = pendingAlbumSource
    if (albumSource != null) {
        var name by remember(albumSource) { mutableStateOf(albumSource.name) }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { pendingAlbumSource = null },
            title = { Text("导入到相册") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingAlbumSource = null
                    importToAlbum(albumSource, name.ifBlank { "相册" })
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { pendingAlbumSource = null }) { Text("取消") } }
        )
    }

    val extract = extractTarget
    if (extract != null) {
        var password by remember(extract) { mutableStateOf("") }
        var enc by remember(extract) { mutableStateOf("GBK") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { extractTarget = null },
            title = { Text("解压") },
            text = {
                Column {
                    Text(extract.name, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码（可空）") },
                        singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChip("GBK", enc == "GBK") { enc = "GBK" }
                        SortChip("UTF-8", enc == "UTF-8") { enc = "UTF-8" }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val dest = File(cwd, extract.nameWithoutExtension)
                    extractTarget = null
                    runTask("正在解压…") {
                        withContext(Dispatchers.IO) {
                            Engine.extractAuto(extract, dest, enc, password.ifBlank { null }, null)
                        }
                        pendingAlbumSource = dest
                    }
                }) { Text("解压") }
            },
            dismissButton = { TextButton(onClick = { extractTarget = null }) { Text("取消") } }
        )
    }

    val compressList = compressFor
    if (compressList != null) {
        val cPrefs = remember { ctx.getSharedPreferences("prologue_compress", Context.MODE_PRIVATE) }
        var fmt by remember { mutableStateOf(Fmt.values()[cPrefs.getInt("fmt", 0)]) }
        var level by remember { mutableStateOf(cPrefs.getInt("level", 5)) }
        var password by remember { mutableStateOf("") }
        var splitMb by remember { mutableStateOf("") }
        var deleteAfter by remember { mutableStateOf(cPrefs.getBoolean("delete", false)) }
        var encoding by remember { mutableStateOf(cPrefs.getString("encoding", "UTF-8") ?: "UTF-8") }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { compressFor = null },
            title = { Text("压缩设置") },
            text = {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Fmt.values().forEach { f ->
                            SortChip(f.label, fmt == f) { fmt = f }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChip("存储", level == 0) { level = 0 }
                        SortChip("标准", level == 5) { level = 5 }
                        SortChip("最大", level == 9) { level = 9 }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChip("UTF-8", encoding == "UTF-8") { encoding = "UTF-8" }
                        SortChip("GBK", encoding == "GBK") { encoding = "GBK" }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码（仅 ZIP，可空）") },
                        singleLine = true
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = splitMb,
                        onValueChange = { splitMb = it.filter { c -> c.isDigit() } },
                        label = { Text("分卷大小 MB（仅 ZIP，可空）") },
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(
                            checked = deleteAfter,
                            onCheckedChange = { deleteAfter = it }
                        )
                        Text("压缩后删除源文件", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val ext = when (fmt) {
                        Fmt.ZIP -> "zip"
                        Fmt.SEVEN_Z -> "7z"
                        Fmt.TAR -> "tar"
                    }
                    val out = File(cwd, "压缩_$stamp.$ext")
                    val split = (splitMb.toLongOrNull() ?: 0L) * 1024 * 1024
                    cPrefs.edit()
                        .putInt("fmt", fmt.ordinal)
                        .putInt("level", level)
                        .putBoolean("delete", deleteAfter)
                        .putString("encoding", encoding)
                        .apply()
                    compressFor = null
                    runTask("正在压缩…") {
                        withContext(Dispatchers.IO) {
                            Engine.compressAdvanced(
                                compressList, out,
                                when (fmt) {
                                    Fmt.ZIP -> Engine.FMT_ZIP
                                    Fmt.SEVEN_Z -> Engine.FMT_7Z
                                    Fmt.TAR -> Engine.FMT_TAR
                                },
                                level,
                                password.ifBlank { null },
                                if (fmt == Fmt.ZIP) split else 0L,
                                encoding,
                                null
                            )
                        }
                        if (deleteAfter) compressList.forEach { it.deleteRecursively() }
                        Toast.makeText(ctx, "已生成 ${out.name}", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("开始") }
            },
            dismissButton = { TextButton(onClick = { compressFor = null }) { Text("取消") } }
        )
    }

    val rename = renameFile
    if (rename != null) {
        var name by remember(rename) { mutableStateOf(rename.name) }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { renameFile = null },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    renameFile = null
                    val target = File(rename.parentFile, name)
                    if (target.exists()) {
                        Toast.makeText(ctx, "同名文件已存在", Toast.LENGTH_SHORT).show()
                    } else {
                        rename.renameTo(target)
                        refresh++
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameFile = null }) { Text("取消") } }
        )
    }

    val props = propsFile
    var sha by remember(props) { mutableStateOf<String?>(null) }
    LaunchedEffect(props) {
        if (props != null && !props.isDirectory && props.length() in 1..(128L * 1024 * 1024)) {
            sha = withContext(Dispatchers.IO) {
                try {
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    props.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            md.update(buf, 0, n)
                        }
                    }
                    md.digest().joinToString("") { "%02x".format(it) }
                } catch (e: Exception) {
                    null
                }
            }
        }
    }
    if (props != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { propsFile = null },
            title = { Text("属性") },
            text = {
                Column {
                    Text("名称：${props.name}", fontSize = 13.sp)
                    Text("位置：${props.parentFile?.name}", fontSize = 13.sp)
                    Text(
                        "大小：" + if (props.isDirectory) "${props.walkTopDown().count()} 项"
                        else humanSize(props.length()),
                        fontSize = 13.sp
                    )
                    Text(
                        "修改时间：" + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                            .format(Date(props.lastModified())),
                        fontSize = 13.sp
                    )
                    if (sha != null) {
                        Text("SHA-256：$sha", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { propsFile = null }) { Text("关闭") } }
        )
    }

    val arc = archivePreview
    if (arc != null) {
        LaunchedEffect(arc) {
            archiveEntries = try {
                withContext(Dispatchers.IO) { Engine.listAuto(arc, null) }
            } catch (e: Exception) {
                listOf("读取失败：${e.message}")
            }
        }
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { archivePreview = null; archiveEntries = null },
            title = { Text(arc.name) },
            text = {
                val list = archiveEntries
                if (list == null) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                } else {
                    LazyColumn(Modifier.height(320.dp)) {
                        items(list) { name -> Text(name, fontSize = 13.sp) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    extractTarget = arc
                    archivePreview = null
                    archiveEntries = null
                }) { Text("解压") }
            },
            dismissButton = {
                TextButton(onClick = { archivePreview = null; archiveEntries = null }) { Text("关闭") }
            }
        )
    }

    val folder = folderPreview
    if (folder != null) {
        val images = remember(folder) {
            folder.listFiles { f -> f.isFile && isImageName(f.name) }?.toList() ?: emptyList()
        }
        Dialog(onDismissRequest = { folderPreview = null }) {
            Surface(shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text(folder.name, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(10.dp))
                    if (images.isEmpty()) {
                        Text("这个文件夹里没有图片", fontSize = 13.sp)
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.height(320.dp)
                        ) {
                            gridItems(images) { img ->
                                AsyncImage(
                                    model = img,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            previewFile = img
                                            folderPreview = null
                                        }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val preview = previewFile
    if (preview != null) {
        PhotoViewerDialog(
            listOf(preview),
            0,
            onDismiss = { previewFile = null },
            onDeleted = { refresh++ },
            trashBucket = PrologueTrash.Bucket.FILES
        )
    }

    val message = busy
    if (message != null) {
        Dialog(onDismissRequest = {}) {
            Surface(shape = RoundedCornerShape(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(20.dp)) {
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
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f)
        else MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        ),
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable { onClick() }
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

/** 弹窗底部的整宽胶囊按钮：主操作淡主色底、危险操作红字、其余中性。 */
@Composable
internal fun ProloguePillButton(
    text: String,
    primary: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    TextButton(
        onClick = onClick,
        shape = CircleShape,
        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
            containerColor = if (primary) colors.primary.copy(alpha = 0.14f)
            else colors.onSurface.copy(alpha = 0.06f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
    ) {
        Text(
            text,
            color = when {
                danger -> colors.error
                primary -> colors.primary
                else -> colors.onSurface
            }
        )
    }
}

@Composable
private fun MenuRow(label: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, fontSize = 15.sp) },
        onClick = onClick,
        trailingIcon = {
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    )
}

@Composable
private fun FileRow(
    file: File,
    selected: Boolean,
    favorite: Boolean,
    actions: List<Pair<String, () -> Unit>>,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                else Color.Transparent
            )
            .padding(vertical = 8.dp, horizontal = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (isImageName(file.name) && !file.isDirectory) {
                AsyncImage(
                    model = file,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(fileIcon(file), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
                if (file.isDirectory) "${file.listFiles()?.size ?: 0} 项"
                else "${humanSize(file.length())} · ${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(file.lastModified()))}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        if (favorite) {
            Icon(
                Icons.Outlined.Star,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "更多")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                actions.forEach { (label, action) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        leadingIcon = {
                            Icon(
                                actionIcon(label),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (label == "删除") MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = {
                            menuOpen = false
                            action()
                        }
                    )
                }
            }
        }
    }
    }
}
