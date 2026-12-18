package com.dsh.unzip.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 私密相册的落盘保险箱。
 *
 * 打开私密会话时，把 `filesDir/私密相册.vault` 解密解压到
 * `filesDir/私密会话/{相册,回收站}`，界面只操作这些会话明文文件；
 * 关闭私密会话时再把两个目录打成一个 zip、AES-GCM 加密回容器，最后删除会话目录。
 *
 * 容器格式：MAGIC + 12 字节 IV + AES-GCM 密文（密文里是 zip）。
 * 加解密密钥只存在 AndroidKeyStore 里，不落地、不导出。
 *
 * 性能注意：每次进入/离开私密相册都会整包解压/压缩，私密内容越大越慢。
 */
internal object ProloguePrivateVault {
    private const val KEY_ALIAS = "prologue_private_vault_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_SIZE = 12
    private const val BUFFER_SIZE = 64 * 1024

    private const val CONTAINER_NAME = "私密相册.vault"
    private const val CONTAINER_TMP_NAME = "私密相册.vault.tmp"
    private const val CONTAINER_BAK_NAME = "私密相册.vault.bak"
    private const val TEMP_ZIP_NAME = "私密相册.vault.tmp.zip"
    private const val SESSION_NAME = "私密会话"
    private const val SESSION_DELETING_NAME = "私密会话.deleting"
    private const val SESSION_MIGRATE_TMP_NAME = "私密会话.migrate.tmp"
    private const val MARKER_NAME = ".active"
    private const val ALBUM_NAME = "相册"
    private const val TRASH_NAME = "回收站"
    private const val FILES_NAME = "文件"
    private const val NOTES_NAME = "笔记"

    private const val LEGACY_TRASH_BASE = "回收站"
    private const val LEGACY_PRIVATE_BUCKET = "私密"
    private const val LEGACY_ALBUM_NAME = "私密相册"

    private const val META_SUFFIX = ".meta"
    private const val META_KEY_PATH = "originalPath"

    private val MAGIC = "NRIV1".toByteArray(Charsets.US_ASCII)

    private val mutex = Mutex()
    @Volatile
    private var refCount = 0
    @Volatile
    private var manualCount = 0
    private val leaseIds = mutableSetOf<Long>()
    private var nextLeaseId = 1L

    /**
     * 一次私密会话的持有凭证。重复调用 [release] 只会生效一次，
     * 因此界面可以在退出路径和 DisposableEffect 里都安全地释放。
     */
    internal class Lease internal constructor(
        private val context: Context,
        private val id: Long
    ) {
        suspend fun release() {
            ProloguePrivateVault.releaseLease(context, id)
        }
    }

    private data class MigrationCopy(
        val source: File,
        val target: File,
        val verifySize: Boolean
    )

    // ---------------- 对外生命周期 ----------------

