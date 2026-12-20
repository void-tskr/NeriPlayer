package com.dsh.unzip.ui.her

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueQQClientGatewayTest {
    @Test
    fun `ready persists session and dispatch advances seq only after admission`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ArrayList<HerQqGatewaySession?>()
        val seqCallbacks = ArrayList<Long>()
        val messages = ArrayList<QqIncomingMessage>()
        var admit = true
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            onMessage = { message ->
                messages += message
                admit
            },
            onGatewaySession = { value -> session += value; true },
            onGatewaySeq = { seq -> seqCallbacks += seq; true }
        )
        val socket = FakeWebSocket()

        client.handlePayload(socket, hello(10_000), "token")
        assertTrue(socket.sent.any { JSONObject(it).optInt("op") == 2 })
        client.handlePayload(
            socket,
            """{"op":0,"s":5,"t":"READY","d":{"session_id":"sess-1","resume_gateway_url":"wss://resume"}}""",
            "token"
        )
        assertEquals("sess-1", session.single()?.sessionId)
        assertEquals(5L, client.currentLastSeqForTest())

        client.handlePayload(socket, dispatch("event-1", "msg-1", 6), "token")
        assertEquals(6L, client.currentLastSeqForTest())
        assertEquals("event-1", messages.single().eventId)
        assertEquals(6L, messages.single().seq)
        assertTrue(seqCallbacks.isEmpty())

        admit = false
        client.handlePayload(socket, dispatch("event-2", "msg-2", 7), "token")
        assertEquals(6L, client.currentLastSeqForTest())
        assertEquals(2, messages.size)
        client.stop()
        scope.cancel()
    }

    @Test
    fun `persistence callback exception does not advance seq`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            initialSession = HerQqGatewaySession("sess", "wss://resume", 4L),
            onMessage = { error("state save failed") },
            onGatewaySession = { true },
            onGatewaySeq = { true }
        )
        val socket = FakeWebSocket()
        client.handlePayload(socket, hello(10_000), "token")

        client.handlePayload(socket, dispatch("event", "msg", 5), "token")

        assertEquals(4L, client.currentLastSeqForTest())
        client.stop()
        scope.cancel()
    }

    @Test
    fun `initial session uses resume and op9 clears persisted session`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val sessionUpdates = ArrayList<HerQqGatewaySession?>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            initialSession = HerQqGatewaySession("sess-old", "wss://resume", 4L),
            onMessage = { true },
            onGatewaySession = { value -> sessionUpdates += value; true },
            onGatewaySeq = { true }
        )
        val socket = FakeWebSocket()

        client.handlePayload(socket, hello(10_000), "token")
        val resume = socket.sent.map { JSONObject(it) }.first { it.optInt("op") == 6 }
        assertEquals("sess-old", resume.getJSONObject("d").optString("session_id"))
        assertEquals(4L, resume.getJSONObject("d").optLong("seq"))

        client.handlePayload(socket, """{"op":9,"d":false}""", "token")
        assertTrue(sessionUpdates.any { it == null })
        assertNull(client.currentLastSeqForTest())
        client.stop()
        scope.cancel()
    }

    @Test
    fun `op9 clear failure keeps memory and disk session aligned`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val attempts = ArrayList<HerQqGatewaySession?>()
        var mode = 0
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            initialSession = HerQqGatewaySession("sess-old", "wss://resume", 4L),
            onMessage = { true },
            onGatewaySession = { value ->
                attempts += value
                when {
                    value != null -> true
                    mode == 0 -> throw IOException("disk full")
                    mode == 1 -> false
                    else -> true
                }
            },
            onGatewaySeq = { true }
        )
        val socket = FakeWebSocket()
        client.handlePayload(socket, hello(10_000), "token")

        client.handlePayload(socket, """{"op":9,"d":false}""", "token")
        assertNotNull(client.currentSessionForTest())
        assertEquals(4L, client.currentLastSeqForTest())

        mode = 1
        client.handlePayload(socket, """{"op":9,"d":false}""", "token")
        assertNotNull(client.currentSessionForTest())
        assertEquals(4L, client.currentLastSeqForTest())

        mode = 2
        client.handlePayload(socket, """{"op":9,"d":false}""", "token")
        assertNull(client.currentSessionForTest())
        assertNull(client.currentLastSeqForTest())
        client.stop()
        scope.cancel()
    }

    @Test
    fun `op7 forces reconnect but keeps the resumable session`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val statuses = ArrayList<String>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            initialSession = HerQqGatewaySession("sess", "wss://resume", 3L),
            onMessage = { true },
            onGatewaySession = { true },
            onGatewaySeq = { true },
            onStatus = { statuses += it }
        )
        val socket = FakeWebSocket()
        client.handlePayload(socket, hello(10_000), "token")

        client.handlePayload(socket, """{"op":7,"d":null}""", "token")

        assertEquals("sess", client.currentSessionForTest()?.sessionId)
        assertEquals(3L, client.currentLastSeqForTest())
        assertTrue(statuses.any { it.contains("重连") })
        client.stop()
        scope.cancel()
    }

    @Test
    fun `control dispatch persists seq through callback`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val seqs = ArrayList<Long>()
        val client = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            onMessage = { true },
            onGatewaySeq = { seq -> seqs += seq; true },
            onGatewaySession = { true }
        )
        val socket = FakeWebSocket()
        client.handlePayload(socket, hello(10_000), "token")
        client.handlePayload(socket, """{"op":0,"s":2,"t":"C2C_MSG_REJECT","d":{}}""", "token")

        assertEquals(listOf(2L), seqs)
        assertEquals(2L, client.currentLastSeqForTest())
        client.stop()
        scope.cancel()
    }

    private fun hello(interval: Long): String =
        """{"op":10,"d":{"heartbeat_interval":$interval}}"""

    private fun dispatch(eventId: String, msgId: String, seq: Long): String =
        """{"op":0,"s":$seq,"id":"$eventId","t":"C2C_MESSAGE_CREATE","d":{"id":"$msgId","content":"hello","author":{"user_openid":"open-1"}}}"""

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
