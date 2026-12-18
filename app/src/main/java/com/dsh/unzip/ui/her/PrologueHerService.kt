package com.dsh.unzip.ui.her

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * “她在线上”：QQ 官方机器人收发 + 序内主动提醒 + 夜间日记。
 * 只有用户在「设定 → 保持在线」打开时才运行。
 */
class PrologueHerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val chatMutex = Mutex()
    private var qqClient: PrologueQQClient? = null
    private var loopJob: Job? = null
    private var started = false
    /** QQ 群聊独立临时上下文：每群只保留内存上下文和独立临时状态，绝不写入私聊。 */
    private val groupBuffers = mutableMapOf<String, MutableList<HerChatMessage>>()
    private val groupStates = mutableMapOf<String, HerDynamicState>()

    private val prefs by lazy { getSharedPreferences("prologue_her_service", Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startForegroundCompat("她", "在序里")
        started = true
        loopJob = scope.launch {
            runRuntime()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            loopJob = scope.launch { runRuntime() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        qqClient?.stop()
        qqClient = null
        loopJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private suspend fun runRuntime() {
        val state = PrologueHerStore.load(this)
        val secrets = PrologueHerStore.loadSecrets(this)
        refreshVectors(state)
        if (state.settings.backgroundEnabled) {
            updateOnlineNotification("在序里")
            startQqIfNeeded(state, secrets)
        }
        while (scope.isActive) {
            delay(5 * 60_000L)
            runPeriodicTasks()
        }
    }

    private suspend fun refreshVectors(state: HerState) {
        val cache = PrologueHerStore.loadVectors(this)
        PrologueHerStores.vectorCache = PrologueHerVector.validate(
            cache,
            state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        )
    }

    private suspend fun startQqIfNeeded(state: HerState, secrets: HerSecrets) {
        val qq = state.settings.qq
        if (!qq.enabled || qq.appId.isBlank() || secrets.qqAppSecret.isBlank()) return
        qqClient?.stop()
        val client = PrologueQQClient(
            appId = qq.appId,
            appSecret = secrets.qqAppSecret,
            scope = scope,
            onMessage = { message -> handleIncoming(message) },
            onGroupMessage = { message -> handleGroupIncoming(message) },
            onFriendAdded = { openId -> handleFriendAdded(openId) },
            onStatus = { _ -> }
        )
        qqClient = client
        client.start()
    }

    private suspend fun handleFriendAdded(openId: String) {
        chatMutex.withLock {
            val state = PrologueHerStore.load(this)
            if (state.settings.qq.ownerOpenId.isBlank()) {
                PrologueHerStore.save(
                    this,
                    state.copy(settings = state.settings.copy(qq = state.settings.qq.copy(ownerOpenId = openId)))
                )
            }
        }
    }

    private data class ReplyOutcome(
        val text: String,
        val dynamicState: HerDynamicState,
        val usedMemoryIds: Set<String> = emptySet(),
        val usedEventIds: Set<String> = emptySet(),
        val usedSampleIds: Set<String> = emptySet()
    )

    /** 私聊：1 次 Query Embedding + 2 次 LLM；成功才提交动态状态。 */
    private suspend fun generatePrivateReply(
        state: HerState,
        secrets: HerSecrets,
        query: String,
        images: List<String>
    ): ReplyOutcome? {
        val now = System.currentTimeMillis()
        val queryVector = if (PrologueHerAi.requiresEmbedding(state)) {
            PrologueHerVector.embed(state, secrets.apiKey, query)
        } else null
        val history = state.messages.takeLast(HER_CHAT_CONTEXT_TURNS)
        val recall = PrologueHerRetrieval.recall(state, query, queryVector)
        val decision = PrologueHerAi.decide(
            state = state,
            apiKey = secrets.apiKey,
            query = query,
            history = history,
            dynamic = state.dynamicState,
            recall = recall
        )
        val projected = PrologueHerStateEngine.project(state.dynamicState, decision, now)
        val samples = PrologueHerRetrieval.selectSamples(state, query, decision, queryVector)
        val messages = PrologueHerAi.buildFormalMessages(
            state = state,
            query = query,
            userImages = images,
            history = history,
            dynamic = projected,
            recall = recall,
            samples = samples,
            decision = decision
        )
        val builder = StringBuilder()
        PrologueHerAi.streamFormalReply(state, secrets.apiKey, messages).collect { builder.append(it) }
        val text = builder.toString().trim()
        if (text.isEmpty()) return null
        return ReplyOutcome(
            text = text,
            dynamicState = PrologueHerStateEngine.commit(projected, System.currentTimeMillis()),
            usedMemoryIds = recall.memories.map { it.id }.toSet(),
            usedEventIds = recall.events.map { it.id }.toSet(),
            usedSampleIds = samples.map { it.id }.toSet()
        )
    }

    private suspend fun handleIncoming(message: QqIncomingMessage) {
        chatMutex.withLock {
            val state = PrologueHerStore.load(this)
            val secrets = PrologueHerStore.loadSecrets(this)
            val qq = state.settings.qq
            if (!qq.enabled) return
            var current = state
            if (current.settings.qq.ownerOpenId.isBlank()) {
                current = current.copy(
                    settings = current.settings.copy(qq = current.settings.qq.copy(ownerOpenId = message.openId))
                )
                PrologueHerStore.save(this, current)
            }
            if (current.settings.qq.ownerOpenId != message.openId) return
            val content = message.content.trim()
            if (content.isBlank()) return
            val base = current
            val userMessage = HerChatMessage(
                role = "user",
                content = content,
                source = "qq",
                images = message.images
            )
            current = current.withMessage(userMessage)
            PrologueHerStore.save(this, current)

            val outcome = if (!PrologueHerAi.isConfigured(base)) {
                null
            } else {
                try {
                    generatePrivateReply(base, secrets, content, message.images)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
            val reply = outcome?.text?.ifBlank { "我刚刚走神了，你再跟我说一遍？" }
                ?: if (!PrologueHerAi.isConfigured(base)) {
                    "我现在还没接通模型，等她在序里设置好再聊。"
                } else {
                    "我现在有点没回过神来…"
                }
            if (outcome != null) {
                val successAt = System.currentTimeMillis()
                current = current.copy(
                    dynamicState = outcome.dynamicState,
                    memories = current.memories.map {
                        if (it.id in outcome.usedMemoryIds) it.copy(lastUsedAt = successAt, updatedAt = successAt)
                        else it
                    },
                    events = current.events.map {
                        if (it.id in outcome.usedEventIds) it.copy(updatedAt = successAt) else it
                    },
                    dialogueSamples = current.dialogueSamples.map {
                        if (it.id in outcome.usedSampleIds) it.copy(lastUsedAt = successAt) else it
                    }
                )
            }
            current = current.withMessage(
                HerChatMessage(role = "assistant", content = reply, source = "qq")
            )
            PrologueHerStore.save(this, current)
            qqClient?.sendPrivate(message.openId, reply, message.msgId)
        }
    }

    /**
     * QQ 群聊：独立临时 dynamic state + 群上下文；不读私聊记忆/日记/事件，不写私聊。
     * 支持 @ 回复、全量群消息缓存、未 @ 时按频率主动接话。
     */
    private suspend fun handleGroupIncoming(message: QqGroupIncomingMessage) {
        chatMutex.withLock {
            var state = PrologueHerStore.load(this)
            val secrets = PrologueHerStore.loadSecrets(this)
            val qq = state.settings.qq
            if (!qq.enabled || !qq.groupEnabled) return
            val whitelist = qq.groupWhitelist
                .split(',', '，', ' ', '\n')
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (whitelist.isEmpty()) {
                // 只在被 @ 时自动绑定；全量消息不主动绑定陌生群。
                if (!message.atMe) return
                state = state.copy(
                    settings = state.settings.copy(qq = qq.copy(groupWhitelist = message.groupOpenId))
                )
                PrologueHerStore.save(this, state)
            } else if (message.groupOpenId !in whitelist) {
                return
            }
            if (!message.atMe) {
                if (!qq.groupAllMessages || !qq.groupActiveEnabled) return
            }
            val content = message.content.trim()
            if (content.isBlank()) return
            val contextLimit = qq.groupContextSize.coerceIn(4, 60)
            val buffer = groupBuffers.getOrPut(message.groupOpenId) { mutableListOf() }
            val cutoff = System.currentTimeMillis() - 30 * 60_000L
            buffer.removeAll { it.createdAt < cutoff }
            while (buffer.size > contextLimit) buffer.removeAt(0)
            val history = buffer.toList()
            buffer += HerChatMessage(
                role = "user",
                content = content,
                source = "group",
                images = message.images
            )
            while (buffer.size > contextLimit + 2) buffer.removeAt(0)

            val shouldRespond = if (message.atMe) {
                true
            } else {
                groupProactiveAllowed(qq, message.groupOpenId)
            }
            if (!shouldRespond) return

            val groupDynamic = groupStates[message.groupOpenId] ?: HerDynamicState()
            val reply: String
            val FALLBACK = "我现在有点没回过神来…"
            if (!PrologueHerAi.isConfigured(state)) {
                reply = "我现在还没接通模型，等她在序里设置好再聊。"
            } else {
                reply = try {
                    val decision = PrologueHerAi.decide(
                        state = state,
                        apiKey = secrets.apiKey,
                        query = content,
                        history = history,
                        dynamic = groupDynamic,
                        recall = HerRecall()
                    )
                    val projected = PrologueHerStateEngine.project(groupDynamic, decision)
                    // 群聊不注入任何私聊记忆/事件/风格样本。
                    val messages = PrologueHerAi.buildFormalMessages(
                        state = state,
                        query = content,
                        userImages = message.images,
                        history = history,
                        dynamic = projected,
                        recall = HerRecall(),
                        samples = emptyList(),
                        decision = decision
                    )
                    val builder = StringBuilder()
                    PrologueHerAi.streamFormalReply(state, secrets.apiKey, messages)
                        .collect { builder.append(it) }
                    val text = builder.toString().trim()
                    if (text.isNotBlank()) {
                        groupStates[message.groupOpenId] = PrologueHerStateEngine.commit(projected)
                        text
                    } else FALLBACK
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    FALLBACK
                }
            }
            buffer += HerChatMessage(role = "assistant", content = reply, source = "group")
            while (buffer.size > contextLimit + 2) buffer.removeAt(0)
            val msgId = if (message.atMe) message.msgId else null
            qqClient?.sendGroup(message.groupOpenId, reply, msgId)
            if (!message.atMe) {
                markGroupProactive(message.groupOpenId)
            }
        }
    }

    private fun groupKey(groupOpenId: String): String = groupOpenId.hashCode().toUInt().toString(16)

    private fun groupProactiveAllowed(qq: HerQQConfig, groupOpenId: String): Boolean {
        val key = groupKey(groupOpenId)
        val now = System.currentTimeMillis()
        val intervalMs = qq.groupActiveIntervalMinutes
            .coerceIn(1, 24 * 60) * 60_000L
        if (now - prefs.getLong("group_last_$key", 0L) < intervalMs) return false
        val today = LocalDate.now().toString()
        val count = prefs.getInt("group_count_${key}_$today", 0)
        return count < qq.groupActiveDailyLimit.coerceIn(1, 100)
    }

    private fun markGroupProactive(groupOpenId: String) {
        val key = groupKey(groupOpenId)
        val today = LocalDate.now().toString()
        val countKey = "group_count_${key}_$today"
        val count = prefs.getInt(countKey, 0)
        prefs.edit()
            .putLong("group_last_$key", System.currentTimeMillis())
            .putInt(countKey, count + 1)
            .apply()
    }

    private suspend fun runPeriodicTasks() {
        val state = PrologueHerStore.load(this)
        val secrets = PrologueHerStore.loadSecrets(this)
        if (!state.settings.backgroundEnabled) {
            stopSelf()
            return
        }
        maybeAutoDiary(state, secrets)
        maybeProactive(state, secrets)
    }

    private suspend fun maybeAutoDiary(state: HerState, secrets: HerSecrets) {
        val now = java.time.ZonedDateTime.now()
        if (now.hour < 22) return
        val today = now.toLocalDate().toString()
        if (state.diaries.any { it.date == today }) return
        if (prefs.getString(KEY_DIARY_ATTEMPT, null) == today) return
        if (!PrologueHerAi.isConfigured(state) || !state.settings.qq.enabled && !state.settings.cloud.enabled) return
        prefs.edit().putString(KEY_DIARY_ATTEMPT, today).apply()
        val dayMessages = state.messages.filter {
            Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()).toLocalDate().toString() == today
        }.ifEmpty { state.messages.takeLast(12) }
        if (dayMessages.isEmpty()) return
        val transcript = dayMessages.joinToString("\n") {
            (if (it.role == "user") "用户" else state.persona.name.ifBlank { "她" }) + "：" + it.content
        }.take(10_000)
        val system = "你是${state.persona.name.ifBlank { "她" }}。请以她的第一人称写一篇简短自然的日记，只输出正文，不要标题和 Markdown。"
        val prompt = "日期：$today\n今天的聊天：\n$transcript\n\n请写今天的日记，约 150-300 字。"
        try {
            val content = PrologueHerAi.complete(state, secrets.apiKey, system, prompt, maxTokens = 900)
            if (content.isNotBlank()) {
                PrologueHerStore.save(
                    this,
                    state.copy(
                        diaries = (state.diaries.filterNot { it.date == today } + HerDiary(
                            date = today,
                            content = content
                        )).sortedByDescending { it.date }
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 日记失败不打扰；下一次不重复尝试，等用户手动写。
        }
    }

    private suspend fun maybeProactive(state: HerState, secrets: HerSecrets) {
        if (!state.settings.activeEnabled) return
        if (!PrologueHerAi.isConfigured(state)) return
        val now = java.time.ZonedDateTime.now()
        if (isQuietHour(now.hour, state.settings.activeQuietStart, state.settings.activeQuietEnd)) return
        val today = now.toLocalDate().toString()
        val count = if (prefs.getString(KEY_PROACTIVE_DATE, null) == today) {
            prefs.getInt(KEY_PROACTIVE_COUNT, 0)
        } else 0
        val limit = state.settings.activeDailyLimit.coerceIn(1, 50)
        if (count >= limit) return
        val intervalMs = state.settings.activeIntervalMinutes
            .coerceIn(15, 24 * 60) * 60_000L
        val lastMessageAt = state.messages.lastOrNull()?.createdAt ?: 0L
        if (System.currentTimeMillis() - lastMessageAt < intervalMs) return
        val lastProactiveAt = prefs.getLong(KEY_LAST_PROACTIVE, 0L)
        if (System.currentTimeMillis() - lastProactiveAt < intervalMs) return
        val name = state.persona.name.ifBlank { "她" }
        val memories = state.memories.filter { it.supersededBy.isNullOrBlank() }
            .sortedByDescending { it.importance }.take(5)
            .joinToString("\n") { "- ${it.content}" }
        val recent = state.messages.takeLast(6).joinToString("\n") {
            (if (it.role == "user") "用户" else name) + "：" + it.content
        }
        val system = "你是$name。现在你想主动给用户发一条很短的消息。不要解释，不要提到自己是 AI，只输出这一句话。" +
            "只能使用下面给出的记忆和最近对话里确实存在的事；没有任何具体事由时，只发一句自然的问候，" +
            "不要编造过去发生的事、约定或共同经历。"
        val prompt = buildString {
            append("现在时间：").append(now.format(DateTimeFormatter.ofPattern("M月d日 HH:mm")))
            if (lastMessageAt > 0) {
                append("\n上次聊天：").append(
                    Instant.ofEpochMilli(lastMessageAt).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
                )
            }
            if (memories.isNotBlank()) append("\n你记得的事：\n").append(memories)
            if (recent.isNotBlank()) append("\n最近对话：\n").append(recent)
            append("\n请写一句主动消息，短一点，像突然想起他。")
        }
        val text = try {
            PrologueHerAi.complete(state, secrets.apiKey, system, prompt, temperature = 0.8, maxTokens = 200)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return
        }
        if (text.isBlank()) return
        val qq = state.settings.qq
        val canQq = qq.enabled && qq.ownerOpenId.isNotBlank() && qq.activeEnabled && qqClient != null
        val sentQq = if (canQq) {
            runCatching { qqClient?.sendPrivate(qq.ownerOpenId, text) == true }.getOrDefault(false)
        } else false
        if (!sentQq) {
            postMessageNotification(name, text)
        }
        PrologueHerStore.save(
            this,
            state.withMessage(
                HerChatMessage(
                    role = "assistant",
                    content = text,
                    source = if (sentQq) "qq" else "local",
                    proactive = true
                )
            )
        )
        prefs.edit()
            .putString(KEY_PROACTIVE_DATE, today)
            .putInt(KEY_PROACTIVE_COUNT, count + 1)
            .putLong(KEY_LAST_PROACTIVE, System.currentTimeMillis())
            .apply()
    }

    private fun isQuietHour(hour: Int, start: Int, end: Int): Boolean {
        val s = start.coerceIn(0, 23)
        val e = end.coerceIn(0, 23)
        return if (s == e) false else if (s > e) hour >= s || hour < e else hour in s until e
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ONLINE,
                "她在线",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "她会一直在线" }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MESSAGES,
                "她的主动消息",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "她主动来找你" }
        )
    }

    private fun startForegroundCompat(title: String, text: String) {
        val notification = buildOnlineNotification(title, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID_ONLINE,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID_ONLINE, notification)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun updateOnlineNotification(status: String) {
        val manager = getSystemService(NotificationManager::class.java)
        runCatching {
            // 常驻通知只显示稳定文案，QQ 握手/连接状态不暴露给用户。
            manager.notify(NOTIFICATION_ID_ONLINE, buildOnlineNotification("她", "在序里"))
        }
    }

    private fun buildOnlineNotification(title: String, text: String) =
        NotificationCompat.Builder(this, CHANNEL_ONLINE)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(launchAppIntent())
            .build()

    private fun postMessageNotification(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        runCatching {
            manager.notify(
                (System.currentTimeMillis() % 100000).toInt() + 1200,
                NotificationCompat.Builder(this, CHANNEL_MESSAGES)
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentTitle(title)
                    .setContentText(text.take(120))
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1000)))
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setContentIntent(launchAppIntent())
                    .build()
            )
        }
    }

    private fun launchAppIntent(): PendingIntent? {
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } ?: return null
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        private const val CHANNEL_ONLINE = "prologue_her_online"
        private const val CHANNEL_MESSAGES = "prologue_her_messages"
        private const val NOTIFICATION_ID_ONLINE = 8801
        private const val ACTION_START = "com.dsh.unzip.her.START"
        private const val ACTION_STOP = "com.dsh.unzip.her.STOP"
        private const val KEY_PROACTIVE_DATE = "proactive_date"
        private const val KEY_PROACTIVE_COUNT = "proactive_count"
        private const val KEY_LAST_PROACTIVE = "last_proactive"
        private const val KEY_DIARY_ATTEMPT = "diary_attempt"

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, PrologueHerService::class.java).setAction(ACTION_START)
                )
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, PrologueHerService::class.java))
            }
        }
    }
}
