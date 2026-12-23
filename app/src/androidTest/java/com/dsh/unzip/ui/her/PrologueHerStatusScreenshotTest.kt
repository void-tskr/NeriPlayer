package com.dsh.unzip.ui.her

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.Base64
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.testing.TestComposeActivity
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Captures real screenshots of the production character home screen running on
 * the Android emulator. The encrypted state is loaded through PrologueHerStore
 * and the whole PrologueHerScreen (header, character status center, dock) is
 * rendered by the real Compose code. The fixture image is a generated test
 * portrait used to verify the replaceable portrait slot; no user portrait is
 * replaced by the implementation.
 */
@RunWith(AndroidJUnit4::class)
class PrologueHerStatusScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<TestComposeActivity>()

    private val appContext get() = compose.activity.applicationContext

    private fun fixturePortraitBase64(): String {
        val bitmap = Bitmap.createBitmap(640, 760, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 640f, 760f,
            intArrayOf(Color.rgb(232, 214, 255), Color.rgb(176, 202, 255), Color.rgb(255, 226, 231)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 640f, 760f, paint)
        paint.shader = null
        paint.color = Color.argb(70, 255, 255, 255)
        canvas.drawCircle(500f, 150f, 90f, paint)
        paint.color = Color.rgb(112, 87, 166)
        canvas.drawCircle(320f, 300f, 105f, paint)
        paint.color = Color.rgb(255, 244, 239)
        canvas.drawOval(190f, 390f, 450f, 760f, paint)
        paint.color = Color.rgb(92, 70, 145)
        canvas.drawRect(210f, 250f, 430f, 430f, paint)
        paint.color = Color.rgb(255, 195, 205)
        canvas.drawCircle(280f, 320f, 10f, paint)
        canvas.drawCircle(360f, 320f, 10f, paint)
        paint.color = Color.argb(170, 255, 177, 193)
        canvas.drawCircle(320f, 370f, 22f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bitmap.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun fixtureState(): HerState {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState()).copy(
            persona = HerPersona(
                name = "小序",
                identity = "住在序里的角色",
                style = "自然、亲近、认真倾听",
                portraitBase64 = fixturePortraitBase64()
            )
        )
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val channel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val now = System.currentTimeMillis()
        val memA = HerMemory(
            id = "shot-mem-a", kind = "relationship", content = "喜欢轻松自然的聊天",
            importance = 4, confidence = 0.9f, userConfirmed = true, scopeId = scope.id,
            sourceMessageIds = listOf("shot-msg-1", "shot-msg-2"), sourceMessageId = "shot-msg-1",
            sourceChannelId = channel.id, sourceConversationId = channel.id,
            layer = HER_MEMORY_LAYER_L2, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            provenanceStatus = HER_PROVENANCE_VERIFIED, proposalId = "shot-prop-a",
            createdAt = now - 40_000, updatedAt = now - 10_000, occurredAt = now - 45_000
        )
        val memB = HerMemory(
            id = "shot-mem-b", kind = "fact", content = "喜欢花和春天的偏好",
            importance = 3, confidence = 0.82f, userConfirmed = false, scopeId = scope.id,
            sourceMessageIds = listOf("shot-msg-2"), sourceChannelId = channel.id,
            sourceConversationId = channel.id, layer = HER_MEMORY_LAYER_L1,
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, provenanceStatus = HER_PROVENANCE_UNAVAILABLE,
            createdAt = now - 30_000, updatedAt = now - 8_000
        )
        val memC = HerMemory(
            id = "shot-mem-c", kind = "preference", content = "对花和春天的偏好",
            importance = 3, confidence = 0.74f, userConfirmed = false, scopeId = scope.id,
            layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            provenanceStatus = HER_PROVENANCE_UNKNOWN,
            createdAt = now - 35_000, updatedAt = now - 6_000
        )
        val memD = HerMemory(
            id = "shot-mem-d", kind = "preference", content = "关于某次开心的互动",
            importance = 4, confidence = 0.88f, userConfirmed = true, scopeId = scope.id,
            layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            provenanceStatus = HER_PROVENANCE_VERIFIED,
            createdAt = now - 28_000, updatedAt = now - 5_000
        )
        val event = HerEvent(
            id = "shot-evt-a", summary = "一起聊到了花和春天", importance = 3,
            scopeId = scope.id, sourceMessageIds = listOf("shot-msg-1", "shot-msg-2"),
            sourceChannelId = channel.id, sourceConversationId = channel.id,
            createdAt = now - 30_000, updatedAt = now - 25_000, occurredAt = now - 40_000
        )
        val messages = listOf(
            HerChatMessage(
                id = "shot-msg-1", role = "user", content = "最近看到花开了，心情很好。",
                createdAt = now - 45_000, scopeId = scope.id, channelId = channel.id,
                conversationId = channel.id, provenanceStatus = HER_PROVENANCE_VERIFIED
            ),
            HerChatMessage(
                id = "shot-msg-2", role = "assistant", content = "听起来很温柔，我也跟着开心了一点。",
                createdAt = now - 42_000, scopeId = scope.id, channelId = channel.id,
                conversationId = channel.id, provenanceStatus = HER_PROVENANCE_VERIFIED
            )
        )
        val proposal = HerMemoryProposal(
            id = "shot-prop-a", scopeId = scope.id, targetMemoryId = memA.id,
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, layer = HER_MEMORY_LAYER_L2,
            kind = memA.kind, content = memA.content, sourceMessageIds = listOf("shot-msg-1", "shot-msg-2"),
            sourceEventIds = listOf(event.id), sourceChannelId = channel.id,
            sourceConversationId = channel.id,
            governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            evidenceSummary = "多次自然对话支持", createdAt = now - 30_000, decidedAt = now - 25_000
        )
        val evidence = HerMemoryEvidence(
            id = "shot-evidence-a", sourceId = "shot-msg-1", scopeId = scope.id,
            channelId = channel.id, conversationId = channel.id, role = "user",
            occurredAt = now - 45_000, excerpt = "最近看到花开了，心情很好。",
            memoryIds = listOf(memA.id), eventIds = listOf(event.id), createdAt = now - 30_000
        )
        val cognitionScope = HerCognitionScopeState(
            scopeId = scope.id,
            emotion = HerEmotionState(
                dims = mapOf("喜" to 0.36f, "感激" to 0.19f, "自豪" to 0.13f, "思" to 0.07f, "忧" to 0.04f, "悲" to 0.03f),
                fastDims = mapOf("喜" to 0.14f, "感激" to 0.05f, "自豪" to 0.04f, "思" to 0.02f),
                mood = 0.32f, drift = 0.2f, ruminationLoad = 0.12f,
                pent = mapOf("忧" to 0.03f), lastTickAt = now
            ),
            neurochem = HerNeurochemState(), psyche = HerPsycheState(reframeSkill = 0.81f, lastTickAt = now),
            selfModel = HerSelfModelState(
                agency = mapOf("care" to HerAgencyBelief(name = "care", label = "照顾", expected = 0.72f, count = 3, hit = 2)),
                agencyLog = listOf(HerAgencyLogEntry(text = "这次回应让她感觉被理解", at = now - 20_000, id = "shot-agency")),
                needs = HerNeedsState(
                    contactLevel = 0.52f, understoodLevel = 0.48f, novelty = 0.26f,
                    setpoints = mapOf("contact" to 0.2f, "understood" to 0.3f, "novelty" to 0.1f),
                    lastNeedsAt = now - 20_000
                ),
                knowledge = HerKnowledgeCalibration(
                    bias = 0.04f, count = 4, right = 3, lastText = "花的偏好", lastFok = 0.64f,
                    lastGot = true, lastAt = now - 18_000
                ),
                predictions = listOf(
                    HerSelfPrediction(
                        id = "shot-pred-1", kind = "feel", emotion = "喜", sure = 0.63f, signal = 0.63f,
                        done = "right", checkedAt = now - 16_000, at = now - 25_000, due = now - 20_000,
                        say = "会觉得轻松"
                    ),
                    HerSelfPrediction(
                        id = "shot-pred-2", kind = "feel", emotion = "喜", sure = 0.58f, signal = 0.58f,
                        at = now - 12_000, due = now + 3_600_000, say = "还会保持一点开心"
                    )
                ),
                conflicts = listOf(
                    HerCognitiveConflict(
                        label = "想靠近又怕打扰", pull = 0.28f, at = now - 22_000,
                        advancedAt = now - 19_000, id = "shot-conflict"
                    )
                ),
                lastTickAt = now
            ),
            memoryLinks = listOf(
                HerEmotionMemoryLink(
                    id = "shot-link-a", scopeId = scope.id, sourceMessageId = "shot-msg-1",
                    memoryIds = listOf(memA.id), eventIds = listOf(event.id),
                    dims = mapOf("喜" to 0.36f, "感激" to 0.19f), intensity = 0.36f,
                    confidence = 0.9f, createdAt = now - 35_000, updatedAt = now - 15_000
                )
            ),
            lastSleepAt = now - 3_600_000, updatedAt = now - 10_000
        )
        return base.copy(
            messages = messages,
            memories = listOf(memA, memB, memC, memD),
            events = listOf(event),
            reflections = listOf(
                HerReflection(
                    id = "shot-ref", content = "这次互动让我感觉不错，但我还需要更多经历来确认自己的判断。",
                    periodStart = now - 86_400_000, periodEnd = now - 3_600_000,
                    sourceMemoryIds = listOf(memA.id), sourceEventIds = listOf(event.id),
                    sourceChannelIds = listOf(channel.id), scopeId = scope.id,
                    createdAt = now - 3_600_000, provenanceStatus = HER_PROVENANCE_VERIFIED
                )
            ),
            selfVersions = listOf(
                HerSelfVersion(
                    id = "shot-self", content = "我在学着自然地说出关心。",
                    scopeId = scope.id, createdAt = now - 7_200_000,
                    sourceMemoryIds = listOf(memA.id), provenanceStatus = HER_PROVENANCE_VERIFIED
                )
            ),
            memoryProposals = listOf(proposal),
            memoryEvidences = listOf(evidence),
            cognition = HerCognitionState(scopes = mapOf(scope.id to cognitionScope)),
            dynamicState = base.dynamicState.copy(
                relationship = HerRelationship(familiarity = 64, trust = 68, closeness = 68),
                updatedAt = now - 10_000
            )
        )
    }

    private fun installFixture() {
        val saved = runBlocking { PrologueHerStore.saveState(appContext, fixtureState()) }
        assertTrue("fixture state save failed", saved.isSuccess)
    }

    private fun saveScreenshot(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val bytes = ByteArrayOutputStream()
        assertTrue("screenshot encode failed: $name", bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        val payload = bytes.toByteArray()
        // Other instrumented tests in the same shard clean filesDir; keep screenshots
        // in a sibling app-private directory and an external app-specific mirror so CI
        // collection has two independent paths.
        val internalDir = appContext.getDir("status-screenshots", Context.MODE_PRIVATE).apply { mkdirs() }
        val internalFile = File(internalDir, "$name.png")
        FileOutputStream(internalFile).use { it.write(payload) }
        appContext.getExternalFilesDir(null)?.let { root ->
            val externalDir = File(root, "prologue-status-screenshots").apply { mkdirs() }
            File(externalDir, "$name.png").writeBytes(payload)
        }
        Log.i("PrologueHerStatusScreenshots", "screenshot=${internalFile.absolutePath} bytes=${internalFile.length()}")
    }

    private fun enterStatusCenter() {
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodesWithText("角色").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("角色")[0].performClick()
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodesWithText("精力").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    @Test
    fun captureLightThemeStatusCenterScreenshots() {
        installFixture()
        try {
            compose.setContent {
                NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                    Surface(modifier = androidx.compose.ui.Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrologueHerScreen(onExit = {})
                    }
                }
            }
            enterStatusCenter()
            saveScreenshot("status-health-light")
            compose.onNodeWithTag("status-tab-brain").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("认知状态").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-brain-light")
            compose.onNodeWithTag("status-tab-self").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("自我状态").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-self-light")
            compose.onNodeWithTag("status-tab-memory").performClick()
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText("记忆库").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onAllNodes(hasScrollToIndexAction())[1].performScrollToIndex(6)
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("关于某次开心的互动").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-memory-light")
            compose.onAllNodes(hasScrollToIndexAction())[1].performScrollToIndex(9)
            compose.waitForIdle()
            compose.onNodeWithTag("status-memory-card-shot-mem-a").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("记忆详情").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-memory-detail-light")
            compose.onNodeWithText("来源追踪").performScrollTo()
            compose.waitForIdle()
            saveScreenshot("status-memory-source-light")
        } finally {
            runBlocking {
                runCatching {
                    PrologueHerStore.saveState(
                        appContext, PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
                    )
                }
            }
        }
    }

    @Test
    fun editMemoryFromStatusCenterDetailUpdatesRealAppState() {
        installFixture()
        try {
            compose.setContent {
                NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                    Surface(modifier = androidx.compose.ui.Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrologueHerScreen(onExit = {})
                    }
                }
            }
            enterStatusCenter()
            compose.onNodeWithTag("status-tab-memory").performClick()
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText("记忆库").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onAllNodes(hasScrollToIndexAction())[1].performScrollToIndex(9)
            compose.waitForIdle()
            compose.onNodeWithTag("status-memory-card-shot-mem-a").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("记忆详情").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("编辑").performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("编辑记忆").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasSetTextAction()).performTextReplacement("喜欢自然亲近的聊天，也喜欢被认真回应。")
            compose.onNodeWithText("保存").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("喜欢自然亲近的聊天，也喜欢被认真回应。", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            runBlocking {
                runCatching {
                    PrologueHerStore.saveState(
                        appContext, PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
                    )
                }
            }
        }
    }

    @Test
    fun captureDarkThemeStatusCenterScreenshots() {
        installFixture()
        try {
            compose.setContent {
                NeriTheme(false, true, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                    Surface(modifier = androidx.compose.ui.Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrologueHerScreen(onExit = {})
                    }
                }
            }
            enterStatusCenter()
            saveScreenshot("status-health-dark")
            compose.onNodeWithTag("status-tab-brain").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("认知状态").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-brain-dark")
            compose.onNodeWithTag("status-tab-self").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("自我状态").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-self-dark")
            compose.onNodeWithTag("status-tab-memory").performClick()
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText("记忆库").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onAllNodes(hasScrollToIndexAction())[1].performScrollToIndex(6)
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("关于某次开心的互动").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            saveScreenshot("status-memory-dark")
        } finally {
            runBlocking {
                runCatching {
                    PrologueHerStore.saveState(
                        appContext, PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
                    )
                }
            }
        }
    }
}
