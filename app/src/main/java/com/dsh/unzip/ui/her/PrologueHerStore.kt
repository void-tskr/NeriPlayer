package com.dsh.unzip.ui.her

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * “她”的本地数据。全部在 App 私有目录，AES-GCM 加密；模型 Key / QQ Secret
 * 单独放在 secrets.enc，不进入导出包。向量缓存可重建，单独放在 vectors.enc。
 */
internal object PrologueHerStore {
    private const val DIR_NAME = "her"
    private const val STATE_NAME = "state.enc"
    private const val SECRETS_NAME = "secrets.enc"
    private const val VECTORS_NAME = "vectors.enc"
    private const val BACKUP_DIR = "backup"
    private const val EXPORT_FORMAT = "prologue-her-export"
    private const val EXPORT_VERSION = HER_EXPORT_VERSION

    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val prettyGson = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
    private val mutex = Mutex()

    private fun root(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stateFile(context: Context) = File(root(context), STATE_NAME)
    private fun secretsFile(context: Context) = File(root(context), SECRETS_NAME)
    private fun vectorsFile(context: Context) = File(root(context), VECTORS_NAME)

    private fun writeAtomic(file: File, bytes: ByteArray) {
        PrologueHerAtomicFile.writeBlocking(file, bytes)
    }

    private fun stateRepository(context: Context): PrologueHerStateRepository =
        PrologueHerStateRepository(
            stateFile = stateFile(context),
            backupDir = File(root(context), BACKUP_DIR)
        )

    private fun readSecrets(context: Context): HerSecrets {
        val file = secretsFile(context)
        if (!file.isFile) return HerSecrets()
        return runCatching {
            gson.fromJson(PrologueHerCrypto.decryptText(file.readBytes()), HerSecrets::class.java)
                ?: HerSecrets()
        }.getOrDefault(HerSecrets())
    }

    private fun readVectors(context: Context): HerVectorCache {
        val file = vectorsFile(context)
        if (!file.isFile) return HerVectorCache()
        return runCatching {
            val plain = PrologueHerCrypto.decryptText(file.readBytes())
            val root = runCatching { JsonParser.parseString(plain).asJsonObject }.getOrNull()
                ?: return@runCatching HerVectorCache()
            val defaults = gson.toJsonTree(HerVectorCache()).asJsonObject
            val merged = mergeDefaults(root, defaults)
            gson.fromJson(merged, HerVectorCache::class.java) ?: HerVectorCache()
        }.getOrDefault(HerVectorCache())
    }

    private fun mergeDefaults(actual: com.google.gson.JsonObject, defaults: com.google.gson.JsonObject): com.google.gson.JsonObject {
        val result = com.google.gson.JsonObject()
        for ((key, defaultElement) in defaults.entrySet()) {
            val value = actual.get(key)
            if (value == null || value.isJsonNull) {
                result.add(key, defaultElement)
            } else if (value.isJsonObject && defaultElement.isJsonObject) {
                result.add(key, mergeDefaults(value.asJsonObject, defaultElement.asJsonObject))
            } else {
                result.add(key, value)
            }
        }
        for ((key, value) in actual.entrySet()) {
            if (!defaults.has(key)) result.add(key, value)
        }
        return result
    }

    internal suspend fun loadState(context: Context): HerStateReadResult =
        withContext(Dispatchers.IO) {
            mutex.withLock { stateRepository(context).loadBlocking() }
        }

    internal suspend fun loadSecrets(context: Context): HerSecrets = withContext(Dispatchers.IO) {
        mutex.withLock { readSecrets(context) }
    }

    internal suspend fun loadVectors(context: Context): HerVectorCache = withContext(Dispatchers.IO) {
        mutex.withLock { readVectors(context) }
    }

    internal suspend fun saveState(context: Context, state: HerState): Result<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { stateRepository(context).saveBlocking(state) }
            }
        }

    internal suspend fun saveSecrets(context: Context, secrets: HerSecrets): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    writeAtomic(
                        secretsFile(context),
                        PrologueHerCrypto.encryptText(gson.toJson(secrets))
                    )
                }.isSuccess
            }
        }

    internal suspend fun saveVectors(context: Context, cache: HerVectorCache): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    writeAtomic(
                        vectorsFile(context),
                        PrologueHerCrypto.encryptText(gson.toJson(cache))
                    )
                }.isSuccess
            }
        }

    internal suspend fun clearVectors(context: Context) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { vectorsFile(context).delete() }
            }
        }
    }

    /** 读取 Stage 3A/3B 侧车迁移审计，仅供本地业主查看。 */
    internal fun migrationAuditStore(context: Context): PrologueHerMigrationAuditStore =
        PrologueHerMigrationAuditStore(
            journalFile = File(root(context), "migration.enc"),
            cipher = PrologueHerCrypto
        )

    /** 在 Coordinator 事务内、替换前创建并校验状态备份。 */
    internal suspend fun backupState(context: Context, prefix: String): Result<File?> =
        withContext(Dispatchers.IO) {
            mutex.withLock { stateRepository(context).backupBlocking(prefix) }
        }

    internal suspend fun exportZip(context: Context?, state: HerState, output: OutputStream): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    ZipOutputStream(output.buffered()).use { zip ->
                        val manifest = com.google.gson.JsonObject().apply {
                            addProperty("format", HER_EXPORT_FORMAT)
                            addProperty("version", EXPORT_VERSION)
                            addProperty("schemaVersion", state.schemaVersion)
                            addProperty("exportedAt", System.currentTimeMillis())
                        }
                        zip.putNextEntry(ZipEntry("manifest.json"))
                        zip.write(prettyGson.toJson(manifest).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("her.json"))
                        zip.write(prettyGson.toJson(PrologueHerExportMapper.toExport(state)).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                }.isSuccess
            }
        }

    internal suspend fun importZip(
        context: Context?,
        input: InputStream,
        targetState: HerState? = null
    ): HerState? =
        withContext(Dispatchers.IO) {
            runCatching {
                var state: HerState? = null
                val maxTotalBytes = 32L * 1024L * 1024L
                var totalRead = 0L
                ZipInputStream(input.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    var entries = 0
                    while (entry != null && entries < 16) {
                        entries++
                        if (entry.name == "her.json" && !entry.isDirectory) {
                            val out = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8 * 1024)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                totalRead += read
                                if (totalRead > maxTotalBytes) error("import archive exceeds stream limit")
                                out.write(buffer, 0, read)
                            }
                            val text = String(out.toByteArray(), Charsets.UTF_8)
                            val root = com.google.gson.JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
                            if (root?.get("format")?.takeIf { it.isJsonPrimitive }?.asString == HER_EXPORT_FORMAT) {
                                val file = gson.fromJson(text, HerExportFile::class.java)
                                    ?: error("export DTO did not map")
                                state = PrologueHerExportMapper.fromExport(file, targetState)
                            } else {
                                state = normalizeImportedState(PrologueHerMigration.parseState(text))
                            }
                        } else {
                            // Bound skipped entries too; never trust entry sizes from the archive.
                            val buffer = ByteArray(8 * 1024)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                totalRead += read
                                if (totalRead > maxTotalBytes) error("import archive exceeds stream limit")
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                state
            }.getOrNull()
        }

    internal suspend fun purgeBackups(context: Context?): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (context == null) return@withContext Result.success(Unit)
            mutex.withLock {
                runCatching {
                    val dir = File(root(context), BACKUP_DIR)
                    if (dir.isDirectory) {
                        dir.listFiles()?.forEach { runCatching { it.delete() } }
                    }
                }
            }
        }
}
