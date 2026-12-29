package moe.ouom.neriplayer.receipt.core.internal.store

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.runBlocking

/**
 * Internal bridge used by the app repository through its fixed reflection entry.
 * It owns no state of its own; every commit/recovery is delegated to HerTrustedStateStore.
 */
internal object HerStateStoreBridge {
    @JvmStatic
    fun commitState(
        statePath: String,
        journalPath: String,
        txId: String,
        baseRevision: Long,
        nextBytes: ByteArray
    ): String = runBlocking {
        val ack = HerTrustedStateStore(PathStateFileSystem(File(statePath), File(journalPath)))
            .commit(txId, baseRevision, nextBytes)
        encode(ack)
    }

    @JvmStatic
    fun recoverState(statePath: String, journalPath: String): String = runBlocking {
        val ack = HerTrustedStateStore(PathStateFileSystem(File(statePath), File(journalPath))).recover()
        encode(ack)
    }

    private fun encode(ack: HerCommitAck): String =
        listOf(ack.state.name, ack.txId, ack.revision.toString(), ack.stateHash, ack.reason)
            .joinToString("|") { it.replace("|", "/").replace("\n", " ") }
}

internal class PathStateFileSystem(
    private val stateFile: File,
    private val journalFile: File
) : HerStateFileSystem {
    private fun tempFile(txId: String): File {
        val safe = txId.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        return File(stateFile.absoluteFile.parentFile, "${stateFile.name}.tmp.$safe")
    }

    override suspend fun readState(): ByteArray? = if (stateFile.isFile) stateFile.readBytes() else null

    override suspend fun writeTemp(txId: String, bytes: ByteArray): Boolean = runCatching {
        stateFile.absoluteFile.parentFile?.mkdirs()
        val target = tempFile(txId)
        FileOutputStream(target, false).use {
            it.write(bytes); it.flush(); it.fd.sync()
        }
        true
    }.getOrDefault(false)

    override suspend fun fsyncTemp(txId: String): Boolean = runCatching {
        val target = tempFile(txId)
        if (!target.isFile) return@runCatching false
        FileOutputStream(target, true).use { it.fd.sync() }
        true
    }.getOrDefault(false)

    override suspend fun appendJournal(line: String): Boolean = runCatching {
        stateFile.absoluteFile.parentFile?.mkdirs()
        FileOutputStream(journalFile, true).use {
            it.write(line.toByteArray(Charsets.UTF_8)); it.flush(); it.fd.sync()
        }
        true
    }.getOrDefault(false)

    override suspend fun fsyncJournal(): Boolean = runCatching {
        if (!journalFile.isFile) return@runCatching false
        FileOutputStream(journalFile, true).use { it.fd.sync() }
        true
    }.getOrDefault(false)

    override suspend fun renameTemp(txId: String): Boolean {
        val source = tempFile(txId)
        if (!source.isFile) return false
        return try {
            Files.move(
                source.toPath(), stateFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
            )
            true
        } catch (_: Throwable) {
            runCatching {
                Files.move(source.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            }.getOrDefault(false)
        }
    }

    override suspend fun fsyncDirectory(): Boolean = runCatching {
        val parent = stateFile.absoluteFile.parentFile ?: return@runCatching false
        FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
        true
    }.getOrDefault(false)

    override suspend fun deleteTemp(txId: String) {
        runCatching { tempFile(txId).delete() }
    }

    override suspend fun readJournal(): String =
        if (journalFile.isFile) journalFile.readText(Charsets.UTF_8) else ""
}
