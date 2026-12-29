package com.dsh.unzip.ui.her

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * End-to-end private QQ path:
 * Gateway C2C_MESSAGE_CREATE -> durable inbox admission -> real Service.handleIncoming ->
 * real AI HTTP calls -> reply/outbox transaction -> real QQ HTTP delivery.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PrologueHerQqEndToEndTest {
    private lateinit var server: MockWebServer
    private val aiRequests = AtomicInteger(0)
    private val qqSendRequests = AtomicInteger(0)
    private val aiPaths = ArrayList<String>()
    private val qqSendPaths = ArrayList<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                return when (path) {
                    "/v1/chat/completions" -> {
                        val n = aiRequests.incrementAndGet()
                        aiPaths += path
                        val content = if (n == 1) {
                            """{"scenario":"日常聊天","behavior":"陪伴","posture":"平静","replyLength":"short"}"""
                        } else {
                            "收到啦，我在。"
                        }
                        sse(content)
                    }
                    "/v2/users/open-e2e-1/messages" -> {
                        qqSendRequests.incrementAndGet()
                        qqSendPaths += path
                        json("""{"id":"qq-out-e2e-1"}""")
                    }
                    else -> MockResponse(code = 404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    @Test
    fun `paired QQ private message reaches gateway inbox AI reply outbox and QQ send`() = runBlocking {
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(
                settings = HerSettings(
                    cloud = HerCloudConfig(
                        enabled = true,
                        baseUrl = server.url("/v1").toString().trimEnd('/'),
                        model = "mock-chat",
                        decisionModel = "mock-decision",
                        embeddingEnabled = false
                    ),
                    qq = HerQQConfig(enabled = true, appId = "app"),
                    backgroundEnabled = true
                )
            )
        )
        val storage = InMemoryStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        coordinator.load()
        val resolver = PrologueHerScopeResolver(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val local = (resolver.resolve(
            state0.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val created = coordinator.createQqPairingSession(local, now = 1_000L) as HerPairingCreateOutcome.Created
        val pending = coordinator.redeemQqPairing(
            local, created.command, externalAccountId = "open-e2e-1", now = 1_002L
        ) as HerPairingRedeemOutcome.PendingActivation
        assertTrue(coordinator.confirmQqPendingBinding(local, pending.bindingId, now = 1_003L) is HerStateCommitResult.Committed)
        val paired = (coordinator.snapshot() as HerStateReadResult.Success).state
        val qqAccess = (resolver.resolve(
            paired.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "open-e2e-1"
        ) as HerScopeResolution.Granted).access
        assertEquals(HER_QQ_PAIRING_VERIFICATION_METHOD, qqAccess.bindingStatus.let { paired.identity.bindings.single { b -> b.id == qqAccess.bindingId }.verificationMethod })

        // 1) Real Gateway parser/client dispatch of an ordinary QQ private message.
        val gatewayMessages = ArrayList<QqIncomingMessage>()
        val gatewayScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gatewayClient = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = gatewayScope,
            onMessage = { message -> gatewayMessages += message; true },
            onGatewaySession = { true },
            onGatewaySeq = { true },
            baseUrl = server.url("/").toString().trimEnd('/')
        )
        val sentFrames = ArrayList<String>()
        val socket = fakeWebSocket(sentFrames)
        gatewayClient.handlePayload(socket, """{"op":10,"d":{"heartbeat_interval":45000}}""", "token")
        gatewayClient.handlePayload(
            socket,
            """{"op":0,"s":5,"t":"READY","d":{"session_id":"sess-e2e","resume_gateway_url":"wss://resume"}}""",
            "token"
        )
        gatewayClient.handlePayload(
            socket,
            """{"op":0,"s":6,"id":"event-e2e-1","t":"C2C_MESSAGE_CREATE","d":{"id":"msg-e2e-1","content":"今天想和你说句话","author":{"user_openid":"open-e2e-1"}}}""",
            "token"
        )
        assertEquals(1, gatewayMessages.size)
        val message = gatewayMessages.single()
        assertEquals("event-e2e-1", message.eventId)
        assertEquals("open-e2e-1", message.openId)
        assertEquals("今天想和你说句话", message.content)
        assertEquals(6L, gatewayClient.currentLastSeqForTest())
        gatewayClient.stop()
        gatewayScope.cancel()

        // 2) Real service ingress adapter writes durable receipt and hands it off.
        val queuedReceipts = ArrayList<HerQqInboxReceipt>()
        val localNow = (coordinator.snapshot() as HerStateReadResult.Success).state
        val localAccess = (resolver.resolve(
            localNow.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        assertTrue(admitQqPrivateIncoming(coordinator, localAccess, message) { queuedReceipts += it })
        assertEquals(1, queuedReceipts.size)
        val admitted = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_QQ_INBOX_STATUS_RECEIVED, admitted.qqInbox.single().status)

        // 3) Real Service.handleIncoming -> real AI requests -> reply/outbox -> real QQ send.
        val service = newUnattachedService()
        injectLazy(service, "coordinator\$delegate", lazyOf(coordinator))
        injectLazy(service, "scopeResolver\$delegate", lazyOf(PrologueHerScopeResolver(coordinator)))
        injectLazy(service, "memoryManager\$delegate", lazy<PrologueHerMemoryManager> {
            throw IllegalStateException("memory extraction disabled for e2e isolation")
        })
        val qqClient = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            onMessage = { true },
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokenProvider = { "test-token" }
        )
        val manager = field(service, "qqClients").get(service) as PrologueHerQqClientManager<PrologueQQClient>
        val currentField = PrologueHerQqClientManager::class.java.getDeclaredField("current").apply { isAccessible = true }
        currentField.set(manager, qqClient)
        try {
            callSuspend(service, "handleIncoming", message)
        } finally {
            runCatching { service.onDestroy() }
        }

        val final = (coordinator.snapshot() as HerStateReadResult.Success).state
        val debugState = "aiRequests=${aiRequests.get()} aiPaths=$aiPaths qqSend=${qqSendRequests.get()} " +
            "inbox=${final.qqInbox} outbox=${final.qqOutbox} " +
            "messages=${final.messages.map { it.role + "/" + it.source + "/" + it.content }} " +
            "qqEnabled=${final.settings.qq.enabled} aiConfigured=${PrologueHerAi.isConfigured(final)}"
        assertTrue("expected at least decision+generation AI requests; $debugState", aiRequests.get() >= 2)
        assertTrue("unexpected AI paths; $debugState", aiPaths.all { it == "/v1/chat/completions" })
        assertTrue("expected real QQ private POST; $debugState", qqSendRequests.get() >= 1)
        assertTrue("unexpected QQ send paths; $debugState", qqSendPaths.all { it == "/v2/users/open-e2e-1/messages" })

        val userMessage = final.messages.single { it.role == "user" && it.source == "qq" }
        val assistant = final.messages.single { it.role == "assistant" && it.source == "qq" }
        assertEquals("今天想和你说句话", userMessage.content)
        assertEquals("收到啦，我在。", assistant.content)
        val receipt = final.qqInbox.single()
        assertEquals(HER_QQ_INBOX_STATUS_COMPLETED, receipt.status)
        assertNotNull(receipt.outboxId)
        val outbox = final.qqOutbox.single()
        assertEquals(outbox.id, receipt.outboxId)
        // Sent outbox terminal records clear the reply body by design.
        assertTrue(outbox.content.isEmpty())
        assertEquals("outboxError=${outbox.error}; outbox=$outbox", HER_QQ_OUTBOX_STATUS_SENT, outbox.status)
        assertEquals("qq-out-e2e-1", outbox.externalMessageId)
        assertEquals("open-e2e-1", outbox.targetId)
        assertEquals("msg-e2e-1", outbox.replyToMsgId)
        assertFalse(final.messages.any { it.content.contains("我还") && it.content.contains("回过神来") })
    }


    @Test
    fun `ai proactive decision creates existing action and queues QQ outbox for real Service send`() = runBlocking {
        val now = System.currentTimeMillis()
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(
                activeEnabled = true,
                activeIntervalMinutes = 15,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                behaviorEnabled = true,
                backgroundEnabled = true,
                qq = HerQQConfig(enabled = true, activeEnabled = true, appId = "app")
            ))
        )
        val storage = InMemoryStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        coordinator.load()
        val resolver = PrologueHerScopeResolver(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val local = (resolver.resolve(
            state0.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val created = coordinator.createQqPairingSession(local, now = 1_000L) as HerPairingCreateOutcome.Created
        val pending = coordinator.redeemQqPairing(
            local, created.command, externalAccountId = "open-e2e-1", now = 1_002L
        ) as HerPairingRedeemOutcome.PendingActivation
        assertTrue(coordinator.confirmQqPendingBinding(local, pending.bindingId, now = 1_003L) is HerStateCommitResult.Committed)
        val paired = (coordinator.snapshot() as HerStateReadResult.Success).state
        val pairedLocal = (resolver.resolve(
            paired.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        assertTrue(coordinator.setBehaviorEnabled(pairedLocal, true, now) is HerStateCommitResult.Committed)
        val access = (resolver.resolve(
            paired.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        var decideCalls = 0
        var generateCalls = 0
        PrologueHerMotivationRuntime.runModelAndLocal(
            coordinator = coordinator,
            access = access,
            aiConfigured = true,
            generate = { _, _ -> generateCalls++; error("generation callback must not run when AI supplied content") },
            decideOutreach = {
                decideCalls++
                """{"send":true,"reason":"想和你分享现在","delayMinutes":0,"content":"AI 真实 QQ 链路测试消息"}"""
            },
            clock = { now }
        )
        val afterDecision = (coordinator.snapshot() as HerStateReadResult.Success).state
        val action = afterDecision.behavior.intents.values.single {
            it.actionType == HER_ACTION_TYPE_OUTREACH_PRIVATE
        }
        val outbox = afterDecision.qqOutbox.single()
        assertEquals(1, decideCalls)
        assertEquals(0, generateCalls)
        assertEquals("想和你分享现在", action.summary)
        assertEquals("AI 真实 QQ 链路测试消息", action.generatedContent)
        assertEquals(HER_CHANNEL_QQ_PRIVATE, action.targetChannel)
        assertEquals(action.id, outbox.sourceActionIntentId)
        assertEquals("AI 真实 QQ 链路测试消息", outbox.content)
        assertEquals(HER_QQ_OUTBOX_STATUS_PENDING, outbox.status)
        assertEquals(1, afterDecision.behavior.roleGlobalOutreachBudget.globalOutreachCountToday)
        assertTrue(afterDecision.qqOutbox.isNotEmpty())

        val service = newUnattachedService()
        injectLazy(service, "coordinator\$delegate", lazyOf(coordinator))
        injectLazy(service, "scopeResolver\$delegate", lazyOf(PrologueHerScopeResolver(coordinator)))
        injectLazy(service, "memoryManager\$delegate", lazy<PrologueHerMemoryManager> {
            throw IllegalStateException("memory extraction disabled for outreach e2e isolation")
        })
        val qqClient = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            onMessage = { true },
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokenProvider = { "test-token" }
        )
        val manager = field(service, "qqClients").get(service) as PrologueHerQqClientManager<PrologueQQClient>
        val currentField = PrologueHerQqClientManager::class.java.getDeclaredField("current").apply { isAccessible = true }
        currentField.set(manager, qqClient)
        try {
            callSuspend(service, "deliverQqOutbox", outbox.id)
        } finally {
            runCatching { service.onDestroy() }
        }

        val final = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals("expected one real QQ HTTP send", 1, qqSendRequests.get())
        assertEquals(listOf("/v2/users/open-e2e-1/messages"), qqSendPaths)
        val finalOutbox = final.qqOutbox.single { it.id == outbox.id }
        assertEquals(HER_QQ_OUTBOX_STATUS_SENT, finalOutbox.status)
        assertEquals("qq-out-e2e-1", finalOutbox.externalMessageId)
        assertEquals("open-e2e-1", finalOutbox.targetId)
        val finalAction = final.behavior.intents.getValue(action.id)
        assertEquals(HER_ACTION_STATUS_COMPLETED, finalAction.status)
        assertEquals(HER_DELIVERY_PLATFORM_ACCEPTED, finalAction.deliveryState)
        assertEquals(HER_OUTCOME_PENDING, finalAction.outcomeState)
        assertEquals(action.id, finalOutbox.sourceActionIntentId)
        assertEquals(1, decideCalls)
        assertEquals(0, generateCalls)
        assertEquals(1, final.qqOutbox.size)
    }

    @Test
    fun `real Service send race with stale recovery resolves late SENT receipt`() = runBlocking {
        val requestStarted = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.url.encodedPath.endsWith("/messages")) {
                    qqSendRequests.incrementAndGet()
                    requestStarted.complete(Unit)
                    runBlocking { releaseResponse.await() }
                    json("""{"id":"qq-race-late-1"}""")
                } else {
                    MockResponse(code = 404)
                }
            }
        }
        val initial = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(
                activeEnabled = true,
                activeIntervalMinutes = 15,
                activeQuietStart = 0,
                activeQuietEnd = 0,
                behaviorEnabled = true,
                qq = HerQQConfig(enabled = true, activeEnabled = true, appId = "app")
            ))
        )
        val storage = InMemoryStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        coordinator.load()
        val resolver = PrologueHerScopeResolver(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val local = (resolver.resolve(state0.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID) as HerScopeResolution.Granted).access
        val created = coordinator.createQqPairingSession(local, now = 1_000L) as HerPairingCreateOutcome.Created
        val pending = coordinator.redeemQqPairing(local, created.command, externalAccountId = "open-e2e-1", now = 1_002L) as HerPairingRedeemOutcome.PendingActivation
        assertTrue(coordinator.confirmQqPendingBinding(local, pending.bindingId, now = 1_003L) is HerStateCommitResult.Committed)
        val paired = (coordinator.snapshot() as HerStateReadResult.Success).state
        val qqAccess = (resolver.resolve(paired.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "open-e2e-1") as HerScopeResolution.Granted).access
        val scopeId = qqAccess.scopeId!!
        val actionId = "act-race-e2e"
        val outboxId = "out-race-e2e"
        val messageId = "msg-race-e2e"
        val action = HerActionIntent(
            id = actionId, scopeId = scopeId, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SUBMITTED, deliveryState = HER_DELIVERY_QUEUED,
            sourceIntentionId = "intent-race-e2e", targetChannel = HER_CHANNEL_QQ_PRIVATE,
            targetKind = HER_QQ_KIND_PRIVATE, targetBindingId = qqAccess.bindingId.orEmpty(),
            generatedContent = "race content", summary = "race", topicKey = normalizeTopicKey("race"),
            createdAt = System.currentTimeMillis() - 20_000L, updatedAt = System.currentTimeMillis() - 10_000L,
            revision = 2L,
            delivery = HerActionDeliveryRef(localMessageId = messageId, outboxId = outboxId, transportEligibleAt = 0L)
        )
        val outbox = HerQqOutboxRecord(
            id = outboxId, idempotencyKey = outboxId, targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open-e2e-1", content = "race content", localMessageId = messageId,
            sourceActionIntentId = actionId, status = HER_QQ_OUTBOX_STATUS_PENDING,
            attempts = 0, createdAt = System.currentTimeMillis() - 20_000L,
            updatedAt = System.currentTimeMillis() - 10_000L
        )
        val message = HerChatMessage(
            id = messageId, role = "assistant", content = "race content", scopeId = scopeId,
            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
            sourceActionIntentId = actionId, outboxId = outboxId,
            createdAt = System.currentTimeMillis() - 10_000L
        )
        val seeded = paired.copy(
            settings = paired.settings.copy(
                activeEnabled = true, activeQuietStart = 0, activeQuietEnd = 0,
                behaviorEnabled = true,
                qq = paired.settings.qq.copy(enabled = true, activeEnabled = true)
            ),
            behavior = paired.behavior.copy(
                migrationState = HerBehaviorMigrationState.CONFIRMED,
                intents = mapOf(actionId to action)
            ),
            qqOutbox = listOf(outbox),
            messages = paired.messages + message
        )
        assertTrue(coordinator.replace(local, "seed-race-e2e", seeded) is HerStateCommitResult.Committed)
        val access = (resolver.resolve(paired.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID) as HerScopeResolution.Granted).access
        val service = newUnattachedService()
        injectLazy(service, "coordinator\$delegate", lazyOf(coordinator))
        injectLazy(service, "scopeResolver\$delegate", lazyOf(PrologueHerScopeResolver(coordinator)))
        injectLazy(service, "memoryManager\$delegate", lazy<PrologueHerMemoryManager> {
            throw IllegalStateException("memory extraction disabled for race isolation")
        })
        val qqClient = PrologueQQClient(
            appId = "app",
            appSecret = "secret",
            scope = scope,
            onMessage = { true },
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokenProvider = { "test-token" }
        )
        val manager = field(service, "qqClients").get(service) as PrologueHerQqClientManager<PrologueQQClient>
        val currentField = PrologueHerQqClientManager::class.java.getDeclaredField("current").apply { isAccessible = true }
        currentField.set(manager, qqClient)
        try {
            val delivery = launch(Dispatchers.Default) {
                callSuspend(service, "deliverQqOutbox", outboxId)
            }
            withTimeout(30_000L) { requestStarted.await() }
            // The real Service request is still in flight. Stale recovery moves it to UNKNOWN.
            val recovered = coordinator.recoverStaleQqSending(
                access, System.currentTimeMillis() + HER_QQ_OUTBOX_SENDING_STALE_MS + 5_000L
            )
            assertTrue("stale recovery failed: $recovered", recovered is HerStateCommitResult.Committed)
            val mid = (coordinator.snapshot() as HerStateReadResult.Success).state
            assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, mid.qqOutbox.single().status)
            assertEquals(HER_ACTION_STATUS_UNKNOWN, mid.behavior.intents.getValue(actionId).status)
            // Release the delayed gateway response; production code must route it as a late receipt.
            releaseResponse.complete(Unit)
            withTimeout(30_000L) { delivery.join() }
        } finally {
            runCatching { service.onDestroy() }
        }
        val final = (coordinator.snapshot() as HerStateReadResult.Success).state
        val resolved = final.behavior.intents.getValue(actionId)
        assertEquals(HER_ACTION_STATUS_COMPLETED, resolved.status)
        assertEquals(HER_DELIVERY_PLATFORM_ACCEPTED, resolved.deliveryState)
        assertEquals(HER_OUTCOME_PENDING, resolved.outcomeState)
        assertEquals(HER_QQ_OUTBOX_STATUS_SENT, final.qqOutbox.single().status)
        assertEquals("qq-race-late-1", final.qqOutbox.single().externalMessageId)
        assertEquals(HerChatMessageDeliveryStatus.SENT, final.messages.single { it.id == messageId }.deliveryStatus)
        assertEquals(1, final.behavior.intents.size)
        assertEquals(1, qqSendRequests.get())
    }

    private fun newUnattachedService(): PrologueHerService =
        Robolectric.buildService(PrologueHerService::class.java).get()

    private fun field(target: Any, name: String): java.lang.reflect.Field =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private fun injectLazy(target: Any, fieldName: String, value: Lazy<*>) {
        field(target, fieldName).set(target, value)
    }

    private suspend fun callSuspend(target: Any, name: String, vararg args: Any?): Any? {
        val method = target.javaClass.getDeclaredMethod(
            name,
            *args.map { it!!::class.java }.toTypedArray(),
            Continuation::class.java
        ).apply { isAccessible = true }
        return suspendCoroutineUninterceptedOrReturn { continuation ->
            try {
                method.invoke(target, *args, continuation)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    private fun fakeWebSocket(sent: MutableList<String>): WebSocket =
        Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java)
        ) { _, method, args ->
            when (method.name) {
                "send" -> {
                    sent += args!![0] as String
                    true
                }
                "close" -> true
                "cancel" -> Unit
                "queueSize" -> 0L
                "request" -> null
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as WebSocket

    private fun sse(content: String): MockResponse {
        val chunk = JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject().put(
                    "delta",
                    JSONObject().put("content", content)
                )
            )
        ).toString()
        return MockResponse.Builder()
            .code(200)
            .addHeader("Content-Type", "text/event-stream")
            .body("data: $chunk\n\ndata: [DONE]\n\n")
            .build()
    }

    private fun json(body: String): MockResponse = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()

    private class InMemoryStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        var persistedState: HerState = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            persistedState = state
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
}
