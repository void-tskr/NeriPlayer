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
    private const val EXPORT_VERSION = 2

    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val prettyGson = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
    private val mutex = Mutex()

    private fun root(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stateFile(context: Context) = File(root(context), STATE_NAME)
    private fun secretsFile(context: Context) = File(root(context), SECRETS_NAME)
    private fun vectorsFile(context: Context) = File(root(context), VECTORS_NAME)

    private fun writeAtomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(bytes)
        if (file.exists()) file.delete()
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    private fun backupFile(context: Context, source: File, prefix: String) {
        if (!source.isFile) return
        runCatching {
            val dir = File(root(context), BACKUP_DIR).apply { mkdirs() }
            source.copyTo(File(dir, "$prefix-${System.currentTimeMillis()}.enc"), overwrite = false)
        }
    }

    private fun readState(context: Context): HerState {
        val file = stateFile(context)
        if (!file.isFile) return HerState()
        return runCatching {
            val plain = PrologueHerCrypto.decryptText(file.readBytes())
            val root = runCatching { JsonParser.parseString(plain).asJsonObject }.getOrNull()
            val oldSchema = root?.get("schemaVersion")?.takeIf { !it.isJsonNull }?.asInt ?: 1
            val hasLegacyExamples = root?.get("examples")?.let {
                it.isJsonArray && it.asJsonArray.size() > 0
            } == true
            val state = PrologueHerMigration.parseState(plain)
            // 迁移前保底备份原文件；只在确实要升级格式时写回。
            if (oldSchema < HER_SCHEMA_VERSION || hasLegacyExamples || state.schemaVersion < HER_SCHEMA_VERSION) {
                backupFile(context, file, "state-migrate")
                runCatching {
                    writeAtomic(stateFile(context), PrologueHerCrypto.encryptText(gson.toJson(state)))
                }
            }
            state
        }.getOrDefault(HerState())
    }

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

    internal suspend fun load(context: Context): HerState = withContext(Dispatchers.IO) {
        mutex.withLock { readState(context) }
    }

    internal suspend fun loadSecrets(context: Context): HerSecrets = withContext(Dispatchers.IO) {
        mutex.withLock { readSecrets(context) }
    }

    internal suspend fun loadVectors(context: Context): HerVectorCache = withContext(Dispatchers.IO) {
        mutex.withLock { readVectors(context) }
    }

    internal suspend fun save(context: Context, state: HerState): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    writeAtomic(
                        stateFile(context),
                        PrologueHerCrypto.encryptText(gson.toJson(state))
                    )
                }.isSuccess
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

    /** 导入前留一份本机数据，避免导入错文件后无法回退。 */
    internal suspend fun backupBeforeImport(context: Context) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    backupFile(context, stateFile(context), "state")
                    backupFile(context, secretsFile(context), "secrets")
                }
            }
        }
    }

    internal suspend fun exportZip(context: Context, state: HerState, output: OutputStream): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    ZipOutputStream(output.buffered()).use { zip ->
                        val manifest = org.json.JSONObject()
                            .put("format", EXPORT_FORMAT)
                            .put("version", EXPORT_VERSION)
                            .put("schemaVersion", state.schemaVersion)
                            .put("exportedAt", System.currentTimeMillis())
                        zip.putNextEntry(ZipEntry("manifest.json"))
                        zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("her.json"))
                        zip.write(prettyGson.toJson(state).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                }.isSuccess
            }
        }

    internal suspend fun importZip(context: Context, input: InputStream): HerState? =
        withContext(Dispatchers.IO) {
            runCatching {
                var state: HerState? = null
                ZipInputStream(input.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    var entries = 0
                    while (entry != null && entries < 16) {
                        entries++
                        if (entry.name == "her.json" && !entry.isDirectory) {
                            val bytes = zip.readBytes()
                            if (bytes.size > 32 * 1024 * 1024) error("her.json too large")
                            state = PrologueHerMigration.parseState(String(bytes, Charsets.UTF_8))
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                state
            }.getOrNull()
        }
}
