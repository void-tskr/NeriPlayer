package com.dsh.unzip.ui.notes

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 预览里的一种 Markdown 块。 */
internal sealed interface NoteMdBlock {
    data class Heading(val level: Int, val text: String) : NoteMdBlock
    data class Paragraph(val text: String) : NoteMdBlock
    data class Bullet(val text: String) : NoteMdBlock
    data class Numbered(val number: Int, val text: String) : NoteMdBlock
    data class Task(val text: String, val checked: Boolean, val lineIndex: Int) : NoteMdBlock
    data class Quote(val text: String) : NoteMdBlock
    data class Code(val code: String) : NoteMdBlock
    data class Image(val alt: String, val target: String) : NoteMdBlock
    object Divider : NoteMdBlock
}

private val NOTE_HEADING_REGEX = Regex("^(#{1,6})\\s+(.*)$")
private val NOTE_TASK_LINE_REGEX = Regex("^\\s*[-*+]\\s+\\[([ xX])]\\s+(.*)$")
private val NOTE_BULLET_REGEX = Regex("^\\s*[-*+]\\s+(.*)$")
private val NOTE_NUMBERED_REGEX = Regex("^\\s*(\\d+)[.)]\\s+(.*)$")
private val NOTE_QUOTE_REGEX = Regex("^\\s*>\\s?(.*)$")
private val NOTE_IMAGE_LINE_REGEX = Regex("^!\\[([^\\]]*)]\\(([^)]*)\\)$")
private val NOTE_TASK_MARK_REGEX = Regex("^(\\s*[-*+]\\s+\\[)([ xX])(])")

/**
 * 把 Markdown 源切成块。只识别设计里要求的语法（标题、列表、待办、引用、代码、分割线、图片），
 * 其它内容按普通段落原文显示。
 */
internal fun parseNoteMarkdown(source: String): List<NoteMdBlock> {
    val lines = source.split('\n')
    val blocks = ArrayList<NoteMdBlock>()
    val paragraph = StringBuilder()

    fun flushParagraph() {
        if (paragraph.isNotBlank()) {
            blocks.add(NoteMdBlock.Paragraph(paragraph.toString().trim()))
            paragraph.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i].removeSuffix("\r")
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }
        if (trimmed.startsWith("```")) {
            flushParagraph()
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                code.append(lines[i].removeSuffix("\r")).append('\n')
                i++
            }
            if (i < lines.size) i++
            blocks.add(NoteMdBlock.Code(code.toString().trimEnd('\n')))
            continue
        }
        val heading = NOTE_HEADING_REGEX.matchEntire(trimmed)
        if (heading != null) {
            flushParagraph()
            blocks.add(NoteMdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim()))
            i++
            continue
        }
        if (NOTE_DIVIDER_LINE_REGEX.matches(trimmed)) {
            flushParagraph()
            blocks.add(NoteMdBlock.Divider)
            i++
            continue
        }
        val image = NOTE_IMAGE_LINE_REGEX.matchEntire(trimmed)
        if (image != null) {
            flushParagraph()
            blocks.add(NoteMdBlock.Image(image.groupValues[1], image.groupValues[2].trim()))
            i++
            continue
        }
        val task = NOTE_TASK_LINE_REGEX.matchEntire(line)
        if (task != null) {
            flushParagraph()
            blocks.add(
                NoteMdBlock.Task(
                    text = task.groupValues[2],
                    checked = task.groupValues[1].equals("x", ignoreCase = true),
                    lineIndex = i
                )
            )
            i++
            continue
        }
        val bullet = NOTE_BULLET_REGEX.matchEntire(line)
        if (bullet != null) {
            flushParagraph()
            blocks.add(NoteMdBlock.Bullet(bullet.groupValues[1]))
            i++
            continue
        }
        val numbered = NOTE_NUMBERED_REGEX.matchEntire(line)
        if (numbered != null) {
            flushParagraph()
            blocks.add(NoteMdBlock.Numbered(numbered.groupValues[1].toIntOrNull() ?: 1, numbered.groupValues[2]))
            i++
            continue
        }
        val quote = NOTE_QUOTE_REGEX.matchEntire(line)
        if (quote != null) {
            flushParagraph()
            blocks.add(NoteMdBlock.Quote(quote.groupValues[1]))
            i++
            continue
        }
        if (paragraph.isNotEmpty()) paragraph.append('\n')
        paragraph.append(trimmed)
        i++
    }
    flushParagraph()
    return blocks
}

