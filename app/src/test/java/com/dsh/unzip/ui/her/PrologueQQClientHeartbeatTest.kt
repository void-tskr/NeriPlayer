package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.Dispatchers
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueQQClientHeartbeatTest {
    @Test
    fun `continuous missing ack crosses the timeout and never resets its timestamp`() = runTest {
        val statuses = ArrayList<String>()
        val socket = FakeWebSocket()
        val client = startedClient(this, { testScheduler.currentTime }, statuses)
        runCurrent()

        client.handlePayload(socket, hello(10_000), "token")
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, socket.op1Count())
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, socket.op1Count())
        assertTrue(statuses.none { it.contains("ACK 超时") })
        advanceTimeBy(10_000)
        runCurrent()

        assertTrue(statuses.any { it.contains("ACK 超时") })
        assertEquals(1, socket.op1Count())
        client.stop()
    }

    @Test
    fun `ack timeout closes the socket and triggers a reconnect generation`() = runTest {
        val sockets = ArrayList<FakeWebSocket>()
        val statuses = ArrayList<String>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = this,
            frameDispatcher = Dispatchers.Unconfined,
            nowMs = { testScheduler.currentTime },
            tokenProvider = { "token" },
            gatewayProvider = { "wss://fake" },
            socketFactory = { _, _ -> FakeWebSocket().also { sockets += it } },
            onMessage = { true },
            onStatus = { statuses += it }
        )
        client.start()
        runCurrent()
        assertEquals(1, sockets.size)
        val first = sockets.single()

        client.handlePayload(first, hello(10_000), "token")
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(statuses.any { it.contains("ACK 超时") })
        assertTrue(first.closed)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, sockets.size)
        client.stop()
    }

    @Test
    fun `ack clears waiting state and permits the next heartbeat`() = runTest {
        val statuses = ArrayList<String>()
        val socket = FakeWebSocket()
        val client = startedClient(this, { testScheduler.currentTime }, statuses)
        runCurrent()

        client.handlePayload(socket, hello(10_000), "token")
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, socket.op1Count())
        assertEquals(10_000L, client.currentHeartbeatPendingForTest())
        client.handlePayload(socket, """{"op":11}""", "token")
        assertEquals(0L, client.currentHeartbeatPendingForTest())

        advanceTimeBy(10_000)
        runCurrent()

        assertEquals(2, socket.op1Count())
        assertTrue(statuses.none { it.contains("ACK 超时") })
        client.stop()
    }

    @Test
    fun `delayed ack before timeout prevents reconnect`() = runTest {
        val statuses = ArrayList<String>()
        val socket = FakeWebSocket()
        val client = startedClient(this, { testScheduler.currentTime }, statuses)
        runCurrent()

        client.handlePayload(socket, hello(10_000), "token")
        advanceTimeBy(10_000)
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        client.handlePayload(socket, """{"op":11}""", "token")
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(2, socket.op1Count())
        assertTrue(statuses.none { it.contains("ACK 超时") })
        client.stop()
    }

    private fun startedClient(
        scope: kotlinx.coroutines.CoroutineScope,
        now: () -> Long,
        statuses: MutableList<String>
    ): PrologueQQClient = PrologueQQClient(
        appId = "app",
        appSecret = "secret",
        scope = scope,
        frameDispatcher = Dispatchers.Unconfined,
        nowMs = now,
        tokenProvider = { "token" },
        gatewayProvider = { "wss://fake" },
        socketFactory = { _, _ -> FakeWebSocket() },
        onMessage = { true },
        onStatus = { statuses += it }
    ).also { client ->
        client.start()
    }

    private fun hello(interval: Long): String =
        """{"op":10,"d":{"heartbeat_interval":$interval}}"""

    private class FakeWebSocket : WebSocket {
        val sent = ArrayList<String>()
        var closed: Boolean = false
        override fun request(): Request = Request.Builder().url("wss://example.invalid").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sent += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() = Unit

        fun op1Count(): Int = sent.count { JSONObject(it).optInt("op") == 1 }
    }
}
