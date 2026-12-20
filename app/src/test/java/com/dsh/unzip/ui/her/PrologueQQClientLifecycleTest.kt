package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueQQClientLifecycleTest {
    @Test
    fun `stale socket callbacks are ignored after reconnect generation changes`() = runTest {
        val sockets = ArrayList<FakeWebSocket>()
        val listeners = ArrayList<WebSocketListener>()
        val received = ArrayList<String>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = this,
            frameDispatcher = Dispatchers.Unconfined,
            tokenProvider = { "token" },
            gatewayProvider = { "wss://fake" },
            socketFactory = { _, listener ->
                val socket = FakeWebSocket()
                sockets += socket
                listeners += listener
                socket
            },
            onMessage = { received += it.eventId; true }
        )
        client.start()
        runCurrent()
        assertEquals(1, listeners.size)

        listeners[0].onClosed(sockets[0], 1000, "closed")
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, listeners.size)

        listeners[0].onMessage(sockets[0], dispatch("stale-event", 1))
        listeners[0].onFailure(sockets[0], kotlinx.coroutines.CancellationException("stale"), null)
        runCurrent()

        assertTrue(received.isEmpty())
        client.stop()
    }

    @Test
    fun `stop invalidates old callbacks and cancels pending reconnect`() = runTest {
        val sockets = ArrayList<FakeWebSocket>()
        val listeners = ArrayList<WebSocketListener>()
        val received = ArrayList<String>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = this,
            frameDispatcher = Dispatchers.Unconfined,
            tokenProvider = { "token" },
            gatewayProvider = { "wss://fake" },
            socketFactory = { _, listener ->
                val socket = FakeWebSocket()
                sockets += socket
                listeners += listener
                socket
            },
            onMessage = { received += it.eventId; true }
        )
        client.start()
        runCurrent()
        val oldListener = listeners.single()
        client.stop()

        oldListener.onMessage(sockets.single(), dispatch("after-stop", 1))
        advanceTimeBy(10_000)
        runCurrent()

        assertTrue(received.isEmpty())
        assertEquals(1, listeners.size)
        assertEquals(0L, client.currentHeartbeatPendingForTest())
    }

    @Test
    fun `stop during gateway acquisition never creates a socket`() = runTest {
        val sockets = ArrayList<FakeWebSocket>()
        val listeners = ArrayList<WebSocketListener>()
        val gatewayGate = CompletableDeferred<Unit>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = this,
            frameDispatcher = Dispatchers.Unconfined,
            tokenProvider = { "token" },
            gatewayProvider = {
                gatewayGate.await()
                "wss://fake"
            },
            socketFactory = { _, listener ->
                val socket = FakeWebSocket()
                sockets += socket
                listeners += listener
                socket
            },
            onMessage = { true }
        )
        client.start()
        runCurrent()
        assertTrue(sockets.isEmpty())

        client.stop()
        gatewayGate.complete(Unit)
        runCurrent()

        assertTrue(sockets.isEmpty())
        assertTrue(listeners.isEmpty())
    }

    @Test
    fun `websocket callback returns while message persistence is suspended`() = runBlocking {
        val sockets = ArrayList<FakeWebSocket>()
        val listeners = ArrayList<WebSocketListener>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = this,
            frameDispatcher = Dispatchers.Default,
            tokenProvider = { "token" },
            gatewayProvider = { "wss://fake" },
            socketFactory = { _, listener ->
                val socket = FakeWebSocket()
                sockets += socket
                listeners += listener
                socket
            },
            onMessage = {
                started.complete(Unit)
                release.await()
                finished.complete(Unit)
                true
            }
        )
        client.start()
        withTimeout(5_000) {
            while (listeners.isEmpty()) kotlinx.coroutines.delay(10)
        }
        assertFalse(finished.isCompleted)

        listeners[0].onMessage(sockets[0], dispatch("slow-event", 1))
        withTimeout(5_000) { started.await() }
        assertFalse(finished.isCompleted)
        release.complete(Unit)
        withTimeout(5_000) { finished.await() }

        client.stop()
    }

    private fun dispatch(eventId: String, seq: Long): String =
        """{"op":0,"s":$seq,"id":"$eventId","t":"C2C_MESSAGE_CREATE","d":{"id":"$eventId","content":"hello","author":{"user_openid":"open-1"}}}"""

    private class FakeWebSocket : WebSocket {
        val sent = ArrayList<String>()
        override fun request(): Request = Request.Builder().url("wss://example.invalid").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sent += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() = Unit
    }
}
