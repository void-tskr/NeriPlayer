package com.dsh.unzip.ui

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/** 看图页「下载到手机」保存到的系统相册相簿名。 */
internal const val GALLERY_ALBUM_NAME = "序"

private fun galleryRelativePath(): String = "${Environment.DIRECTORY_PICTURES}/$GALLERY_ALBUM_NAME"

/**
 * 把 [source] 复制一份到系统相册 `Pictures/序`，同名文件自动加序号。
 *
 * Android 10+ 走 MediaStore 插入，不需要存储权限；Android 9 及以下由调用方先拿
 * WRITE_EXTERNAL_STORAGE 权限，再写公共目录并用 MediaScanner 登记。
 *
 * @return 实际保存的显示名（含扩展名），用于 Toast 提示保存位置
 */
internal fun saveImageToPictures(context: Context, source: File): String {
    if (!source.isFile) throw IOException("文件不存在")
    val extension = normalizeImageExtension(source.extension)
    val mimeType = imageMimeType(extension)
    val baseName = sanitizeFileBase(source.nameWithoutExtension)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        saveWithMediaStore(context, source, baseName, extension, mimeType)
    } else {
        saveToLegacyPictures(context, source, baseName, extension, mimeType)
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun saveWithMediaStore(
    context: Context,
    source: File,
    baseName: String,
    extension: String,
    mimeType: String
): String {
    val resolver = context.contentResolver
    val relativePath = galleryRelativePath()
    val displayName = uniqueDisplayName(baseName, extension, existingPicturesNames(context, relativePath))
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("无法写入系统相册")
    try {
        resolver.openOutputStream(uri)?.use { output ->
            source.inputStream().use { input -> input.copyTo(output) }
        } ?: throw IOException("无法打开相册文件")
        resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
            null,
            null
        )
        return displayName
    } catch (error: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun existingPicturesNames(context: Context, relativePath: String): Set<String> {
    val names = mutableSetOf<String>()
    runCatching {
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?)",
            arrayOf("$relativePath/", relativePath),
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            if (index >= 0) {
                while (cursor.moveToNext()) {
                    cursor.getString(index)?.let { names.add(it) }
                }
            }
        }
    }
    // MediaStore 查询不到时兜底直接看目录（同包名下已保存的文件可直接列出）
    runCatching {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            GALLERY_ALBUM_NAME
        )
        dir.listFiles()?.forEach { if (it.isFile) names.add(it.name) }
    }
    return names
}

@Suppress("DEPRECATION")
private fun saveToLegacyPictures(
    context: Context,
    source: File,
    baseName: String,
    extension: String,
    mimeType: String
): String {
    val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
    val targetDir = File(picturesDir, GALLERY_ALBUM_NAME).apply {
        if (!exists() && !mkdirs()) throw IOException("无法创建 Pictures/$GALLERY_ALBUM_NAME 目录")
    }
    val existing = targetDir.listFiles()?.filter { it.isFile }?.map { it.name }?.toSet() ?: emptySet()
    val displayName = uniqueDisplayName(baseName, extension, existing)
    val target = File(targetDir, displayName)
    source.inputStream().use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    }
    MediaScannerConnection.scanFile(
        context,
        arrayOf(target.absolutePath),
        arrayOf(mimeType),
        null
    )
    return displayName
}

private fun uniqueDisplayName(baseName: String, extension: String, existing: Set<String>): String {
    fun taken(name: String) = existing.any { it.equals(name, ignoreCase = true) }
    var candidate = "$baseName.$extension"
    var index = 1
    while (taken(candidate)) {
        candidate = "${baseName}_${index++}.$extension"
    }
    return candidate
}

private fun normalizeImageExtension(extension: String): String = when (extension.lowercase(Locale.US)) {
    "jpeg", "jpg" -> "jpg"
    "png" -> "png"
    "webp" -> "webp"
    "gif" -> "gif"
    "bmp" -> "bmp"
    "heic" -> "heic"
    "heif" -> "heif"
    "avif" -> "avif"
    "tif", "tiff" -> "tiff"
    else -> "jpg"
}

private fun imageMimeType(extension: String): String = when (extension) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "bmp" -> "image/bmp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "avif" -> "image/avif"
    "tiff" -> "image/tiff"
    else -> "image/jpeg"
}

private fun sanitizeFileBase(raw: String): String {
    val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKD)
    return normalized
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .trim()
        .trimEnd('.')
        .ifBlank { "image" }
}
