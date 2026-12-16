package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RectangleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 裁剪框与手势状态，保存时按同一套几何换算回原图像素。 */
private data class CropViewport(
    val bitmap: Bitmap,
    val frameWidthPx: Float,
    val frameHeightPx: Float,
    val baseScale: Float,
    val relativeScale: Float,
    val offset: Offset
)

/**
 * 设置自定义背景图时的自由裁剪：拖动 + 双指缩放，裁剪框比例等于屏幕比例，
 * 确认后才把裁剪结果交给背景存储；取消不改当前背景。
 */
@Composable
internal fun BackgroundCropDialog(
    sourceUri: Uri,
    onDismiss: () -> Unit,
    onConfirm: (File) -> Unit
) {
    val ctx = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val screenRatio = (configuration.screenWidthDp.toFloat() / configuration.screenHeightDp.toFloat())
        .takeIf { it > 0.2f && it < 5f } ?: 0.5f
    var bitmap by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(sourceUri) { mutableStateOf(false) }
    var relativeScale by remember(sourceUri) { mutableStateOf(1f) }
    var offset by remember(sourceUri) { mutableStateOf(Offset.Zero) }
    var saving by remember(sourceUri) { mutableStateOf(false) }
    val frameSize = remember(sourceUri) { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(sourceUri) {
        val result = withContext(Dispatchers.IO) {
            runCatching { decodeBackgroundBitmap(ctx, sourceUri) }.getOrNull()
        }
        bitmap = result
        if (result == null) failed = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    "裁剪背景",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 8.dp)
                )
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val bmp = bitmap
                    if (bmp != null) {
                        val availableW = constraints.maxWidth.toFloat()
                        val availableH = constraints.maxHeight.toFloat()
                        val frameWidthPx = min(availableW, availableH * screenRatio)
                        val frameHeightPx = frameWidthPx / screenRatio
                        frameSize.value = Offset(frameWidthPx, frameHeightPx)
                        val baseScale = max(frameWidthPx / bmp.width, frameHeightPx / bmp.height)
                        val totalScale = baseScale * relativeScale
                        Box(
                            Modifier
                                .align(Alignment.Center)
                                .size(
                                    with(density) { frameWidthPx.toDp() },
                                    with(density) { frameHeightPx.toDp() }
                                )
                                .border(
                                    width = 1.dp,
                                    color = Color.White.copy(alpha = 0.5f),
                                    shape = RectangleShape
                                )
                                .pointerInput(bmp, frameWidthPx, frameHeightPx) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        val next = (relativeScale * zoom).coerceIn(1f, 6f)
                                        val ts = baseScale * next
                                        val maxX = max(0f, (bmp.width * ts - frameWidthPx) / 2f)
                                        val maxY = max(0f, (bmp.height * ts - frameHeightPx) / 2f)
                                        offset = Offset(
                                            (offset.x + pan.x).coerceIn(-maxX, maxX),
                                            (offset.y + pan.y).coerceIn(-maxY, maxY)
                                        )
                                        relativeScale = next
                                    }
                                }
                        ) {
                            val image = remember(bmp) { bmp.asImageBitmap() }
                            Canvas(Modifier.fillMaxSize()) {
                                val ts = totalScale
                                val left = (size.width - bmp.width * ts) / 2f + offset.x
                                val top = (size.height - bmp.height * ts) / 2f + offset.y
                                withTransform({
                                    translate(left = left, top = top)
                                    scale(scaleX = ts, scaleY = ts, pivot = Offset.Zero)
                                }) {
                                    drawImage(
                                        image = image,
                                        filterQuality = FilterQuality.Medium
                                    )
                                }
                            }
                        }
                    } else if (failed) {
                        Text(
                            "无法读取这张图片",
                            color = Color.White,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
                Text(
                    "拖动移动，双指缩放；框内就是最终的背景",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", color = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        enabled = bitmap != null && !saving,
                        onClick = {
                            val bmp = bitmap ?: return@Button
                            val framePx = frameSize.value
                            if (framePx.x <= 0f || framePx.y <= 0f) return@Button
                            val viewport = CropViewport(
                                bitmap = bmp,
                                frameWidthPx = framePx.x,
                                frameHeightPx = framePx.y,
                                baseScale = max(framePx.x / bmp.width, framePx.y / bmp.height),
                                relativeScale = relativeScale,
                                offset = offset
                            )
                            saving = true
                            val outFile = File(
                                ctx.cacheDir,
                                "bg_crop_${System.currentTimeMillis()}.jpg"
                            )
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { viewport.render(outFile) }.isSuccess
                                }
                                saving = false
                                if (ok) onConfirm(outFile) else onDismiss()
                            }
                        }
                    ) { Text("确定") }
                }
            }
        }
    }
}

private fun CropViewport.render(outFile: File) {
    val ts = baseScale * relativeScale
    val left = (frameWidthPx - bitmap.width * ts) / 2f + offset.x
    val top = (frameHeightPx - bitmap.height * ts) / 2f + offset.y
    val srcLeft = (-left / ts).coerceIn(0f, bitmap.width.toFloat())
    val srcTop = (-top / ts).coerceIn(0f, bitmap.height.toFloat())
    val srcRight = ((frameWidthPx - left) / ts).coerceIn(0f, bitmap.width.toFloat())
    val srcBottom = ((frameHeightPx - top) / ts).coerceIn(0f, bitmap.height.toFloat())
    val outW = 1080
    val outH = max(1, (outW * frameHeightPx / frameWidthPx).roundToInt())
    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val src = Rect(
        srcLeft.roundToInt().coerceIn(0, bitmap.width),
        srcTop.roundToInt().coerceIn(0, bitmap.height),
        max(srcLeft.roundToInt(), srcRight.roundToInt()).coerceIn(0, bitmap.width),
        max(srcTop.roundToInt(), srcBottom.roundToInt()).coerceIn(0, bitmap.height)
    )
    canvas.drawBitmap(
        bitmap,
        src,
        Rect(0, 0, outW, outH),
        Paint(Paint.FILTER_BITMAP_FLAG)
    )
    out.compress(Bitmap.CompressFormat.JPEG, 92, outFile.outputStream())
    out.recycle()
}

private fun decodeBackgroundBitmap(ctx: android.content.Context, uri: Uri): Bitmap {
    val source = ImageDecoder.createSource(ctx.contentResolver, uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val longest = max(w, h)
        if (longest > 2048) {
            val scale = 2048f / longest
            decoder.setTargetSize(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
        }
    }
}
