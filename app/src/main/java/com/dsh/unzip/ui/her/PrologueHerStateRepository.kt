package com.dsh.unzip.ui.her

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal sealed interface HerStateReadResult {
    data class Success(
        val state: HerState,
        val migrated: Boolean = false
    ) : HerStateReadResult

    data object NotFound : HerStateReadResult
    data class Corrupted(val cause: Throwable) : HerStateReadResult
    data class UnsupportedVersion(val version: Int) : HerStateReadResult
    data class MigrationFailed(
        val from: Int,
        val to: Int,
        val cause: Throwable
    ) : HerStateReadResult
}

/**
 * State-only persistence: strict read, atomic save, verified backups and safe restore.
 * Kept independent of Android so the failure paths can be JVM-tested with a fake cipher.
 */
internal class PrologueHerStateRepository(
    private val stateFile: File,
    private val backupDir: File,
    private val cipher: PrologueHerCipher = PrologueHerCrypto,
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create(),
    private val maxBackups: Int = 10,
    private val maxBackupBytes: Long = 64L * 1024L * 1024L
) {
    suspend fun load(): HerStateReadResult =
        withContext(Dispatchers.IO) { loadBlocking() }

    suspend fun save(state: HerState): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { saveBlocking(state) } }

    /** False means the state file did not exist; no backup was written. */
    suspend fun backup(prefix: String): Result<File?> =
        withContext(Dispatchers.IO) { backupBlocking(prefix) }

    suspend fun restore(backupFile: File): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { restoreBlocking(backupFile) } }

    internal fun loadBlocking(): HerStateReadResult {
        if (!stateFile.isFile) return HerStateReadResult.NotFound
        val bytes = runCatching { stateFile.readBytes() }.getOrElse {
            return HerStateReadResult.Corrupted(it)
        }
        val decoded = runCatching { decodeState(bytes) }.getOrElse {
            return HerStateReadResult.Corrupted(it)
        }
        if (decoded.schemaVersion > HER_SCHEMA_VERSION) {
            return HerStateReadResult.UnsupportedVersion(decoded.schemaVersion)
        }

        val state = runCatching { PrologueHerMigration.parseStateRaw(decoded.plainJson) }.getOrElse {
            return HerStateReadResult.Corrupted(it)
        }
        val needsMigration = decoded.schemaVersion < HER_SCHEMA_VERSION ||
            state.examples.isNotEmpty()
        val migrated = runCatching { PrologueHerMigration.migrate(state) }.getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_SCHEMA_VERSION,
                cause = it
            )
        }

        if (!needsMigration) {
            return HerStateReadResult.Success(migrated)
        }

        val prepared = backupBlocking("state-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val saved = runCatching { saveBlocking(migrated) }
        if (saved.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("migration write failed")
            )
        }
        return HerStateReadResult.Success(migrated, migrated = true)
    }

    internal fun saveBlocking(state: HerState) {
        val plain = gson.toJson(state).toByteArray(Charsets.UTF_8)
        val encrypted = cipher.encrypt(plain)
        PrologueHerAtomicFile.writeBlocking(stateFile, encrypted)
    }

    internal fun backupBlocking(prefix: String): Result<File?> {
        if (!stateFile.isFile) return Result.success(null)
        val bytes = runCatching { stateFile.readBytes() }.getOrElse {
            return Result.failure(it)
        }
        if (!backupDir.exists() && !backupDir.mkdirs()) {
            return Result.failure(IllegalStateException("cannot create backup dir: $backupDir"))
        }
        val safePrefix = prefix.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val target = File(
            backupDir,
            "$safePrefix-${System.currentTimeMillis()}-${UUID.randomUUID()}.enc"
        )
        return try {
            PrologueHerAtomicFile.writeBlocking(target, bytes)
            // A backup is not useful if it cannot be decrypted and parsed.
            verifyDecodable(target.readBytes())
            trimBackups()
            Result.success(target)
        } catch (error: Throwable) {
            runCatching { if (target.exists()) target.delete() }
            Result.failure(error)
        }
    }

    internal fun restoreBlocking(backupFile: File) {
        val bytes = backupFile.readBytes()
        verifyDecodable(bytes)

        val previousBytes = if (stateFile.isFile) stateFile.readBytes() else null
        val safety = if (previousBytes != null) {
            File(backupDir, "restore-safety-${System.currentTimeMillis()}-${UUID.randomUUID()}.enc").also {
                if (!backupDir.exists()) backupDir.mkdirs()
                PrologueHerAtomicFile.writeBlocking(it, previousBytes)
            }
        } else {
            null
        }

        PrologueHerAtomicFile.writeBlocking(stateFile, bytes)
        val verified = runCatching { verifyDecodable(stateFile.readBytes()) }
        if (verified.isFailure) {
            if (safety != null) {
                PrologueHerAtomicFile.writeBlocking(stateFile, safety.readBytes())
            } else {
                runCatching { stateFile.delete() }
            }
            throw IllegalStateException("restored state verification failed", verified.exceptionOrNull())
        }
        if (safety != null) {
            runCatching { safety.delete() }
        }
    }

    private fun decodeState(bytes: ByteArray): DecodedState {
        val plain = String(cipher.decrypt(bytes), Charsets.UTF_8)
        val root = runCatching { JsonParser.parseString(plain) }.getOrElse {
            throw IllegalArgumentException("state JSON is invalid", it)
        }
        if (!root.isJsonObject) {
            throw IllegalArgumentException("state JSON root is not an object")
        }
        val schema = root.asJsonObject.get("schemaVersion")
            ?.takeIf { !it.isJsonNull }
            ?.let { runCatching { it.asInt }.getOrElse { throw IllegalArgumentException("invalid schemaVersion", it) } }
            ?: 1
        return DecodedState(plain, schema)
    }

    private fun verifyDecodable(bytes: ByteArray) {
        val decoded = decodeState(bytes)
        if (decoded.schemaVersion > HER_SCHEMA_VERSION) {
            throw IllegalStateException("backup schemaVersion ${decoded.schemaVersion} is newer than $HER_SCHEMA_VERSION")
        }
        // Parse structure, but do not write/migrate during verification.
        PrologueHerMigration.parseStateRaw(decoded.plainJson)
    }

    private fun trimBackups() {
        val files = backupDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".enc") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        var kept = 0
        var keptBytes = 0L
        files.forEach { file ->
            val size = file.length()
            if (kept >= maxBackups || (kept > 0 && keptBytes + size > maxBackupBytes)) {
                runCatching { file.delete() }
            } else {
                kept++
                keptBytes += size
            }
        }
    }

    private data class DecodedState(
        val plainJson: String,
        val schemaVersion: Int
    )
}
