@file:OptIn(ExperimentalCoroutinesApi::class)
package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    val memberName: String? = null,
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
 * QQ 官方机器人（WebSocket 收、HTTPS 发）。WebSocket 回调只负责快速 ACK
 * 与入队；独立单线程 worker 顺序完成“收据 + seq”持久化，回调返回 true
 * 才推进心跳序号。
 */
@OptIn(ExperimentalCoroutinesApi::class)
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
    baseUrl: String = "https://api.bot.qq.com",
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val frameDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val tokenProvider: (suspend (Boolean) -> String)? = null,
    private val gatewayProvider: (suspend (String) -> String)? = null,
    private val socketFactory: ((Request, WebSocketListener) -> WebSocket)? = null,
    private val heartbeatAckTimeoutOverrideMs: Long? = null
) : PrologueHerQqClientHandle {
    private val apiBaseUrl = baseUrl.trimEnd('/')

    internal val apiBaseUrlForReceipt: String get() = apiBaseUrl
    internal val appSecretForReceipt: String get() = appSecret
    internal fun receiptTokenSource(): moe.ouom.neriplayer.receipt.HerQqTokenSource =
        moe.ouom.neriplayer.receipt.HerQqTokenSource { force -> acquireToken(force) }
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
    @Volatile private var heartbeatAckPendingSince = 0L
    @Volatile private var heartbeatAckTimeoutMs = 0L
    @Volatile private var heartbeatJob: Job? = null
    @Volatile private var reconnectJob: Job? = null
    @Volatile private var frameJob: Job? = null
    @Volatile private var reconnectAttempts = 0
    private val reconnectLock = Any()
    private var reconnectScheduledForGeneration = -1
    private val incomingFrames = Channel<IncomingFrame>(256)

    private data class IncomingFrame(
        val webSocket: WebSocket,
        val text: String,
        val accessToken: String,
        val generation: Int
    )

    override fun start() {
        synchronized(reconnectLock) {
            if (running) return
            running = true
            reconnectAttempts = 0
            reconnectScheduledForGeneration = -1
            reconnectJob?.cancel()
            reconnectJob = null
        }
        frameJob?.cancel()
        frameJob = scope.launch(frameDispatcher) {
            for (frame in incomingFrames) {
                if (!running || frame.generation != generation || frame.webSocket !== webSocket) continue
                try {
                    handlePayload(frame.webSocket, frame.text, frame.accessToken)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onStatus("处理 Gateway 帧失败：${e.message ?: "未知错误"}")
                    forceReconnect(frame.generation)
                }
            }
        }
        val connectJob = scope.launch { connect() }
        synchronized(reconnectLock) {
            if (!running) {
                connectJob.cancel()
            } else if (reconnectScheduledForGeneration == -1) {
                reconnectJob = connectJob
            }
        }
    }

    override fun stop() {
        synchronized(reconnectLock) {
            running = false
            generation++
            reconnectScheduledForGeneration = -1
            reconnectJob?.cancel()
            reconnectJob = null
        }
        heartbeatJob?.cancel()
        heartbeatJob = null
        frameJob?.cancel()
        frameJob = null
        heartbeatAckPendingSince = 0L
        lastHeartbeatSentAt = 0L
        runCatching { webSocket?.close(1000, "bye") }
        webSocket = null
        while (incomingFrames.tryReceive().isSuccess) {
            // Drop frames that belong to the stopped connection.
        }
    }

    private suspend fun connect() {
        val myGeneration = synchronized(reconnectLock) {
            if (!running) return
            reconnectScheduledForGeneration = -1
            ++generation
        }
        try {
            val access = acquireToken()
            if (!running || myGeneration != generation) return
            val gateway = currentSession?.takeIf {
                it.sessionId.isNotBlank() && it.resumeUrl.isNotBlank() &&
                    it.lastSeq != null
            }?.resumeUrl ?: acquireGateway(access)
            if (!running || myGeneration != generation) return
            val request = Request.Builder().url(gateway).build()
            val listener = listener(myGeneration, access)
            val socket = socketFactory?.invoke(request, listener)
                ?: websocketHttp.newWebSocket(request, listener)
            if (!running || myGeneration != generation) {
                // stop()/reload happened while connecting: never leave this socket alive.
                runCatching { socket.close(1000, "stale") }
                return
            }
            webSocket = socket
            onStatus("connecting")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onStatus("连接失败：${e.message ?: "未知错误"}")
            scheduleReconnect(myGeneration)
        }
    }

    private fun scheduleReconnect(myGeneration: Int) {
        synchronized(reconnectLock) {
            if (!running || myGeneration != generation) return
            if (reconnectScheduledForGeneration == myGeneration) return
            if (!scope.isActive) return
            reconnectScheduledForGeneration = myGeneration
            val attempt = reconnectAttempts.coerceIn(0, 6)
            reconnectAttempts++
            val backoff = (5_000L * (1L shl attempt)).coerceAtMost(60_000L)
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(backoff)
                connect()
            }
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
                val op = runCatching { JSONObject(text).optInt("op", -1) }.getOrElse {
                    onStatus("解析消息失败：${it.message}")
                    forceReconnect(myGeneration)
                    return
                }
                if (op == 11) {
                    handleHeartbeatAck()
                    return
                }
                if (!incomingFrames.trySend(
                        IncomingFrame(webSocket, text, accessToken, myGeneration)
                    ).isSuccess
                ) {
                    onStatus("Gateway 接收队列已满")
                    forceReconnect(myGeneration)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (myGeneration == generation) onStatus("连接关闭：$code")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (myGeneration != generation) return
                if (this@PrologueQQClient.webSocket === webSocket) {
                    this@PrologueQQClient.webSocket = null
                }
                heartbeatJob?.cancel()
                heartbeatAckPendingSince = 0L
                scheduleReconnect(myGeneration)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (myGeneration != generation) return
                onStatus("连接断开：${t.message ?: "未知错误"}")
                if (this@PrologueQQClient.webSocket === webSocket) {
                    this@PrologueQQClient.webSocket = null
                }
                heartbeatJob?.cancel()
                heartbeatAckPendingSince = 0L
                scheduleReconnect(myGeneration)
            }
        }

    internal suspend fun handlePayload(webSocket: WebSocket, text: String, accessToken: String) {
        val root = JSONObject(text)
        val op = root.optInt("op", -1)
        val seq = root.optLong("s").takeIf { root.has("s") }
        when (op) {
            10 -> {
                heartbeatIntervalMs = root.optJSONObject("d")?.optLong("heartbeat_interval", 45_000L)
                    ?.coerceAtLeast(10_000L) ?: 45_000L
                heartbeatAckTimeoutMs = heartbeatAckTimeoutOverrideMs
                    ?: (heartbeatIntervalMs * 2L)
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
                            updatedAt = nowMs()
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
                    synchronized(reconnectLock) { reconnectAttempts = 0 }
                    heartbeatAckPendingSince = 0L
                    lastHeartbeatSentAt = 0L
                    lastHeartbeatAckAt = nowMs()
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
                handleHeartbeatAck()
            }
            7 -> {
                onStatus("平台要求重连")
                forceReconnect(generation)
            }
            9 -> {
                onStatus("会话失效")
                val session = currentSession
                if (session == null) {
                    forceReconnect(generation)
                    return
                }
                val cleared = try {
                    onGatewaySession(null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onStatus("会话清除持久化异常：${e.message ?: "未知错误"}")
                    false
                }
                if (!cleared) {
                    // Memory must stay equal to the still-persisted disk session.
                    onStatus("会话清除持久化失败，保留磁盘会话")
                    forceReconnect(generation)
                    return
                }
                currentSession = null
                lastSeq = null
                forceReconnect(generation)
            }
        }
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatAckPendingSince = 0L
        lastHeartbeatSentAt = 0L
        lastHeartbeatAckAt = nowMs()
        heartbeatJob = scope.launch {
            while (isActive && running) {
                delay(heartbeatIntervalMs)
                val now = nowMs()
                val pendingSince = heartbeatAckPendingSince
                if (pendingSince > 0L) {
                    val timeout = heartbeatAckTimeoutMs.coerceAtLeast(heartbeatIntervalMs)
                    if (now - pendingSince >= timeout) {
                        onStatus("心跳 ACK 超时")
                        forceReconnect(generation)
                        break
                    }
                    // Still waiting for the one outstanding ACK. Never replace
                    // its timestamp with a subsequent heartbeat send.
                    continue
                }
                heartbeatAckPendingSince = now
                val heartbeat = JSONObject().apply {
                    put("op", 1)
                    put("d", lastSeq ?: JSONObject.NULL)
                }
                if (!webSocket.send(heartbeat.toString())) {
                    heartbeatAckPendingSince = 0L
                    onStatus("心跳发送失败")
                    forceReconnect(generation)
                    break
                }
                lastHeartbeatSentAt = now
            }
        }
    }

    private fun handleHeartbeatAck() {
        heartbeatAckPendingSince = 0L
        lastHeartbeatAckAt = nowMs()
    }

    private suspend fun handleDispatch(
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
                return try {
                    onMessage(message)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onStatus("处理消息失败：${e.message}")
                    false
                }
            }
            "GROUP_AT_MESSAGE_CREATE", "GROUP_MESSAGE_CREATE" -> {
                val atMe = type == "GROUP_AT_MESSAGE_CREATE"
                val groupOpenId = data.optString("group_openid")
                val author = data.optJSONObject("author")
                val memberOpenId = author?.optString("member_openid").orEmpty()
                    .ifEmpty { data.optString("group_member_openid") }
                val memberName = listOf(
                    author?.optString("username").orEmpty(),
                    author?.optString("nickname").orEmpty(),
                    author?.optString("member_name").orEmpty(),
                    data.optString("member_name")
                ).firstOrNull { it.isNotBlank() }?.trim()?.take(80)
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
                    memberName = memberName,
                    content = content,
                    msgId = msgId,
                    images = images,
                    atMe = atMe,
                    seq = seq
                )
                return try {
                    onGroupMessage(message)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onStatus("处理群消息失败：${e.message}")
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
                    try {
                        onFriendAdded(openId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        onStatus("处理好友事件失败：${e.message}")
                    }
                }
                return persistSeq(seq)
            }
            "C2C_MSG_REJECT" -> onStatus("主人关闭了主动消息")
            "C2C_MSG_RECEIVE" -> onStatus("主人允许主动消息")
            else -> Unit
        }
        return persistSeq(seq)
    }

    private suspend fun persistSeq(seq: Long?): Boolean {
        if (seq == null) return true
        return try {
            onGatewaySeq(seq)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onStatus("序号持久化失败：${e.message}")
            false
        }
    }

    private suspend fun persistSession(session: HerQqGatewaySession): Boolean =
        try {
            onGatewaySession(session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onStatus("Gateway 会话持久化失败：${e.message}")
            false
        }

    internal fun currentLastSeqForTest(): Long? = lastSeq

    private fun updateLocalSeq(seq: Long) {
        lastSeq = seq
        currentSession = currentSession?.copy(
            lastSeq = seq,
            updatedAt = nowMs()
        )
    }

    internal fun currentSessionForTest(): HerQqGatewaySession? = currentSession

    internal fun currentHeartbeatPendingForTest(): Long = heartbeatAckPendingSince

    private fun forceReconnect(myGeneration: Int) {
        if (myGeneration != generation) return
        heartbeatJob?.cancel()
        heartbeatAckPendingSince = 0L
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

    private suspend fun acquireToken(force: Boolean = false): String =
        tokenProvider?.invoke(force) ?: fetchToken(force)

    private suspend fun acquireGateway(accessToken: String): String =
        gatewayProvider?.invoke(accessToken) ?: fetchGateway(accessToken)

    private suspend fun fetchToken(force: Boolean = false): String {
        if (!force && token.isNotBlank() && nowMs() < tokenExpiresAt - 60_000) {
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
        tokenExpiresAt = nowMs() + json.optLong("expires_in", 7200L) * 1000L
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
            acquireToken()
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
                acquireToken(force = true)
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
            acquireToken()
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
                acquireToken(force = true)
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
