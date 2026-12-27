package moe.ouom.neriplayer.receipt.core.internal.host

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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
