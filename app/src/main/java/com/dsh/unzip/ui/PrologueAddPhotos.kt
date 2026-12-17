package com.dsh.unzip.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.common.NeriSheetDragHandle
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.FrostedCardBackground
import moe.ouom.neriplayer.ui.component.overlay.rememberFrostedSnapshot
import moe.ouom.neriplayer.ui.theme.NeriDesign

data class SourceAlbum(val name: String, val count: Int, val cover: Uri?)

private fun videoPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
    ) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

private fun hasVideoPermission(ctx: Context): Boolean {
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    if (ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) return true
    // Android 14+ 的部分授权也能读取用户选中的视频，不再一直显示“去授权”
    return Build.VERSION.SDK_INT >= 34 &&
        ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
        PackageManager.PERMISSION_GRANTED
}

private fun querySourceAlbums(ctx: Context, videoMode: Boolean): List<SourceAlbum> {
    val map = LinkedHashMap<String, Pair<Int, Uri?>>()
    val collection = if (videoMode) {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    } else {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }
    val projection = arrayOf("_id", "bucket_display_name")
    ctx.contentResolver.query(
        collection,
        projection, null, null,
        "date_added DESC"
    )?.use { c ->
        val idCol = c.getColumnIndexOrThrow("_id")
        val bucketCol = c.getColumnIndex("bucket_display_name")
        while (c.moveToNext()) {
            val name = (if (bucketCol >= 0) c.getString(bucketCol) else null) ?: "其他"
            val id = c.getLong(idCol)
            val uri = android.content.ContentUris.withAppendedId(collection, id)
            val old = map[name]
            map[name] = if (old == null) 1 to uri else (old.first + 1) to old.second
        }
    }
    return map.map { (k, v) -> SourceAlbum(k, v.first, v.second) }
        .sortedByDescending { it.count }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PrologueAddPhotosSheet(
    onDismiss: () -> Unit,
    onPick: (bucket: String, videos: Boolean) -> Unit
) {
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(0) }
    var sources by remember { mutableStateOf<List<SourceAlbum>>(emptyList()) }
    var videoGranted by remember { mutableStateOf(hasVideoPermission(ctx)) }
    val videoPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { videoGranted = hasVideoPermission(ctx) }
    LaunchedEffect(tab, videoGranted) {
        sources = withContext(Dispatchers.IO) { querySourceAlbums(ctx, tab == 1) }
    }
    val enhanced = NeriDesign.tokens.enhancedEffects
    val frostedSnapshot = rememberFrostedSnapshot(enabled = enhanced)
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f

    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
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
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            ) {
                NeriSheetDragHandle(Modifier.align(Alignment.CenterHorizontally))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    Tile("全部图片", Icons.Outlined.PhotoLibrary, Modifier.weight(1f)) {
                        onPick("全部", false)
                    }
                    Tile("全部视频", Icons.Outlined.VideoLibrary, Modifier.weight(1f)) {
                        onPick("全部", true)
                    }
                }
                Text(
                    "更多相册",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp)
                )
                CleanSegmentedTabs(
                    labels = listOf("图片", "视频"),
                    selectedIndex = tab,
                    onSelected = { tab = it },
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(Modifier.height(10.dp))
                if (tab == 1 && !videoGranted) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    ) {
                        Text(
                            "需要视频访问权限才能列出视频相册",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { videoPermissionLauncher.launch(videoPermissions()) }) {
                            Text("去授权")
                        }
                    }
                } else if (sources.isEmpty()) {
                    Text(
                        if (tab == 1) "没有读取到视频相册" else "没有读取到相册，请检查照片访问权限",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .height(260.dp)
                ) {
                    items(sources, key = { it.name }) { album ->
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onPick(album.name, tab == 1) }
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (album.cover != null) {
                                    if (tab == 1) {
                                        VideoAlbumCover(
                                            uri = album.cover,
                                            modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                                        )
                                    } else {
                                        AsyncImage(
                                            model = album.cover,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                                        )
                                    }
                                } else {
                                    Icon(
                                        if (tab == 1) Icons.Outlined.VideoLibrary else Icons.Outlined.PhotoLibrary,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                album.name,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${album.count}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tile(
    label: String,
    icon: ImageVector,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

/** 视频相册的封面：Coil 解不了视频 URI，改用系统缩略图 API。 */
@Composable
private fun VideoAlbumCover(uri: Uri, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val thumb by produceState<ImageBitmap?>(initialValue = null, key1 = uri) {
        value = withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    ctx.contentResolver.loadThumbnail(uri, android.util.Size(160, 160), null)
                        .asImageBitmap()
                }.getOrNull()
            } else {
                null
            }
        }
    }
    val bitmap = thumb
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(
                Icons.Outlined.VideoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
