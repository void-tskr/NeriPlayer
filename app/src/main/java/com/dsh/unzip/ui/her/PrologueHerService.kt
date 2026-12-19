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
    private val coordinator by lazy { PrologueHerRuntime.coordinator(this) }
    private val scopeResolver by lazy { PrologueHerScopeResolver(coordinator) }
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
        val state = when (val result = coordinator.load()) {
            is HerStateReadResult.Success -> result.state
            HerStateReadResult.NotFound -> HerState()
            else -> {
                updateOnlineNotification("读取数据失败：" + result.describeFailure())
                stopSelf()
                return
            }
        }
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
        // Stage 2: 不再通过普通 update 自动认领 ownerOpenId。
        // 旧 ownerOpenId 只迁移为 LEGACY_PENDING_VERIFICATION；正式配对由 Stage 4 管理流程完成。
        openId.length
    }

    private data class ReplyOutcome(
        val text: String,
        val decision: HerDecision,
        val dynamicState: HerDynamicState,
        val usedMemoryIds: Set<String> = emptySet(),
        val usedEventIds: Set<String> = emptySet(),
        val usedSampleIds: Set<String> = emptySet()
    )

    /** 私聊：1 次 Query Embedding + 2 次 LLM；成功才提交动态状态。 */
    private suspend fun generatePrivateReply(
        state: HerState,
        access: HerAccessContext,
        secrets: HerSecrets,
        query: String,
        images: List<String>,
        trace: HerDebugTrace? = null
    ): ReplyOutcome? {
        val now = System.currentTimeMillis()
        fun addPhase(phase: HerDebugPhase) {
            trace?.let { it.phases = it.phases + phase }
        }
        var currentStage = "embedding"
        trace?.let {
            it.promptVersion = HER_PROMPT_VERSION
            it.chatModel = state.settings.cloud.model
            it.decisionModel = state.settings.cloud.decisionModel.trim()
                .ifBlank { state.settings.cloud.model }
            it.embeddingModel = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
            it.stateProjected = null
        }
        try {
            val embeddingStarted = System.currentTimeMillis()
            val embedding = if (PrologueHerAi.requiresEmbedding(state)) {
                PrologueHerVector.embedDetailed(state, secrets.apiKey, query)
            } else {
                HerEmbeddingCall(
                    requested = false,
                    success = false,
                    durationMs = 0L,
                    model = state.settings.cloud.embeddingModel
                )
            }
            val queryVector = embedding.vector
            addPhase(
                HerDebugPhase(
                    name = "embedding",
                    startedAt = embeddingStarted,
                    durationMs = embedding.durationMs,
                    success = embedding.success,
                    error = embedding.error,
                    degraded = embedding.requested && !embedding.success,
                    detail = if (!embedding.requested) "未请求" else embedding.model
                )
            )
            currentStage = "retrieval"
            val recallStarted = System.currentTimeMillis()
            val history = state.contextMessages(access).takeLast(HER_CHAT_CONTEXT_TURNS)
            val recall = PrologueHerRetrieval.recall(state, access, query, queryVector)
            addPhase(
                HerDebugPhase(
                    name = "retrieval",
                    startedAt = recallStarted,
                    durationMs = System.currentTimeMillis() - recallStarted,
                    success = true,
                    detail = "memories=${recall.memories.size}, events=${recall.events.size}"
                )
            )
            currentStage = "decision"
            val decisionCall = PrologueHerAi.decideDetailed(
                state = state,
                apiKey = secrets.apiKey,
                query = query,
                history = history,
                dynamic = state.dynamicState,
                recall = recall
            )
            val decision = decisionCall.decision
            addPhase(
                HerDebugPhase(
                    name = "decision_llm",
                    startedAt = System.currentTimeMillis() - decisionCall.durationMs,
                    durationMs = decisionCall.durationMs,
                    success = decisionCall.llmSuccess && decisionCall.parseValid,
                    error = decisionCall.error,
                    degraded = !decisionCall.llmSuccess || !decisionCall.parseValid ||
                        decisionCall.warnings.isNotEmpty(),
                    detail = when {
                        !decisionCall.llmSuccess || !decisionCall.parseValid -> "使用默认决策"
                        decisionCall.warnings.isNotEmpty() ->
                            "JSON 有效，warnings=${decisionCall.warnings.size}"
                        else -> "JSON 有效"
                    }
                )
            )
            val projected = PrologueHerStateEngine.project(state.dynamicState, decision, now)
            val effectiveRecall = if (decision.recall) recall else HerRecall()
            trace?.let {
                it.decision = decision.toDebugDecision()
                it.decisionRequest = decisionCall.request.map { message -> message.toDebugMessage() }
                it.decisionRaw = decisionCall.raw
                it.decisionFallback = !decisionCall.llmSuccess || !decisionCall.parseValid
                it.decisionWarnings = decisionCall.warnings
                it.stateProjected = projected
                it.recall = HerDebugRecall(
                    memories = effectiveRecall.memories,
                    events = effectiveRecall.events
                )
            }
            currentStage = "sample_selection"
            val selectionStarted = System.currentTimeMillis()
            val selection = PrologueHerRetrieval.chooseSamples(
                state = state,
                access = access,
                query = query,
                decision = decision,
                queryVector = queryVector,
                debug = state.settings.debug
            )
            val samples = selection.injected
            addPhase(
                HerDebugPhase(
                    name = "sample_selection",
                    startedAt = selectionStarted,
                    durationMs = System.currentTimeMillis() - selectionStarted,
                    success = true,
                    degraded = selection.fixedMissing.isNotEmpty(),
                    detail = buildString {
                        append("mode=").append(state.settings.debug.mode)
                        append(", injected=").append(selection.injected.size)
                        append(", candidates=").append(selection.candidates.size)
                        if (selection.fixedMissing.isNotEmpty()) {
                            append(", fixedMissing=").append(selection.fixedMissing.joinToString(","))
                        }
                    }
                )
            )
            trace?.let {
                it.sampleCandidates = selection.candidates
                it.injectedSamples = selection.injected.map { sample -> sample.toDebugSample() }
                it.fixedSampleRequested = selection.fixedRequested
                it.fixedSampleMissing = selection.fixedMissing
            }
            currentStage = "build_request"
            val messages = PrologueHerAi.buildFormalMessages(
                state = state,
                query = query,
                userImages = images,
                history = history,
                dynamic = projected,
                recall = effectiveRecall,
                samples = samples,
                decision = decision
            )
            trace?.let {
                it.generationRequest = HerDebugGenerationRequest(
                    promptVersion = HER_PROMPT_VERSION,
                    persona = state.persona.toDebugPersona(),
                    dynamicState = projected,
                    memories = effectiveRecall.memories,
                    events = effectiveRecall.events,
                    samples = samples.map { sample -> sample.toDebugSample() },
                    context = history.map { message -> message.toDebugMessage() },
                    decision = decision.toDebugDecision(),
                    messages = messages.map { message -> message.toDebugMessage() },
                    imageCount = images.size
                )
            }
            currentStage = "generation"
            val generationStarted = System.currentTimeMillis()
            var firstTokenMs: Long? = null
            val builder = StringBuilder()
            try {
                PrologueHerAi.streamFormalReply(state, secrets.apiKey, messages).collect { delta ->
                    if (firstTokenMs == null) {
                        firstTokenMs = System.currentTimeMillis() - generationStarted
                    }
                    builder.append(delta)
                }
            } catch (e: Throwable) {
                addPhase(
                    HerDebugPhase(
                        name = "generation_llm",
                        startedAt = generationStarted,
                        durationMs = System.currentTimeMillis() - generationStarted,
                        success = false,
                        error = e.message ?: "生成请求失败",
                        firstTokenMs = firstTokenMs
                    )
                )
                trace?.let {
                    it.reply = builder.toString().trim()
                    it.replyPartial = it.reply.isNotBlank()
                }
                throw e
            }
            val text = builder.toString().trim()
            addPhase(
                HerDebugPhase(
                    name = "generation_llm",
                    startedAt = generationStarted,
                    durationMs = System.currentTimeMillis() - generationStarted,
                    success = text.isNotEmpty(),
                    error = if (text.isEmpty()) "模型没有返回内容" else null,
                    firstTokenMs = firstTokenMs
                )
            )
            trace?.let { it.reply = text }
            if (text.isEmpty()) return null
            return ReplyOutcome(
                text = text,
                decision = decision,
                dynamicState = PrologueHerStateEngine.commit(projected, System.currentTimeMillis()),
                usedMemoryIds = effectiveRecall.memories.map { it.id }.toSet(),
                usedEventIds = effectiveRecall.events.map { it.id }.toSet(),
                usedSampleIds = samples.map { it.id }.toSet()
            )
        } catch (e: CancellationException) {
            trace?.let {
                it.status = "cancelled"
                it.failureStage = it.failureStage ?: currentStage
                it.stateCommitted = false
                it.replyPartial = it.reply.isNotBlank()
            }
            throw e
        } catch (e: Throwable) {
            trace?.let {
                it.status = "failed"
                it.failureStage = it.failureStage ?: currentStage
                it.error = it.error ?: (e.message ?: "生成失败")
                it.stateCommitted = false
            }
            throw e
        }
    }

    private suspend fun handleIncoming(message: QqIncomingMessage) {
        chatMutex.withLock {
            val state = when (val result = coordinator.snapshot()) {
                is HerStateReadResult.Success -> result.state
                else -> return
            }
            val secrets = PrologueHerStore.loadSecrets(this)
            val qq = state.settings.qq
            if (!qq.enabled) return
            var current = state
            val access = (scopeResolver.resolve(
                current.characterInstanceId,
                HER_CHANNEL_QQ_PRIVATE,
                message.openId
            ) as? HerScopeResolution.Granted)?.access ?: return@withLock
            val content = message.content.trim()
            if (content.isBlank()) return
            val base = current
            val debugConfig = base.settings.debug
            val trace = if (debugConfig.enabled) {
                HerDebugTrace(
                    traceId = PrologueHerDebugStore.newTraceId(),
                    startedAt = System.currentTimeMillis(),
                    channel = "qq",
                    mode = debugConfig.mode,
                    promptVersion = HER_PROMPT_VERSION,
                    chatModel = base.settings.cloud.model,
                    decisionModel = base.settings.cloud.decisionModel.trim()
                        .ifBlank { base.settings.cloud.model },
                    embeddingModel = base.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" },
                    userInput = content,
                    contextBefore = base.contextMessages(access)
                        .takeLast(HER_CHAT_CONTEXT_TURNS)
                        .map { it.toDebugMessage() },
                    dynamicStateBefore = base.dynamicState
                )
            } else null
            val userMessage = HerChatMessage(
                role = "user",
                content = content,
                source = "qq",
                images = message.images
            )
            try {
                val userCommit = coordinator.updateWithAccess(
                    access = access,
                    reason = "qq.user"
                ) { currentState, _ -> currentState.withMessage(userMessage) }
                if (userCommit !is HerStateCommitResult.Committed) {
                    trace?.let {
                        it.status = "failed"
                        it.failureStage = "persist"
                        it.error = "用户消息保存失败"
                        it.stateCommitted = false
                    }
                    return@withLock
                }
                current = userCommit.state
                val configured = PrologueHerAi.isConfigured(base)
                var outcome: ReplyOutcome? = null
                if (!configured) {
                    trace?.let {
                        it.status = "failed"
                        it.failureStage = "config"
                        it.error = "AI 未启用"
                    }
                } else {
                    outcome = try {
                        generatePrivateReply(base, access, secrets, content, message.images, trace)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        trace?.let {
                            if (it.status == "running") it.status = "failed"
                            if (it.failureStage == null) it.failureStage = "generation"
                            if (it.error == null) it.error = e.message ?: "生成失败"
                            it.stateCommitted = false
                        }
                        null
                    }
                }
                val reply = outcome?.text?.ifBlank { "我刚刚走神了，你再跟我说一遍？" }
                    ?: if (!configured) {
                        "我现在还没接通模型，等她在序里设置好再聊。"
                    } else {
                        "我现在有点没回过神来…"
                    }
                val successAt = System.currentTimeMillis()
                val assistant = HerChatMessage(role = "assistant", content = reply, source = "qq")
                val replyOutcome = outcome
                val finalCommit = coordinator.updateWithAccess(
                    access = access,
                    reason = "qq.reply"
                ) { latest, currentAccess ->
                    var next = latest
                    if (replyOutcome != null) {
                        val latestProjected = PrologueHerStateEngine.project(
                            latest.dynamicState,
                            replyOutcome.decision,
                            successAt
                        )
                        val committedState = PrologueHerStateEngine.commit(latestProjected, successAt)
                        next = next.copy(
                            dynamicState = committedState,
                            memories = next.memories.map {
                                if (it.id in replyOutcome.usedMemoryIds &&
                                    it.scopeId == currentAccess.scopeId
                                ) {
                                    it.copy(lastUsedAt = successAt, updatedAt = successAt)
                                } else it
                            },
                            events = next.events.map {
                                if (it.id in replyOutcome.usedEventIds &&
                                    it.scopeId == currentAccess.scopeId
                                ) {
                                    it.copy(updatedAt = successAt)
                                } else it
                            },
                            dialogueSamples = next.dialogueSamples.map {
                                if (it.id in replyOutcome.usedSampleIds &&
                                    it.scopeId == currentAccess.scopeId
                                ) {
                                    it.copy(lastUsedAt = successAt)
                                } else it
                            }
                        )
                    }
                    next.withMessage(assistant)
                }
                if (finalCommit is HerStateCommitResult.Committed) {
                    current = finalCommit.state
                    trace?.let {
                        it.reply = reply
                        it.stateCommitted = true
                        it.stateAfterCommit = finalCommit.state.dynamicState
                        if (replyOutcome != null) {
                            it.usedMemoryIds = replyOutcome.usedMemoryIds.toList()
                            it.usedEventIds = replyOutcome.usedEventIds.toList()
                            it.usedSampleIds = replyOutcome.usedSampleIds.toList()
                            it.status = "completed"
                        } else if (it.status == "running") {
                            it.status = "failed"
                            if (it.failureStage == null) it.failureStage = "generation"
                            if (it.error == null) it.error = "未生成有效回复"
                        }
                    }
                    qqClient?.sendPrivate(message.openId, reply, message.msgId)
                } else {
                    trace?.let {
                        it.reply = reply
                        it.stateCommitted = false
                        it.status = "failed"
                        it.failureStage = "persist"
                        it.error = "回复保存失败，未发送"
                    }
                }
            } catch (e: CancellationException) {
                trace?.let {
                    it.status = "cancelled"
                    it.failureStage = it.failureStage ?: "generation"
                    it.stateCommitted = false
                }
                throw e
            } finally {
                trace?.let {
                    it.finishedAt = System.currentTimeMillis()
                    if (it.status == "running") {
                        it.status = "failed"
                        if (it.failureStage == null) it.failureStage = "generation"
                    }
                    PrologueHerDebugStore.recordAsync(this, it)
                }
            }
        }
    }

    /**
     * QQ 群聊：独立临时 dynamic state + 群上下文；不读私聊记忆/日记/事件，不写私聊。
     * 支持 @ 回复、全量群消息缓存、未 @ 时按频率主动接话。
     */
    private suspend fun handleGroupIncoming(message: QqGroupIncomingMessage) {
        chatMutex.withLock {
            var state = when (val result = coordinator.snapshot()) {
                is HerStateReadResult.Success -> result.state
                else -> return
            }
            val secrets = PrologueHerStore.loadSecrets(this)
            val qq = state.settings.qq
            if (!qq.enabled || !qq.groupEnabled) return
            val whitelist = qq.groupWhitelist
                .split(',', '，', ' ', '\n')
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (whitelist.isEmpty() || message.groupOpenId !in whitelist) {
                // Stage 2: 群消息不能再通过普通 update 自动写设置/白名单。
                // 群白名单由受控的设置管理接口写入。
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
            val debugConfig = state.settings.debug
            val trace = if (debugConfig.enabled) {
                HerDebugTrace(
                    traceId = PrologueHerDebugStore.newTraceId(),
                    startedAt = System.currentTimeMillis(),
                    channel = "group",
                    mode = debugConfig.mode,
                    promptVersion = HER_PROMPT_VERSION,
                    chatModel = state.settings.cloud.model,
                    decisionModel = state.settings.cloud.decisionModel.trim()
                        .ifBlank { state.settings.cloud.model },
                    embeddingModel = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" },
                    userInput = content,
                    contextBefore = history.map { it.toDebugMessage() },
                    dynamicStateBefore = groupDynamic
                )
            } else null
            fun groupPhase(phase: HerDebugPhase) {
                trace?.let { it.phases = it.phases + phase }
            }
            val FALLBACK = "我现在有点没回过神来…"
            try {
                groupPhase(
                    HerDebugPhase(
                        name = "embedding",
                        startedAt = System.currentTimeMillis(),
                        durationMs = 0L,
                        success = false,
                        detail = "群聊不执行私聊向量检索"
                    )
                )
                val reply: String
                if (!PrologueHerAi.isConfigured(state)) {
                    reply = "我现在还没接通模型，等她在序里设置好再聊。"
                    trace?.let {
                        it.status = "failed"
                        it.failureStage = "config"
                        it.error = "AI 未启用"
                        it.stateCommitted = false
                    }
                } else {
                    reply = try {
                        val decisionCall = PrologueHerAi.decideDetailed(
                            state = state,
                            apiKey = secrets.apiKey,
                            query = content,
                            history = history,
                            dynamic = groupDynamic,
                            recall = HerRecall()
                        )
                        val decision = decisionCall.decision
                        groupPhase(
                            HerDebugPhase(
                                name = "decision_llm",
                                startedAt = System.currentTimeMillis() - decisionCall.durationMs,
                                durationMs = decisionCall.durationMs,
                                success = decisionCall.llmSuccess && decisionCall.parseValid,
                                error = decisionCall.error,
                                degraded = !decisionCall.llmSuccess || !decisionCall.parseValid ||
                                    decisionCall.warnings.isNotEmpty(),
                                detail = when {
                                    !decisionCall.llmSuccess || !decisionCall.parseValid -> "使用默认决策"
                                    decisionCall.warnings.isNotEmpty() ->
                                        "JSON 有效，warnings=${decisionCall.warnings.size}"
                                    else -> "JSON 有效"
                                }
                            )
                        )
                        val projected = PrologueHerStateEngine.project(groupDynamic, decision)
                        trace?.let {
                            it.decision = decision.toDebugDecision()
                            it.decisionRequest = decisionCall.request.map { m -> m.toDebugMessage() }
                            it.decisionRaw = decisionCall.raw
                            it.decisionFallback = !decisionCall.llmSuccess || !decisionCall.parseValid
                            it.decisionWarnings = decisionCall.warnings
                            it.stateProjected = projected
                        }
                        groupPhase(
                            HerDebugPhase(
                                name = "sample_selection",
                                startedAt = System.currentTimeMillis(),
                                durationMs = 0L,
                                success = true,
                                detail = "群聊不注入 JSONL 样本（测试模式不适用）"
                            )
                        )
                        // 群聊始终不读、不注入任何私聊记忆/事件/风格样本。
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
                        trace?.let {
                            it.generationRequest = HerDebugGenerationRequest(
                                promptVersion = HER_PROMPT_VERSION,
                                persona = state.persona.toDebugPersona(),
                                dynamicState = projected,
                                memories = emptyList(),
                                events = emptyList(),
                                samples = emptyList(),
                                context = history.map { m -> m.toDebugMessage() },
                                decision = decision.toDebugDecision(),
                                messages = messages.map { m -> m.toDebugMessage() },
                                imageCount = message.images.size
                            )
                        }
                        val generationStarted = System.currentTimeMillis()
                        var firstTokenMs: Long? = null
                        val builder = StringBuilder()
                        try {
                            PrologueHerAi.streamFormalReply(state, secrets.apiKey, messages)
                                .collect { delta ->
                                    if (firstTokenMs == null) {
                                        firstTokenMs = System.currentTimeMillis() - generationStarted
                                    }
                                    builder.append(delta)
                                }
                        } catch (e: Throwable) {
                            groupPhase(
                                HerDebugPhase(
                                    name = "generation_llm",
                                    startedAt = generationStarted,
                                    durationMs = System.currentTimeMillis() - generationStarted,
                                    success = false,
                                    error = e.message ?: "生成请求失败",
                                    firstTokenMs = firstTokenMs
                                )
                            )
                            trace?.let {
                                it.reply = builder.toString().trim()
                                it.replyPartial = it.reply.isNotBlank()
                            }
                            throw e
                        }
                        val text = builder.toString().trim()
                        groupPhase(
                            HerDebugPhase(
                                name = "generation_llm",
                                startedAt = generationStarted,
                                durationMs = System.currentTimeMillis() - generationStarted,
                                success = text.isNotEmpty(),
                                error = if (text.isEmpty()) "模型没有返回内容" else null,
                                firstTokenMs = firstTokenMs
                            )
                        )
                        trace?.let { it.reply = text }
                        if (text.isNotBlank()) {
                            val committed = PrologueHerStateEngine.commit(projected)
                            groupStates[message.groupOpenId] = committed
                            trace?.let {
                                it.stateCommitted = true
                                it.stateAfterCommit = committed
                                it.status = "completed"
                            }
                            text
                        } else {
                            trace?.let {
                                it.status = "failed"
                                it.failureStage = "generation"
                                it.error = "模型没有返回内容"
                                it.stateCommitted = false
                            }
                            FALLBACK
                        }
                    } catch (e: CancellationException) {
                        trace?.let {
                            it.status = "cancelled"
                            it.failureStage = it.failureStage ?: "generation"
                            it.stateCommitted = false
                        }
                        throw e
                    } catch (e: Throwable) {
                        trace?.let {
                            it.status = "failed"
                            it.failureStage = it.failureStage ?: "generation"
                            it.error = it.error ?: (e.message ?: "生成失败")
                            it.stateCommitted = false
                        }
                        FALLBACK
                    }
                }
                trace?.let { it.reply = reply }
                buffer += HerChatMessage(role = "assistant", content = reply, source = "group")
                while (buffer.size > contextLimit + 2) buffer.removeAt(0)
                val msgId = if (message.atMe) message.msgId else null
                qqClient?.sendGroup(message.groupOpenId, reply, msgId)
                if (!message.atMe) {
                    markGroupProactive(message.groupOpenId)
                }
            } catch (e: CancellationException) {
                trace?.let {
                    it.status = "cancelled"
                    it.failureStage = it.failureStage ?: "generation"
                    it.stateCommitted = false
                }
                throw e
            } finally {
                trace?.let {
                    it.finishedAt = System.currentTimeMillis()
                    if (it.status == "running") {
                        it.status = "failed"
                        if (it.failureStage == null) it.failureStage = "generation"
                    }
                    PrologueHerDebugStore.recordAsync(this, it)
                }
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
        val state = when (val result = coordinator.snapshot()) {
            is HerStateReadResult.Success -> result.state
            else -> {
                updateOnlineNotification("读取数据失败：" + result.describeFailure())
                stopSelf()
                return
            }
        }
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
        val access = (scopeResolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access ?: return
        if (state.diaries.any { it.date == today && it.scopeId == access.scopeId }) return
        if (prefs.getString(KEY_DIARY_ATTEMPT, null) == today) return
        if (!PrologueHerAi.isConfigured(state) || !state.settings.qq.enabled && !state.settings.cloud.enabled) return
        prefs.edit().putString(KEY_DIARY_ATTEMPT, today).apply()
        val scopedMessages = state.scopedMessages(access)
        val dayMessages = scopedMessages.filter {
            Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()).toLocalDate().toString() == today
        }.ifEmpty { scopedMessages.takeLast(12) }
        if (dayMessages.isEmpty()) return
        val transcript = dayMessages.joinToString("\n") {
            (if (it.role == "user") "用户" else state.persona.name.ifBlank { "她" }) + "：" + it.content
        }.take(10_000)
        val system = "你是${state.persona.name.ifBlank { "她" }}。请以她的第一人称写一篇简短自然的日记，只输出正文，不要标题和 Markdown。"
        val prompt = "日期：$today\n今天的聊天：\n$transcript\n\n请写今天的日记，约 150-300 字。"
        try {
            val content = PrologueHerAi.complete(state, secrets.apiKey, system, prompt, maxTokens = 900)
            if (content.isNotBlank()) {
                coordinator.updateWithAccess(
                    access = access,
                    reason = "autoDiary"
                ) { current, currentAccess ->
                    current.copy(
                        diaries = (current.diaries.filterNot {
                            it.date == today && it.scopeId == currentAccess.scopeId
                        } + HerDiary(
                            date = today,
                            content = content,
                            scopeId = currentAccess.scopeId ?: ""
                        )).sortedByDescending { it.date }
                    )
                }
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
        // 不再让模型自由写主动消息：只引用用户确认过的记忆，否则发固定问候。
        val draft = PrologueHerProactive.compose(state)
        val text = draft.text
        if (text.isBlank()) return
        val qq = state.settings.qq
        val canQq = qq.enabled && qq.ownerOpenId.isNotBlank() && qq.activeEnabled && qqClient != null
        val qqAccess = if (canQq) {
            (scopeResolver.resolve(
                state.characterInstanceId,
                HER_CHANNEL_QQ_PRIVATE,
                qq.ownerOpenId
            ) as? HerScopeResolution.Granted)?.access
        } else null
        val localAccess = (scopeResolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access
        var sentQq = false
        if (qqAccess != null) {
            sentQq = runCatching {
                qqClient?.sendPrivate(qq.ownerOpenId, text) == true
            }.getOrDefault(false)
        }
        val access = if (sentQq) qqAccess else localAccess
        if (access == null) return
        if (!sentQq) {
            postMessageNotification(name, text)
        }
        val sentAt = System.currentTimeMillis()
        val proactiveMessage = HerChatMessage(
            role = "assistant",
            content = text,
            source = if (sentQq) "qq" else "local",
            proactive = true
        )
        coordinator.updateWithAccess(
            access = access,
            reason = "proactive"
        ) { current, currentAccess ->
            val next = current.withMessage(proactiveMessage)
            if (draft.memoryId != null) {
                next.copy(
                    memories = next.memories.map {
                        if (it.id == draft.memoryId &&
                            it.scopeId == currentAccess.scopeId
                        ) {
                            it.copy(lastUsedAt = sentAt)
                        } else it
                    }
                )
            } else {
                next
            }
        }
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
