package com.dsh.unzip.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.asImageBitmap
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DevicePhoto(val uri: Uri, val bucket: String, val durationMs: Long = 0L)

private fun queryPhotos(ctx: Context, videoMode: Boolean): List<DevicePhoto> {
    val list = mutableListOf<DevicePhoto>()
    val collection = if (videoMode) {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    } else {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }
    val projection = if (videoMode) {
        arrayOf("_id", "bucket_display_name", "duration")
    } else {
        arrayOf("_id", "bucket_display_name")
    }
    val sort = "date_added DESC"
    ctx.contentResolver.query(collection, projection, null, null, sort)?.use { c ->
        val idCol = c.getColumnIndexOrThrow("_id")
        val bucketCol = c.getColumnIndex("bucket_display_name")
        val durationCol = if (videoMode) c.getColumnIndex("duration") else -1
        while (c.moveToNext() && list.size < 5000) {
            val id = c.getLong(idCol)
            val uri = ContentUris.withAppendedId(collection, id)
            val bucket = if (bucketCol >= 0) c.getString(bucketCol) ?: "其他" else "其他"
            list.add(
                DevicePhoto(
                    uri = uri,
                    bucket = bucket,
                    durationMs = if (durationCol >= 0) c.getLong(durationCol) else 0L
                )
            )
        }
    }
    return list
}

private fun mediaPermissions(videoMode: Boolean): Array<String> {
    return if (Build.VERSION.SDK_INT >= 33) {
        val primary = if (videoMode) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_IMAGES
        arrayOf(primary, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

private fun hasImagePermission(ctx: Context, videoMode: Boolean): Boolean {
    val perm = if (Build.VERSION.SDK_INT >= 33) {
        if (videoMode) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    if (ctx.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
        return true
    }
    // Android 14+ 只授权了部分照片/视频时，拿到的就是这部分选择
    return Build.VERSION.SDK_INT >= 34 &&
        ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
}

@Composable
fun ProloguePhotoPicker(
    initialBucket: String? = null,
    videoMode: Boolean = false,
    onClose: () -> Unit,
    onPicked: (List<Uri>) -> Unit
) {
    val ctx = LocalContext.current
    androidx.activity.compose.BackHandler(onBack = onClose)
    var granted by remember { mutableStateOf(hasImagePermission(ctx, videoMode)) }
    var photos by remember { mutableStateOf<List<DevicePhoto>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var bucket by remember { mutableStateOf(initialBucket ?: "全部") }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        granted = result.values.any { it } || hasImagePermission(ctx, videoMode)
    }

    LaunchedEffect(granted) {
        if (granted) {
            loading = true
            photos = withContext(Dispatchers.IO) { queryPhotos(ctx, videoMode) }
            loading = false
        }
    }
    LaunchedEffect(Unit) {
        if (!granted) {
            permissionLauncher.launch(mediaPermissions(videoMode))
        }
    }

    val buckets = remember(photos) { listOf("全部") + photos.map { it.bucket }.distinct().sorted() }
    val shown = if (bucket == "全部") photos else photos.filter { it.bucket == bucket }

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "关闭")
            }
            Text(
                if (selected.isEmpty()) {
                    if (videoMode) "选择视频" else "选择照片"
                } else {
                    "已选 ${selected.size} ${if (videoMode) "个" else "张"}"
                },
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (shown.isNotEmpty()) {
                TextButton(onClick = {
                    selected = if (selected.size == shown.size) emptySet()
                    else shown.map { it.uri.toString() }.toSet()
                }) { Text(if (selected.size == shown.size) "取消全选" else "全选") }
            }
        }

        if (!granted) {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    if (videoMode) "需要视频访问权限才能显示手机视频" else "需要照片访问权限才能显示手机相册",
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = {
                    permissionLauncher.launch(mediaPermissions(videoMode))
                }) { Text("去授权") }
            }
            return@Column
        }

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }

        androidx.compose.foundation.lazy.LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(buckets.size) { index ->
                val name = buckets[index]
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (bucket == name) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.clickable { bucket = name }
                ) {
                    Text(
                        name,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = PaddingValues(bottom = 120.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(shown, key = { it.uri.toString() }) { photo ->
                val key = photo.uri.toString()
                val on = selected.contains(key)
                Box(
                    Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable {
                            selected = if (on) selected - key else selected + key
                        }
                ) {
                    if (videoMode) {
                        val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                            initialValue = null,
                            key1 = photo.uri
                        ) {
                            value = withContext(Dispatchers.IO) {
                                if (Build.VERSION.SDK_INT >= 29) {
                                    runCatching {
                                        ctx.contentResolver.loadThumbnail(
                                            photo.uri,
                                            android.util.Size(160, 160),
                                            null
                                        ).asImageBitmap()
                                    }.getOrNull()
                                } else {
                                    null
                                }
                            }
                        }
                        if (thumb != null) {
                            Image(
                                bitmap = thumb!!,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.VideoLibrary,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        AsyncImage(
                            model = photo.uri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (videoMode && photo.durationMs > 0) {
                        Text(
                            formatVideoDuration(photo.durationMs),
                            color = Color.White,
                            fontSize = 10.sp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .background(Color(0x99000000), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                    if (on) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                        )
                        Icon(
                            Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(18.dp)
                        )
                    }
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
                    .padding(bottom = 20.dp, start = 20.dp, end = 20.dp)
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("已选 ${selected.size} 张", modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        onPicked(selected.map { Uri.parse(it) })
                    }) { Text("导入") }
                }
            }
        }
    }
}
