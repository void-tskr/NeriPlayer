package moe.ouom.neriplayer.receipt.core.internal.host

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Durable append-only Host journal: each record is length-prefixed, flushed and
 * fsynced before the caller performs the in-memory Host state transition.
 */
internal data class HerHostJournalSnapshot(
    val observationCount: Int,
    val recoveryCount: Int,
    val truncatedTail: Boolean
)

internal class HerFileHostJournal(private val file: File) : HerHostJournal {
    private val lock = Mutex()

    private suspend fun append(type: Int, writer: (DataOutputStream) -> Unit): Result<Unit> =
        lock.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    file.parentFile?.let { parent ->
                        if (!parent.exists() && !parent.mkdirs()) error("journal directory unavailable")
                    }
                    val body = ByteArrayOutputStream()
                    val data = DataOutputStream(body)
                    data.writeByte(type)
                    writer(data)
                    data.flush()
                    val bytes = body.toByteArray()
                    FileOutputStream(file, true).use { out ->
                        val framed = DataOutputStream(out)
                        framed.writeInt(bytes.size)
                        framed.write(bytes)
                        framed.flush()
                        out.fd.sync()
                    }
                    Unit
                }
            }
        }

    private fun DataOutputStream.writeStringValue(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    /** Reads and structurally validates append-framed records; a crash-truncated tail is reported. */
    suspend fun readSnapshot(): Result<HerHostJournalSnapshot> = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                if (!file.exists()) return@runCatching HerHostJournalSnapshot(0, 0, false)
                val bytes = file.readBytes()
                val data = DataInputStream(ByteArrayInputStream(bytes))
                var observations = 0
                var recoveries = 0
                var truncated = false
                while (data.available() > 0) {
                    if (data.available() < 4) {
                        truncated = true
                        break
                    }
                    val length = data.readInt()
                    if (length <= 0 || length > 1_048_576) error("invalid journal frame length")
                    if (length > data.available()) {
                        truncated = true
                        break
                    }
                    val frame = ByteArray(length)
                    data.readFully(frame)
                    val record = DataInputStream(ByteArrayInputStream(frame))
                    when (val type = record.readUnsignedByte()) {
                        1 -> { // observation
                            skipString(record); skipString(record); skipString(record)
                            record.readLong(); skipString(record); record.readLong()
                            observations++
                        }
                        2 -> { // recovery
                            skipString(record); skipString(record); skipString(record)
                            skipString(record); record.readLong()
                            recoveries++
                        }
                        else -> error("unknown journal frame type $type")
                    }
                    if (record.available() != 0) error("journal frame trailing bytes")
                }
                HerHostJournalSnapshot(observations, recoveries, truncated)
            }
        }
    }

    private fun skipString(record: DataInputStream) {
        val length = record.readInt()
        if (length < 0 || length > 65_536) error("invalid journal string length")
        if (length > record.available()) throw EOFException("truncated journal string")
        record.skipBytes(length)
    }

    override suspend fun appendObservation(record: HerObservationJournalRecord): Result<Unit> =
        append(1) { data ->
            data.writeStringValue(record.ticketIdHash)
            data.writeStringValue(record.dispatchAttemptId)
            data.writeStringValue(record.observationDigest)
            data.writeLong(record.observedAt)
            data.writeStringValue(record.outcome.name)
            data.writeLong(record.recordedAt)
        }

    override suspend fun appendRecovery(record: HerRecoveryLedgerRecord): Result<Unit> =
        append(2) { data ->
            data.writeStringValue(record.ticketIdHash)
            data.writeStringValue(record.dispatchAttemptId)
            data.writeStringValue(record.reason)
            data.writeStringValue(record.observationDigest.orEmpty())
            data.writeLong(record.recordedAt)
        }
}
