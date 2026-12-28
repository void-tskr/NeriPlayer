package moe.ouom.neriplayer.receipt.core.internal.host

import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOutcome

class HerFileHostJournalTest {
    @Test
    fun `journal appends flushed records and survives instance recreation`() = runTest {
        val file = File.createTempFile("her-host-journal", ".bin")
        try {
            file.delete()
            val journal = HerFileHostJournal(file)
            val observation = HerObservationJournalRecord(
                ticketIdHash = "ticket-hash", dispatchAttemptId = "attempt:test",
                observationDigest = "observation-digest", observedAt = 1_000L,
                outcome = HerEvidenceOutcome.SENT, recordedAt = 1_001L
            )
            assertTrue(journal.appendObservation(observation).isSuccess)
            val firstLength = file.length()
            assertTrue(firstLength > 0L)
            val restarted = HerFileHostJournal(file)
            val snapshot = restarted.readSnapshot().getOrThrow()
            assertTrue(snapshot.observationCount == 1 && snapshot.recoveryCount == 0 && !snapshot.truncatedTail)
            assertTrue(restarted.appendRecovery(
                HerRecoveryLedgerRecord(
                    ticketIdHash = "ticket-hash", dispatchAttemptId = "attempt:test",
                    reason = "recovery", observationDigest = "observation-digest",
                    recordedAt = 1_002L
                )
            ).isSuccess)
            assertTrue(file.length() > firstLength)
            assertEquals(1, restarted.readSnapshot().getOrThrow().recoveryCount)
            assertTrue(restarted.appendLifecycle(
                HerHostLifecycleRecord("ISSUED", "ticket-hash", "attempt:test", "fp", "", 1_004L)
            ).isSuccess)
            assertEquals(1, restarted.readReplay().getOrThrow().lifecycles.size)
            // Crash during an append leaves an incomplete trailing frame; it must be detectable.
            val full = file.readBytes()
            file.writeBytes(full.copyOf(full.size - 3))
            val truncated = restarted.readSnapshot().getOrThrow()
            assertTrue(truncated.truncatedTail)
            assertEquals(1, truncated.observationCount)
            assertEquals(0, truncated.recoveryCount)
            val repaired = restarted.recoverTail().getOrThrow()
            assertTrue(!repaired.truncatedTail)
            assertEquals(1, repaired.observationCount)
            assertTrue(file.length() == firstLength)
            assertTrue(restarted.appendRecovery(
                HerRecoveryLedgerRecord(
                    ticketIdHash = "ticket-hash", dispatchAttemptId = "attempt:test",
                    reason = "after-repair", observationDigest = null, recordedAt = 1_003L
                )
            ).isSuccess)
            assertEquals(1, restarted.readSnapshot().getOrThrow().recoveryCount)
        } finally {
            file.delete()
        }
    }
}
