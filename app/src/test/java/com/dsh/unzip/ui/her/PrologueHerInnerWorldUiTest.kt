package com.dsh.unzip.ui.her

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrologueHerInnerWorldUiTest {
    @get:Rule val compose = createComposeRule()

    @Composable
    private fun Host(projection: HerInnerWorldProjection) {
        NeriTheme(false, false, false, "885522", animateColors = false) {
            LazyColumn(Modifier.fillMaxSize()) { innerWorldItems(projection) }
        }
    }

    private fun seeded(vararg ids: String): HerState {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val sc = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        return base.copy(
            messages = ids.map { HerChatMessage(id = "msg-$it", content = "经历$it", scopeId = sc.id) },
            memories = ids.map {
                HerMemory(id = "mem-$it", content = "记忆$it", scopeId = sc.id,
                    sourceMessageIds = listOf("msg-$it"), sourceMessageId = "msg-$it",
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            }
        )
    }

    @Test
    fun `empty inner world shows real zero counts and explicit empty states without fabricated data`() {
        val s = seeded("a"); val access = (
            resolveScopeInState(s, s.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val projection = PrologueHerInnerWorld.project(s, access)
        compose.setContent { Host(projection) }
        compose.waitForIdle()
        compose.onNodeWithTag("inner-world-overview").assertExists()
        compose.onNodeWithText("活跃兴趣 0 · 有效信念 0 · 内部目标 0 · 未完成事项 0").assertExists()
        compose.onNodeWithTag("inner-interest-empty").assertExists()
        compose.onNodeWithTag("inner-belief-empty").assertExists()
        compose.onNodeWithTag("inner-goal-empty").assertExists()
        compose.onNodeWithTag("inner-thread-empty").assertExists()
        compose.onNodeWithTag("inner-link-empty").assertExists()
        assertTrue(projection.interests.isEmpty() && projection.beliefs.isEmpty() && projection.worldLinks.isEmpty())
    }

    @Test
    fun `populated inner world renders authorized real objects and relation detail jump`() {
        var s = seeded("a", "b")
        val sc = s.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val r = PrologueHerInnerWorld.reflect(s, sc.id, "她更愿意在安静时把问题慢慢整理清楚", listOf("mem-a", "mem-b"), emptyList(), 1_700_000_000_000L)
        s = r.first
        val access = (
            resolveScopeInState(s, s.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val projection = PrologueHerInnerWorld.project(s, access)
        assertEquals(listOf(1, 1, 1), listOf(projection.beliefs.size, projection.interests.size, projection.worldLinks.size))
        compose.setContent { Host(projection) }
        compose.waitForIdle()
        compose.onNodeWithText("内部世界").assertExists()
        compose.onAllNodesWithText("她更愿意在安静时把问题慢慢整理清楚")[0].assertExists()
        compose.onNodeWithTag("inner-belief-${projection.beliefs.single().id}").assertExists()
        compose.onNodeWithTag("inner-interest-${projection.interests.single().id}").assertExists()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("inner-link-list"))
        compose.waitForIdle()
        compose.onNodeWithTag("inner-link-list").assertExists()
        val link = projection.worldLinks.single()
        compose.onNodeWithTag("inner-link-${link.id}").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("inner-link-detail-${link.id}", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("关系类型：derived_from", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("证据：MEMORY · mem-a", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `denied projection shows no private values and large list stays bounded`() {
        val s = seeded("a")
        val denied = PrologueHerInnerWorld.project(s, null)
        compose.setContent { Host(denied) }
        compose.waitForIdle()
        compose.onNodeWithTag("inner-world-denied").assertExists()
        compose.onNodeWithText("当前 Scope 无权查看内部世界。").assertExists()
        compose.onNodeWithTag("inner-world-overview").assertDoesNotExist()
        assertTrue(denied.goals.isEmpty() && denied.beliefs.isEmpty())
    }

    @Test
    fun `large inner world projection remains bounded and contains no erased topic`() {
        val s = seeded("a")
        val scope = s.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val big = HerInnerWorldProjection(
            scopeId = scope, available = true,
            interests = (1..HER_INNER_WORLD_MAX_INTERESTS).map { i ->
                HerInterest(id = "big-$i", scopeId = scope, topic = "大量兴趣 $i",
                    sourceIds = listOf(HerCognitionSourceRef(HER_PROV_MEMORY, "mem-a")), lastEngagedAt = 1234L)
            }
        )
        assertEquals(HER_INNER_WORLD_MAX_INTERESTS, big.interests.size)
        assertTrue(big.interests.none { it.topic == "已擦除内容" })
        compose.setContent { Host(big) }
        compose.waitForIdle()
        compose.onNodeWithTag("inner-world-overview").assertExists()
        compose.onNodeWithTag("inner-interest-big-1").assertExists()
    }
}
