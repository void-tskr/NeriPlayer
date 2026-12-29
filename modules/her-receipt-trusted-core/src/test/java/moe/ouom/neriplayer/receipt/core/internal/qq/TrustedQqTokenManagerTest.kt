package moe.ouom.neriplayer.receipt.core.internal.qq

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrustedQqTokenManagerTest {
    @Test
    fun `token cache force refresh and credential clear stay core-owned`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"access_token":"token-1","expires_in":7200}"""))
            server.enqueue(MockResponse().setBody("""{"access_token":"token-2","expires_in":7200}"""))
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
            server.shutdown()
        }
    }
}
