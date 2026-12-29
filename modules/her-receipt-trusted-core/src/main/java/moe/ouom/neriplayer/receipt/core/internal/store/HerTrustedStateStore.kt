package moe.ouom.neriplayer.receipt.core.internal.store

import java.security.MessageDigest
import java.util.Base64

internal enum class HerCommitState { COMMITTED, NOT_COMMITTED, INDETERMINATE }

internal data class HerCommitAck(
    val state: HerCommitState,
    val txId: String,
    val revision: Long = 0L,
    val stateHash: String = "",
    val reason: String = ""
)

internal enum class HerRestoreStage(val journalName: String) {
    INTENT("RESTORE_INTENT"),
    DISPOSITION("RESTORE_DISPOSITION"),
    EPOCH_MARKER("RESTORE_EPOCH_MARKER"),
    STATE_COMMIT("RESTORE_STATE_COMMIT"),
    COMPLETION("RESTORE_COMPLETION")
}

internal data class HerRestoreReconcile(
    val restoreId: String,
    val lastDurableStage: HerRestoreStage?,
    val stateCommitted: Boolean,
    val requiresRecovery: Boolean,
    val reason: String = ""
)

internal interface HerStateFileSystem {
    suspend fun readState(): ByteArray?
    suspend fun writeTemp(txId: String, bytes: ByteArray): Boolean
    suspend fun fsyncTemp(txId: String): Boolean
    suspend fun appendJournal(line: String): Boolean
    suspend fun fsyncJournal(): Boolean
    suspend fun renameTemp(txId: String): Boolean
    suspend fun fsyncDirectory(): Boolean
    suspend fun deleteTemp(txId: String)
    suspend fun readJournal(): String
}

/**
 * Durable StateStore protocol:
 * temp write -> fsync temp -> journal intent -> fsync journal -> rename -> fsync dir -> readback.
 * No optimistic ack: only proof from the State bytes/journal yields COMMITTED/NOT_COMMITTED.
 * Anything else is INDETERMINATE and must be retained as RECOVERY_REQUIRED.
 */
internal class HerTrustedStateStore(private val fs: HerStateFileSystem) {
    suspend fun commit(txId: String, baseRevision: Long, nextStateBytes: ByteArray): HerCommitAck {
        if (txId.isBlank()) return HerCommitAck(HerCommitState.NOT_COMMITTED, txId, reason = "invalid_tx")
        val baseBytes = fs.readState()
        val baseHash = baseBytes?.let(::sha256Hex) ?: "EMPTY"
        val nextHash = sha256Hex(nextStateBytes)
        // Already committed with identical bytes: idempotent duplicate response.
        if (baseHash == nextHash && journalHasCommitted(txId, nextHash)) {
            return HerCommitAck(HerCommitState.COMMITTED, txId, baseRevision + 1L, nextHash, "duplicate_committed")
        }
        if (!fs.writeTemp(txId, nextStateBytes.copyOf())) {
            return settledAfterAbort(txId, baseRevision, baseHash, nextHash, "temp_write_failed")
        }
        if (!fs.fsyncTemp(txId)) {
            fs.deleteTemp(txId)
            return settledAfterAbort(txId, baseRevision, baseHash, nextHash, "temp_fsync_failed")
        }
        val intent = journalLine(
            kind = "COMMIT_INTENT", txId = txId, fields = mapOf(
                "baseHash" to baseHash, "nextHash" to nextHash, "revision" to (baseRevision + 1L).toString()
            )
        )
        if (!fs.appendJournal(intent) || !fs.fsyncJournal()) {
            fs.deleteTemp(txId)
            // State was not renamed (rename not attempted); prove old State still equals base.
            val still = fs.readState()?.let(::sha256Hex) ?: "EMPTY"
            if (still == baseHash) {
                return HerCommitAck(HerCommitState.NOT_COMMITTED, txId, baseRevision, baseHash, "journal_failed_before_rename")
            }
            return HerCommitAck(HerCommitState.INDETERMINATE, txId, baseRevision, still, "journal_failed_state_unexpected")
        }
        val renamed = fs.renameTemp(txId)
        if (!renamed) {
            val still = fs.readState()?.let(::sha256Hex) ?: "EMPTY"
            if (still == nextHash) {
                return committedOrIndeterminate(txId, baseRevision + 1L, nextHash)
            }
            if (still == baseHash) {
                fs.appendJournal(journalLine("COMMIT_ABORTED", txId, mapOf("reason" to "rename_failed")))
                fs.fsyncJournal()
                return HerCommitAck(HerCommitState.NOT_COMMITTED, txId, baseRevision, baseHash, "rename_failed")
            }
            return HerCommitAck(HerCommitState.INDETERMINATE, txId, baseRevision, still, "rename_failed_state_ambiguous")
        }
        if (!fs.fsyncDirectory()) {
            // Rename visible but directory durability is unknown: readback may prove new concrete bytes.
            return committedOrIndeterminate(txId, baseRevision + 1L, nextHash)
        }
        return committedOrIndeterminate(txId, baseRevision + 1L, nextHash)
    }

