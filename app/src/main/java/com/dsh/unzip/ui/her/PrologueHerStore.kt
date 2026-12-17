package com.dsh.unzip.ui.her

import android.content.Context
import com.google.gson.GsonBuilder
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
 * 单独放在 secrets.enc，不进入导出包。
 */
internal object PrologueHerStore {
    private const val DIR_NAME = "her"
    private const val STATE_NAME = "state.enc"
    private const val SECRETS_NAME = "secrets.enc"
    private const val BACKUP_DIR = "backup"
    private const val EXPORT_FORMAT = "prologue-her-export"
    private const val EXPORT_VERSION = 1

    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val prettyGson = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
    private val mutex = Mutex()

    private fun root(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stateFile(context: Context) = File(root(context), STATE_NAME)
    private fun secretsFile(context: Context) = File(root(context), SECRETS_NAME)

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

    private fun readState(context: Context): HerState {
        val file = stateFile(context)
        if (!file.isFile) return HerState()
        return runCatching {
            val state = gson.fromJson(PrologueHerCrypto.decryptText(file.readBytes()), HerState::class.java)
                ?: HerState()
            // 1.2.0 的数据没有主动提醒间隔字段；Gson 缺字段会落成 0，这里补回默认值。
            if (state.settings.activeIntervalMinutes <= 0) {
                state.copy(
                    settings = state.settings.copy(activeIntervalMinutes = 360)
                )
            } else {
                state
            }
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

    internal suspend fun load(context: Context): HerState = withContext(Dispatchers.IO) {
        mutex.withLock { readState(context) }
    }

    internal suspend fun loadSecrets(context: Context): HerSecrets = withContext(Dispatchers.IO) {
        mutex.withLock { readSecrets(context) }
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

    /** 导入前留一份本机数据，避免导入错文件后无法回退。 */
    internal suspend fun backupBeforeImport(context: Context) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val root = root(context)
                    val dir = File(root, BACKUP_DIR).apply { mkdirs() }
                    val state = stateFile(context)
                    if (state.isFile) {
                        state.copyTo(File(dir, "state-${System.currentTimeMillis()}.enc"), overwrite = true)
                    }
                    val secrets = secretsFile(context)
                    if (secrets.isFile) {
                        secrets.copyTo(File(dir, "secrets-${System.currentTimeMillis()}.enc"), overwrite = true)
                    }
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
                            state = gson.fromJson(
                                String(bytes, Charsets.UTF_8),
                                HerState::class.java
                            )?.let { imported ->
                                if (imported.settings.activeIntervalMinutes <= 0) {
                                    imported.copy(
                                        settings = imported.settings.copy(activeIntervalMinutes = 360)
                                    )
                                } else imported
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                state
            }.getOrNull()
        }
}
