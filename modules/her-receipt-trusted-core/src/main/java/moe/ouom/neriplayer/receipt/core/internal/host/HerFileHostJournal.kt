package moe.ouom.neriplayer.receipt.core.internal.host

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOutcome

/**
 * Durable append-only Host journal: each record is length-prefixed, flushed and
 * fsynced before the caller performs the in-memory Host state transition.
 */
internal data class HerHostJournalSnapshot(
    val observationCount: Int,
    val recoveryCount: Int,
    val truncatedTail: Boolean,
    val lifecycleCount: Int = 0
)

internal class HerFileHostJournal(private val file: File) : HerHostJournal {
    private val lock = Mutex()

    private data class ParsedJournal(
        val snapshot: HerHostJournalSnapshot,
        val replay: HerHostJournalReplay,
        val validBytes: Int
    )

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

    private fun readString(record: DataInputStream): String {
        val length = record.readInt()
        if (length < 0 || length > 65_536) error("invalid journal string length")
        if (length > record.available()) throw EOFException("truncated journal string")
        val bytes = ByteArray(length)
        record.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun parseJournal(bytes: ByteArray): ParsedJournal {
        val data = DataInputStream(ByteArrayInputStream(bytes))
        val observations = mutableListOf<HerObservationJournalRecord>()
        val recoveries = mutableListOf<HerRecoveryLedgerRecord>()
        val lifecycles = mutableListOf<HerHostLifecycleRecord>()
        var truncated = false
        var validBytes = 0
        var frameSequence = 0L
        while (data.available() > 0) {
            val remaining = data.available()
            if (remaining < 4) {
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
                1 -> {
                    val ticketHash = readString(record)
                    val attempt = readString(record)
                    val digest = readString(record)
                    val observedAt = record.readLong()
                    val outcomeName = readString(record)
                    val recordedAt = record.readLong()
                    val outcome = HerEvidenceOutcome.values().firstOrNull { it.name == outcomeName }
                        ?: error("invalid observation outcome")
                    observations += HerObservationJournalRecord(
                        ticketHash, attempt, digest, observedAt, outcome, recordedAt, ++frameSequence
                    )
                }
                2 -> {
                    val ticketHash = readString(record)
                    val attempt = readString(record)
                    val reason = readString(record)
                    val digest = readString(record).takeIf { it.isNotEmpty() }
                    val recordedAt = record.readLong()
                    recoveries += HerRecoveryLedgerRecord(ticketHash, attempt, reason, digest, recordedAt, ++frameSequence)
                }
                3 -> {
                    val event = readString(record)
                    val ticketHash = readString(record)
                    val attempt = readString(record)
                    val bindingFingerprint = readString(record)
                    val reason = readString(record)
                    val recordedAt = record.readLong()
                    val actionIntentId = readString(record)
                    val outboxId = readString(record)
                    val targetId = readString(record)
                    val scopeId = readString(record)
                    val dispatchRevision = record.readLong()
                    lifecycles += HerHostLifecycleRecord(
                        event, ticketHash, attempt, bindingFingerprint, reason, recordedAt,
                        actionIntentId, outboxId, targetId, scopeId, dispatchRevision, ++frameSequence
                    )
                }
                else -> error("unknown journal frame type $type")
            }
            if (record.available() != 0) error("journal frame trailing bytes")
            validBytes += 4 + length
        }
        return ParsedJournal(
            snapshot = HerHostJournalSnapshot(
                observations.size, recoveries.size, truncated, lifecycles.size
            ),
            replay = HerHostJournalReplay(observations.toList(), recoveries.toList(), lifecycles.toList()),
            validBytes = validBytes
        )
    }

    /** Reads and structurally validates append-framed records; a crash-truncated tail is reported. */
    suspend fun readSnapshot(): Result<HerHostJournalSnapshot> = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                if (!file.exists()) return@runCatching HerHostJournalSnapshot(0, 0, false)
                parseJournal(file.readBytes()).snapshot
            }
        }
    }

    /** Reads complete replay records; a truncated/corrupt journal is rejected rather than guessed. */
    override suspend fun readReplay(): Result<HerHostJournalReplay> = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                if (!file.exists()) return@runCatching HerHostJournalReplay()
                val parsed = parseJournal(file.readBytes())
                require(!parsed.snapshot.truncatedTail) { "journal truncated; recover tail before replay" }
                parsed.replay
            }
        }
    }

    /**
     * Startup repair: truncate an incomplete crash tail back to the last durable frame,
     * fsync the shortened file, and verify it reads cleanly.
     */
    suspend fun recoverTail(): Result<HerHostJournalSnapshot> = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                if (!file.exists()) return@runCatching HerHostJournalSnapshot(0, 0, false)
                val bytes = file.readBytes()
                val parsed = parseJournal(bytes)
                if (parsed.snapshot.truncatedTail) {
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.setLength(parsed.validBytes.toLong()); raf.fd.sync()
                    }
                }
                val verified = parseJournal(file.readBytes())
                require(!verified.snapshot.truncatedTail) { "journal tail still truncated after repair" }
                verified.snapshot
            }
        }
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

    override suspend fun appendLifecycle(record: HerHostLifecycleRecord): Result<Unit> =
        append(3) { data ->
            data.writeStringValue(record.event)
            data.writeStringValue(record.ticketIdHash)
            data.writeStringValue(record.dispatchAttemptId)
            data.writeStringValue(record.bindingFingerprint)
            data.writeStringValue(record.reason)
            data.writeLong(record.recordedAt)
            data.writeStringValue(record.actionIntentId)
            data.writeStringValue(record.outboxId)
            data.writeStringValue(record.targetId)
            data.writeStringValue(record.scopeId)
            data.writeLong(record.dispatchRevision)
        }
}