    suspend fun recover(now: Long = System.currentTimeMillis()): HerCommitAck {
        val state = fs.readState()?.let(::sha256Hex) ?: "EMPTY"
        val journal = fs.readJournal()
        val intents = parse(journal).filter { it.kind == "COMMIT_INTENT" }
        val last = intents.lastOrNull()
            ?: return HerCommitAck(HerCommitState.NOT_COMMITTED, "", 0L, state, "no_pending_commit")
        val txId = last.txId ?: ""
        val baseHash = last.fields["baseHash"] ?: ""
        val nextHash = last.fields["nextHash"] ?: ""
        val revision = last.fields["revision"]?.toLongOrNull() ?: 0L
        if (state == nextHash) {
            // State proof is authoritative; append a durable complete marker best-effort.
            fs.appendJournal(journalLine("COMMIT_COMPLETE", txId, mapOf("stateHash" to state)))
            fs.fsyncJournal()
            return HerCommitAck(HerCommitState.COMMITTED, txId, revision, state, "journal_state_reconciled")
        }
        if (state == baseHash || state == "EMPTY" && baseHash == "EMPTY") {
            // State still old and no rename effect: NotCommitted, but never infers unsent for transport callers.
            return HerCommitAck(HerCommitState.NOT_COMMITTED, txId, maxOf(0L, revision - 1L), baseHash, "state_is_base")
        }
        return HerCommitAck(HerCommitState.INDETERMINATE, txId, 0L, state, "state_journal_mismatch")
    }

    /** Reads the current durable State bytes without mutating them (used by core authority recovery). */
    suspend fun readStateBytes(): ByteArray? = fs.readState()

    /** Appends one Restore stage marker with fsync; durable stage must precede next side effect. */
    suspend fun appendRestoreStage(restoreId: String, stage: HerRestoreStage, fields: Map<String, String> = emptyMap()): Boolean {
        if (restoreId.isBlank()) return false
        val ok = fs.appendJournal(journalLine(stage.journalName, restoreId, fields)) && fs.fsyncJournal()
        return ok
    }

    /**
     * Restarts from intent/disposition/epoch/commit/completion journal and State bytes.
     * Epoch marker without durable State commit is fail-closed RECOVERY_REQUIRED, never reopens old credentials.
     */
    suspend fun reconcileRestore(restoreId: String, expectedStateHash: String? = null): HerRestoreReconcile {
        val events = parse(fs.readJournal()).filter { it.txId == restoreId }
        val stages = events.mapNotNull { ev -> HerRestoreStage.values().firstOrNull { it.journalName == ev.kind } }
        val lastStage = stages.maxByOrNull { it.ordinal }
        val stateHash = fs.readState()?.let(::sha256Hex) ?: "EMPTY"
        val commitEvent = events.lastOrNull { it.kind == HerRestoreStage.STATE_COMMIT.journalName }
        val committed = commitEvent != null && (
            (expectedStateHash != null && stateHash == expectedStateHash) ||
                stateHash == commitEvent.fields["nextHash"]
            )
        if (commitEvent != null && !committed) {
            return HerRestoreReconcile(restoreId, lastStage, false, true, "state_commit_indeterminate")
        }
        if (lastStage == HerRestoreStage.EPOCH_MARKER && !committed) {
            return HerRestoreReconcile(restoreId, lastStage, false, true, "epoch_without_state_commit")
        }
        if (lastStage == HerRestoreStage.COMPLETION && !committed) {
            return HerRestoreReconcile(restoreId, lastStage, false, true, "completion_without_state_commit")
        }
        // Epoch marker durable without completion marker is still a completed sanitized State commit; restart may complete marker.
        return HerRestoreReconcile(restoreId, lastStage, committed, requiresRecovery = false)
    }

    private suspend fun settledAfterAbort(
        txId: String, baseRevision: Long, baseHash: String, nextHash: String, reason: String
    ): HerCommitAck {
        val state = fs.readState()?.let(::sha256Hex) ?: "EMPTY"
        return if (state == nextHash && journalHasCommitted(txId, nextHash)) {
            HerCommitAck(HerCommitState.COMMITTED, txId, baseRevision + 1L, nextHash, "readback_committed")
        } else if (state == baseHash) {
            HerCommitAck(HerCommitState.NOT_COMMITTED, txId, baseRevision, baseHash, reason)
        } else {
            HerCommitAck(HerCommitState.INDETERMINATE, txId, baseRevision, state, "$reason:state_ambiguous")
        }
    }

    private suspend fun committedOrIndeterminate(txId: String, revision: Long, nextHash: String): HerCommitAck {
        val state = fs.readState()?.let(::sha256Hex) ?: "EMPTY"
        if (state == nextHash) {
            fs.appendJournal(journalLine("COMMIT_COMPLETE", txId, mapOf("stateHash" to state)))
            fs.fsyncJournal()
            return HerCommitAck(HerCommitState.COMMITTED, txId, revision, state, "readback_hash_match")
        }
        return HerCommitAck(HerCommitState.INDETERMINATE, txId, revision, state, "readback_mismatch")
    }

    private suspend fun journalHasCommitted(txId: String, nextHash: String): Boolean =
        parse(fs.readJournal()).any {
            it.kind == "COMMIT_COMPLETE" && it.txId == txId && it.fields["stateHash"] == nextHash
        }

    private fun journalLine(kind: String, txId: String, fields: Map<String, String>): String {
        val payload = fields.entries.joinToString(",") { (k, v) ->
            "$k=${Base64.getUrlEncoder().withoutPadding().encodeToString(v.toByteArray(Charsets.UTF_8))}"
        }
        return "$kind|$txId|$payload\n"
    }

    private data class JournalEvent(val kind: String, val txId: String, val fields: Map<String, String>)

    private fun parse(text: String): List<JournalEvent> = text.lineSequence().mapNotNull { line ->
        val parts = line.split('|', limit = 3)
        if (parts.size < 2 || parts[0].isBlank()) return@mapNotNull null
        val fields = if (parts.size == 3 && parts[2].isNotBlank()) {
            parts[2].split(',').mapNotNull { kv ->
                val pair = kv.split('=', limit = 2)
                if (pair.size != 2) return@mapNotNull null
                pair[0] to String(Base64.getUrlDecoder().decode(pair[1]), Charsets.UTF_8)
            }.toMap()
        } else emptyMap()
        JournalEvent(parts[0], parts[1], fields)
    }.toList()

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
