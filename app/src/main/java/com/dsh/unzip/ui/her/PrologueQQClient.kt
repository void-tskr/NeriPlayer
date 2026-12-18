package com.dsh.unzip.ui.her

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.util.Collections
import java.util.concurrent.TimeUnit

internal data class QqIncomingMessage(
    val openId: String,
    val content: String,
    val msgId: String,
    val images: List<String> = emptyList()
)

internal data class QqGroupIncomingMessage(
    val groupOpenId: String,
    val memberOpenId: String,
    val content: String,
    val msgId: String,
    val images: List<String> = emptyList(),
    /** true = 群里 @ 了她；false = 全量群消息（未 @）。 */
    val atMe: Boolean = true
)

/**
 * QQ 官方机器人（WebSocket 收、HTTPS 发）。不接个人 QQ、不碰 QQ 空间。
 * 私聊 + 群聊仅 @ 回复；图片/表情附件转成多模态输入。
 */
internal class PrologueQQClient(
    private val appId: String,
    private val appSecret: String,
    private val scope: CoroutineScope,
    private val onMessage: suspend (QqIncomingMessage) -> Unit,
    private val onGroupMessage: suspend (QqGroupIncomingMessage) -> Unit = {},
    private val onFriendAdded: suspend (String) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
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
    private val seen = Collections.synchronizedSet(LinkedHashSet<String>())

    @Volatile private var running = false
    @Volatile private var token = ""
    @Volatile private var tokenExpiresAt = 0L
    @Volatile private var lastSeq: Long? = null
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var generation = 0
    private var heartbeatIntervalMs = 45_000L

    fun start() {
        if (running) return
        running = true
        reconnectJob?.cancel()
        reconnectJob = scope.launch { connect() }
    }

    fun stop() {
        running = false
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
            val gateway = fetchGateway(access)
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
        reconnectJob = scope.launch {
            delay(5_000)
            connect()
        }
    }

    private fun listener(myGeneration: Int, accessToken: String): WebSocketListener =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatus("已连接，等待鉴权")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!running || myGeneration != generation) return
                runCatching { handlePayload(webSocket, text, accessToken) }
                    .onFailure { onStatus("解析消息失败：${it.message}") }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                onStatus("连接关闭：$code")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                heartbeatJob?.cancel()
                scheduleReconnect(myGeneration)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStatus("连接断开：${t.message ?: "未知错误"}")
                heartbeatJob?.cancel()
                scheduleReconnect(myGeneration)
            }
        }

    private fun handlePayload(webSocket: WebSocket, text: String, accessToken: String) {
        val root = JSONObject(text)
        val op = root.optInt("op", -1)
        if (op == 0 && root.optString("t") == "READY") {
            onStatus("ready")
            return
        }
        root.optLong("s").takeIf { root.has("s") }?.let { lastSeq = it }
        when (op) {
            10 -> {
                heartbeatIntervalMs = root.optJSONObject("d")?.optLong("heartbeat_interval", 45_000L)
                    ?.coerceAtLeast(10_000L) ?: 45_000L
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
                startHeartbeat(webSocket)
            }
            0 -> {
                val type = root.optString("t")
                val data = root.optJSONObject("d")
                if (data != null) {
                    handleDispatch(type, data, root.optString("id"))
                }
            }
            7 -> onStatus("平台要求重连")
            9 -> onStatus("会话失效")
        }
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && running) {
                delay(heartbeatIntervalMs)
                val seq = lastSeq
                val heartbeat = JSONObject().apply {
                    put("op", 1)
                    put("d", seq ?: JSONObject.NULL)
                }
                webSocket.send(heartbeat.toString())
            }
        }
    }

    private fun handleDispatch(type: String, data: JSONObject, eventId: String) {
        val dedupeKey = eventId.ifEmpty { data.optString("id") }
        if (dedupeKey.isNotEmpty() && !seen.add(dedupeKey)) return
        if (seen.size > 200) {
            synchronized(seen) {
                val iterator = seen.iterator()
                repeat((seen.size - 100).coerceAtLeast(0)) {
                    if (iterator.hasNext()) {
                        iterator.next()
                        iterator.remove()
                    }
                }
            }
        }
        when (type) {
            "C2C_MESSAGE_CREATE" -> {
                val author = data.optJSONObject("author")
                val openId = author?.optString("user_openid").orEmpty()
                    .ifEmpty { data.optString("user_openid") }
                val msgId = data.optString("id")
                val images = findImages(data)
                val content = messageText(data, images, stripMentions = false)
                if (openId.isNotBlank() && content.isNotBlank() && msgId.isNotBlank()) {
                    scope.launch {
                        runCatching {
                            onMessage(QqIncomingMessage(openId, content, msgId, images))
                        }.onFailure { onStatus("处理消息失败：${it.message}") }
                    }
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
                if (
                    groupOpenId.isNotBlank() &&
                    content.isNotBlank() &&
                    msgId.isNotBlank()
                ) {
                    scope.launch {
                        runCatching {
                            onGroupMessage(
                                QqGroupIncomingMessage(
                                    groupOpenId = groupOpenId,
                                    memberOpenId = memberOpenId,
                                    content = content,
                                    msgId = msgId,
                                    images = images,
                                    atMe = atMe
                                )
                            )
                        }.onFailure { onStatus("处理群消息失败：${it.message}") }
                    }
                }
            }
            "FRIEND_ADD" -> {
                val openId = data.optString("openid").ifEmpty {
                    data.optString("user_openid").ifEmpty {
                        data.optJSONObject("author")?.optString("union_openid").orEmpty()
                    }
                }
                if (openId.isNotBlank()) {
                    scope.launch {
                        runCatching { onFriendAdded(openId) }
                            .onFailure { onStatus("处理好友事件失败：${it.message}") }
                    }
                }
            }
            "C2C_MSG_REJECT" -> onStatus("主人关闭了主动消息")
            "C2C_MSG_RECEIVE" -> onStatus("主人允许主动消息")
        }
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
            .url("https://api.bot.qq.com/app/getAppAccessToken")
            .post(body.toRequestBody(jsonType))
            .build()
        val responseText = withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { it.body?.string().orEmpty() }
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
            .url("https://api.bot.qq.com/gateway")
            .header("Authorization", "QQBot $accessToken")
            .build()
        val responseText = withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { it.body?.string().orEmpty() }
        }
        val url = runCatching { JSONObject(responseText).optString("url") }.getOrNull().orEmpty()
        return url.ifBlank { "wss://api.bot.qq.com/websocket/" }
    }

    /**
     * 发私聊。传 [msgId] 即被动回复；不传就是主动消息（受 QQ 平台开关和频率限制）。
     */
    suspend fun sendPrivate(
        openUserId: String,
        content: String,
        msgId: String? = null,
        seq: Int = 1
    ): Boolean {
        if (openUserId.isBlank() || content.isBlank()) return false
        var access = fetchToken()
        var response = postPrivate(access, openUserId, content, msgId, seq)
        if (response.code == 401) {
            access = fetchToken(force = true)
            response = postPrivate(access, openUserId, content, msgId, seq)
        }
        val ok = response.bodyText.contains("\"id\"")
        if (!ok) onStatus("QQ 发送失败：${response.bodyText.take(160)}")
        return ok
    }

    /** 群聊被动回复：只回复群里被 @ 的那条消息。 */
    suspend fun sendGroup(
        groupOpenId: String,
        content: String,
        msgId: String? = null,
        seq: Int = 1
    ): Boolean {
        if (groupOpenId.isBlank() || content.isBlank()) return false
        var access = fetchToken()
        var response = postGroup(access, groupOpenId, content, msgId, seq)
        if (response.code == 401) {
            access = fetchToken(force = true)
            response = postGroup(access, groupOpenId, content, msgId, seq)
        }
        val ok = response.bodyText.contains("\"id\"")
        if (!ok) onStatus("群消息发送失败：${response.bodyText.take(160)}")
        return ok
    }

    private data class PostResult(val code: Int, val bodyText: String)

    private suspend fun postGroup(
        accessToken: String,
        groupOpenId: String,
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
            .url("https://api.bot.qq.com/v2/groups/$groupOpenId/messages")
            .header("Authorization", "QQBot $accessToken")
            .post(body.toRequestBody(jsonType))
            .build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                PostResult(response.code, response.body?.string().orEmpty())
            }
        }
    }

    private suspend fun postPrivate(
        accessToken: String,
        openUserId: String,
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
            .url("https://api.bot.qq.com/v2/users/$openUserId/messages")
            .header("Authorization", "QQBot $accessToken")
            .post(body.toRequestBody(jsonType))
            .build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                PostResult(response.code, response.body?.string().orEmpty())
            }
        }
    }
}
