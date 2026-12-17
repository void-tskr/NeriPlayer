package com.dsh.unzip.ui.notes

/** 本地图片在 Markdown 里的引用前缀：`![说明](prologue-media:<mediaId>)`。 */
internal const val NOTE_MEDIA_PREFIX = "prologue-media:"

private val NOTE_MEDIA_REGEX = Regex("prologue-media:([A-Za-z0-9_-]+)")
private val NOTE_DIVIDER_REGEX = Regex("^([-*_])(\\s*\\1){2,}$")
private val NOTE_URL_IMAGE_REGEX = Regex("!\\[([^\\]]*)]\\(([^)]*)\\)")
private val NOTE_URL_LINK_REGEX = Regex("\\[([^\\]]*)]\\(([^)]*)\\)")

/**
 * 中英文混排的字数统计：CJK 每个字算一个，连续拉丁字母/数字算一个词，
 * Markdown 符号、空白和标点不计入。
 */
internal fun noteWordCount(text: String): Int {
    var count = 0
    var inLatinWord = false
    for (ch in text) {
        when {
            ch.isWhitespace() -> inLatinWord = false
            ch.isCjkCharacter() -> {
                count++
                inLatinWord = false
            }
            ch.isLetterOrDigit() -> {
                if (!inLatinWord) {
                    count++
                    inLatinWord = true
                }
            }
            else -> inLatinWord = false
        }
    }
    return count
}

private fun Char.isCjkCharacter(): Boolean {
    val code = code
    return code in 0x4E00..0x9FFF ||
        code in 0x3400..0x4DBF ||
        code in 0x3040..0x30FF ||
        code in 0xAC00..0xD7AF
}

/**
 * 列表卡片用的摘要：把 Markdown 还原成纯文本，压掉空行后截取前 [maxChars] 个字符。
 * 只存摘要不会单独落盘，而是每次保存时和元数据一起写入加密索引。
 */
internal fun noteExcerpt(markdown: String, maxChars: Int = 160): String {
    val plain = noteMarkdownToPlainText(markdown).replace(Regex("\\s+"), " ").trim()
    if (plain.length <= maxChars) return plain
    return plain.take(maxChars) + "…"
}

/** 粗略把 Markdown 还原为可读纯文本（用于摘要、导出 TXT、复制全文）。 */
internal fun noteMarkdownToPlainText(markdown: String): String {
    val out = StringBuilder()
    var inCodeFence = false
    markdown.replace("\r\n", "\n").replace('\r', '\n').lines().forEach { rawLine ->
        val trimmed = rawLine.trimStart()
        if (trimmed.startsWith("```")) {
            inCodeFence = !inCodeFence
            return@forEach
        }
        if (inCodeFence) {
            out.append(rawLine.trimEnd()).append('\n')
            return@forEach
        }
        if (trimmed.isBlank()) {
            out.append('\n')
            return@forEach
        }
        val withoutListIndent = trimmed.trimStart()
        if (NOTE_DIVIDER_REGEX.matches(withoutListIndent)) return@forEach
        var text = withoutListIndent
        text = text.replace(Regex("^#{1,6}\\s+"), "")
        text = text.replace(Regex("^>\\s?"), "")
        text = text.replace(Regex("^[-*+]\\s+\\[[ xX]]\\s+"), "")
        text = text.replace(Regex("^[-*+]\\s+"), "")
        text = text.replace(Regex("^\\d+[.)]\\s+"), "")
        text = NOTE_URL_IMAGE_REGEX.replace(text) { it.groupValues[1] }
        text = NOTE_URL_LINK_REGEX.replace(text) { it.groupValues[1] }
        text = text.replace("**", "").replace("__", "").replace("~~", "").replace("`", "")
        text = text.replace(Regex("(?<!\\*)\\*(?!\\*)"), "")
        text = text.replace(Regex("(?<!_)_(?!_)"), "")
        out.append(text.trimEnd()).append('\n')
    }
    return out.toString().replace(Regex("\\n{3,}"), "\n\n").trim()
}

/** 从 Markdown 正文里找出所有本地图片 mediaId（保持出现顺序、去重）。 */
internal fun noteMediaIds(markdown: String): List<String> {
    val ids = LinkedHashSet<String>()
    NOTE_MEDIA_REGEX.findAll(markdown).forEach { match ->
        ids.add(match.groupValues[1])
    }
    return ids.toList()
}

/** 解析图片标记的目标地址；本地图片返回 mediaId，其它地址返回 null。 */
internal fun noteMediaIdFromTarget(target: String): String? {
    val cleaned = target.trim().removePrefix("<").removeSuffix(">")
    if (!cleaned.startsWith(NOTE_MEDIA_PREFIX)) return null
    val id = cleaned.removePrefix(NOTE_MEDIA_PREFIX).trim()
    return id.takeIf { it.isNotEmpty() }
}

/** Markdown 图片标记的 target。 */
internal fun noteMediaTarget(mediaId: String): String = NOTE_MEDIA_PREFIX + mediaId
