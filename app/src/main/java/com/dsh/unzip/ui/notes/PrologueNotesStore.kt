package com.dsh.unzip.ui.notes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 笔记分类（笔记本）。 */
internal data class NoteFolder(
    val id: String,
    val name: String,
    val createdAt: Long
)

/** 笔记标签。 */
internal data class NoteTag(
    val id: String,
    val name: String,
    val createdAt: Long
)

/**
 * 一篇笔记的元数据。正文不在这里，保存在独立的加密文件里；
 * 元数据（含标题、摘要、字数、图片引用）放在加密索引中，便于列表/搜索。
 */
internal data class NoteMeta(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean = false,
    val locked: Boolean = false,
    val folderId: String? = null,
    val tagIds: List<String> = emptyList(),
    val deletedAt: Long? = null,
    val wordCount: Int = 0,
    val excerpt: String = "",
    val mediaIds: List<String> = emptyList()
)

/** 元数据 + Markdown 正文。 */
internal data class Note(
    val meta: NoteMeta,
    val body: String
)

/** 一次读取到的全部数据；[notes] 里包含回收站笔记（deletedAt 非空）。 */
internal data class NotesSnapshot(
    val notes: List<NoteMeta>,
    val folders: List<NoteFolder>,
    val tags: List<NoteTag>
)

/** 导入 zip 的结果统计。 */
internal data class NoteImportResult(
    val notes: Int,
    val folders: Int,
    val tags: Int,
    val media: Int
)

/** 图片媒体信息（只存在加密索引里）。 */
internal data class NoteMediaInfo(
    val id: String,
    val fileName: String,
    val mime: String
)

/**
 * 笔记数据层。
 *
 * 存储位置：[Context.filesDir]/notes/ 下：
 * - `index.enc`：AES-GCM 加密的 JSON，保存分类、标签、笔记元数据和图片元数据；
 * - `body/<noteId>.enc`：AES-GCM 加密的 Markdown 正文；
 * - `media/<mediaId>.enc`：AES-GCM 加密的图片原始字节。
 *
 * 全部操作都在 Dispatchers.IO 上执行并用一把 Mutex 串行化；索引和正文在内存里有缓存，
 * 写入时先写临时文件再改名，避免半截文件。密钥由 [PrologueNotesCrypto] 管理。
 * 不做任何外部存储/MediaStore 访问，导入/导出只走 SAF 的输入输出流。
 */
internal object PrologueNotesStore {
    private const val DIR_NAME = "notes"
    private const val INDEX_NAME = "index.enc"
    private const val BODY_DIR = "body"
    private const val MEDIA_DIR = "media"
    private const val EXPORT_FORMAT = "prologue-notes-export"
    private const val EXPORT_VERSION = 1
    private const val MAX_IMPORT_ENTRIES = 5_000
    private const val MAX_IMPORT_BYTES = 200L * 1024L * 1024L

    private val mutex = Mutex()
    private var cachedRootPath: String? = null
    private var cachedIndex: Index? = null
    private val bodyCache = HashMap<String, String>()

    private class Index(
        var folders: MutableList<NoteFolder> = mutableListOf(),
        var tags: MutableList<NoteTag> = mutableListOf(),
        var notes: MutableList<NoteMeta> = mutableListOf(),
        var media: MutableList<NoteMediaInfo> = mutableListOf()
    )

    // ---------------- 目录与缓存 ----------------

