package moe.ouom.neriplayer.receipt.core.internal.qq

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrustedQqTokenManagerTest {
    @Test
    fun `token cache force refresh and credential clear stay core-owned`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"access_token":"token-1","expires_in":7200}""").build())
            server.enqueue(MockResponse.Builder().code(200).body("""{"access_token":"token-2","expires_in":7200}""").build())
            val store = TrustedQqCredentialStore()
            store.setCredentials("app-id", "app-secret", server.url("/").toString())
            var now = 10_000L
            val manager = TrustedQqTokenManager(store, clock = { now })
            assertEquals("token-1", manager.resolveToken())
            assertEquals("token-1", manager.resolveToken())
            assertEquals(1, server.requestCount)
            assertEquals("token-2", manager.resolveToken(forceRefresh = true))
            assertEquals(2, server.requestCount)
            assertNotNull(server.takeRequest().body)
            assertNotNull(server.takeRequest().body)
            store.clear()
            assertNull(manager.resolveToken())
        } finally {
            server.close()
        }
    }
}
