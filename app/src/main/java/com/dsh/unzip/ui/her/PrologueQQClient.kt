package com.dsh.unzip.ui.her

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

internal data class QqIncomingMessage(
    val eventId: String,
    val openId: String,
    val content: String,
    val msgId: String,
    val images: List<String> = emptyList(),
    val seq: Long? = null
)

internal data class QqGroupIncomingMessage(
    val eventId: String,
    val groupOpenId: String,
    val memberOpenId: String,
    val content: String,
    val msgId: String,
    val images: List<String> = emptyList(),
    val atMe: Boolean = true,
    val seq: Long? = null
)

internal enum class QqSendOutcome { SENT, RETRYABLE, PERMANENT, UNKNOWN }

internal data class QqSendResult(
    val outcome: QqSendOutcome,
    val code: Int? = null,
    val detail: String? = null,
    val retryAfterMs: Long? = null,
    val messageId: String? = null
)

/**
 * QQ 官方机器人（WebSocket 收、HTTPS 发）。接收回调在 Gateway 线程内同步
 * 完成“收据 + seq”持久化；只有回调返回 true 才推进心跳序号。
 */
internal class PrologueQQClient(
    private val appId: String,
    private val appSecret: String,
    private val scope: CoroutineScope,
    initialSession: HerQqGatewaySession? = null,
    private val onMessage: suspend (QqIncomingMessage) -> Boolean,
    private val onGroupMessage: suspend (QqGroupIncomingMessage) -> Boolean = { true },
    private val onFriendAdded: suspend (String) -> Unit = {},
    private val onStatus: (String) -> Unit = {},
    private val onGatewaySession: suspend (HerQqGatewaySession?) -> Boolean = { true },
    private val onGatewaySeq: suspend (Long) -> Boolean = { true },
    baseUrl: String = "https://api.bot.qq.com"
) {
    private val apiBaseUrl = baseUrl.trimEnd('/')
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
    private val websocketHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    @Volatile private var running = false
    @Volatile private var token = ""
    @Volatile private var tokenExpiresAt = 0L
    @Volatile private var lastSeq: Long? = initialSession?.lastSeq
    @Volatile private var currentSession: HerQqGatewaySession? = initialSession
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var generation = 0
    @Volatile private var heartbeatIntervalMs = 45_000L
    @Volatile private var lastHeartbeatSentAt = 0L
    @Volatile private var lastHeartbeatAckAt = 0L
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0

    fun start() {
        if (running) return
        running = true
        reconnectAttempts = 0
        reconnectJob?.cancel()
        reconnectJob = scope.launch { connect() }
    }

    fun stop() {
        running = false
        generation++
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        runCatching { webSocket?.close(1000, "bye") }
        webSocket = null
    }

    private suspend fun connect() {
        if (!running) return
        val myGeneration = ++generation
        try {
            val access = fetchToken()
            val gateway = currentSession?.takeIf {
                it.sessionId.isNotBlank() && it.resumeUrl.isNotBlank() &&
                    it.lastSeq != null
            }?.resumeUrl ?: fetchGateway(access)
            val request = Request.Builder().url(gateway).build()
            webSocket = websocketHttp.newWebSocket(request, listener(myGeneration, access))
            onStatus("connecting")
        } catch (e: Throwable) {
            onStatus("连接失败：${e.message ?: "未知错误"}")
            scheduleReconnect(myGeneration)
        }
    }

    private fun scheduleReconnect(myGeneration: Int) {
        if (!running || myGeneration != generation) return
        reconnectJob?.cancel()
        val attempt = reconnectAttempts.coerceIn(0, 6)
        reconnectAttempts++
        val backoff = (5_000L * (1L shl attempt)).coerceAtMost(60_000L)
        reconnectJob = scope.launch {
            delay(backoff)
            connect()
        }
    }

    private fun listener(myGeneration: Int, accessToken: String): WebSocketListener =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!running || myGeneration != generation) {
                    runCatching { webSocket.close(1000, "stale") }
                    return
                }
                onStatus("已连接，等待鉴权")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!running || myGeneration != generation) return
                runCatching { handlePayload(webSocket, text, accessToken) }
                    .onFailure {
                        onStatus("解析消息失败：${it.message}")
                        forceReconnect(myGeneration)
                    }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (myGeneration == generation) onStatus("连接关闭：$code")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (myGeneration != generation) return
                heartbeatJob?.cancel()
                scheduleReconnect(myGeneration)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (myGeneration != generation) return
                onStatus("连接断开：${t.message ?: "未知错误"}")
                heartbeatJob?.cancel()
                scheduleReconnect(myGeneration)
            }
        }

    internal fun handlePayload(webSocket: WebSocket, text: String, accessToken: String) {
        val root = JSONObject(text)
        val op = root.optInt("op", -1)
        val seq = root.optLong("s").takeIf { root.has("s") }
        when (op) {
            10 -> {
                heartbeatIntervalMs = root.optJSONObject("d")?.optLong("heartbeat_interval", 45_000L)
                    ?.coerceAtLeast(10_000L) ?: 45_000L
                val session = currentSession
                if (session != null && session.sessionId.isNotBlank() &&
                    session.lastSeq != null && session.resumeUrl.isNotBlank()
                ) {
                    val resume = JSONObject().apply {
                        put("op", 6)
                        put("d", JSONObject().apply {
                            put("token", "QQBot $accessToken")
                            put("session_id", session.sessionId)
                            put("seq", session.lastSeq)
                        })
                    }
                    webSocket.send(resume.toString())
                } else {
                    val identify = JSONObject().apply {
                        put("op", 2)
                        put("d", JSONObject().apply {
                            put("token", "QQBot $accessToken")
                            put("intents", 1 shl 25)
                            put("shard", org.json.JSONArray().put(0).put(1))
                            put("properties", JSONObject().apply {
                                put("\$os", "android")
                                put("\$browser", "prologue")
                                put("\$device", "prologue")
                            })
                        })
                    }
                    webSocket.send(identify.toString())
                }
                startHeartbeat(webSocket)
            }
            0 -> {
                val type = root.optString("t")
                val data = root.optJSONObject("d")
                if (type == "READY" || type == "RESUMED") {
                    val sessionId = data?.optString("session_id").orEmpty()
                        .ifBlank { currentSession?.sessionId.orEmpty() }
                    val resumeUrl = data?.optString("resume_gateway_url").orEmpty()
                        .ifBlank { currentSession?.resumeUrl.orEmpty() }
                    if (sessionId.isNotBlank()) {
                        val next = HerQqGatewaySession(
                            sessionId = sessionId,
                            resumeUrl = resumeUrl,
                            lastSeq = seq ?: currentSession?.lastSeq,
                            updatedAt = System.currentTimeMillis()
                        )
                        if (!persistSession(next)) {
                            forceReconnect(generation)
                            return
                        }
                        currentSession = next
                        lastSeq = next.lastSeq
                    } else if (seq != null) {
                        lastSeq = seq
                    }
                    reconnectAttempts = 0
                    lastHeartbeatSentAt = 0L
                    lastHeartbeatAckAt = System.currentTimeMillis()
                    onStatus("ready")
                    return
                }
                if (data != null) {
                    val accepted = handleDispatch(type, data, root.optString("id"), seq)
                    if (!accepted) {
                        onStatus("事件持久化失败，停止推进 QQ 序号")
                        forceReconnect(generation)
                        return
                    }
                } else if (seq != null) {
                    if (!persistSeq(seq)) {
                        forceReconnect(generation)
                        return
                    }
                }
                if (seq != null) updateLocalSeq(seq)
            }
            11 -> {
                lastHeartbeatAckAt = System.currentTimeMillis()
            }
            7 -> {
                onStatus("平台要求重连")
                forceReconnect(generation)
            }
            9 -> {
                onStatus("会话失效")
                runBlocking { onGatewaySession(null) }
                currentSession = null
                lastSeq = null
                forceReconnect(generation)
            }
        }
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatJob?.cancel()
        lastHeartbeatSentAt = 0L
        lastHeartbeatAckAt = System.currentTimeMillis()
        heartbeatJob = scope.launch {
            while (isActive && running) {
                delay(heartbeatIntervalMs)
                val now = System.currentTimeMillis()
                if (lastHeartbeatSentAt > 0L &&
                    lastHeartbeatAckAt < lastHeartbeatSentAt &&
                    now - lastHeartbeatSentAt > heartbeatIntervalMs * 2
                ) {
                    onStatus("心跳 ACK 超时")
                    forceReconnect(generation)
                    break
                }
                val seq = lastSeq
                val heartbeat = JSONObject().apply {
                    put("op", 1)
                    put("d", seq ?: JSONObject.NULL)
                }
                val sentAt = System.currentTimeMillis()
                if (!webSocket.send(heartbeat.toString())) {
                    onStatus("心跳发送失败")
                    forceReconnect(generation)
                    break
                }
                lastHeartbeatSentAt = sentAt
            }
        }
    }

    private fun handleDispatch(
        type: String,
        data: JSONObject,
        rawEventId: String,
        seq: Long?
    ): Boolean {
        val eventId = rawEventId.ifEmpty { data.optString("id") }
        when (type) {
            "C2C_MESSAGE_CREATE" -> {
                val author = data.optJSONObject("author")
                val openId = author?.optString("user_openid").orEmpty()
                    .ifEmpty { data.optString("user_openid") }
                val msgId = data.optString("id")
                val images = findImages(data)
                val content = messageText(data, images, stripMentions = false)
                if (openId.isBlank() || content.isBlank() || msgId.isBlank()) {
                    return persistSeq(seq)
                }
                val message = QqIncomingMessage(
                    eventId = eventId.ifEmpty { msgId },
                    openId = openId,
                    content = content,
                    msgId = msgId,
                    images = images,
                    seq = seq
                )
                return runCatching { runBlocking { onMessage(message) } }.getOrElse {
                    onStatus("处理消息失败：${it.message}")
                    false
                }
            }
            "GROUP_AT_MESSAGE_CREATE", "GROUP_MESSAGE_CREATE" -> {
                val atMe = type == "GROUP_AT_MESSAGE_CREATE"
                val groupOpenId = data.optString("group_openid")
                val author = data.optJSONObject("author")
                val memberOpenId = author?.optString("member_openid").orEmpty()
                    .ifEmpty { data.optString("group_member_openid") }
                val msgId = data.optString("id")
                val images = findImages(data)
                val content = messageText(data, images, stripMentions = true)
                if (groupOpenId.isBlank() || content.isBlank() || msgId.isBlank()) {
                    return persistSeq(seq)
                }
                val message = QqGroupIncomingMessage(
                    eventId = eventId.ifEmpty { msgId },
                    groupOpenId = groupOpenId,
                    memberOpenId = memberOpenId,
                    content = content,
                    msgId = msgId,
                    images = images,
                    atMe = atMe,
                    seq = seq
                )
                return runCatching { runBlocking { onGroupMessage(message) } }.getOrElse {
                    onStatus("处理群消息失败：${it.message}")
                    false
                }
            }
            "FRIEND_ADD" -> {
                val openId = data.optString("openid").ifEmpty {
                    data.optString("user_openid").ifEmpty {
                        data.optJSONObject("author")?.optString("union_openid").orEmpty()
                    }
                }
                if (openId.isNotBlank()) {
                    runCatching { runBlocking { onFriendAdded(openId) } }
                        .onFailure { onStatus("处理好友事件失败：${it.message}") }
                }
                return persistSeq(seq)
            }
            "C2C_MSG_REJECT" -> onStatus("主人关闭了主动消息")
            "C2C_MSG_RECEIVE" -> onStatus("主人允许主动消息")
            else -> Unit
        }
        return persistSeq(seq)
    }

    private fun persistSeq(seq: Long?): Boolean {
        if (seq == null) return true
        return runCatching { runBlocking { onGatewaySeq(seq) } }.getOrElse {
            onStatus("序号持久化失败：${it.message}")
            false
        }
    }

    private fun persistSession(session: HerQqGatewaySession): Boolean =
        runCatching { runBlocking { onGatewaySession(session) } }.getOrElse {
            onStatus("Gateway 会话持久化失败：${it.message}")
            false
        }

    internal fun currentLastSeqForTest(): Long? = lastSeq

    private fun updateLocalSeq(seq: Long) {
        lastSeq = seq
        currentSession = currentSession?.copy(
            lastSeq = seq,
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun forceReconnect(myGeneration: Int) {
        if (myGeneration != generation) return
        heartbeatJob?.cancel()
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(4000, "reconnect") }
        scheduleReconnect(myGeneration)
    }

    private fun findImages(data: JSONObject): List<String> {
        val attachments = data.optJSONArray("attachments") ?: return emptyList()
        val images = ArrayList<String>()
        for (i in 0 until attachments.length()) {
            val item = attachments.optJSONObject(i) ?: continue
            val type = item.optString("content_type")
            if (!type.startsWith("image", ignoreCase = true)) continue
            val url = item.optString("url").trim()
            if (url.isNotBlank() && url !in images) images += url
        }
        return images.take(4)
    }

    private fun messageText(data: JSONObject, images: List<String>, stripMentions: Boolean): String {
        var text = data.optString("content").trim()
        if (stripMentions) {
            text = text.replace(Regex("""<@!?[^>]+>"""), " ").trim()
        }
        text = parseFaces(text)
        if (text.isBlank() && images.isNotEmpty()) text = "[图片]"
        return text
    }

    /** QQ 官方表情是 <faceType=...,ext="base64-json">，ext 里带可读的表情文字。 */
    private fun parseFaces(text: String): String =
        Regex("""<faceType[^>]*>""").replace(text) { match ->
            val tag = match.value
            val encoded = Regex("""ext="([^"]*)"""").find(tag)?.groupValues?.get(1).orEmpty()
            if (encoded.isBlank()) return@replace "[表情]"
            val decoded = runCatching {
                String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
            }.getOrNull() ?: runCatching {
                String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
            }.getOrNull()
            val label = decoded?.let {
                runCatching { JSONObject(it).optString("text") }.getOrNull()
            }.orEmpty().trim()
            if (label.isBlank()) "[表情]" else "[表情：$label]"
        }

    private suspend fun fetchToken(force: Boolean = false): String {
        if (!force && token.isNotBlank() && System.currentTimeMillis() < tokenExpiresAt - 60_000) {
            return token
        }
        val body = JSONObject().apply {
            put("appId", appId)
            put("clientSecret", appSecret)
        }.toString()
        val request = Request.Builder()
            .url("$apiBaseUrl/app/getAppAccessToken")
            .post(body.toRequestBody(jsonType))
            .build()
        val responseText = withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("获取 QQ access_token 失败 HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }
        }
        val json = JSONObject(responseText)
        val code = json.optInt("code", 0)
        if (code != 0) throw IllegalStateException("无法获取 QQ access_token（code=$code）")
        val access = json.optString("access_token")
        if (access.isBlank()) throw IllegalStateException("QQ access_token 为空")
        token = access
        tokenExpiresAt = System.currentTimeMillis() + json.optLong("expires_in", 7200L) * 1000L
        return access
    }

    private suspend fun fetchGateway(accessToken: String): String {
        val request = Request.Builder()
            .url("$apiBaseUrl/gateway")
            .header("Authorization", "QQBot $accessToken")
            .build()
        val url = withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("获取 QQ Gateway 失败 HTTP ${response.code}")
                }
                runCatching { JSONObject(response.body?.string().orEmpty()).optString("url") }.getOrNull()
                    .orEmpty()
            }
        }
        if (url.isBlank()) throw IllegalStateException("QQ Gateway URL 为空")
        return url
    }

    suspend fun sendPrivate(
        openUserId: String,
        content: String,
        msgId: String? = null,
        seq: Int = 1
    ): QqSendResult {
        if (openUserId.isBlank() || content.isBlank()) {
            return QqSendResult(QqSendOutcome.PERMANENT, detail = "invalid private message")
        }
        val access = try {
            fetchToken()
        } catch (e: Throwable) {
            return QqSendResult(QqSendOutcome.RETRYABLE, detail = e.message ?: "token unavailable")
        }
        var response = try {
            postPrivate(access, openUserId, content, msgId, seq)
        } catch (e: Throwable) {
            return QqSendResult(QqSendOutcome.UNKNOWN, detail = e.message ?: "private send unknown")
        }
        if (response.code == 401) {
            val refreshed = try {
                fetchToken(force = true)
            } catch (e: Throwable) {
                return QqSendResult(QqSendOutcome.RETRYABLE, detail = e.message ?: "token refresh failed")
            }
            response = try {
                postPrivate(refreshed, openUserId, content, msgId, seq)
            } catch (e: Throwable) {
                return QqSendResult(QqSendOutcome.UNKNOWN, detail = e.message ?: "private retry unknown")
            }
        }
        return parseSendResult(response, "QQ 发送失败")
    }

    /** 群聊被动回复：只回复群里被 @ 的那条消息。 */
    suspend fun sendGroup(
        groupOpenId: String,
        content: String,
        msgId: String? = null,
        seq: Int = 1
    ): QqSendResult {
        if (groupOpenId.isBlank() || content.isBlank()) {
            return QqSendResult(QqSendOutcome.PERMANENT, detail = "invalid group message")
        }
        val access = try {
            fetchToken()
        } catch (e: Throwable) {
            return QqSendResult(QqSendOutcome.RETRYABLE, detail = e.message ?: "token unavailable")
        }
        var response = try {
            postGroup(access, groupOpenId, content, msgId, seq)
        } catch (e: Throwable) {
            return QqSendResult(QqSendOutcome.UNKNOWN, detail = e.message ?: "group send unknown")
        }
        if (response.code == 401) {
            val refreshed = try {
                fetchToken(force = true)
            } catch (e: Throwable) {
                return QqSendResult(QqSendOutcome.RETRYABLE, detail = e.message ?: "token refresh failed")
            }
            response = try {
                postGroup(refreshed, groupOpenId, content, msgId, seq)
            } catch (e: Throwable) {
                return QqSendResult(QqSendOutcome.UNKNOWN, detail = e.message ?: "group retry unknown")
            }
        }
        return parseSendResult(response, "群消息发送失败")
    }

    private fun parseSendResult(response: PostResult, label: String): QqSendResult {
        val isSuccess = response.code in 200..299
        if (isSuccess) {
            val messageId = runCatching {
                JSONObject(response.bodyText).optString("id")
            }.getOrNull()?.takeIf { it.isNotBlank() }
            if (messageId != null) {
                return QqSendResult(QqSendOutcome.SENT, response.code, messageId = messageId)
            }
            onStatus("$label：响应缺少 id，投递结果未知")
            return QqSendResult(QqSendOutcome.UNKNOWN, response.code, "response missing id")
        }
        if (response.code == 429 || response.code >= 500) {
            val detail = response.bodyText.take(160)
            onStatus("$label：$detail")
            return QqSendResult(
                QqSendOutcome.RETRYABLE,
                response.code,
                detail,
                retryAfterMs = parseRetryAfterMs(response.retryAfter)
            )
        }
        if (response.code == 401) {
            return QqSendResult(QqSendOutcome.PERMANENT, response.code, "unauthorized after token refresh")
        }
        val detail = response.bodyText.take(160)
        onStatus("$label：$detail")
        return QqSendResult(QqSendOutcome.PERMANENT, response.code, detail)
    }

    private fun parseRetryAfterMs(value: String?): Long? {
        val seconds = value?.trim()?.toLongOrNull() ?: return null
        return seconds.coerceAtLeast(0L) * 1000L
    }

    private data class PostResult(val code: Int, val bodyText: String, val retryAfter: String? = null)

    private suspend fun postGroup(
        accessToken: String,
        groupOpenId: String,
        content: String,
        msgId: String?,
        seq: Int
    ): PostResult = postMessage(
        url = "$apiBaseUrl/v2/groups/$groupOpenId/messages",
        accessToken = accessToken,
        content = content,
        msgId = msgId,
        seq = seq
    )

    private suspend fun postPrivate(
        accessToken: String,
        openUserId: String,
        content: String,
        msgId: String?,
        seq: Int
    ): PostResult = postMessage(
        url = "$apiBaseUrl/v2/users/$openUserId/messages",
        accessToken = accessToken,
        content = content,
        msgId = msgId,
        seq = seq
    )

    private suspend fun postMessage(
        url: String,
        accessToken: String,
        content: String,
        msgId: String?,
        seq: Int
    ): PostResult {
        val body = JSONObject().apply {
            put("content", content)
            put("msg_type", 0)
            if (msgId != null) {
                put("msg_id", msgId)
                put("msg_seq", seq)
            }
        }.toString()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "QQBot $accessToken")
            .post(body.toRequestBody(jsonType))
            .build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                PostResult(
                    code = response.code,
                    bodyText = response.body?.string().orEmpty(),
                    retryAfter = response.header("Retry-After")
                )
            }
        }
    }
}
