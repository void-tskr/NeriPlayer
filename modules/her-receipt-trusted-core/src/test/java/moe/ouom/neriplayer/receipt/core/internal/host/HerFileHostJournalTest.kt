package moe.ouom.neriplayer.receipt.core.internal.host

import java.io.File
import kotlinx.coroutines.test.runTest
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
            assertTrue(HerFileHostJournal(file).appendRecovery(
                HerRecoveryLedgerRecord(
                    ticketIdHash = "ticket-hash", dispatchAttemptId = "attempt:test",
                    reason = "recovery", observationDigest = "observation-digest",
                    recordedAt = 1_002L
                )
            ).isSuccess)
            assertTrue(file.length() > firstLength)
        } finally {
            file.delete()
        }
    }
}