    private fun root(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun indexFile(root: File) = File(root, INDEX_NAME)

    private fun bodyFile(root: File, id: String) =
        File(File(root, BODY_DIR).apply { mkdirs() }, "$id.enc")

    private fun mediaFile(root: File, id: String) =
        File(File(root, MEDIA_DIR).apply { mkdirs() }, "$id.enc")

    private fun newId(prefix: String): String =
        prefix + UUID.randomUUID().toString().replace("-", "")

    /** 给还没落盘的新笔记生成 id；真正保存前不会产生任何文件。 */
    internal fun newNoteId(): String = newId("n")

    /** 读取（必要时解密）索引；调用方必须持有 [mutex]。 */
    private fun indexLocked(context: Context): Index {
        val root = root(context)
        if (cachedRootPath != root.absolutePath) {
            cachedRootPath = root.absolutePath
            cachedIndex = null
            bodyCache.clear()
        }
        cachedIndex?.let { return it }
        val file = indexFile(root)
        val loaded = if (file.isFile) {
            parseIndex(PrologueNotesCrypto.decryptText(file.readBytes()))
        } else {
            Index()
        }
        cachedIndex = loaded
        return loaded
    }

    /** 把索引加密落盘；调用方必须持有 [mutex]。 */
    private fun persistIndexLocked(context: Context, index: Index): Boolean {
        val root = root(context)
        return runCatching {
            val json = indexToJson(index).toString()
            writeAtomic(indexFile(root), PrologueNotesCrypto.encryptText(json))
        }.isSuccess
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun readBodyLocked(context: Context, id: String): String {
        if (bodyCache.containsKey(id)) return bodyCache[id].orEmpty()
        val root = root(context)
        val file = bodyFile(root, id)
        if (!file.isFile) {
            bodyCache[id] = ""
            return ""
        }
        val text = PrologueNotesCrypto.decryptText(file.readBytes())
        bodyCache[id] = text
        return text
    }

    // ---------------- 读取与搜索 ----------------

    /** 读取全部元数据（包含回收站条目），供首页/回收站使用。 */
    suspend fun snapshot(context: Context): NotesSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = indexLocked(context)
            NotesSnapshot(
                notes = index.notes.toList(),
                folders = index.folders.toList(),
                tags = index.tags.toList()
            )
        }
    }

