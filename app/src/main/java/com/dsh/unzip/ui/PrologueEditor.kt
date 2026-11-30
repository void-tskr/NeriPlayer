package com.dsh.unzip.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.widget.Toast
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

private fun loadSampled(file: File, max: Int = 2048): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, opts)
    var sample = 1
    while (opts.outWidth / sample > max || opts.outHeight / sample > max) sample *= 2
    val opts2 = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.absolutePath, opts2)
}

private fun colorMatrixOf(brightness: Float, contrast: Float, saturation: Float): ColorMatrix {
    val cm = ColorMatrix()
    val sat = ColorMatrix().apply { setSaturation(saturation) }
    val c = contrast
    val t = (1f - c) * 127.5f + brightness * 255f
    val contrastM = ColorMatrix(floatArrayOf(
        c, 0f, 0f, 0f, t,
        0f, c, 0f, 0f, t,
        0f, 0f, c, 0f, t,
        0f, 0f, 0f, 1f, 0f
    ))
    cm.postConcat(sat)
    cm.postConcat(contrastM)
    return cm
}

@Composable
fun ImageEditorDialog(file: File, onClose: () -> Unit, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    var bitmap by remember(file) { mutableStateOf<Bitmap?>(null) }
    var rotate by remember { mutableStateOf(0) }
    var flipH by remember { mutableStateOf(false) }
    var flipV by remember { mutableStateOf(false) }
    var aspect by remember { mutableStateOf(0) }
    var brightness by remember { mutableStateOf(0f) }
    var contrast by remember { mutableStateOf(1f) }
    var saturation by remember { mutableStateOf(1f) }
    var filter by remember { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(file) {
        bitmap = withContext(Dispatchers.IO) { loadSampled(file) }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            fun doSave() {

                        val src = bitmap ?: return
                        saving = true
                        val r = rotate
                        val fh = flipH
                        val fv = flipV
                        val asp = aspect
                        val br = brightness
                        val ct = contrast
                        val sat = saturation
                        val fl = filter
                        Thread {
                            try {
                                val matrix = Matrix()
                                matrix.postRotate(r.toFloat())
                                matrix.postScale(if (fh) -1f else 1f, if (fv) -1f else 1f)
                                var out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
                                if (asp != 0) {
                                    val target = when (asp) {
                                        1 -> 1f
                                        2 -> 4f / 3f
                                        else -> 16f / 9f
                                    }
                                    val w = out.width
                                    val h = out.height
                                    val cw: Int
                                    val ch: Int
                                    if (w / h.toFloat() > target) {
                                        ch = h
                                        cw = (h * target).toInt()
                                    } else {
                                        cw = w
                                        ch = (w / target).toInt()
                                    }
                                    out = Bitmap.createBitmap(
                                        out,
                                        (w - cw) / 2,
                                        (h - ch) / 2,
                                        cw,
                                        ch
                                    )
                                }
                                val result = Bitmap.createBitmap(out.width, out.height, Bitmap.Config.ARGB_8888)
                                val canvas = Canvas(result)
                                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                                val cm = colorMatrixOf(br, ct, sat)
                                if (fl == 1) cm.postConcat(ColorMatrix().apply { setSaturation(1.4f) })
                                if (fl == 2) cm.postConcat(ColorMatrix().apply { setSaturation(0.75f) })
                                if (fl == 3) cm.postConcat(ColorMatrix().apply { setSaturation(0f) })
                                paint.colorFilter = ColorMatrixColorFilter(cm)
                                canvas.drawBitmap(out, 0f, 0f, paint)
                                val target = File(file.parentFile, file.nameWithoutExtension + "_edited.jpg")
                                FileOutputStream(target).use { fos ->
                                    result.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                                }
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    saving = false
                                    Toast.makeText(ctx, "已保存：${target.name}", Toast.LENGTH_SHORT).show()
                                    onSaved()
                                    onClose()
                                }
                            } catch (e: Exception) {
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    saving = false
                                    Toast.makeText(ctx, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }.start()
                
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("编辑", fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = bitmap
                if (bmp != null) {
                    ComposeCanvas(Modifier.fillMaxSize()) {
                        val image = bmp.asImageBitmap()
                        val scale = minOf(size.width / image.width, size.height / image.height)
                        val w = image.width * scale
                        val h = image.height * scale
                        drawIntoCanvas { c ->
                            val nc = c.nativeCanvas
                            nc.save()
                            nc.translate((size.width - w) / 2f, (size.height - h) / 2f)
                            nc.scale(scale, scale)
                            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                            paint.colorFilter = ColorMatrixColorFilter(
                                colorMatrixOf(brightness, contrast, saturation)
                            )
                            if (rotate != 0 || flipH || flipV) {
                                val m = Matrix()
                                m.postRotate(rotate.toFloat(), bmp.width / 2f, bmp.height / 2f)
                                m.postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f, bmp.width / 2f, bmp.height / 2f)
                                nc.drawBitmap(bmp, m, paint)
                            } else {
                                nc.drawBitmap(bmp, 0f, 0f, paint)
                            }
                            nc.restore()
                        }
                    }
                } else {
                    Text("加载中…")
                }
            }

            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { rotate = (rotate + 90) % 360 }) { Text("旋转") }
                    TextButton(onClick = { flipH = !flipH }) { Text("水平翻转") }
                    TextButton(onClick = { flipV = !flipV }) { Text("垂直翻转") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("原图", "1:1", "4:3", "16:9").forEachIndexed { i, label ->
                        val on = aspect == i
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (on) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { aspect = i }
                        ) {
                            Text(label, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                    }
                }
                Text("亮度", fontSize = 11.sp)
                Slider(value = brightness, onValueChange = { brightness = it }, valueRange = -0.5f..0.5f)
                Text("对比度", fontSize = 11.sp)
                Slider(value = contrast, onValueChange = { contrast = it }, valueRange = 0.5f..1.6f)
                Text("饱和度", fontSize = 11.sp)
                Slider(value = saturation, onValueChange = { saturation = it }, valueRange = 0f..2f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("原色", "鲜明", "柔和", "黑白").forEachIndexed { i, label ->
                        val on = filter == i
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (on) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { filter = i }
                        ) {
                            Text(label, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                    }
                }
                PrologueActionBar(
                    actions = listOf(
                        "取消" to Icons.Outlined.Close,
                        "旋转" to Icons.Outlined.Rotate90DegreesCw,
                        "水平" to Icons.Outlined.Flip,
                        "垂直" to Icons.Outlined.SwapVert,
                        "保存" to Icons.Outlined.Check
                    ),
                    dangerIndex = 0,
                    onAction = { index ->
                        when (index) {
                            0 -> onClose()
                            1 -> rotate = (rotate + 90) % 360
                            2 -> flipH = !flipH
                            3 -> flipV = !flipV
                            else -> if (!saving) doSave()
                        }
                    },
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth()
                )
            }
        }
    }
}
