package moe.ouom.neriplayer.receipt.trust

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerQqTokenSource
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceV2Codec
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOutcome
import moe.ouom.neriplayer.receipt.core.internal.host.HerFileHostJournal
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostLifecycleRecord
import moe.ouom.neriplayer.receipt.core.internal.host.HerObservationJournalRecord
import java.io.File
import java.security.MessageDigest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

private interface HerDispatchTicket {
    val issuer: Any?
    val dispatchAttemptId: String get() = ""
    @Test fun `epoch fence compares persistent journal sequence when timestamps are out of order`() = runTest {
        val file = File.createTempFile("her-runtime-epoch-seq", ".bin")
        file.delete()
        val journal = HerFileHostJournal(file)
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "old-ticket", "attempt:old", "old-fp", "", 5_000L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "old-ticket", "attempt:old", "old-fp", "", 5_001L)
        ).getOrThrow()
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val runtime = TrustedReceiptRuntime(port = Port(localBinding()), notificationSink = { true })
            assertTrue(runtime.recordEpochFence(2L))
            val reopened = HerFileHostJournal(file)
            val replay = reopened.readReplay().getOrThrow()
            val fence = replay.lifecycles.last { it.event == "EPOCH_FENCE" }
            assertTrue(fence.sequence > 0L)
            assertTrue(replay.lifecycles.filter { it.event != "EPOCH_FENCE" }.all { it.sequence < fence.sequence })
            val second = TrustedReceiptRuntime(port = Port(localBinding()), notificationSink = { true })
            assertTrue(second.hostRecoveryRequirements().isEmpty())
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

}

@RunWith(RobolectricTestRunner::class)
class TrustedReceiptRuntimeTest {
    private open class Port(
        private val binding: HerDispatchBinding,
        private val redeemCount: Int = 1
    ) : HerTicketRedeemPort {
        val redemptions = AtomicInteger()
        var completed: HerReceiptEvidence? = null
        var outcome: HerReceiptOutcome? = null
        var external: String? = null
        var error: String? = null
        var retryAfter: Long? = null
        var completeCalls = 0
        override suspend fun redeemDispatch(ticket: Any): HerDispatchBinding? {
            if (redemptions.get() >= redeemCount) return null
            redemptions.incrementAndGet()
            return binding
        }
        override suspend fun completeDispatch(
            ticket: Any, outcome: HerReceiptOutcome,
            evidence: HerReceiptEvidence?, externalMessageId: String?, error: String?,
            retryAfterMs: Long?
        ): Boolean {
            completeCalls++
            this.outcome = outcome; completed = evidence
            this.external = externalMessageId; this.error = error; this.retryAfter = retryAfterMs
            return true
        }
    }

    private fun qqBinding(baseUrl: String, token: HerQqTokenSource? = HerQqTokenSource { "token" }) =
        HerDispatchBinding(
            actionIntentId = "act-qq", outboxId = "out-qq", localMessageId = "msg-qq",
            targetId = "target-qq", scopeId = "scope", dispatchRevision = 1L,
            content = "hello", targetKind = "private", appId = "app", appSecret = "secret",
            apiBaseUrl = baseUrl, tokenSource = token
        )

    private fun localBinding(context: Context? = null) = HerDispatchBinding(
        actionIntentId = "act-local", localMessageId = "msg-local", targetId = "local-host",
        scopeId = "scope", dispatchRevision = 1L, content = "hello", targetKind = "local",
        notificationTitle = "Prologue", notificationText = "hello local", hostContext = context
    )

    private val ticket = object : HerDispatchTicket { override val issuer: Any? = null }

    private fun newServer(): MockWebServer = MockWebServer().also { it.start() }