private val NOTE_DIVIDER_LINE_REGEX = Regex("^([-*_])(\\s*\\1){2,}$")

/** 预览里点待办框时改写源文本中对应行的 `[ ]` / `[x]`。 */
internal fun toggleNoteTaskLine(source: String, lineIndex: Int): String {
    val lines = source.split('\n').toMutableList()
    if (lineIndex !in lines.indices) return source
    val line = lines[lineIndex]
    val match = NOTE_TASK_MARK_REGEX.find(line) ?: return source
    val current = match.groupValues[2]
    val replacement = if (current == " ") "x" else " "
    val range = match.groups[2]?.range ?: return source
    lines[lineIndex] = line.replaceRange(range, replacement)
    return lines.joinToString("\n")
}

/** 预览区：按块渲染 Markdown。自身不滚动，交给编辑器外层滚动容器。 */
@Composable
internal fun NoteMarkdownPreview(
    source: String,
    onSourceChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val blocks = remember(source) { parseNoteMarkdown(source) }
    var fullscreenMediaId by remember { mutableStateOf<String?>(null) }
    Column(modifier = modifier) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            when (block) {
                is NoteMdBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> 22.sp
                        2 -> 19.sp
                        3 -> 17.sp
                        else -> 16.sp
                    }
                    NoteRichText(
                        text = block.text,
                        fontSize = size,
                        fontWeight = if (block.level <= 2) FontWeight.SemiBold else FontWeight.Medium,
                        lineHeight = size * 1.35f
                    )
                }
                is NoteMdBlock.Paragraph -> NoteRichText(
                    text = block.text,
                    fontSize = 16.sp,
                    lineHeight = 24.sp
                )
                is NoteMdBlock.Bullet -> Row {
                    Text(
                        "•",
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(18.dp)
                    )
                    NoteRichText(
                        text = block.text,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                is NoteMdBlock.Numbered -> Row {
                    Text(
                        "${block.number}.",
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(24.dp)
                    )
                    NoteRichText(
                        text = block.text,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                is NoteMdBlock.Task -> Row(verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable { onSourceChange(toggleNoteTaskLine(source, block.lineIndex)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (block.checked) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                            contentDescription = if (block.checked) "取消完成" else "标记完成",
                            tint = if (block.checked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    NoteRichText(
                        text = block.text,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 10.dp)
                    )
                }
                is NoteMdBlock.Quote -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                    )
                    Spacer(Modifier.width(10.dp))
                    NoteRichText(
                        text = block.text,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                is NoteMdBlock.Code -> Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = block.code,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }
                is NoteMdBlock.Image -> {
                    val mediaId = noteMediaIdFromTarget(block.target)
                    if (mediaId != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { fullscreenMediaId = mediaId }
                        ) {
                            NoteEncryptedImage(
                                mediaId = mediaId,
                                contentDescription = block.alt,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        Text(
                            "![${block.alt}](${block.target})",
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                NoteMdBlock.Divider -> HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
        }
    }

    val mediaId = fullscreenMediaId
    if (mediaId != null) {
        NoteFullscreenImage(mediaId, onDismiss = { fullscreenMediaId = null })
    }
}

/**
 * 渲染一行行内 Markdown（粗体、斜体、删除线、行内代码、链接）。
 * 链接使用 Compose 的 LinkAnnotation，在系统浏览器/对应 App 里打开。
 */
@Composable
private fun NoteRichText(
    text: String,
    fontSize: TextUnit,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Normal,
    color: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHigh
    val annotated = remember(text, linkColor, codeBackground) {
        buildAnnotatedString {
            appendInlineMarkdown(
                text = text,
                linkColor = linkColor,
                codeBackground = codeBackground,
                onOpenLink = { url ->
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }
            )
        }
    }
    Text(
        text = annotated,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight,
        color = color,
        modifier = modifier
    )
}

private data class NoteParsedLink(val label: String, val url: String, val end: Int)

private fun parseNoteLink(text: String, start: Int): NoteParsedLink? {
    if (start >= text.length || text[start] != '[') return null
    val closeBracket = text.indexOf(']', start + 1)
    if (closeBracket < 0 || closeBracket + 1 >= text.length) return null
    if (text[closeBracket + 1] != '(') return null
    val closeParen = text.indexOf(')', closeBracket + 2)
    if (closeParen < 0) return null
    return NoteParsedLink(
        label = text.substring(start + 1, closeBracket),
        url = text.substring(closeBracket + 2, closeParen).trim(),
        end = closeParen + 1
    )
}

private fun AnnotatedString.Builder.appendInlineMarkdown(
    text: String,
    linkColor: Color,
    codeBackground: Color,
    onOpenLink: (String) -> Unit
) {
    var index = 0
    while (index < text.length) {
        if (text.startsWith("![", index)) {
            val link = parseNoteLink(text, index + 1)
            if (link != null) {
                append(link.label)
                index = link.end
                continue
            }
        }
        if (text[index] == '[') {
            val link = parseNoteLink(text, index)
            if (link != null) {
                withLink(
                    LinkAnnotation.Clickable(
                        tag = "note-link:" + link.url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline
                            )
                        ),
                        linkInteractionListener = { onOpenLink(link.url) }
                    )
                ) {
                    appendInlineMarkdown(link.label, linkColor, codeBackground, onOpenLink)
                }
                index = link.end
                continue
            }
        }
        if (text.startsWith("**", index) || text.startsWith("__", index)) {
            val marker = text.substring(index, index + 2)
            val end = text.indexOf(marker, index + 2)
            if (end >= index + 2) {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                appendInlineMarkdown(text.substring(index + 2, end), linkColor, codeBackground, onOpenLink)
                pop()
                index = end + 2
                continue
            }
        }
        if (text.startsWith("~~", index)) {
            val end = text.indexOf("~~", index + 2)
            if (end >= index + 2) {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                appendInlineMarkdown(text.substring(index + 2, end), linkColor, codeBackground, onOpenLink)
                pop()
                index = end + 2
                continue
            }
        }
        if (text[index] == '*' || text[index] == '_') {
            val marker = text[index]
            val end = text.indexOf(marker, index + 1)
            if (end > index + 1) {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                appendInlineMarkdown(text.substring(index + 1, end), linkColor, codeBackground, onOpenLink)
                pop()
                index = end + 1
                continue
            }
        }
        if (text[index] == '`') {
            val end = text.indexOf('`', index + 1)
            if (end > index + 1) {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBackground
                    )
                )
                append(text.substring(index + 1, end))
                pop()
                index = end + 1
                continue
            }
        }
        append(text[index])
        index++
    }
}

/** 本地加密图片：在 IO 线程解密并解码，加载完成前显示占位。 */
@Composable
private fun NoteEncryptedImage(
    mediaId: String,
    contentDescription: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = mediaId) {
        value = withContext(Dispatchers.IO) {
            PrologueNotesStore.loadMedia(context, mediaId)?.let { bytes ->
                decodeNoteImage(bytes, maxDimension = 2048)
            }
        }
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = contentDescription,
            contentScale = ContentScale.FillWidth,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.height(160.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "图片加载中…",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 点击预览图片后的全屏查看；点任意处或返回键关闭。 */
@Composable
private fun NoteFullscreenImage(mediaId: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = mediaId) {
        value = withContext(Dispatchers.IO) {
            PrologueNotesStore.loadMedia(context, mediaId)?.let { bytes ->
                decodeNoteImage(bytes, maxDimension = 4096)
            }
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val colors = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.scrim.copy(alpha = 0.97f),
            contentColor = colors.inverseOnSurface
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                val image = bitmap
                if (image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator(color = colors.inverseOnSurface)
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.statusBars)
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = "关闭")
                }
            }
        }
    }
}

/** 按最大边长采样解码，避免大图在预览里直接把内存撑爆。 */
private fun decodeNoteImage(bytes: ByteArray, maxDimension: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}