    /** 读取单篇笔记（正文）。 */
    suspend fun loadNote(context: Context, id: String): Note? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = indexLocked(context)
            val meta = index.notes.firstOrNull { it.id == id } ?: return@withLock null
            Note(meta, readBodyLocked(context, id))
        }
    }

    /**
     * 搜索标题、正文和标签。锁定笔记不参与搜索，回收站笔记也会被跳过。
     * 调用方负责做 200ms 防抖。
     */
    suspend fun search(context: Context, query: String): List<NoteMeta> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val needle = query.trim().lowercase(Locale.ROOT)
                if (needle.isEmpty()) return@withLock emptyList()
                val index = indexLocked(context)
                val tagNames = index.tags.associate { it.id to it.name.lowercase(Locale.ROOT) }
                index.notes
                    .asSequence()
                    .filter { it.deletedAt == null && !it.locked }
                    .filter { meta ->
                        meta.title.lowercase(Locale.ROOT).contains(needle) ||
                            meta.tagIds.any { tagNames[it]?.contains(needle) == true } ||
                            runCatching { readBodyLocked(context, meta.id) }
                                .getOrDefault("")
                                .lowercase(Locale.ROOT)
                                .contains(needle)
                    }
                    .sortedWith(noteDefaultOrder)
                    .toList()
            }
        }

    private val noteDefaultOrder: Comparator<NoteMeta> =
        compareByDescending<NoteMeta> { it.pinned }.thenByDescending { it.updatedAt }

    // ---------------- 笔记 CRUD ----------------

    /** 新建或更新一篇笔记。正文和索引都会重新加密落盘。 */
    suspend fun saveNote(context: Context, note: Note): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            mutex.withLock {
                val index = indexLocked(context)
                val meta = note.meta.copy(
                    wordCount = noteWordCount(note.body),
                    excerpt = noteExcerpt(note.body),
                    mediaIds = noteMediaIds(note.body)
                )
                val root = root(context)
                writeAtomic(
                    bodyFile(root, meta.id),
                    PrologueNotesCrypto.encryptText(note.body)
                )
                val existing = index.notes.indexOfFirst { it.id == meta.id }
                if (existing >= 0) index.notes[existing] = meta else index.notes.add(meta)
                val ok = persistIndexLocked(context, index)
                if (ok) bodyCache[meta.id] = note.body
                ok
            }
        }.getOrDefault(false)
    }

    /** 把一组笔记放进回收站（软删除，保留正文和图片）。 */
    suspend fun softDelete(context: Context, ids: Collection<String>): Int =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val targets = ids.toSet()
                val index = indexLocked(context)
                val now = System.currentTimeMillis()
                var count = 0
                index.notes.forEachIndexed { i, meta ->
                    if (meta.id in targets && meta.deletedAt == null) {
                        index.notes[i] = meta.copy(deletedAt = now)
                        count++
                    }
                }
                if (count > 0) persistIndexLocked(context, index)
                count
            }
        }

    /** 从回收站恢复。 */
    suspend fun restore(context: Context, ids: Collection<String>): Int =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val targets = ids.toSet()
                val index = indexLocked(context)
                var count = 0
                index.notes.forEachIndexed { i, meta ->
                    if (meta.id in targets && meta.deletedAt != null) {
                        index.notes[i] = meta.copy(deletedAt = null)
                        count++
                    }
                }
                if (count > 0) persistIndexLocked(context, index)
                count
            }
        }

    /**
     * 永久删除笔记并清理不再被其它笔记引用的图片和正文文件。
     * 回收站的「永久删除」和「清空」都走这里。
     */
    suspend fun deleteForever(context: Context, ids: Collection<String>): Int =
        withContext(Dispatchers.IO) {
            mutex.withLock { deleteForeverLocked(context, ids) }
        }

    private fun deleteForeverLocked(context: Context, ids: Collection<String>): Int {
        val targets = ids.toSet()
        val index = indexLocked(context)
        val removed = index.notes.filter { it.id in targets }
        if (removed.isEmpty()) return 0
        val removedIds = removed.map { it.id }.toSet()
        index.notes.removeAll { it.id in removedIds }

        val stillReferenced = index.notes.flatMap { it.mediaIds }.toSet()
        val removedMediaIds = removed.flatMap { it.mediaIds }.toSet() - stillReferenced
        index.media.removeAll { it.id in removedMediaIds }

        val root = root(context)
        removed.forEach { meta ->
            bodyFile(root, meta.id).delete()
            bodyCache.remove(meta.id)
        }
        removedMediaIds.forEach { mediaFile(root, it).delete() }
        persistIndexLocked(context, index)
        return removed.size
    }

    /** 清空回收站里的全部笔记，返回删除数量。 */
    suspend fun emptyTrash(context: Context): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = indexLocked(context)
            val ids = index.notes.filter { it.deletedAt != null }.map { it.id }
            if (ids.isEmpty()) 0 else deleteForeverLocked(context, ids)
        }
    }

    /** 批量置顶/取消置顶。 */
    suspend fun setPinned(context: Context, ids: Collection<String>, pinned: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val targets = ids.toSet()
                val index = indexLocked(context)
                var changed = false
                index.notes.forEachIndexed { i, meta ->
                    if (meta.id in targets && meta.pinned != pinned) {
                        index.notes[i] = meta.copy(pinned = pinned)
                        changed = true
                    }
                }
                if (!changed) true else persistIndexLocked(context, index)
            }
        }

    /** 批量移动到分类；[folderId] 为 null 表示「未分类」。 */
    suspend fun moveToFolder(context: Context, ids: Collection<String>, folderId: String?): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val targets = ids.toSet()
                val index = indexLocked(context)
                val validFolder = folderId?.takeIf { id -> index.folders.any { it.id == id } }
                var changed = false
                index.notes.forEachIndexed { i, meta ->
                    if (meta.id in targets && meta.folderId != validFolder) {
                        index.notes[i] = meta.copy(folderId = validFolder)
                        changed = true
                    }
                }
                if (!changed) true else persistIndexLocked(context, index)
            }
        }

    /** 给一批笔记统一加上或移除某个标签。 */
    suspend fun setTagOnNotes(
        context: Context,
        ids: Collection<String>,
        tagId: String,
        present: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val targets = ids.toSet()
            val index = indexLocked(context)
            if (present && index.tags.none { it.id == tagId }) return@withLock false
            var changed = false
            index.notes.forEachIndexed { i, meta ->
                if (meta.id in targets) {
                    val has = tagId in meta.tagIds
                    if (has != present) {
                        index.notes[i] = meta.copy(
                            tagIds = if (present) meta.tagIds + tagId
                            else meta.tagIds.filter { it != tagId }
                        )
                        changed = true
                    }
                }
            }
            if (!changed) true else persistIndexLocked(context, index)
        }
    }

    // ---------------- 分类 ----------------

    suspend fun createFolder(context: Context, name: String): NoteFolder? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val trimmed = name.trim()
                if (trimmed.isEmpty()) return@withLock null
                val index = indexLocked(context)
                if (index.folders.any { it.name.equals(trimmed, ignoreCase = true) }) {
                    return@withLock null
                }
                val folder = NoteFolder(newId("f"), trimmed, System.currentTimeMillis())
                index.folders.add(folder)
                if (persistIndexLocked(context, index)) folder else {
                    index.folders.remove(folder)
                    null
                }
            }
        }

    suspend fun renameFolder(context: Context, id: String, name: String): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val trimmed = name.trim()
                if (trimmed.isEmpty()) return@withLock false
                val index = indexLocked(context)
                if (index.folders.any { it.id != id && it.name.equals(trimmed, ignoreCase = true) }) {
                    return@withLock false
                }
                val position = index.folders.indexOfFirst { it.id == id }
                if (position < 0) return@withLock false
                index.folders[position] = index.folders[position].copy(name = trimmed)
                persistIndexLocked(context, index)
            }
        }

    /** 删除分类；其中的笔记回到「未分类」，笔记本身不会删除。 */
    suspend fun deleteFolder(context: Context, id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = indexLocked(context)
            if (index.folders.none { it.id == id }) return@withLock false
            index.folders.removeAll { it.id == id }
            index.notes.forEachIndexed { i, meta ->
                if (meta.folderId == id) index.notes[i] = meta.copy(folderId = null)
            }
            persistIndexLocked(context, index)
        }
    }

    // ---------------- 标签 ----------------

    suspend fun createTag(context: Context, name: String): NoteTag? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val trimmed = name.trim().removePrefix("#").trim()
            if (trimmed.isEmpty()) return@withLock null
            val index = indexLocked(context)
            if (index.tags.any { it.name.equals(trimmed, ignoreCase = true) }) {
                return@withLock null
            }
            val tag = NoteTag(newId("t"), trimmed, System.currentTimeMillis())
            index.tags.add(tag)
            if (persistIndexLocked(context, index)) tag else {
                index.tags.remove(tag)
                null
            }
        }
    }

    /** 删除标签，并从所有笔记上摘掉它。 */
    suspend fun deleteTag(context: Context, id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = indexLocked(context)
            if (index.tags.none { it.id == id }) return@withLock false
            index.tags.removeAll { it.id == id }
            index.notes.forEachIndexed { i, meta ->
                if (id in meta.tagIds) {
                    index.notes[i] = meta.copy(tagIds = meta.tagIds.filter { it != id })
                }
            }
            persistIndexLocked(context, index)
        }
    }

    // ---------------- 图片 ----------------

    private suspend fun readUriBytes(context: Context, uri: Uri): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
        }

    private fun displayNameOf(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    /** 通过系统图片选择器拿到的 Uri：复制原始字节并加密进私有目录，返回 mediaId。 */
    suspend fun importImage(context: Context, uri: Uri): String? =
        withContext(Dispatchers.IO) {
            val bytes = readUriBytes(context, uri) ?: return@withContext null
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                ?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            val fileName = displayNameOf(context, uri)?.takeIf { it.isNotBlank() }
                ?: ("image." + extensionForMime(mime))
            runCatching {
                mutex.withLock {
                    val index = indexLocked(context)
                    val id = newId("m")
                    writeAtomic(mediaFile(root(context), id), PrologueNotesCrypto.encrypt(bytes))
                    index.media.add(NoteMediaInfo(id, fileName, mime))
                    if (persistIndexLocked(context, index)) id else {
                        index.media.removeAll { it.id == id }
                        mediaFile(root(context), id).delete()
                        null
                    }
                }
            }.getOrNull()
        }

    /** 解密一张本地图片的原始字节，供预览显示。 */
    suspend fun loadMedia(context: Context, mediaId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                mutex.withLock {
                    val file = mediaFile(root(context), mediaId)
                    if (!file.isFile) null else PrologueNotesCrypto.decrypt(file.readBytes())
                }
            }.getOrNull()
        }

    // ---------------- 导出 / 导入 / 分享 ----------------

    private fun extensionForMime(mime: String): String {
        val lower = mime.lowercase(Locale.ROOT)
        return when {
            lower.contains("png") -> "png"
            lower.contains("webp") -> "webp"
            lower.contains("gif") -> "gif"
            lower.contains("bmp") -> "bmp"
            lower.contains("heic") || lower.contains("heif") -> "heic"
            lower.contains("avif") -> "avif"
            lower.contains("jpeg") || lower.contains("jpg") -> "jpg"
            else -> "bin"
        }
    }

    /**
     * 导出 zip：`notes.json`（明文笔记元数据、正文、分类和标签）+ `media` 目录（明文图片）。
     * 只导出未进回收站的笔记。锁定笔记也会被导出成明文，界面需要事先明确确认。
     */
    suspend fun exportZip(context: Context, output: OutputStream): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                mutex.withLock {
                    val index = indexLocked(context)
                    val notes = index.notes.filter { it.deletedAt == null }
                    val usedMedia = notes.flatMap { it.mediaIds }.toSet()
                    val media = index.media.filter { it.id in usedMedia }

                    val mediaJson = JSONArray()
                    val mediaEntries = mutableListOf<Pair<String, File>>()
                    media.forEach { info ->
                        val entryName = "media/${info.id}.${extensionForMime(info.mime)}"
                        mediaJson.put(
                            JSONObject()
                                .put("id", info.id)
                                .put("fileName", info.fileName)
                                .put("mime", info.mime)
                                .put("entry", entryName)
                        )
                        mediaEntries.add(entryName to mediaFile(root(context), info.id))
                    }

                    val notesJson = JSONArray()
                    notes.forEach { meta ->
                        notesJson.put(metaJson(meta).put("body", readBodyLocked(context, meta.id)))
                    }

                    val rootJson = JSONObject()
                        .put("format", EXPORT_FORMAT)
                        .put("version", EXPORT_VERSION)
                        .put("exportedAt", System.currentTimeMillis())
                        .put("folders", JSONArray().also { array ->
                            index.folders.forEach { array.put(folderJson(it)) }
                        })
                        .put("tags", JSONArray().also { array ->
                            index.tags.forEach { array.put(tagJson(it)) }
                        })
                        .put("notes", notesJson)
                        .put("media", mediaJson)

                    ZipOutputStream(output).use { zip ->
                        zip.putNextEntry(ZipEntry("notes.json"))
                        zip.write(rootJson.toString().toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        mediaEntries.forEach { (entryName, file) ->
                            if (!file.isFile) return@forEach
                            val plain = PrologueNotesCrypto.decrypt(file.readBytes())
                            zip.putNextEntry(ZipEntry(entryName))
                            zip.write(plain)
                            zip.closeEntry()
                        }
                    }
                }
                true
            }.getOrDefault(false)
        }

    /**
     * 导入 zip。分类/标签按名字并入现有数据，笔记和图片都换成新 id，
     * 避免覆盖本机已有笔记；正文里的图片引用会一起重写。
     * 传入的流若是无效 zip/JSON 返回 null。
     */
    suspend fun importZip(context: Context, input: InputStream): NoteImportResult? =
        withContext(Dispatchers.IO) {
            val files = HashMap<String, ByteArray>()
            val readOk = runCatching {
                var total = 0L
                ZipInputStream(input).use { zip ->
                    var entry = zip.nextEntry
                    var count = 0
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            count++
                            require(count <= MAX_IMPORT_ENTRIES) { "too many entries" }
                            val bytes = zip.readBytes()
                            total += bytes.size
                            require(total <= MAX_IMPORT_BYTES) { "zip too large" }
                            files[entry.name] = bytes
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            }.isSuccess
            if (!readOk) return@withContext null

            val jsonBytes = files["notes.json"] ?: return@withContext null
            val json = runCatching {
                JSONObject(String(jsonBytes, Charsets.UTF_8))
            }.getOrNull() ?: return@withContext null

            runCatching {
                mutex.withLock {
                    val index = indexLocked(context)
                    val now = System.currentTimeMillis()
                    var addedFolders = 0
                    var addedTags = 0
                    var addedNotes = 0
                    var addedMedia = 0

                    // 分类：同名复用本机分类，否则新建。
                    val folderMap = HashMap<String, String>()
                    json.optJSONArray("folders")?.let { array ->
                        for (i in 0 until array.length()) {
                            val obj = array.optJSONObject(i) ?: continue
                            val oldId = obj.optString("id")
                            val name = obj.optString("name").trim()
                            if (oldId.isEmpty() || name.isEmpty()) continue
                            val existing = index.folders.firstOrNull {
                                it.name.equals(name, ignoreCase = true)
                            }
                            if (existing != null) {
                                folderMap[oldId] = existing.id
                            } else {
                                val folder = NoteFolder(newId("f"), name, now)
                                index.folders.add(folder)
                                folderMap[oldId] = folder.id
                                addedFolders++
                            }
                        }
                    }

                    // 标签：同名复用，否则新建。
                    val tagMap = HashMap<String, String>()
                    json.optJSONArray("tags")?.let { array ->
                        for (i in 0 until array.length()) {
                            val obj = array.optJSONObject(i) ?: continue
                            val oldId = obj.optString("id")
                            val name = obj.optString("name").trim().removePrefix("#").trim()
                            if (oldId.isEmpty() || name.isEmpty()) continue
                            val existing = index.tags.firstOrNull {
                                it.name.equals(name, ignoreCase = true)
                            }
                            if (existing != null) {
                                tagMap[oldId] = existing.id
                            } else {
                                val tag = NoteTag(newId("t"), name, now)
                                index.tags.add(tag)
                                tagMap[oldId] = tag.id
                                addedTags++
                            }
                        }
                    }

                    // 图片：解开明文后重新加密，换成新的 mediaId。
                    val mediaMap = HashMap<String, String>()
                    json.optJSONArray("media")?.let { array ->
                        for (i in 0 until array.length()) {
                            val obj = array.optJSONObject(i) ?: continue
                            val oldId = obj.optString("id")
                            val entryName = obj.optString("entry")
                            val bytes = files[entryName] ?: continue
                            if (oldId.isEmpty()) continue
                            val newMediaId = newId("m")
                            writeAtomic(
                                mediaFile(root(context), newMediaId),
                                PrologueNotesCrypto.encrypt(bytes)
                            )
                            index.media.add(
                                NoteMediaInfo(
                                    id = newMediaId,
                                    fileName = obj.optString("fileName").ifBlank { "image" },
                                    mime = obj.optString("mime").ifBlank { "image/jpeg" }
                                )
                            )
                            mediaMap[oldId] = newMediaId
                            addedMedia++
                        }
                    }

                    // 笔记：统一换新 id，重写分类/标签/图片引用。
                    json.optJSONArray("notes")?.let { array ->
                        for (i in 0 until array.length()) {
                            val obj = array.optJSONObject(i) ?: continue
                            var body = obj.optString("body")
                            mediaMap.forEach { (oldId, newId) ->
                                body = body.replace(NOTE_MEDIA_PREFIX + oldId, NOTE_MEDIA_PREFIX + newId)
                            }
                            val parsed = parseMeta(obj)
                            val newNoteId = newId("n")
                            val meta = parsed.copy(
                                id = newNoteId,
                                folderId = parsed.folderId?.let { folderMap[it] },
                                tagIds = parsed.tagIds.mapNotNull { tagMap[it] },
                                deletedAt = null,
                                wordCount = noteWordCount(body),
                                excerpt = noteExcerpt(body),
                                mediaIds = noteMediaIds(body)
                            )
                            writeAtomic(
                                bodyFile(root(context), newNoteId),
                                PrologueNotesCrypto.encryptText(body)
                            )
                            index.notes.add(meta)
                            addedNotes++
                        }
                    }

                    if (persistIndexLocked(context, index)) {
                        NoteImportResult(
                            notes = addedNotes,
                            folders = addedFolders,
                            tags = addedTags,
                            media = addedMedia
                        )
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

    // ---------------- JSON ----------------

    private fun folderJson(folder: NoteFolder) = JSONObject()
        .put("id", folder.id)
        .put("name", folder.name)
        .put("createdAt", folder.createdAt)

    private fun tagJson(tag: NoteTag) = JSONObject()
        .put("id", tag.id)
        .put("name", tag.name)
        .put("createdAt", tag.createdAt)

    private fun metaJson(meta: NoteMeta) = JSONObject()
        .put("id", meta.id)
        .put("title", meta.title)
        .put("createdAt", meta.createdAt)
        .put("updatedAt", meta.updatedAt)
        .put("pinned", meta.pinned)
        .put("locked", meta.locked)
        .put("folderId", meta.folderId.orEmpty())
        .put("tagIds", JSONArray(meta.tagIds))
        .put("deletedAt", meta.deletedAt ?: 0L)
        .put("wordCount", meta.wordCount)
        .put("excerpt", meta.excerpt)
        .put("mediaIds", JSONArray(meta.mediaIds))

    private fun parseMeta(obj: JSONObject): NoteMeta {
        val tagIds = obj.optJSONArray("tagIds")?.let { array ->
            buildList {
                for (i in 0 until array.length()) {
                    val id = array.optString(i)
                    if (id.isNotBlank()) add(id)
                }
            }
        }.orEmpty()
        val mediaIds = obj.optJSONArray("mediaIds")?.let { array ->
            buildList {
                for (i in 0 until array.length()) {
                    val id = array.optString(i)
                    if (id.isNotBlank()) add(id)
                }
            }
        }.orEmpty()
        return NoteMeta(
            id = obj.optString("id"),
            title = obj.optString("title"),
            createdAt = obj.optLong("createdAt", 0L),
            updatedAt = obj.optLong("updatedAt", 0L),
            pinned = obj.optBoolean("pinned", false),
            locked = obj.optBoolean("locked", false),
            folderId = obj.optString("folderId").takeIf { it.isNotBlank() },
            tagIds = tagIds,
            deletedAt = obj.optLong("deletedAt", 0L).takeIf { it > 0L },
            wordCount = obj.optInt("wordCount", 0),
            excerpt = obj.optString("excerpt"),
            mediaIds = mediaIds
        )
    }

    private fun indexToJson(index: Index): JSONObject = JSONObject()
        .put("version", 1)
        .put("folders", JSONArray().also { array -> index.folders.forEach { array.put(folderJson(it)) } })
        .put("tags", JSONArray().also { array -> index.tags.forEach { array.put(tagJson(it)) } })
        .put("notes", JSONArray().also { array -> index.notes.forEach { array.put(metaJson(it)) } })
        .put("media", JSONArray().also { array ->
            index.media.forEach { info ->
                array.put(
                    JSONObject()
                        .put("id", info.id)
                        .put("fileName", info.fileName)
                        .put("mime", info.mime)
                )
            }
        })

    private fun parseIndex(text: String): Index {
        val index = Index()
        val obj = JSONObject(text)
        obj.optJSONArray("folders")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) {
                    index.folders.add(NoteFolder(id, name, o.optLong("createdAt", 0L)))
                }
            }
        }
        obj.optJSONArray("tags")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) {
                    index.tags.add(NoteTag(id, name, o.optLong("createdAt", 0L)))
                }
            }
        }
        obj.optJSONArray("notes")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                if (o.optString("id").isNotBlank()) index.notes.add(parseMeta(o))
            }
        }
        obj.optJSONArray("media")?.let { array ->
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isNotBlank()) {
                    index.media.add(
                        NoteMediaInfo(
                            id = id,
                            fileName = o.optString("fileName"),
                            mime = o.optString("mime")
                        )
                    )
                }
            }
        }
        return index
    }
}