    /** 0→1 时解锁/迁移私密会话；已有持有者时只增加引用计数。 */
    suspend fun acquire(ctx: Context) {
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                if (refCount == 0) ensureSessionLocked(ctx)
                manualCount++
                refCount++
            }
        }
    }

    /** 1→0 时把会话压回容器；还有别的持有者时只减少引用计数。 */
    suspend fun release(ctx: Context) {
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                if (manualCount <= 0) return@withLock
                manualCount--
                refCount--
                if (refCount == 0) packSessionLocked(ctx)
            }
        }
    }

    /**
     * [acquire] 的可防重复释放版本，供 Compose 界面使用。
     * 返回的 [Lease] 只能释放一次；重复释放不会影响其他持有者。
     */
    suspend fun acquireLease(ctx: Context): Lease {
        val app = ctx.applicationContext ?: ctx
        return withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                if (refCount == 0) ensureSessionLocked(app)
                val id = nextLeaseId++
                leaseIds.add(id)
                refCount++
                Lease(app, id)
            }
        }
    }

    internal suspend fun releaseLease(ctx: Context, id: Long) {
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                if (!leaseIds.remove(id)) return@withLock
                if (refCount > 0) refCount--
                if (refCount == 0) packSessionLocked(ctx)
            }
        }
    }

    /**
     * 给私密会话外的调用方临时加文件用：进入会话 → 执行 [block] → 释放回容器。
     * [block] 在 IO 线程执行；即使调用方协程被取消，也会跑完并完成打包。
     */
    suspend fun withSession(
        ctx: Context,
        block: suspend (albumRoot: File) -> Unit
    ) {
        withContext(NonCancellable) {
            acquire(ctx)
            try {
                withContext(Dispatchers.IO) { block(sessionAlbumRoot(ctx)) }
            } finally {
                release(ctx)
            }
        }
    }

    /** 当前进程里是否有私密会话正在被持有。 */
    internal fun isSessionActive(): Boolean = refCount > 0

    /** 工作态私密相册根目录（只有会话打开时才应被读写）。 */
    fun sessionAlbumRoot(ctx: Context): File =
        File(File(ctx.filesDir, SESSION_NAME), ALBUM_NAME)

    /** 工作态私密回收站目录（只有会话打开时才应被读写）。 */
    fun sessionTrashRoot(ctx: Context): File =
        File(File(ctx.filesDir, SESSION_NAME), TRASH_NAME)

    /** 工作态保险库文件目录（只有会话打开时才应被读写）。 */
    fun sessionFilesRoot(ctx: Context): File =
        File(File(ctx.filesDir, SESSION_NAME), FILES_NAME)

    /** 工作态保险库笔记目录（只有会话打开时才应被读写）。 */
    fun sessionNotesRoot(ctx: Context): File =
        File(File(ctx.filesDir, SESSION_NAME), NOTES_NAME)

    // ---------------- 路径 ----------------

    private fun sessionRoot(ctx: Context): File = File(ctx.filesDir, SESSION_NAME)

    private fun markerFile(ctx: Context): File = File(sessionRoot(ctx), MARKER_NAME)

    private fun containerFile(ctx: Context): File = File(ctx.filesDir, CONTAINER_NAME)

    private fun containerTempFile(ctx: Context): File = File(ctx.filesDir, CONTAINER_TMP_NAME)

    private fun containerBackupFile(ctx: Context): File = File(ctx.filesDir, CONTAINER_BAK_NAME)

    private fun tempZipFile(ctx: Context): File = File(ctx.filesDir, TEMP_ZIP_NAME)

    private fun deletingRoot(ctx: Context): File = File(ctx.filesDir, SESSION_DELETING_NAME)

    private fun migrateTempFile(ctx: Context): File = File(ctx.filesDir, SESSION_MIGRATE_TMP_NAME)

    private fun externalBase(ctx: Context): File =
        ctx.getExternalFilesDir(null) ?: ctx.filesDir

    private fun legacyAlbumRoot(ctx: Context): File =
        File(externalBase(ctx), LEGACY_ALBUM_NAME)

    private fun legacyTrashRoot(ctx: Context): File =
        File(File(externalBase(ctx), LEGACY_TRASH_BASE), LEGACY_PRIVATE_BUCKET)

    private fun ensureSessionDirs(ctx: Context) {
        sessionAlbumRoot(ctx).mkdirs()
        sessionTrashRoot(ctx).mkdirs()
        sessionFilesRoot(ctx).mkdirs()
        sessionNotesRoot(ctx).mkdirs()
    }

    private fun cleanupTransientLocked(ctx: Context) {
        runCatching { deletingRoot(ctx).deleteRecursively() }
        runCatching { tempZipFile(ctx).delete() }
        runCatching { containerTempFile(ctx).delete() }
        runCatching { migrateTempFile(ctx).delete() }
    }

    // ---------------- 打开会话 ----------------

    private fun ensureSessionLocked(ctx: Context) {
        cleanupTransientLocked(ctx)
        val marker = markerFile(ctx)
        val container = containerFile(ctx)
        val backup = containerBackupFile(ctx)

        // 极少数情况下容器在主替换窗口里丢失，用上一份备份兜底。
        if (!marker.exists() && !container.exists() && backup.exists()) {
            runCatching { replaceAtomically(backup, container) }
        }

        if (marker.exists()) {
            // 上次进程被杀时留下的活动会话：直接沿用，绝不重新解容器覆盖它。
            ensureSessionDirs(ctx)
            cleanupLegacyLeftovers(ctx)
            runCatching { backup.delete() }
        } else if (container.exists()) {
            restoreSessionFromContainer(ctx, container)
            ensureSessionDirs(ctx)
            cleanupLegacyLeftovers(ctx)
            runCatching { backup.delete() }
        } else {
            ensureSessionDirs(ctx)
            migrateLegacyLocked(ctx)
        }

        ensureSessionDirs(ctx)
        writeMarkerLocked(ctx)
    }

    private fun writeMarkerLocked(ctx: Context) {
        FileOutputStream(markerFile(ctx)).use { out ->
            out.write(1)
            out.flush()
            out.fd.sync()
        }
    }

    private fun cleanupLegacyLeftovers(ctx: Context) {
        // 容器或活动会话已经存在时，外部旧明文目录只可能是迁移残留，直接清掉。
        val oldAlbum = legacyAlbumRoot(ctx)
        val oldTrash = legacyTrashRoot(ctx)
        if (oldAlbum.exists()) runCatching { oldAlbum.deleteRecursively() }
        if (oldTrash.exists()) runCatching { oldTrash.deleteRecursively() }
    }

    private fun restoreSessionFromContainer(ctx: Context, container: File) {
        val zip = tempZipFile(ctx)
        runCatching { zip.delete() }
        try {
            decryptFile(container, zip)
            clearSessionDirs(ctx)
            ensureSessionDirs(ctx)
            try {
                unzipIntoSession(ctx, zip)
            } catch (e: Exception) {
                clearSessionDirs(ctx)
                throw e
            }
        } finally {
            runCatching { zip.delete() }
        }
    }

    private fun clearSessionDirs(ctx: Context) {
        val roots = listOf(
            sessionAlbumRoot(ctx),
            sessionTrashRoot(ctx),
            sessionFilesRoot(ctx),
            sessionNotesRoot(ctx)
        )
        roots.forEach { it.deleteRecursively() }
        if (roots.any { it.exists() }) {
            throw IOException("无法清理私密会话目录")
        }
    }

    // ---------------- 旧明文迁移 ----------------

    private fun migrateLegacyLocked(ctx: Context) {
        val oldAlbum = legacyAlbumRoot(ctx)
        val oldTrash = legacyTrashRoot(ctx)
        if (!oldAlbum.exists() && !oldTrash.exists()) return

        ensureSessionDirs(ctx)
        val oldAlbumPrefix = oldAlbum.absolutePath
        val newAlbumPrefix = sessionAlbumRoot(ctx).absolutePath
        val copied = mutableListOf<MigrationCopy>()

        if (oldAlbum.isDirectory) {
            copyLegacyAlbumContents(ctx, oldAlbum, sessionAlbumRoot(ctx), copied)
        }
        if (oldTrash.isDirectory) {
            copyLegacyTrashContents(
                ctx, oldTrash, sessionTrashRoot(ctx),
                oldAlbumPrefix, newAlbumPrefix, copied
            )
        }

        // 先校验副本完整，再删除原文件。任何一步失败都保持原目录不动。
        copied.forEach { item ->
            if (!item.target.exists()) {
                throw IOException("私密相册迁移不完整：${item.source.name}")
            }
            if (item.verifySize && item.source.isFile &&
                item.target.length() != item.source.length()
            ) {
                throw IOException("私密相册迁移不完整：${item.source.name}")
            }
        }

        if (oldAlbum.isDirectory) runCatching { oldAlbum.deleteRecursively() }
        if (oldTrash.isDirectory) runCatching { oldTrash.deleteRecursively() }
    }

    private fun copyLegacyAlbumContents(
        ctx: Context,
        oldRoot: File,
        newRoot: File,
        copied: MutableList<MigrationCopy>
    ) {
        newRoot.mkdirs()
        oldRoot.walkTopDown().filter { it != oldRoot }.forEach { source ->
            val target = File(newRoot, source.relativeTo(oldRoot).path)
            if (source.isDirectory) {
                target.mkdirs()
                copied.add(MigrationCopy(source, target, false))
            } else {
                target.parentFile?.mkdirs()
                copyFileAtomically(ctx, source, target)
                copied.add(MigrationCopy(source, target, true))
            }
        }
    }

    private fun copyLegacyTrashContents(
        ctx: Context,
        oldRoot: File,
        newRoot: File,
        oldAlbumPrefix: String,
        newAlbumPrefix: String,
        copied: MutableList<MigrationCopy>
    ) {
        newRoot.mkdirs()
        val children = oldRoot.listFiles() ?: return
        for (child in children) {
            // 有对应文件的 .meta 会跟着文件一起复制，这里跳过避免重复。
            if (child.isFile && child.name.endsWith(META_SUFFIX) &&
                File(oldRoot, child.name.removeSuffix(META_SUFFIX)).exists()
            ) {
                continue
            }

            val target = chooseTrashTarget(newRoot, child)
            if (child.isDirectory) {
                copyLegacyTrashDirectory(ctx, child, target, copied)
            } else {
                target.parentFile?.mkdirs()
                copyFileAtomically(ctx, child, target)
                copied.add(MigrationCopy(child, target, true))
            }

            val meta = File(oldRoot, child.name + META_SUFFIX)
            if (meta.isFile) {
                val metaTarget = File(newRoot, target.name + META_SUFFIX)
                copyTrashMeta(ctx, meta, metaTarget, oldAlbumPrefix, newAlbumPrefix)
                copied.add(MigrationCopy(meta, metaTarget, false))
            }
        }
    }

    private fun copyLegacyTrashDirectory(
        ctx: Context,
        sourceDir: File,
        targetDir: File,
        copied: MutableList<MigrationCopy>
    ) {
        targetDir.mkdirs()
        copied.add(MigrationCopy(sourceDir, targetDir, false))
        sourceDir.walkTopDown().filter { it != sourceDir }.forEach { source ->
            val target = File(targetDir, source.relativeTo(sourceDir).path)
            if (source.isDirectory) {
                target.mkdirs()
                copied.add(MigrationCopy(source, target, false))
            } else {
                target.parentFile?.mkdirs()
                copyFileAtomically(ctx, source, target)
                copied.add(MigrationCopy(source, target, true))
            }
        }
    }

    private fun chooseTrashTarget(dir: File, source: File): File {
        val direct = File(dir, source.name)
        if (!direct.exists()) return direct
        if (direct.isDirectory == source.isDirectory) {
            // 已经在迁移中途留下的同一个文件（大小一致）就原地覆盖，避免重试产生重复条目。
            if (source.isDirectory || direct.length() == source.length()) return direct
        }
        var index = 1
        while (true) {
            val candidate = File(dir, "${source.name}_${index++}")
            if (!candidate.exists()) return candidate
        }
    }

    private fun copyTrashMeta(
        ctx: Context,
        source: File,
        target: File,
        oldAlbumPrefix: String,
        newAlbumPrefix: String
    ) {
        target.parentFile?.mkdirs()
        val stored = runCatching {
            val properties = Properties()
            InputStreamReader(source.inputStream(), Charsets.UTF_8).use { reader ->
                properties.load(reader)
            }
            val originalPath = properties.getProperty(META_KEY_PATH)
            if (!originalPath.isNullOrBlank()) {
                properties.setProperty(
                    META_KEY_PATH,
                    rewritePrivatePath(originalPath, oldAlbumPrefix, newAlbumPrefix)
                )
            }
            OutputStreamWriter(target.outputStream(), Charsets.UTF_8).use { writer ->
                properties.store(writer, null)
            }
            true
        }.getOrDefault(false)
        if (!stored) {
            // .meta 不是合法 Properties 时按普通文件备份，宁可保留也不丢。
            copyFileAtomically(ctx, source, target)
        }
        runCatching { target.setLastModified(source.lastModified()) }
    }

    private fun rewritePrivatePath(path: String, oldPrefix: String, newPrefix: String): String {
        if (oldPrefix.isBlank() || oldPrefix == newPrefix) return path
        return when {
            path == oldPrefix -> newPrefix
            path.startsWith(oldPrefix + File.separator) ->
                newPrefix + path.substring(oldPrefix.length)
            else -> path
        }
    }

    private fun copyFileAtomically(ctx: Context, source: File, target: File) {
        val temp = migrateTempFile(ctx)
        runCatching { temp.delete() }
        FileInputStream(source).use { input ->
            FileOutputStream(temp).use { output ->
                input.copyTo(output)
                output.flush()
                output.fd.sync()
            }
        }
        target.parentFile?.mkdirs()
        replaceAtomically(temp, target)
        runCatching { target.setLastModified(source.lastModified()) }
    }

    // ---------------- 压回容器 ----------------

    private fun packSessionLocked(ctx: Context) {
        val root = sessionRoot(ctx)
        if (!root.exists()) return
        ensureSessionDirs(ctx)

        val zip = tempZipFile(ctx)
        val tmpContainer = containerTempFile(ctx)
        val container = containerFile(ctx)
        val backup = containerBackupFile(ctx)

        try {
            runCatching { zip.delete() }
            runCatching { tmpContainer.delete() }

            packSessionToZip(ctx, zip)
            encryptFile(zip, tmpContainer)

            val headerSize = MAGIC.size + IV_SIZE
            if (!tmpContainer.isFile || tmpContainer.length() <= headerSize) {
                throw IOException("私密相册容器写入失败")
            }

            // 旧容器还在时先留一份 .bak；替换成功且会话删除成功后才删掉。
            if (container.exists()) {
                copyFileSynced(container, backup)
            } else {
                runCatching { backup.delete() }
            }
            replaceAtomically(tmpContainer, container)

            // 从这里开始，新会话已经安全落在容器里。旧明文目录改名为待删目录，
            // .active 标记也随之移走；即使删除半途中断，下次打开也会先清掉它。
            val pending = deletingRoot(ctx)
            if (pending.exists() && !pending.deleteRecursively()) {
                throw IOException("无法清理旧的私密会话")
            }
            if (!root.renameTo(pending)) {
                throw IOException("无法结束私密会话")
            }
            runCatching { pending.deleteRecursively() }
            runCatching { backup.delete() }
        } catch (e: Exception) {
            runCatching { tmpContainer.delete() }
            runCatching { zip.delete() }
            throw e
        } finally {
            runCatching { zip.delete() }
        }
    }

    private fun packSessionToZip(ctx: Context, dest: File) {
        dest.parentFile?.mkdirs()
        runCatching { dest.delete() }
        ZipOutputStream(BufferedOutputStream(FileOutputStream(dest))).use { zos ->
            addDirectoryToZip(zos, sessionAlbumRoot(ctx), ALBUM_NAME)
            addDirectoryToZip(zos, sessionTrashRoot(ctx), TRASH_NAME)
            addDirectoryToZip(zos, sessionFilesRoot(ctx), FILES_NAME)
            addDirectoryToZip(zos, sessionNotesRoot(ctx), NOTES_NAME)
        }
    }

    private fun addDirectoryToZip(zos: ZipOutputStream, root: File, prefix: String) {
        if (!root.exists()) return
        zos.putNextEntry(ZipEntry("$prefix/"))
        zos.closeEntry()
        root.walkTopDown().filter { it != root }.forEach { source ->
            val relative = source.relativeTo(root).path.replace(File.separatorChar, '/')
            val entryName = "$prefix/$relative"
            if (source.isDirectory) {
                zos.putNextEntry(ZipEntry("$entryName/"))
                zos.closeEntry()
            } else {
                zos.putNextEntry(ZipEntry(entryName))
                FileInputStream(source).use { input -> input.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    private fun unzipIntoSession(ctx: Context, zip: File) {
        val albumRoot = sessionAlbumRoot(ctx)
        val trashRoot = sessionTrashRoot(ctx)
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                val normalized = entry.name.replace('\\', '/')
                val parts = normalized.split('/').filter { it.isNotEmpty() }
                if (parts.isEmpty() || parts.any { it == "." || it == ".." }) {
                    zin.closeEntry()
                    continue
                }
                val root = when (parts[0]) {
                    ALBUM_NAME -> albumRoot
                    TRASH_NAME -> trashRoot
                    FILES_NAME -> sessionFilesRoot(ctx)
                    NOTES_NAME -> sessionNotesRoot(ctx)
                    else -> null
                }
                if (root == null) {
                    zin.closeEntry()
                    continue
                }
                val relative = parts.drop(1).joinToString(File.separator)
                val target = if (relative.isEmpty()) root else File(root, relative)
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { out -> zin.copyTo(out) }
                }
                if (entry.time > 0) runCatching { target.setLastModified(entry.time) }
                zin.closeEntry()
            }
        }
    }

    // ---------------- 加解密 ----------------

    private fun encryptFile(source: File, target: File) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        if (iv.size != IV_SIZE) {
            throw IOException("不支持的 GCM IV 长度：${iv.size}")
        }
        runCatching { target.delete() }
        FileOutputStream(target).use { out ->
            out.write(MAGIC)
            out.write(iv)
            FileInputStream(source).use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val encrypted = cipher.update(buffer, 0, read)
                    if (encrypted != null && encrypted.isNotEmpty()) out.write(encrypted)
                }
                val tail = cipher.doFinal()
                if (tail != null && tail.isNotEmpty()) out.write(tail)
            }
            out.flush()
            out.fd.sync()
        }
    }

    private fun decryptFile(source: File, target: File) {
        FileInputStream(source).use { input ->
            val magic = ByteArray(MAGIC.size)
            readFully(input, magic)
            if (!magic.contentEquals(MAGIC)) {
                throw IOException("不是私密相册容器")
            }
            val iv = ByteArray(IV_SIZE)
            readFully(input, iv)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            runCatching { target.delete() }
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val plain = cipher.update(buffer, 0, read)
                    if (plain != null && plain.isNotEmpty()) out.write(plain)
                }
                val tail = cipher.doFinal()
                if (tail != null && tail.isNotEmpty()) out.write(tail)
                out.flush()
                out.fd.sync()
            }
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) throw IOException("私密相册容器不完整")
            offset += read
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    // ---------------- 文件工具 ----------------

    private fun copyFileSynced(source: File, target: File) {
        target.parentFile?.mkdirs()
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output)
                output.flush()
                output.fd.sync()
            }
        }
    }

    private fun replaceAtomically(source: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
