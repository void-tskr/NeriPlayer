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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * “她在线上”：QQ 官方机器人收发 + 序内主动提醒 + 夜间日记。
 * 只有用户在「设定 → 保持在线」打开时才运行。
 */
class PrologueHerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val coordinator by lazy { PrologueHerRuntime.coordinator(this) }
    private val scopeResolver by lazy { PrologueHerScopeResolver(coordinator) }
    private val memoryManager by lazy { PrologueHerRuntime.memoryManager(this) }
    private val qqClients = PrologueHerQqClientManager<PrologueQQClient>()
    private val reloadMutex = Mutex()
    private val memoryVectorMutex = Mutex()
    private var loopJob: Job? = null
    private var started = false
    @Volatile private var runtimeLoaded = false
    @Volatile private var connectionStatus: String = "stopped"
    private val queuedInbox = ConcurrentHashMap.newKeySet<String>()
    private val queuedOutbox = ConcurrentHashMap.newKeySet<String>()
    /** Debug-only correlation from Outbox ID to the single proactive Trace. */
    private val proactiveTraces = ConcurrentHashMap<String, HerDebugTrace>()

    private sealed interface QqWork {
        data class Private(val message: QqIncomingMessage) : QqWork
        data class Group(val message: QqGroupIncomingMessage) : QqWork
        data class Outbox(val id: String) : QqWork
    }

    private val qqQueue = PrologueHerConversationQueue<QqWork>(
        scope = scope,
        maxConversations = 64,
        capacityPerConversation = 32,
        worker = { key, work -> processQqWork(key, work) },
        onFailure = { _, work, error -> markQqWorkFailed(work, error) }
    )

    private val reliabilityScheduler = PrologueHerReliabilityScheduler(scope) {
        try {
            scanQqReliability()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            connectionStatus = "reliability_error:${e.message ?: "unknown"}"
        }
    }

    private val prefs by lazy { getSharedPreferences("prologue_her_service", Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startForegroundCompat("她", "在序里")
        started = true
        launchRuntime()
    }

    /**
     * Runtime loop guard: a storage/QQ/network exception must not reach the process
     * handler. Cancellation still propagates; other failures are recorded and retried
     * after a bounded delay while the service remains foreground.
     */
    private fun launchRuntime() {
        loopJob = scope.launch {
            while (scope.isActive) {
                try {
                    runRuntime()
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    connectionStatus = "runtime_error:${e.message ?: "unknown"}"
                    updateOnlineNotification("后台任务异常，稍后重试")
                    delay(60_000L)
                }
            }
        }
    }

    /**
     * Android 15+ applies a time limit to dataSync foreground services. This service
     * is a messaging/companion runtime, so use the messaging type on API 34+ and keep
     * dataSync only for older Q..33 devices. The explicit callback is a safety net:
     * stop gracefully instead of letting the platform kill the process.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        connectionStatus = "fgs_timeout:$fgsType"
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf(startId)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RELOAD && runtimeLoaded) {
            scope.launch {
                try {
                    reloadQqRuntime()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    connectionStatus = "reload_error:${e.message ?: "unknown"}"
                }
            }
            return START_STICKY
        }
        if (!started) {
            started = true
            launchRuntime()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        qqClients.stopNow()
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
        withContext(Dispatchers.IO) {
            runCatching { coordinator.reconcileErasures() }
            runCatching {
                PrologueHerMemoryGraphRuntime.restore(
                    state, PrologueHerRuntime.memoryGraphStore(this@PrologueHerService)
                )
            }
        }
        PrologueHerMemoryWorkScheduler.applyBackgroundSetting(this, state.settings.backgroundEnabled)
        PrologueHerDiaryWorkScheduler.apply(this, state.settings.backgroundEnabled)
        runtimeLoaded = true
        pruneGroupRatePrefs()
        if (state.settings.backgroundEnabled) {
            updateOnlineNotification("在序里")
            reloadMutex.withLock {
                startQqIfNeeded(state, secrets)
                resumeQqReliability()
            }
        }
        // Recover a due wake/task immediately after process restart.
        val initialWake = (coordinator.snapshot() as? HerStateReadResult.Success)?.state?.behavior?.scheduler?.nextWakeAt
        if (state.settings.backgroundEnabled && initialWake != null && initialWake <= System.currentTimeMillis()) {
            runCatching { runPeriodicTasks() }
        }
        while (scope.isActive) {
            val wakeAt = (coordinator.snapshot() as? HerStateReadResult.Success)?.state?.behavior?.scheduler?.nextWakeAt
            val waitMs = if (wakeAt != null) {
                (wakeAt - System.currentTimeMillis()).coerceIn(30_000L, 5 * 60_000L)
            } else 5 * 60_000L
            delay(waitMs)
            try {
                runPeriodicTasks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                updateOnlineNotification("后台任务失败：${e.message ?: "未知错误"}")
                connectionStatus = "periodic_error:${e.message ?: "unknown"}"
            }
        }
    }

    private suspend fun refreshVectors(state: HerState) {
        val cache = PrologueHerStore.loadVectors(this)
        PrologueHerStores.vectorCache = PrologueHerVector.validate(
            cache,
            state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        )
    }

    private suspend fun reloadQqRuntime() = reloadMutex.withLock {
        connectionStatus = "reloading"
        qqClients.stop()
        clearGroupCaches()
        val local = localAccess()
        if (local != null) {
            try {
                coordinator.recordQqGatewaySession(local, null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                connectionStatus = "session_clear_failed"
            }
        }
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return@withLock
        val secrets = PrologueHerStore.loadSecrets(this)
        if (state.settings.backgroundEnabled) {
            updateOnlineNotification("在序里")
            startQqIfNeeded(state, secrets)
            scanQqReliability()
        } else {
            stopSelf()
        }
    }

    private suspend fun startQqIfNeeded(state: HerState, secrets: HerSecrets) {
        val qq = state.settings.qq
        if (!qq.enabled || qq.appId.isBlank() || secrets.qqAppSecret.isBlank()) {
            qqClients.stop()
            return
        }
        try {
            qqClients.replace {
                PrologueQQClient(
                    appId = qq.appId,
                    appSecret = secrets.qqAppSecret,
                    scope = scope,
                    initialSession = state.qqGatewaySession,
                    onMessage = { message -> acceptIncoming(message) },
                    onGroupMessage = { message -> acceptGroupIncoming(message) },
                    onFriendAdded = { openId -> handleFriendAdded(openId) },
                    onStatus = { status -> connectionStatus = status },
                    onGatewaySession = { session -> persistGatewaySession(session) },
                    onGatewaySeq = { seq -> persistGatewaySeq(seq) }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            connectionStatus = "client_error:${e.message ?: "unknown"}"
        }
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
            it.scopeId = access.scopeId.orEmpty()
            it.characterInstanceId = access.characterInstanceId
            it.accessChannelType = HER_CHANNEL_QQ_PRIVATE
            it.accessBindingStatus = access.bindingStatus
            it.accessGranted = true
            it.accessFailureReason = ""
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
            trace?.contextMessageIds = history.map { it.id }
            val recallResult = PrologueHerRetrieval.recallWithAudit(state, access, query, queryVector)
            val recall = recallResult.recall
            trace?.recallAudit = recallResult.audit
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
                recall = recall,
                access = access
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
            val effectiveRecall = if (!decision.recallExplicit || decision.recall) recall else recall.preservingExplicitUserFacts()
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
            val builtPrompt = PrologueHerAi.buildFormalMessagesBudgeted(
                state = state,
                query = query,
                userImages = images,
                history = history,
                dynamic = projected,
                recall = effectiveRecall,
                samples = samples,
                decision = decision,
                access = access
            )
            val messages = builtPrompt.messages
            trace?.let {
                it.promptBudget = builtPrompt.budget
                it.decisionPromptBudget = decisionCall.promptBudget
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
        val state = when (val result = coordinator.snapshot()) {
            is HerStateReadResult.Success -> result.state
            else -> return
        }
        val secrets = PrologueHerStore.loadSecrets(this)
        val qq = state.settings.qq
        if (!qq.enabled) {
            markQqInboxFailure(message.eventId, "QQ disabled", permanent = true)
            return
        }
        val receipt = state.qqInbox.firstOrNull { it.eventId == message.eventId }
        if (receipt == null || receipt.status == HER_QQ_INBOX_STATUS_COMPLETED) return
        if (isHerQqPairCommand(message.content)) {
            val local = localAccess()
            if (local == null) {
                markQqInboxFailure(message.eventId, "QQ pairing local owner unavailable", permanent = true)
                return
            }
            val pairing = coordinator.redeemQqPairing(
                access = local,
                rawContent = message.content,
                externalAccountId = message.openId,
                now = System.currentTimeMillis()
            )
            when (pairing) {
                is HerPairingRedeemOutcome.PendingActivation -> {
                    // Pairing command is a binding transaction, not chat content or memory.
                    coordinator.markQqInboxStatus(
                        access = local,
                        eventId = message.eventId,
                        status = HER_QQ_INBOX_STATUS_COMPLETED,
                        error = null
                    )
                }
                is HerPairingRedeemOutcome.Rejected -> markQqInboxFailure(
                    message.eventId,
                    "QQ pairing rejected: ${pairing.reason}",
                    permanent = true
                )
            }
            return
        }
        val access = (scopeResolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            message.openId
        ) as? HerScopeResolution.Granted)?.access
        if (access == null) {
            markQqInboxFailure(message.eventId, "QQ private access unavailable", permanent = true)
            return
        }
        val content = message.content.trim()
        if (content.isBlank()) {
            markQqInboxFailure(message.eventId, "blank QQ message", permanent = true)
            return
        }
        PrologueHerPrivateTurnGate.withTurn(access.scopeId.orEmpty()) {
        val base = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: state
        val debugConfig = base.settings.debug
        val trace = if (debugConfig.enabled) {
            HerDebugTrace(
                traceId = PrologueHerDebugStore.newTraceId(),
                startedAt = System.currentTimeMillis(),
                channel = "qq",
                mode = debugConfig.mode,
                gatewayEventId = message.eventId,
                connectionStatus = connectionStatus,
                promptVersion = HER_PROMPT_VERSION,
                chatModel = base.settings.cloud.model,
                decisionModel = base.settings.cloud.decisionModel.trim()
                    .ifBlank { base.settings.cloud.model },
                embeddingModel = base.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" },
                userInput = content,
                contextBefore = debugContextBefore(base, access),
                dynamicStateBefore = base.dynamicState,
                scopeId = access.scopeId.orEmpty(),
                characterInstanceId = access.characterInstanceId,
                accessChannelType = HER_CHANNEL_QQ_PRIVATE,
                accessBindingStatus = access.bindingStatus,
                accessGranted = true,
                contextMessageIds = base.contextMessages(access).takeLast(HER_CHAT_CONTEXT_TURNS).map { it.id }
            ).also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        } else null
        val userMessage = HerChatMessage(
            role = "user",
            content = content,
            source = "qq",
            images = message.images,
            externalMessageId = message.msgId,
            scopeId = access.scopeId.orEmpty(),
            channelId = access.channelId,
            conversationId = access.conversationId ?: access.channelId
        )
        trace?.contextMessageIds = (trace.contextMessageIds + userMessage.id).distinct()
        try {
            val userCommit = coordinator.appendQqInboundUserMessage(
                access = access,
                eventId = message.eventId,
                message = userMessage
            )
            if (userCommit !is HerStateCommitResult.Committed) {
                markQqInboxFailure(message.eventId, "QQ user message save failed")
                trace?.let {
                    it.status = "failed"
                    it.failureStage = "persist"
                    it.error = "用户消息保存失败"
                    it.stateCommitted = false
                }
                return@withTurn
            }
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
            // 1.7.0: input emotion is committed independently of reply generation/commit.
            val cognitionResult = try {
                coordinator.applyCognitionInput(
                    access = access,
                    eventId = "qq:${message.eventId}",
                    text = content,
                    appraisal = outcome?.decision?.cognitive,
                    recalledMemoryIds = outcome?.usedMemoryIds?.toList().orEmpty(),
                    recalledEventIds = outcome?.usedEventIds?.toList().orEmpty(),
                    sourceMessageId = userMessage.id,
                    now = successAt
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (cognitionResult is HerStateCommitResult.Committed) {
                trace?.let {
                    it.cognition = PrologueHerCognition.trace(
                        cognitionResult.state, access, successAt,
                        outcome?.decision?.cognitive, outcome?.usedMemoryIds?.toList().orEmpty()
                    )
                }
            }
            val assistant = HerChatMessage(
                role = "assistant", content = reply, source = "qq",
                createdAt = maxOf(System.currentTimeMillis(), userMessage.createdAt + 1),
                scopeId = access.scopeId.orEmpty(), channelId = access.channelId,
                conversationId = access.conversationId ?: access.channelId
            )
            trace?.contextMessageIds = (trace.contextMessageIds + assistant.id).distinct()
            val replyOutcome = outcome
            val outbox = HerQqOutboxRecord(
                idempotencyKey = "qq-reply:${message.eventId}",
                targetKind = HER_QQ_KIND_PRIVATE,
                targetId = message.openId,
                replyToMsgId = message.msgId,
                content = reply,
                localMessageId = assistant.id,
                sourceEventId = message.eventId
            )
            val finalCommit = coordinator.appendQqPrivateReplyAndOutbox(
                access = access,
                eventId = message.eventId,
                reply = assistant,
                outbox = outbox,
                extraTransform = { latest, currentAccess ->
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
                            }
                        )
                        val scopeId = currentAccess.scopeId.orEmpty()
                        next = PrologueHerCognition.noteAgency(
                            PrologueHerCognition.markUnderstood(next, scopeId, successAt),
                            scopeId, "reply", "完成一次回应", true, successAt,
                            sourceMessageId = userMessage.id
                        )
                    }
                    next
                }
            )
            if (finalCommit is HerStateCommitResult.Committed) {
                trace?.let {
                    it.reply = reply
                    it.stateCommitted = true
                    it.stateAfterCommit = finalCommit.state.dynamicState
                    it.deliveryId = outbox.id
                    it.deliveryStatus = HER_QQ_OUTBOX_STATUS_PENDING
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
                replyOutcome?.usedSampleIds?.forEach { sampleId ->
                    coordinator.recordSampleUsage(access, sampleId)
                }
                val delivery = deliverQqOutbox(outbox.id)
                trace?.let {
                    if (delivery != null) {
                        it.deliveryStatus = delivery.outcome.name
                        it.deliveryError = delivery.detail
                    }
                }
                // Memory formation is asynchronous and never holds the message worker.
                if (PrologueHerAi.isConfigured(base)) {
                    scope.launch {
                        runCatching {
                            memoryManager.extract(access, secrets.apiKey)
                            memoryManager.maybeGenerateReflection(access, secrets.apiKey)
                        }
                        runCatching { syncMemoryVectorsAfterExtraction() }
                    }
                }
            } else {
                markQqInboxFailure(message.eventId, "QQ reply/outbox save failed")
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

    private suspend fun localAccess(): HerAccessContext? {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return null
        return (scopeResolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access
    }

    private suspend fun persistGatewaySession(session: HerQqGatewaySession?): Boolean {
        val access = localAccess() ?: return false
        return coordinator.recordQqGatewaySession(access, session) is HerStateCommitResult.Committed
    }

    private suspend fun persistGatewaySeq(seq: Long): Boolean {
        val access = localAccess() ?: return false
        return coordinator.recordQqGatewaySeq(access, seq) is HerStateCommitResult.Committed
    }

    private suspend fun acceptIncoming(message: QqIncomingMessage): Boolean {
        val access = localAccess() ?: return false
        return admitQqPrivateIncoming(coordinator, access, message) { receipt ->
            enqueueInbox(receipt)
        }
    }

    private suspend fun acceptGroupIncoming(message: QqGroupIncomingMessage): Boolean {
        val access = localAccess() ?: return false
        return admitQqGroupIncoming(coordinator, access, message) { receipt ->
            enqueueInbox(receipt)
        }
    }

    private suspend fun enqueueInbox(receipt: HerQqInboxReceipt): Boolean {
        if (receipt.status == HER_QQ_INBOX_STATUS_COMPLETED ||
            receipt.status == HER_QQ_INBOX_STATUS_FAILED
        ) return false
        if (!queuedInbox.add(receipt.eventId)) return false
        val work = if (receipt.kind == HER_QQ_KIND_GROUP) {
            QqWork.Group(
                QqGroupIncomingMessage(
                    eventId = receipt.eventId,
                    groupOpenId = receipt.groupOpenId.orEmpty(),
                    memberOpenId = receipt.senderOpenId,
                    memberName = receipt.senderName,
                    content = receipt.content,
                    msgId = receipt.msgId,
                    images = receipt.images,
                    atMe = receipt.atMe,
                    seq = receipt.seq
                )
            )
        } else {
            QqWork.Private(
                QqIncomingMessage(
                    eventId = receipt.eventId,
                    openId = receipt.senderOpenId,
                    content = receipt.content,
                    msgId = receipt.msgId,
                    images = receipt.images,
                    seq = receipt.seq
                )
            )
        }
        val submitted = qqQueue.submit(receipt.conversationKey, work)
        if (!submitted) {
            queuedInbox.remove(receipt.eventId)
            scheduleReliabilityScan(5_000L)
        }
        return submitted
    }

    private suspend fun enqueueOutbox(id: String): Boolean {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return false
        val record = state.qqOutbox.firstOrNull { it.id == id } ?: return false
        if (!queuedOutbox.add(id)) return false
        val key = if (record.targetKind == HER_QQ_KIND_GROUP) {
            "group:${record.targetId}"
        } else {
            "private:${record.targetId}"
        }
        val submitted = qqQueue.submit(key, QqWork.Outbox(id))
        if (!submitted) {
            queuedOutbox.remove(id)
            scheduleReliabilityScan(5_000L)
        }
        return submitted
    }

    private suspend fun processQqWork(key: String, work: QqWork) {
        when (work) {
            is QqWork.Private -> {
                try {
                    withTimeout(HER_QQ_PROCESSING_TIMEOUT_MS) {
                        handleIncoming(work.message)
                    }
                } catch (e: TimeoutCancellationException) {
                    markQqInboxFailure(work.message.eventId, "private processing timeout")
                } finally {
                    queuedInbox.remove(work.message.eventId)
                }
            }
            is QqWork.Group -> {
                try {
                    withTimeout(HER_QQ_PROCESSING_TIMEOUT_MS) {
                        handleGroupIncoming(work.message)
                    }
                } catch (e: TimeoutCancellationException) {
                    markQqInboxFailure(work.message.eventId, "group processing timeout")
                } finally {
                    queuedInbox.remove(work.message.eventId)
                }
            }
            is QqWork.Outbox -> {
                try {
                    // Transport enforces its own bounded 20+30+20+30s stages. Do not
                    // cancel a possibly-already-sent attempt with a shorter outer timeout.
                    deliverQqOutbox(work.id)
                } catch (e: TimeoutCancellationException) {
                    val access = localAccess()
                    if (access != null) {
                        val completed = coordinator.completeQqOutbox(
                            access = access,
                            id = work.id,
                            status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                            error = "delivery timeout"
                        )
                        if (completed !is HerStateCommitResult.Committed) {
                            scheduleReliabilityScan(HER_QQ_OUTBOX_SENDING_STALE_MS + 1_000L)
                        }
                    } else {
                        scheduleReliabilityScan(HER_QQ_OUTBOX_SENDING_STALE_MS + 1_000L)
                    }
                } finally {
                    queuedOutbox.remove(work.id)
                }
            }
        }
    }

    private suspend fun markQqWorkFailed(work: QqWork, error: Throwable) {
        when (work) {
            is QqWork.Private -> markQqInboxFailure(work.message.eventId, error.message ?: "private handler failed")
            is QqWork.Group -> markQqInboxFailure(work.message.eventId, error.message ?: "group handler failed")
            is QqWork.Outbox -> {
                val access = localAccess() ?: return
                val completed = coordinator.completeQqOutbox(
                    access = access,
                    id = work.id,
                    status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                    error = error.message ?: "delivery worker failed"
                )
                if (completed !is HerStateCommitResult.Committed) {
                    scheduleReliabilityScan(HER_QQ_OUTBOX_SENDING_STALE_MS + 1_000L)
                }
            }
        }
    }

    private suspend fun markQqInboxFailure(
        eventId: String,
        error: String,
        permanent: Boolean = false
    ) {
        val access = localAccess() ?: return
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val receipt = state.qqInbox.firstOrNull { it.eventId == eventId } ?: return
        if (receipt.status == HER_QQ_INBOX_STATUS_COMPLETED) return
        val status = if (permanent || receipt.attempts >= HER_QQ_INBOX_MAX_ATTEMPTS) {
            HER_QQ_INBOX_STATUS_FAILED
        } else {
            HER_QQ_INBOX_STATUS_RETRYABLE
        }
        coordinator.markQqInboxStatus(access, eventId, status, error)
        if (!permanent && status == HER_QQ_INBOX_STATUS_RETRYABLE) {
            scheduleReliabilityScan(5_000L)
        }
    }

    private fun scheduleReliabilityScan(delayMs: Long) {
        reliabilityScheduler.schedule(delayMs)
    }

    /** Complete the same proactive Trace after the Outbox crosses dispatch/completion. */
    private suspend fun updateProactiveTraceForOutbox(outboxId: String) {
        if (outboxId.isBlank()) return
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val outbox = state.qqOutbox.firstOrNull { it.id == outboxId } ?: return
        val trace = proactiveTraces[outboxId]
            ?: runCatching { PrologueHerDebugStore.findProactiveByOutbox(this, outboxId) }.getOrNull()
            ?: return
        if (trace.channel != "proactive") return
        val action = outbox.sourceActionIntentId?.let { state.behavior.intents[it] }
        val finishedAt = System.currentTimeMillis()
        trace.proactiveOutboxId = outboxId
        trace.deliveryId = outboxId
        trace.deliveryStatus = outbox.status
        trace.deliveryError = outbox.error
        if (!action?.id.isNullOrBlank()) trace.proactiveActionId = action?.id
        trace.phases = trace.phases + HerDebugPhase(
            name = "proactive_dispatch",
            startedAt = outbox.lastAttemptAt ?: finishedAt,
            durationMs = 0L,
            success = outbox.status == HER_QQ_OUTBOX_STATUS_SENT,
            error = outbox.error,
            detail = "outbox=$outboxId; status=${outbox.status}; attempt=${outbox.attempts}; externalId=${outbox.externalMessageId ?: "无"}"
        )
        when (outbox.status) {
            HER_QQ_OUTBOX_STATUS_SENT -> {
                trace.status = "completed"
                trace.finishedAt = finishedAt
                trace.error = null
            }
            HER_QQ_OUTBOX_STATUS_FAILED, HER_QQ_OUTBOX_STATUS_UNKNOWN -> {
                trace.status = "failed"
                trace.finishedAt = finishedAt
                trace.failureStage = "dispatch"
                trace.error = outbox.error ?: outbox.status
            }
            else -> {
                trace.status = "running"
                trace.finishedAt = null
            }
        }
        if (outbox.status in setOf(
                HER_QQ_OUTBOX_STATUS_SENT, HER_QQ_OUTBOX_STATUS_FAILED, HER_QQ_OUTBOX_STATUS_UNKNOWN
            )
        ) {
            proactiveTraces.remove(outboxId)
        } else {
            proactiveTraces[outboxId] = trace
        }
        runCatching { PrologueHerDebugStore.upsert(this, trace) }
    }

    private suspend fun deliverQqOutbox(id: String): QqSendResult? {
        val access = localAccess() ?: return null
        val claim = coordinator.claimQqOutbox(access, id)
        if (!claim.committed) {
            scheduleReliabilityScan(5_000L)
            return null
        }
        val record = claim.record ?: return null
        val gate = coordinator.beginMotivationDispatch(
            access = access,
            outboxId = id,
            now = System.currentTimeMillis()
        )
        when (gate) {
            HerBehaviorDispatchGate.Started, HerBehaviorDispatchGate.NotManaged -> Unit
            is HerBehaviorDispatchGate.Deferred -> {
                scheduleReliabilityScan((gate.nextAt - System.currentTimeMillis()).coerceAtLeast(1_000L))
                return null
            }
            is HerBehaviorDispatchGate.Denied -> return null
        }
        val client = qqClients.current
        val secrets = PrologueHerStore.loadSecrets(this)
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
        val dispatched = coordinator.dispatchQqOutbox(
            access = access,
            outboxId = id,
            now = System.currentTimeMillis(),
            appId = state?.settings?.qq?.appId.orEmpty(),
            appSecret = secrets.qqAppSecret.ifBlank { client?.appSecretForReceipt.orEmpty() },
            apiBaseUrl = client?.apiBaseUrlForReceipt ?: "https://api.bot.qq.com",
            tokenSource = client?.receiptTokenSource()
        )
        val finalState = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
        val outbox = finalState?.qqOutbox?.firstOrNull { it.id == id }
        val completed = if (dispatched) {
            HerStateCommitResult.Committed(finalState!!, finalState.stateRevision)
        } else {
            HerStateCommitResult.PermissionDenied("qq_dispatch_result:${outbox?.status ?: "unknown"}")
        }
        val status = outbox?.status ?: HER_QQ_OUTBOX_STATUS_UNKNOWN
        val now = System.currentTimeMillis()
        val result = when (status) {
            HER_QQ_OUTBOX_STATUS_SENT -> QqSendResult(
                QqSendOutcome.SENT,
                messageId = outbox?.externalMessageId
            )
            HER_QQ_OUTBOX_STATUS_RETRYABLE -> QqSendResult(
                QqSendOutcome.RETRYABLE,
                detail = outbox?.error,
                retryAfterMs = outbox?.nextAttemptAt?.minus(now)?.coerceAtLeast(0L)
            )
            HER_QQ_OUTBOX_STATUS_FAILED -> QqSendResult(
                QqSendOutcome.PERMANENT,
                detail = outbox?.error
            )
            else -> QqSendResult(QqSendOutcome.UNKNOWN, detail = outbox?.error)
        }
        if (completed !is HerStateCommitResult.Committed) {
            // The send may already have reached QQ. Persist the conservative
            // UNKNOWN fallback immediately; if that write also fails, the
            // bounded SENDING timeout will recover it once persistence works.
            val fallback = coordinator.completeQqOutbox(
                access = access,
                id = id,
                status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                error = "delivery completion persistence failed"
            )
            if (fallback !is HerStateCommitResult.Committed) {
                scheduleReliabilityScan(HER_QQ_OUTBOX_SENDING_STALE_MS + 1_000L)
            }
            updateProactiveTraceForOutbox(id)
            return QqSendResult(
                QqSendOutcome.UNKNOWN,
                code = result.code,
                detail = "delivery completion persistence failed"
            )
        }
        if (status == HER_QQ_OUTBOX_STATUS_RETRYABLE) {
            val retryDelay = result.retryAfterMs
                ?: (5_000L * record.attempts.coerceAtLeast(1))
            scheduleReliabilityScan(retryDelay)
        }
        updateProactiveTraceForOutbox(id)
        return result
    }

    private suspend fun resumeQqReliability() {
        val access = localAccess() ?: return
        try {
            coordinator.recoverQqReliability(access)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The scan below still schedules recovery if persistence remains unavailable.
        }
        scanQqReliability()
    }

    private suspend fun scanQqReliability() {
        var state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val now = System.currentTimeMillis()
        val staleSending = state.qqOutbox.any {
            it.status == HER_QQ_OUTBOX_STATUS_SENDING &&
                (it.lastAttemptAt ?: it.updatedAt) <=
                now - HER_QQ_OUTBOX_SENDING_STALE_MS
        }
        if (staleSending) {
            val access = localAccess()
            if (access != null) {
                coordinator.recoverStaleQqSending(access, now)
                state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
            }
        }
        state.qqInbox
            .filter {
                it.status == HER_QQ_INBOX_STATUS_RECEIVED ||
                    it.status == HER_QQ_INBOX_STATUS_RETRYABLE
            }
            .forEach { receipt ->
                enqueueInbox(receipt)
            }
        state.qqOutbox
            .filter {
                (it.status == HER_QQ_OUTBOX_STATUS_PENDING ||
                    it.status == HER_QQ_OUTBOX_STATUS_RETRYABLE) &&
                    (it.nextAttemptAt ?: 0L) <= now
            }
            .forEach { record ->
                enqueueOutbox(record.id)
            }
        val delay = nextQqReliabilityScanDelayMs(
            state = state,
            queuedInbox = queuedInbox,
            queuedOutbox = queuedOutbox,
            now = System.currentTimeMillis()
        )
        // A concurrent schedule may have been made while this scan was running.
        // Do not cancel it here; an idle scan fires once and clears itself.
        if (delay != null) {
            scheduleReliabilityScan(delay)
        }
    }

    private fun pruneGroupRatePrefs() {
        val all = prefs.all
        val stale = groupRateKeysToRemove(
            keys = all.keys,
            values = all.mapValues { (_, value) -> (value as? Long) ?: 0L },
            now = System.currentTimeMillis(),
            today = LocalDate.now().toString()
        )
        if (stale.isNotEmpty()) {
            val editor = prefs.edit()
            stale.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private fun clearGroupCaches() {
        val prefix = prefs.all.keys.filter {
            it.startsWith("group_last_") || it.startsWith("group_count_")
        }
        if (prefix.isNotEmpty()) {
            val editor = prefs.edit()
            prefix.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private suspend fun ensureGroupAccess(groupOpenId: String): HerAccessContext? {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return null
        val existing = (resolveScopeInState(
            state, state.characterInstanceId, HER_CHANNEL_QQ_GROUP, groupOpenId
        ) as? HerScopeResolution.Granted)?.access
        if (existing != null && existing.scopeId != null) return existing
        val local = localAccess() ?: return null
        val created = coordinator.ensureQqGroupIdentity(local, groupOpenId, System.currentTimeMillis())
        if (created !is HerStateCommitResult.Committed) return null
        val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return null
        return (resolveScopeInState(
            latest, latest.characterInstanceId, HER_CHANNEL_QQ_GROUP, groupOpenId
        ) as? HerScopeResolution.Granted)?.access
    }

    private suspend fun markGroupInboxReason(
        eventId: String,
        status: String,
        error: String? = null
    ) {
        val local = localAccess() ?: return
        coordinator.markQqInboxStatus(local, eventId, status, error)
    }

    private fun scheduleGroupMemoryExtraction(access: HerAccessContext, state: HerState, secrets: HerSecrets) {
        if (!PrologueHerAi.isConfigured(state)) return
        scope.launch {
            runCatching {
                memoryManager.extract(access, secrets.apiKey)
                syncMemoryVectorsAfterExtraction()
            }
        }
    }

    /**
     * QQ 群聊拥有独立 group Scope/Channel/Binding、持久化消息、独立记忆与动态状态；
     * 不读取/写入私人 Scope 的记忆、事件、日记、样本或关系状态。
     * 白名单机制已取消；启用群聊后按 @ / 普通群消息开关 / 频率规则处理。
     */
    private suspend fun handleGroupIncoming(message: QqGroupIncomingMessage) {
        val initial = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val receipt = initial.qqInbox.firstOrNull { it.eventId == message.eventId }
        if (receipt == null || receipt.status == HER_QQ_INBOX_STATUS_COMPLETED) return
        val secrets = PrologueHerStore.loadSecrets(this)
        val qq = initial.settings.qq
        if (!qq.enabled || !qq.groupEnabled) {
            markQqInboxFailure(message.eventId, "QQ group disabled", permanent = true)
            return
        }
        val content = message.content.trim()
        if (content.isBlank()) {
            markQqInboxFailure(message.eventId, "blank QQ group message", permanent = true)
            return
        }
        val groupAccess = ensureGroupAccess(message.groupOpenId)
        val groupScopeId = groupAccess?.scopeId.orEmpty()
        if (groupAccess == null || groupScopeId.isBlank()) {
            markQqInboxFailure(message.eventId, "group scope unavailable", permanent = true)
            return
        }
        val now = System.currentTimeMillis()
        val channelId = groupAccess.channelId
        val conversationId = groupAccess.conversationId?.takeIf { it.isNotBlank() } ?: channelId
        val userMessage = HerChatMessage(
            role = "user",
            content = content,
            source = "group",
            images = message.images,
            createdAt = now,
            scopeId = groupScopeId,
            channelId = channelId,
            conversationId = conversationId,
            senderId = message.memberOpenId.trim().takeIf { it.isNotBlank() },
            senderName = message.memberName?.trim()?.take(80)?.takeIf { it.isNotBlank() },
            externalMessageId = message.msgId.ifBlank { message.eventId }
        )
        val appended = coordinator.appendQqInboundUserMessage(groupAccess, message.eventId, userMessage)
        if (appended !is HerStateCommitResult.Committed) {
            markQqInboxFailure(message.eventId, "group user message persist failed", permanent = true)
            return
        }
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        val currentReceipt = state.qqInbox.firstOrNull { it.eventId == message.eventId }
        val currentUserId = currentReceipt?.userMessageId ?: userMessage.id

        // Trigger gates are independent of the removed whitelist mechanism.
        val shouldRespond = when {
            message.atMe -> true
            !qq.groupAllMessages || !qq.groupActiveEnabled -> {
                markGroupInboxReason(
                    message.eventId, HER_QQ_INBOX_STATUS_COMPLETED,
                    error = "group_non_at_disabled"
                )
                scheduleGroupMemoryExtraction(groupAccess, state, secrets)
                return
            }
            else -> groupProactiveAllowed(qq, message.groupOpenId)
        }
        if (!shouldRespond) {
            markGroupInboxReason(
                message.eventId, HER_QQ_INBOX_STATUS_COMPLETED,
                error = "group_active_rate_limited"
            )
            scheduleGroupMemoryExtraction(groupAccess, state, secrets)
            return
        }

        val contextLimit = qq.groupContextSize.coerceIn(4, 60)
        val history = state.contextMessages(groupAccess)
            .filter { it.id != currentUserId }
            .takeLast(contextLimit)
        val groupDynamic = state.groupDynamicStates?.get(groupScopeId) ?: HerDynamicState()
        val debugConfig = state.settings.debug
        val trace = if (debugConfig.enabled) {
            HerDebugTrace(
                traceId = PrologueHerDebugStore.newTraceId(),
                startedAt = System.currentTimeMillis(),
                channel = "group",
                mode = debugConfig.mode,
                gatewayEventId = message.eventId,
                connectionStatus = connectionStatus,
                promptVersion = HER_PROMPT_VERSION,
                chatModel = state.settings.cloud.model,
                decisionModel = state.settings.cloud.decisionModel.trim()
                    .ifBlank { state.settings.cloud.model },
                embeddingModel = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" },
                userInput = content,
                contextBefore = history.map { it.toDebugMessage() },
                dynamicStateBefore = groupDynamic,
                scopeId = groupScopeId,
                characterInstanceId = groupAccess.characterInstanceId,
                accessChannelType = HER_CHANNEL_QQ_GROUP,
                accessBindingStatus = groupAccess.bindingStatus,
                accessGranted = true,
                accessFailureReason = "",
                contextMessageIds = history.map { it.id }
            ).also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        } else null
        fun groupPhase(phase: HerDebugPhase) {
            trace?.let { it.phases = it.phases + phase }
        }
        val FALLBACK = "我现在有点没回过神来…"
        try {
            val embeddingStarted = System.currentTimeMillis()
            val embedding = if (PrologueHerAi.requiresEmbedding(state)) {
                PrologueHerVector.embedDetailed(state, secrets.apiKey, content)
            } else {
                HerEmbeddingCall(
                    requested = false,
                    success = false,
                    durationMs = 0L,
                    model = state.settings.cloud.embeddingModel
                )
            }
            groupPhase(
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
            val recallResult = PrologueHerRetrieval.recallWithAudit(
                state, groupAccess, content, embedding.vector
            )
            val recall = recallResult.recall
            trace?.recallAudit = recallResult.audit
            groupPhase(
                HerDebugPhase(
                    name = "retrieval",
                    startedAt = System.currentTimeMillis(),
                    durationMs = 0L,
                    success = true,
                    detail = "groupMemories=${recall.memories.size}, groupEvents=${recall.events.size}"
                )
            )
            val reply: String
            var effectiveRecall = recall
            var usedMemoryIds = emptySet<String>()
            var usedEventIds = emptySet<String>()
            var groupDynamicCommitted: HerDynamicState? = null
            if (!PrologueHerAi.isConfigured(state)) {
                reply = "我现在还没接通模型，等她在序里设置好再聊。"
                trace?.let {
                    it.status = "failed"
                    it.failureStage = "config"
                    it.error = "AI 未启用"
                    it.stateCommitted = false
                }
            } else {
                val queryForModel = userMessage.herSpeakerLabel() + "：" + content
                reply = try {
                    val decisionCall = PrologueHerAi.decideDetailed(
                        state = state,
                        apiKey = secrets.apiKey,
                        query = queryForModel,
                        history = history,
                        dynamic = groupDynamic,
                        recall = recall,
                        access = groupAccess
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
                    effectiveRecall = if (!decision.recallExplicit || decision.recall) recall else recall.copy(
                        memories = recall.memories.filter {
                            it.sourceNature == HER_MEMORY_SOURCE_SOURCE_SUPPORTED
                        },
                        events = recall.events.filter {
                            it.sourceNature == HER_MEMORY_SOURCE_SOURCE_SUPPORTED
                        }
                    )
                    usedMemoryIds = effectiveRecall.memories.map { it.id }.toSet()
                    usedEventIds = effectiveRecall.events.map { it.id }.toSet()
                    val groupBuiltPrompt = PrologueHerAi.buildFormalMessagesBudgeted(
                        state = state,
                        query = queryForModel,
                        userImages = message.images,
                        history = history,
                        dynamic = projected,
                        recall = effectiveRecall,
                        samples = emptyList(),
                        decision = decision,
                        access = groupAccess
                    )
                    val messages = groupBuiltPrompt.messages
                    trace?.let {
                        it.promptBudget = groupBuiltPrompt.budget
                        it.generationRequest = HerDebugGenerationRequest(
                            promptVersion = HER_PROMPT_VERSION,
                            persona = state.persona.toDebugPersona(),
                            dynamicState = projected,
                            memories = effectiveRecall.memories,
                            events = effectiveRecall.events,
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
                        groupPhase(
                            HerDebugPhase(
                                name = "state_projection",
                                startedAt = System.currentTimeMillis(),
                                durationMs = 0L,
                                success = true,
                                detail = "groupScope=$groupScopeId"
                            )
                        )
                        groupDynamicCommitted = committed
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
            val msgId = if (message.atMe) message.msgId else null
            val assistant = HerChatMessage(
                role = "assistant",
                content = reply,
                source = "group",
                createdAt = maxOf(System.currentTimeMillis(), userMessage.createdAt + 1),
                scopeId = groupScopeId,
                channelId = channelId,
                conversationId = conversationId
            )
            val outbox = HerQqOutboxRecord(
                idempotencyKey = "qq-group-reply:${message.eventId}",
                targetKind = HER_QQ_KIND_GROUP,
                targetId = message.groupOpenId,
                replyToMsgId = msgId,
                content = reply,
                localMessageId = assistant.id,
                sourceEventId = message.eventId
            )
            val committed = coordinator.appendQqGroupTurnAndOutbox(
                access = groupAccess,
                eventId = message.eventId,
                reply = assistant,
                outbox = outbox
            ) { current, _ ->
                val withDynamic = if (groupDynamicCommitted != null) {
                    current.copy(
                        groupDynamicStates = current.groupDynamicStates.orEmpty() +
                            (groupScopeId to groupDynamicCommitted!!)
                    )
                } else current
                withDynamic.copy(
                    memories = withDynamic.memories.map {
                        if (it.scopeId == groupScopeId && it.id in usedMemoryIds) {
                            it.copy(lastUsedAt = now, updatedAt = now)
                        } else it
                    },
                    events = withDynamic.events.map {
                        if (it.scopeId == groupScopeId && it.id in usedEventIds) {
                            it.copy(updatedAt = now)
                        } else it
                    }
                )
            }
            if (committed is HerStateCommitResult.Committed) {
                if (!message.atMe) markGroupProactive(message.groupOpenId)
                trace?.let {
                    it.deliveryId = outbox.id
                    it.deliveryStatus = HER_QQ_OUTBOX_STATUS_PENDING
                }
                val delivery = deliverQqOutbox(outbox.id)
                trace?.let {
                    if (delivery != null) {
                        it.deliveryStatus = delivery.outcome.name
                        it.deliveryError = delivery.detail
                    }
                }
                scheduleGroupMemoryExtraction(groupAccess, state, secrets)
            } else {
                markQqInboxFailure(message.eventId, "group reply/outbox save failed")
                trace?.let {
                    it.status = "failed"
                    it.failureStage = "persist"
                    it.error = "群回复保存失败，未发送"
                    it.stateCommitted = false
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

    private fun groupKey(groupOpenId: String): String =
        sha256Hex(groupOpenId.toByteArray(Charsets.UTF_8)).take(32)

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
        pruneGroupRatePrefs()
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
        runMotivationRuntime(state, secrets)
        scanQqReliability()
    }

    private suspend fun maybeAutoDiary(state: HerState, secrets: HerSecrets) {
        val access = localAccess() ?: return
        PrologueHerDiaryRunner.maybeGenerate(
            context = this,
            coordinator = coordinator,
            state = state,
            access = access,
            secrets = secrets,
            memoryManager = memoryManager
        )
    }

    /** Vector cache follows extraction commits; revoked/expired records are removed first. */
    private suspend fun syncMemoryVectorsAfterExtraction() = memoryVectorMutex.withLock {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return@withLock
        val cloud = state.settings.cloud
        if (!cloud.embeddingEnabled || cloud.embeddingModel.isBlank()) return@withLock
        val model = cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val cache = PrologueHerVector.validate(PrologueHerStores.vectorCache, model)
        val apiKey = PrologueHerStore.loadSecrets(this@PrologueHerService).apiKey
        val updated = PrologueHerVectorBackfill.build(
            state = state,
            current = cache,
            model = model
        ) { texts -> PrologueHerVector.embedBatch(state, apiKey, texts) }.getOrNull()
            ?: return@withLock
        if (PrologueHerStore.saveVectors(this@PrologueHerService, updated)) {
            PrologueHerStores.vectorCache = updated
        }
    }

    private suspend fun runMotivationRuntime(state: HerState, secrets: HerSecrets) {
        val access = localAccess() ?: return
        val beforeTickState = state
        val now = System.currentTimeMillis()
        val monoNow = android.os.SystemClock.elapsedRealtime()
        val bootId = runCatching {
            android.provider.Settings.Global.getInt(
                contentResolver,
                android.provider.Settings.Global.BOOT_COUNT,
                -1
            ).toString()
        }.getOrNull()
        coordinator.tickMotivation(access, now, monoNow, bootId, allowOutreach = false)
        var snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        // Episode-bound maintenance state machine persisted in State, never a prefs last-ID bypass.
        val sleep = snapshot.characterBody.sleep
        val episodeId = sleep.lastEpisodeId
        if (sleep.mode == HerSleepMode.ASLEEP && !episodeId.isNullOrBlank()) {
            coordinator.ensureSleepMaintenanceRequest(access, episodeId, now)
            snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return
        }
        val pendingMaintenance = snapshot.characterBody.sleepMaintenance.filter {
            it.status == HER_SLEEP_MAINT_STATUS_PENDING &&
                (it.scopeId.isBlank() || it.scopeId == access.scopeId)
        }.sortedBy { it.requestedAt }
        if (pendingMaintenance.isNotEmpty()) {
            val enqueued = PrologueHerMemoryWorkScheduler.requestRunNow(this)
            for (request in pendingMaintenance) {
                coordinator.markSleepMaintenanceRequested(
                    access = access,
                    episodeId = request.episodeId,
                    enqueued = enqueued,
                    now = System.currentTimeMillis(),
                    error = if (enqueued) "" else "work_enqueue_failed"
                )
            }
        }
        val aiConfigured = PrologueHerAi.isConfigured(snapshot)
        val debugConfig = snapshot.settings.debug
        var proactiveTrace: HerDebugTrace? = null
        if (debugConfig.enabled) {
            val openActionIds = snapshot.behavior.intents.values
                .filter {
                    it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE &&
                        it.status in setOf(
                            HER_ACTION_STATUS_SCHEDULED, HER_ACTION_STATUS_READY,
                            HER_ACTION_STATUS_GENERATING, HER_ACTION_STATUS_SUBMITTED
                        )
                }
                .map { it.id }
            for (actionId in openActionIds) {
                val existing = PrologueHerDebugStore.findProactiveByAction(this, actionId)
                if (existing != null && existing.status == "running") {
                    proactiveTrace = existing
                    break
                }
            }
            if (proactiveTrace == null) {
                proactiveTrace = HerDebugTrace(
                    traceId = PrologueHerDebugStore.newTraceId(),
                    startedAt = System.currentTimeMillis(),
                    channel = "proactive",
                    mode = debugConfig.mode,
                    connectionStatus = connectionStatus,
                    promptVersion = HER_PROMPT_VERSION,
                    chatModel = snapshot.settings.cloud.model,
                    decisionModel = snapshot.settings.cloud.decisionModel.trim()
                        .ifBlank { snapshot.settings.cloud.model },
                    embeddingModel = snapshot.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" },
                    userInput = "proactive",
                    scopeId = access.scopeId.orEmpty(),
                    characterInstanceId = access.characterInstanceId,
                    accessChannelType = HER_CHANNEL_LOCAL,
                    accessBindingStatus = access.bindingStatus,
                    accessGranted = true
                ).also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
            }
        }
        if (proactiveTrace != null) {
            val governanceDetails = unknownGovernanceTraceDetails(beforeTickState, snapshot)
            if (governanceDetails.isNotEmpty()) {
                val existingDetails = proactiveTrace!!.phases
                    .filter { it.name == "unknown_governance" }
                    .mapNotNull { it.detail }
                    .toSet()
                proactiveTrace!!.phases = proactiveTrace!!.phases + governanceDetails
                    .filter { it !in existingDetails }
                    .map { detail ->
                        HerDebugPhase(
                            name = "unknown_governance",
                            startedAt = now,
                            success = true,
                            detail = detail
                        )
                    }
            }
        }
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = aiConfigured,
            generate = { latest, action ->
                val persona = latest.persona
                val system = "你是${persona.name.ifBlank { "她" }}。请以第一人称自然表达此刻想主动说的话，只输出一条简短消息，不要标题、不要 Markdown、不要编造未提供的经历。"
                withTimeoutOrNull(60_000L) {
                    PrologueHerAi.complete(
                        latest,
                        secrets.apiKey,
                        system,
                        PrologueHerMotivationRuntime.buildPrompt(latest, action),
                        temperature = 0.8,
                        maxTokens = 220
                    )
                } ?: ""
            },
            decideOutreach = { latest ->
                val persona = latest.persona
                val system = "你是${persona.name.ifBlank { "她" }}。请根据自己的角色设定、状态、记忆和规则决定此刻是否主动联系对方；可以决定不联系。只输出 JSON，不要 Markdown、不要解释。"
                withTimeoutOrNull(25_000L) {
                    PrologueHerAi.complete(
                        latest,
                        secrets.apiKey,
                        system,
                        PrologueHerMotivationRuntime.buildDecisionPrompt(latest, access, System.currentTimeMillis()),
                        temperature = 0.5,
                        maxTokens = 500
                    )
                }
            },
            localHostContext = applicationContext,
            trace = proactiveTrace
        )
        val traceToWrite = proactiveTrace
        if (traceToWrite != null && (traceToWrite.phases.isNotEmpty() || traceToWrite.proactiveActionId != null)) {
            if (traceToWrite.proactiveOutboxId.isNullOrBlank()) {
                val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                val latestActionId = traceToWrite.proactiveActionId
                    ?: latest?.behavior?.scopes?.get(access.scopeId.orEmpty())?.scheduler?.activeIntentId
                val action = latestActionId?.let { latest?.behavior?.intents?.get(it) }
                val outboxId = action?.delivery?.outboxId
                if (!outboxId.isNullOrBlank()) {
                    traceToWrite.proactiveOutboxId = outboxId
                    traceToWrite.deliveryId = outboxId
                    traceToWrite.deliveryStatus = latest?.qqOutbox?.firstOrNull { it.id == outboxId }?.status
                        ?: action.deliveryState
                }
                if (traceToWrite.finishedAt == null && traceToWrite.status == "running" &&
                    outboxId.isNullOrBlank() && action?.status in setOf(
                        HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
                        HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
                    )
                ) {
                    traceToWrite.status = if (action?.status == HER_ACTION_STATUS_COMPLETED) "completed" else "failed"
                    traceToWrite.finishedAt = System.currentTimeMillis()
                }
            }
            traceToWrite.proactiveOutboxId?.takeIf { it.isNotBlank() }?.let { outboxId ->
                proactiveTraces[outboxId] = traceToWrite
            }
            PrologueHerDebugStore.upsert(this@PrologueHerService, traceToWrite)
        }
    }

    private fun buildMotivationPrompt(state: HerState, action: HerActionIntent): String {
        val scopeId = action.scopeId
        val visible = state.messages
            .filter { it.scopeId == scopeId && it.role in setOf("user", "assistant") }
            .filter { PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus) }
            .takeLast(8)
        val transcript = visible.joinToString("\n") { message ->
            (if (message.role == "user") "对方" else "我") + "：" + message.content.take(300)
        }.ifBlank { "（暂无最近可见对话）" }
        val desire = state.motivation.desires
            .filter { it.scopeId == scopeId && it.status == HerDesireStatus.ACTIVE }
            .maxByOrNull { it.intensity }
        val motive = desire?.proposition?.take(240) ?: action.summary.take(240)
        return "当前内在牵引：$motive\n最近对话：\n$transcript\n\n请结合当前牵引与最近对话，写一条此刻自然想主动发给对方的话。只输出正文，不要解释。"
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
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID_ONLINE,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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

    private fun postMessageNotification(title: String, text: String): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        return runCatching {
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
        }.isSuccess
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
        private const val ACTION_RELOAD = "com.dsh.unzip.her.RELOAD_QQ"
        private const val KEY_PROACTIVE_DATE = "proactive_date"
        private const val KEY_PROACTIVE_COUNT = "proactive_count"
        private const val KEY_LAST_PROACTIVE = "last_proactive"
        private const val KEY_DIARY_ATTEMPT_DATE = "diary_attempt_date"
        private const val KEY_DIARY_ATTEMPT_COUNT = "diary_attempt_count"

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, PrologueHerService::class.java).setAction(ACTION_START)
                )
            }
        }

        fun reload(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, PrologueHerService::class.java).setAction(ACTION_RELOAD)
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