// ---------------- 文本导出 / 系统分享 ----------------

/** 导出单篇 Markdown：标题作为一级标题，正文原样保留本地图片引用。 */
internal fun noteMarkdown(note: Note): String = buildString {
    val title = note.meta.title.trim()
    if (title.isNotEmpty()) {
        append("# ").append(title).append("\n\n")
    }
    append(note.body)
    if (!endsWith("\n")) append("\n")
}

/** 导出/复制/分享用的纯文本。 */
internal fun notePlainText(note: Note): String {
    val title = note.meta.title.trim()
    val plain = noteMarkdownToPlainText(note.body)
    return when {
        title.isEmpty() -> plain
        plain.isEmpty() -> title
        else -> "$title\n\n$plain"
    }
}

/** 用 ACTION_SEND 分享纯文本。 */
internal fun sharePlainText(context: Context, text: String, subject: String = "笔记") {
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, subject)
        }
        val chooser = Intent.createChooser(send, "分享笔记").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }.onFailure { error ->
        Toast.makeText(context, "分享失败：${error.message}", Toast.LENGTH_SHORT).show()
    }
}

/** 复制纯文本到系统剪贴板。 */
internal fun copyPlainText(context: Context, text: String) {
    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@runCatching
        clipboard.setPrimaryClip(ClipData.newPlainText("笔记", text))
    }.onFailure { error ->
        Toast.makeText(context, "复制失败：${error.message}", Toast.LENGTH_SHORT).show()
    }
}