    @Test fun `qq 2xx with real id produces SENT evidence bound to that id`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"real-msg-1"}""").build())
            val port = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            val runtime = TrustedReceiptRuntime(port = port)
            assertTrue(runtime.dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.SENT, port.outcome)
            val ev = port.completed
            assertNotNull(ev); assertEquals("real-msg-1", ev!!.externalMessageId); assertEquals("real-msg-1", ev.evidenceRef)
            assertTrue(runtime.verify(ev, System.currentTimeMillis()))
            assertEquals("real-msg-1", port.external)
            assertEquals(1, port.completeCalls)
        } finally { server.close() }
    }

    @Test fun `host lifecycle supplies real lease and tx hashes to production evidence`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"host-id-1"}""").build())
            val port = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            val runtime = TrustedReceiptRuntime(port = port)
            assertTrue(runtime.dispatchQq(ticket))
            val ev = port.completed
            assertNotNull(ev)
            assertTrue(ev!!.receiptHandle!!.startsWith("v2."))
            val signed = HerEvidenceV2Codec.decodeSigned(ev.receiptHandle!!)
            assertNotNull(signed)
            val attempt = signed!!.dispatchAttemptId
            fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
            fun synthetic(prefix: String): String = hex(
                MessageDigest.getInstance("SHA-256").digest("$prefix:$attempt".toByteArray())
            )
            assertTrue(hex(signed.ticketIdHash) != synthetic("ticket"))
            assertTrue(hex(signed.ticketLeaseIdHash) != synthetic("lease"))
            assertTrue(hex(signed.settlementTxIdHash) != synthetic("tx"))
            assertTrue(runtime.verify(ev, System.currentTimeMillis()))
        } finally { server.close() }
    }

    @Test fun `ticket attempt identity is bound into evidence sessionRef`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"attempt-bound-1"}""").build())
            val port = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            val runtime = TrustedReceiptRuntime(port = port)
            val attemptTicket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "A".repeat(43)
            }
            assertTrue(runtime.dispatchQq(attemptTicket))
            val ev = port.completed
            assertNotNull(ev)
            assertEquals(attemptTicket.dispatchAttemptId, ev!!.sessionRef)
            assertTrue(runtime.verify(ev, System.currentTimeMillis()))
        } finally { server.close() }
    }

    @Test fun `evidence outside five minute ttl or future skew is rejected`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"ttl-bound"}""").build())
            val port = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            val runtime = TrustedReceiptRuntime(port = port)
            assertTrue(runtime.dispatchQq(ticket))
            val ev = port.completed ?: return@runTest
            assertTrue(runtime.verify(ev, ev.observedAt))
            assertFalse(runtime.verify(ev, ev.observedAt + 5L * 60_000L + 1L))
            assertFalse(runtime.verify(ev, ev.observedAt - 30_001L))
        } finally { server.close() }
    }

    @Test fun `qq 2xx without id or invalid body is UNKNOWN and never SENT`() = runTest {
        val server = newServer()
        try {
            for (body in listOf("""{"reply":"no id"}""", "not json", """{"id":" "}""")) {
                server.enqueue(MockResponse.Builder().code(200).body(body).build())
                val port = Port(qqBinding(server.url("/").toString().trimEnd('/')))
                val runtime = TrustedReceiptRuntime(port = port)
                assertTrue(runtime.dispatchQq(ticket))
                assertEquals(HerReceiptOutcome.UNKNOWN, port.outcome)
                assertNull(port.completed); assertNull(port.external)
                assertEquals(1, port.completeCalls)
            }
        } finally { server.close() }
    }

    @Test fun `qq 401 refreshes token once and retries with real id`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(401).body("""{"code":401}""").build())
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"after-refresh"}""").build())
            val tokens = AtomicInteger()
            val source = HerQqTokenSource { force ->
                tokens.incrementAndGet()
                if (force) "new-token" else "old-token"
            }
            val port = Port(qqBinding(server.url("/").toString().trimEnd('/'), source))
            val runtime = TrustedReceiptRuntime(port = port)
            assertTrue(runtime.dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.SENT, port.outcome)
            assertEquals("after-refresh", port.external)
            assertEquals(2, tokens.get())
            assertEquals(2, server.requestCount)
        } finally { server.close() }
    }

    @Test fun `qq 401 refresh failure is RETRYABLE and 401 after refresh is FAILED`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(MockResponse.Builder().code(404).build())
            val failedRefresh = Port(qqBinding(server.url("/").toString().trimEnd('/'), HerQqTokenSource { null }))
            assertTrue(TrustedReceiptRuntime(port = failedRefresh).dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.RETRYABLE, failedRefresh.outcome)
            assertNull(failedRefresh.completed)

            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(MockResponse.Builder().code(401).build())
            val afterRefresh = Port(qqBinding(server.url("/").toString().trimEnd('/'), HerQqTokenSource { "token" }))
            assertTrue(TrustedReceiptRuntime(port = afterRefresh).dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.FAILED, afterRefresh.outcome)
            assertNull(afterRefresh.completed)
        } finally { server.close() }
    }

    @Test fun `qq 429 and 5xx are RETRYABLE with retryAfter and no evidence`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "3").body("slow down").build())
            val p429 = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            assertTrue(TrustedReceiptRuntime(port = p429).dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.RETRYABLE, p429.outcome)
            assertEquals(3000L, p429.retryAfter); assertNull(p429.completed)

            server.enqueue(MockResponse.Builder().code(503).body("unavailable").build())
            val p503 = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            assertTrue(TrustedReceiptRuntime(port = p503).dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.RETRYABLE, p503.outcome)
            assertNull(p503.completed)
        } finally { server.close() }
    }

    @Test fun `qq timeout network error and cancellation never complete with SENT`() = runBlocking {
        val server = newServer()
        val cancelServer = newServer()
        val releaseCancel = CountDownLatch(1)
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    Thread.sleep(500)
                    return MockResponse.Builder().code(200).body("""{"id":"late"}""").build()
                }
            }
            val timeoutPort = Port(qqBinding(server.url("/").toString().trimEnd('/')))
            val shortClient = OkHttpClient.Builder().connectTimeout(100, TimeUnit.MILLISECONDS)
                .readTimeout(100, TimeUnit.MILLISECONDS).build()
            assertTrue(TrustedReceiptRuntime(http = shortClient, port = timeoutPort).dispatchQq(ticket))
            assertEquals(HerReceiptOutcome.UNKNOWN, timeoutPort.outcome)
            assertNull(timeoutPort.completed)

            cancelServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    releaseCancel.await(5, TimeUnit.SECONDS)
                    return MockResponse.Builder().code(200).body("""{"id":"cancelled"}""").build()
                }
            }
            val cancelledPort = Port(qqBinding(cancelServer.url("/").toString().trimEnd('/')))
            val longClient = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
            val runtime = TrustedReceiptRuntime(http = longClient, port = cancelledPort)
            val job = launch(Dispatchers.Default) { runtime.dispatchQq(ticket) }
            delay(100)
            job.cancelAndJoin()
            // Cancellation after redeem is not "not sent": persist one conservative UNKNOWN.
            assertEquals(1, cancelledPort.completeCalls)
            assertEquals(HerReceiptOutcome.UNKNOWN, cancelledPort.outcome)
            assertNull(cancelledPort.completed)
        } finally {
            releaseCancel.countDown()
            server.close()
            cancelServer.close()
        }

        val offlinePort = Port(qqBinding("http://127.0.0.1:1").copy())
        val quick = OkHttpClient.Builder().connectTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS).build()
        assertTrue(TrustedReceiptRuntime(http = quick, port = offlinePort).dispatchQq(ticket))
        assertEquals(HerReceiptOutcome.UNKNOWN, offlinePort.outcome)
        assertNull(offlinePort.completed)
    }

    @Test fun `runtime replay blocks unresolved binding from durable host journal`() = runTest {
        val file = File.createTempFile("her-runtime-replay", ".bin")
        file.delete()
        val binding = localBinding()
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(
            ("${binding.apiBaseUrl}|${binding.targetKind}|${binding.targetId}|${binding.messageSeq}|" +
                "${binding.replyToMsgId.orEmpty()}|${binding.content}").toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it) }
        val journal = HerFileHostJournal(file)
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "ticket-old", "attempt:old", fingerprint, "", 1_000L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "ticket-old", "attempt:old", fingerprint, "", 1_001L)
        ).getOrThrow()
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val port = Port(binding)
            val runtime = TrustedReceiptRuntime(port = port, notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "D".repeat(43)
            }
            runtime.dispatchLocal(ticket)
            assertEquals(HerReceiptOutcome.UNKNOWN, port.outcome)
            assertEquals(0, journal.readSnapshot().getOrThrow().observationCount)
            assertEquals(2, journal.readSnapshot().getOrThrow().lifecycleCount)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

    @Test fun `runtime replay blocks observed but unsettled attempt and allows settled attempt`() = runTest {
        val file = File.createTempFile("her-runtime-observed", ".bin")
        file.delete()
        val binding = localBinding()
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(
            ("${binding.apiBaseUrl}|${binding.targetKind}|${binding.targetId}|${binding.messageSeq}|" +
                "${binding.replyToMsgId.orEmpty()}|${binding.content}").toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it) }
        val journal = HerFileHostJournal(file)
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "ticket-obs", "attempt:obs", fingerprint, "", 1_000L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "ticket-obs", "attempt:obs", fingerprint, "", 1_001L)
        ).getOrThrow()
        journal.appendObservation(
            HerObservationJournalRecord(
                ticketIdHash = "ticket-obs", dispatchAttemptId = "attempt:obs",
                observationDigest = "obs-digest", observedAt = 1_002L,
                outcome = HerEvidenceOutcome.ACCEPTED, recordedAt = 1_003L
            )
        ).getOrThrow()
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val blockedPort = Port(binding)
            val blocked = TrustedReceiptRuntime(port = blockedPort, notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "H".repeat(43)
            }
            blocked.dispatchLocal(ticket)
            assertEquals(HerReceiptOutcome.UNKNOWN, blockedPort.outcome)
            assertEquals(1, journal.readSnapshot().getOrThrow().observationCount)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
        val file2 = File.createTempFile("her-runtime-settled", ".bin")
        file2.delete()
        val journal2 = HerFileHostJournal(file2)
        journal2.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "ticket-done", "attempt:done", fingerprint, "", 1_000L)
        ).getOrThrow()
        journal2.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "ticket-done", "attempt:done", fingerprint, "", 1_001L)
        ).getOrThrow()
        journal2.appendLifecycle(
            HerHostLifecycleRecord("SETTLED", "ticket-done", "attempt:done", fingerprint, "ok", 1_002L)
        ).getOrThrow()
        System.setProperty(key, file2.absolutePath)
        try {
            val okPort = Port(binding)
            val okRuntime = TrustedReceiptRuntime(port = okPort, notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "I".repeat(43)
            }
            assertTrue(okRuntime.dispatchLocal(ticket))
            assertEquals(HerReceiptOutcome.ACCEPTED, okPort.outcome)
            assertEquals(1, journal2.readSnapshot().getOrThrow().observationCount)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file2.delete()
        }
    }

    @Test fun `runtime replay allows new dispatch after only issued pending ticket`() = runTest {
        val file = File.createTempFile("her-runtime-pending", ".bin")
        file.delete()
        val binding = localBinding()
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(
            ("${binding.apiBaseUrl}|${binding.targetKind}|${binding.targetId}|${binding.messageSeq}|" +
                "${binding.replyToMsgId.orEmpty()}|${binding.content}").toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it) }
        val journal = HerFileHostJournal(file)
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "ticket-pending", "attempt:pending", fingerprint, "", 1_000L)
        ).getOrThrow()
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val port = Port(binding)
            val runtime = TrustedReceiptRuntime(port = port, notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "G".repeat(43)
            }
            assertTrue(runtime.dispatchLocal(ticket))
            assertEquals(HerReceiptOutcome.ACCEPTED, port.outcome)
            assertEquals(1, journal.readSnapshot().getOrThrow().observationCount)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

    @Test fun `runtime epoch fence invalidates prior unresolved journal records`() = runTest {
        val file = File.createTempFile("her-runtime-epoch", ".bin")
        file.delete()
        val journal = HerFileHostJournal(file)
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "old-ticket", "attempt:old", "old-fp", "", 1_000L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "old-ticket", "attempt:old", "old-fp", "", 1_001L)
        ).getOrThrow()
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val first = TrustedReceiptRuntime(port = Port(localBinding()), notificationSink = { true })
            assertTrue(first.recordEpochFence(2L))
            assertTrue(
                "epoch fence must retain old lifecycle audit records",
                journal.readSnapshot().getOrThrow().lifecycleCount >= 3
            )
            val port = Port(localBinding())
            val second = TrustedReceiptRuntime(port = port, notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "F".repeat(43)
            }
            assertTrue(second.dispatchLocal(ticket))
            assertEquals(HerReceiptOutcome.ACCEPTED, port.outcome)
            assertEquals(1, journal.readSnapshot().getOrThrow().observationCount)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

    @Test fun `runtime replay fails closed on corrupt host journal`() = runTest {
        val file = File.createTempFile("her-runtime-corrupt", ".bin")
        file.writeBytes(byteArrayOf(0, 0, 0, 2, 9, 1))
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val port = Port(localBinding())
            val runtime = TrustedReceiptRuntime(port = port, notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "E".repeat(43)
            }
            runtime.dispatchLocal(ticket)
            assertEquals(HerReceiptOutcome.UNKNOWN, port.outcome)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

    @Test fun `local host evidence ref binds ticket attempt identity`() = runTest {
        val port = Port(localBinding())
        val runtime = TrustedReceiptRuntime(port = port, notificationSink = { true })
        val attemptTicket = object : HerDispatchTicket {
            override val issuer: Any? = null
            override val dispatchAttemptId: String = "attempt:" + "B".repeat(43)
        }
        assertTrue(runtime.dispatchLocal(attemptTicket))
        val ev = port.completed
        assertNotNull(ev)
        assertEquals("local-host-submitted:${attemptTicket.dispatchAttemptId}", ev!!.evidenceRef)
        assertTrue(runtime.verify(ev, System.currentTimeMillis()))
    }

    @Test fun `runtime startup repairs truncated host journal before first dispatch`() = runTest {
        val file = File.createTempFile("her-runtime-journal", ".bin")
        file.delete()
        val journal = HerFileHostJournal(file)
        journal.appendObservation(
            HerObservationJournalRecord(
                ticketIdHash = "old-ticket", dispatchAttemptId = "attempt:old",
                observationDigest = "old-digest", observedAt = 1_000L,
                outcome = HerEvidenceOutcome.SENT, recordedAt = 1_001L
            )
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "old-ticket", "attempt:old", "old-fingerprint", "", 1_002L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "old-ticket", "attempt:old", "old-fingerprint", "", 1_003L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("SETTLED", "old-ticket", "attempt:old", "old-fingerprint", "ok", 1_004L)
        ).getOrThrow()
        val full = file.readBytes()
        file.writeBytes(full.copyOf(full.size - 3))
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val runtime = TrustedReceiptRuntime(port = Port(localBinding()), notificationSink = { true })
            val ticket = object : HerDispatchTicket {
                override val issuer: Any? = null
                override val dispatchAttemptId: String = "attempt:" + "C".repeat(43)
            }
            assertTrue(runtime.dispatchLocal(ticket))
            val snapshot = journal.readSnapshot().getOrThrow()
            assertFalse(snapshot.truncatedTail)
            assertEquals(2, snapshot.observationCount)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

    @Test fun `local host success records submission evidence without claiming delivered or read`() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val before = shadowOf(manager).allNotifications.size
        val port = Port(localBinding(app))
        val runtime = TrustedReceiptRuntime(port = port)
        assertTrue(runtime.dispatchLocal(ticket))
        assertEquals(HerReceiptOutcome.ACCEPTED, port.outcome)
        val ev = port.completed
        assertNotNull(ev)
        assertEquals("local_notification_host", ev!!.trustedSource)
        assertEquals("local_host_adapter", ev.receiptAdapterId)
        assertNull(ev.externalMessageId)
        assertTrue(ev.evidenceRef.startsWith("local-host-submitted:"))
        assertTrue(runtime.verify(ev, System.currentTimeMillis()))
        assertEquals(before + 1, shadowOf(manager).allNotifications.size)
    }

    @Test fun `local host rejection exception and duplicate are not accepted`() = runTest {
        val reject = Port(localBinding())
        assertFalse(TrustedReceiptRuntime(port = reject, notificationSink = { false }).dispatchLocal(ticket))
        assertEquals(HerReceiptOutcome.REJECTED, reject.outcome)
        assertNull(reject.completed)

        val permission = Port(localBinding())
        assertFalse(TrustedReceiptRuntime(port = permission, notificationSink = {
            throw SecurityException("permission denied")
        }).dispatchLocal(ticket))
        assertEquals(HerReceiptOutcome.REJECTED, permission.outcome)
        assertNull(permission.completed)

        val failure = Port(localBinding())
        assertFalse(TrustedReceiptRuntime(port = failure, notificationSink = {
            throw IllegalStateException("host failure")
        }).dispatchLocal(ticket))
        assertEquals(HerReceiptOutcome.UNKNOWN, failure.outcome)
        assertNull(failure.completed)

        val once = Port(localBinding())
        val runtime = TrustedReceiptRuntime(port = once, notificationSink = { true })
        assertTrue(runtime.dispatchLocal(ticket))
        assertFalse(runtime.dispatchLocal(ticket))
        assertEquals(1, once.completeCalls)
        assertEquals(1, once.redemptions.get())
    }

    @Test fun `local host missing context is UNKNOWN and forged evidence is rejected`() = runTest {
        val missing = Port(localBinding(null))
        assertFalse(TrustedReceiptRuntime(port = missing).dispatchLocal(ticket))
        assertEquals(HerReceiptOutcome.UNKNOWN, missing.outcome)
        assertNull(missing.completed)
        val runtime = TrustedReceiptRuntime(port = Port(localBinding()))
        val forged = HerReceiptEvidence(
            trustedSource = "local_notification_host", evidenceRef = "x", observedAt = System.currentTimeMillis(),
            relatedActionIntentId = "act-local", relatedLocalMessageId = "msg-local",
            relatedTargetId = "local-host", receiptAdapterId = "local_host_adapter",
            receiptHandle = "forged"
        )
        assertFalse(runtime.verify(forged, System.currentTimeMillis()))
    }

    @Test fun `separate runtimes use isolated keys and reject each other evidence`() = runTest {
        val server = newServer()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"key-a"}""").build())
            val binding = qqBinding(server.url("/").toString().trimEnd('/'))
            val portA = Port(binding)
            val runtimeA = TrustedReceiptRuntime(port = portA)
            assertTrue(runtimeA.dispatchQq(ticket))
            val evidenceA = portA.completed!!
            assertTrue(runtimeA.verify(evidenceA, System.currentTimeMillis()))
            val runtimeB = TrustedReceiptRuntime(port = Port(binding))
            assertFalse(runtimeB.verify(evidenceA, System.currentTimeMillis()))
            assertFalse(runtimeA.verify(evidenceA.copy(relatedTargetId = "other"), System.currentTimeMillis()))
            assertFalse(runtimeA.verify(evidenceA.copy(receiptHandle = "forged"), System.currentTimeMillis()))
        } finally { server.close() }
    }

    @Test fun `local host cancellation propagates without completion`() = runBlocking {
        val port = object : Port(localBinding()) {
            override suspend fun redeemDispatch(ticket: Any): HerDispatchBinding? {
                delay(1_000); return localBinding()
            }
        }
        val job = launch(Dispatchers.Default) {
            TrustedReceiptRuntime(port = port, notificationSink = { true }).dispatchLocal(ticket)
        }
        delay(50); job.cancelAndJoin()
        assertEquals(0, port.completeCalls)
    }
    @Test fun `epoch fence compares persistent journal sequence when timestamps are out of order`() = runTest {
        val file = File.createTempFile("her-runtime-epoch-seq", ".bin")
        file.delete()
        val journal = HerFileHostJournal(file)
        journal.appendLifecycle(
            HerHostLifecycleRecord("ISSUED", "old-ticket", "attempt:old", "old-fp", "", 5_000L)
        ).getOrThrow()
        journal.appendLifecycle(
            HerHostLifecycleRecord("REDEEMED", "old-ticket", "attempt:old", "old-fp", "", 5_001L)
        ).getOrThrow()
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            val runtime = TrustedReceiptRuntime(port = Port(localBinding()), notificationSink = { true })
            assertTrue(runtime.recordEpochFence(2L))
            val reopened = HerFileHostJournal(file)
            val replay = reopened.readReplay().getOrThrow()
            val fence = replay.lifecycles.last { it.event == "EPOCH_FENCE" }
            assertTrue(fence.sequence > 0L)
            assertTrue(replay.lifecycles.filter { it.event != "EPOCH_FENCE" }.all { it.sequence < fence.sequence })
            val second = TrustedReceiptRuntime(port = Port(localBinding()), notificationSink = { true })
            assertTrue(second.hostRecoveryRequirements().isEmpty())
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            file.delete()
        }
    }

}
