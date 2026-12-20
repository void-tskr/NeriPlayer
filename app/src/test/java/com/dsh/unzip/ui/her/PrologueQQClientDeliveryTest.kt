package com.dsh.unzip.ui.her

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class PrologueQQClientDeliveryTest {
    private lateinit var server: MockWebServer
    private var routes: Map<String, MockResponse> = emptyMap()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                routes[request.url.encodedPath] ?: MockResponse(code = 404)
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `successful send requires response id and is SENT`() = runTest {
        routes = mapOf(
            "/app/getAppAccessToken" to json("""{"code":0,"access_token":"tok","expires_in":7200}"""),
            "/v2/users/open-1/messages" to json("""{"id":"qq-message-1"}""")
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val client = client(scope)

        val result = client.sendPrivate("open-1", "hello", "incoming-1", 1)

        assertEquals(QqSendOutcome.SENT, result.outcome)
        assertEquals("qq-message-1", result.messageId)
        client.stop()
        scope.cancel()
    }

    @Test
    fun `429 is retryable with Retry-After and missing response id is unknown`() = runTest {
        routes = mapOf(
            "/app/getAppAccessToken" to json("""{"code":0,"access_token":"tok","expires_in":7200}"""),
            "/v2/users/open-1/messages" to MockResponse.Builder()
                .code(429)
                .addHeader("Retry-After", "3")
                .body("""{"message":"rate limited"}""")
                .build()
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val client = client(scope)

        val limited = client.sendPrivate("open-1", "hello", "incoming-1", 1)

        assertEquals(QqSendOutcome.RETRYABLE, limited.outcome)
        assertEquals(3_000L, limited.retryAfterMs)
        client.stop()
        scope.cancel()
    }

    @Test
    fun `2xx without id is UNKNOWN and is not treated as sent`() = runTest {
        routes = mapOf(
            "/app/getAppAccessToken" to json("""{"code":0,"access_token":"tok","expires_in":7200}"""),
            "/v2/users/open-1/messages" to json("""{"message":"accepted"}""")
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val client = client(scope)

        val result = client.sendPrivate("open-1", "hello", "incoming-1", 1)

        assertEquals(QqSendOutcome.UNKNOWN, result.outcome)
        client.stop()
        scope.cancel()
    }

    private fun client(scope: CoroutineScope): PrologueQQClient = PrologueQQClient(
        appId = "app",
        appSecret = "secret",
        scope = scope,
        onMessage = { true },
        baseUrl = server.url("/").toString().trimEnd('/')
    )

    private fun json(body: String): MockResponse = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()
}
