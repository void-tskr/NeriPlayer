package moe.ouom.neriplayer.receipt.core.internal.qq

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Core-owned QQ app credentials; values never leave trusted-core through app-api. */
internal class TrustedQqCredentialStore {
    private var appId: String = ""
    private var appSecret: String = ""
    private var apiBaseUrl: String = "https://api.bot.qq.com"

    @Synchronized
    fun setCredentials(appId: String, appSecret: String, apiBaseUrl: String = "https://api.bot.qq.com") {
        require(appId.isNotBlank() && appSecret.isNotBlank()) { "QQ credentials must not be blank" }
        this.appId = appId
        this.appSecret = appSecret
        this.apiBaseUrl = apiBaseUrl.trimEnd('/').ifBlank { "https://api.bot.qq.com" }
    }

    @Synchronized
    fun clear() {
        appId = ""
        appSecret = ""
        apiBaseUrl = "https://api.bot.qq.com"
    }

    @Synchronized
    internal fun snapshot(): Snapshot = Snapshot(appId, appSecret, apiBaseUrl)

    internal data class Snapshot(
        val appId: String,
        val appSecret: String,
        val apiBaseUrl: String
    ) {
        val isConfigured: Boolean get() = appId.isNotBlank() && appSecret.isNotBlank()
    }
}

/**
 * Core token resolver for QQ HTTP/WebSocket paths. It owns token caching,
 * 401-mandated force refresh and the 20s per-resolve budget. No access token or
 * appSecret is exposed through app-api.
 */
internal class TrustedQqTokenManager(
    private val credentials: TrustedQqCredentialStore,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val resolveBudgetMs: Long = 20_000L
) {
    private val mutex = Mutex()
    private var token: String = ""
    private var expiresAt: Long = 0L
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun resolveToken(forceRefresh: Boolean = false): String? = withTimeout(resolveBudgetMs) {
        mutex.withLock {
            val snapshot = credentials.snapshot()
            if (!snapshot.isConfigured) return@withLock null
            if (!forceRefresh && token.isNotBlank() && clock() < expiresAt - 60_000L) {
                return@withLock token
            }
            fetchToken(snapshot)
        }
    }

    private suspend fun fetchToken(snapshot: TrustedQqCredentialStore.Snapshot): String? {
        val body = JSONObject().apply {
            put("appId", snapshot.appId)
            put("clientSecret", snapshot.appSecret)
        }.toString()
        val request = Request.Builder()
            .url("${snapshot.apiBaseUrl}/app/getAppAccessToken")
            .post(body.toRequestBody(jsonType))
            .build()
        return runCatching {
            withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    response.body?.string().orEmpty()
                }
            }?.let { responseText ->
                val json = JSONObject(responseText)
                if (json.optInt("code", 0) != 0) return@let null
                val access = json.optString("access_token")
                if (access.isBlank()) return@let null
                token = access
                expiresAt = clock() + json.optLong("expires_in", 7200L) * 1000L
                access
            }
        }.getOrNull()
    }
}
