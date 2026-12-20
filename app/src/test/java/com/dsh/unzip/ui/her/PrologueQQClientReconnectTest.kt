package com.dsh.unzip.ui.her

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueQQClientReconnectTest {
    @Test
    fun `forceReconnect then old onClosed does not schedule a second reconnect`() = runTest {
        val h = harness(this)
        h.client.start()
        runCurrent()
        val first = h.sockets.single()

        h.client.handlePayload(first, """{"op":7,"d":null}""", "token")
        assertTrue(first.closed)
        h.listeners.single().onClosed(first, 4000, "reconnect")
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(2, h.sockets.size)
        h.client.stop()
    }

    @Test
    fun `forceReconnect then old onFailure does not schedule a second reconnect`() = runTest {
        val h = harness(this)
        h.client.start()
        runCurrent()
        val first = h.sockets.single()

        h.client.handlePayload(first, """{"op":7,"d":null}""", "token")
        h.listeners.single().onFailure(first, IOException("closed"), null)
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(2, h.sockets.size)
        h.client.stop()
    }

    @Test
    fun `duplicate old callbacks do not amplify the next backoff`() = runTest {
        val h = harness(this)
        h.client.start()
        runCurrent()
        val first = h.sockets.single()

        h.client.handlePayload(first, """{"op":7,"d":null}""", "token")
        h.listeners.single().onClosed(first, 4000, "reconnect")
        h.listeners.single().onFailure(first, IOException("closed"), null)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, h.sockets.size)

        // The next real close must use attempt=1 (10s), not an amplified attempt.
        h.listeners[1].onClosed(h.sockets[1], 1000, "closed")
        advanceTimeBy(9_999L)
        runCurrent()
        assertEquals(2, h.sockets.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, h.sockets.size)
        h.client.stop()
    }

    @Test
    fun `old generation callbacks cannot affect the new connection`() = runTest {
        val h = harness(this)
        h.client.start()
        runCurrent()
        val first = h.sockets.single()

        h.client.handlePayload(first, """{"op":7,"d":null}""", "token")
        h.listeners.single().onClosed(first, 4000, "reconnect")
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, h.sockets.size)

        h.listeners[0].onClosed(first, 1000, "late")
        h.listeners[0].onFailure(first, IOException("late"), null)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, h.sockets.size)

        // The new generation's own real close still recovers.
        h.listeners[1].onClosed(h.sockets[1], 1000, "closed")
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(3, h.sockets.size)
        h.client.stop()
    }

    @Test
    fun `real close and failure callbacks on one socket schedule only once`() = runTest {
        val h = harness(this)
        h.client.start()
        runCurrent()
        val first = h.sockets.single()

        h.listeners.single().onClosed(first, 1000, "closed")
        h.listeners.single().onFailure(first, IOException("closed"), null)
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(2, h.sockets.size)
        h.client.stop()
    }

    @Test
    fun `real onFailure without forceReconnect still triggers recovery`() = runTest {
        val h = harness(this)
        h.client.start()
        runCurrent()
        val first = h.sockets.single()

        h.listeners.single().onFailure(first, IOException("network down"), null)
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(2, h.sockets.size)
        h.client.stop()
    }

    private fun harness(scope: kotlinx.coroutines.test.TestScope): Harness = Harness(scope)

    private class Harness(scope: kotlinx.coroutines.test.TestScope) {
        val sockets = ArrayList<FakeWebSocket>()
        val listeners = ArrayList<WebSocketListener>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            frameDispatcher = Dispatchers.Unconfined,
            tokenProvider = { "token" },
            gatewayProvider = { "wss://fake" },
            socketFactory = { _, listener ->
                val socket = FakeWebSocket()
                sockets += socket
                listeners += listener
                socket
            },
            onMessage = { true }
        )
    }

    private class FakeWebSocket : WebSocket {
        var closed = false
        override fun request(): Request = Request.Builder().url("wss://example.invalid").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean = true
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }

        override fun cancel() = Unit
    }
}
