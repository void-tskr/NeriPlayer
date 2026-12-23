package com.dsh.unzip.ui.her

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private fun emptyStatusFixture(): HerStatusFixture {
    val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    val access = (
        resolveScopeInState(base, base.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access
    return HerStatusFixture(
        state = base,
        access = access,
        scopeId = access.scopeId.orEmpty(),
        otherScopeId = "missing-other-scope",
        now = 1_700_000_000_000L
    )
}

private class StatusDriver(
    fixture: HerStatusFixture = herStatusFixture()
) {
    val state = mutableStateOf(fixture.state)
    val module = mutableStateOf(HerStatusModule.HEALTH)
    val selected = mutableStateOf<String?>(null)
    val query = mutableStateOf("")
    val kind = mutableStateOf(HER_MEMORY_FILTER_ALL)
    val layer = mutableStateOf(HER_STATUS_LAYER_ALL)
    val status = mutableStateOf(HER_MEMORY_FILTER_ALL)
    val limit = mutableIntStateOf(HER_STATUS_MEMORY_PAGE_SIZE)
    val dark = mutableStateOf(false)
    val style = mutableStateOf(UiStyle.Material)
    val searchFailure = mutableStateOf(false)
    val now = fixture.now
    val erased = mutableListOf<String>()
    val confirmed = mutableListOf<String>()
    val updated = mutableListOf<String>()
    val pickedPortrait = mutableIntStateOf(0)
    val clearedPortrait = mutableIntStateOf(0)
    val retries = mutableIntStateOf(0)
    var eraseFailure: HerStateCommitResult? = null

    val actions = HerStatusActions(
        moduleChange = { module.value = it; if (it != HerStatusModule.MEMORY) selected.value = null },
        queryChange = { query.value = it; limit.intValue = HER_STATUS_MEMORY_PAGE_SIZE },
        kindChange = { kind.value = it; limit.intValue = HER_STATUS_MEMORY_PAGE_SIZE },
        layerChange = { layer.value = it; limit.intValue = HER_STATUS_MEMORY_PAGE_SIZE },
        statusChange = { status.value = it; limit.intValue = HER_STATUS_MEMORY_PAGE_SIZE },
        loadMore = { limit.intValue += HER_STATUS_MEMORY_PAGE_SIZE },
        retrySearch = { retries.intValue++; searchFailure.value = false },
        selectMemory = { selected.value = it },
        backToList = { selected.value = null },
        updateMemory = { memory, content, memoryKind, importance, confirmedValue, done ->
            val newState = state.value.copy(
                memories = state.value.memories.map {
                    if (it.id == memory.id) it.copy(
                        content = content, kind = memoryKind, importance = importance,
                        userConfirmed = confirmedValue, updatedAt = now + 1_000L
                    ) else it
                }
            )
            updated += memory.id
            state.value = newState
            done(HerStateCommitResult.Committed(newState, newState.stateRevision))
        },
        confirmMemory = { memory, done ->
            val newState = state.value.copy(
                memories = state.value.memories.map {
                    if (it.id == memory.id) it.copy(userConfirmed = true, updatedAt = now + 500L) else it
                }
            )
            confirmed += memory.id
            state.value = newState
            done(HerStateCommitResult.Committed(newState, newState.stateRevision))
        },
        eraseMemory = { memory, done ->
            val failure = eraseFailure
            if (failure != null) {
                done(failure)
            } else {
                val newState = state.value.copy(
                    memories = state.value.memories.filterNot { it.id == memory.id }
                )
                erased += memory.id
                state.value = newState
                done(HerStateCommitResult.Committed(newState, newState.stateRevision))
            }
        },
        pickPortrait = { pickedPortrait.intValue++ },
        clearPortrait = { clearedPortrait.intValue++ },
        writeDiary = {},
        generateSelf = {},
        openDiaryArchive = {},
        openPersona = {}
    )
}

@Composable
private fun StatusHost(driver: StatusDriver) {
    val state = driver.state.value
    val access = remember(state) { state.localOwnerMemoryAccess() }
    val graph = remember(state) { buildHerStatusGraph(state, access, driver.now) }
    val overview = remember(state, graph) {
        buildHerStatusCenterUi(state, access, graph, emptyList(), driver.now)
    }
    val detail = remember(state, driver.selected.value, graph) {
        driver.selected.value?.let {
            buildHerStatusMemoryDetail(state, access, it, graph, driver.now)
        }
    }
    val search = if (driver.searchFailure.value) {
        HerStatusMemorySearchState(
            scopeId = access?.scopeId.orEmpty(),
            failed = true,
            errorMessage = "模拟读取失败"
        )
    } else {
        val page = buildHerStatusMemoryPage(
            state, access,
            HerStatusMemoryQuery(
                driver.query.value, driver.kind.value, driver.layer.value, driver.status.value
            ),
            driver.limit.intValue, emptyList(), driver.now
        )
        HerStatusMemorySearchState(scopeId = access?.scopeId.orEmpty(), page = page)
    }
    HerStatusCenterContent(
        state = state,
        access = access,
        overview = overview,
        persona = state.persona,
        selectedModule = driver.module.value,
        selectedMemoryId = driver.selected.value,
        memoryDetail = detail,
        searchState = search,
        query = driver.query.value,
        kind = driver.kind.value,
        layer = driver.layer.value,
        status = driver.status.value,
        expandedFeeling = false,
        onToggleFeeling = {},
        actions = driver.actions,
        modifier = Modifier
    )
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrologueHerStatusCenterComposeTest {
    @get:Rule val compose = createComposeRule()

    private fun setStatus(driver: StatusDriver) {
        compose.setContent {
            NeriTheme(false, driver.dark.value, false, "885522", uiStyle = driver.style.value, animateColors = false) {
                StatusHost(driver)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `all four tabs exist switch modules and memory detail stays inside status center`() {
        val driver = StatusDriver()
        setStatus(driver)
        listOf("health", "brain", "self", "memory").forEach {
            compose.onNodeWithTag("status-tab-$it").assertExists()
        }
        compose.onNodeWithText("身心状态").assertExists()
        compose.onNodeWithText("有点开心").assertExists()
        compose.onNodeWithText("最近一次感受").assertExists()

        compose.onNodeWithTag("status-tab-brain").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("认知状态").assertExists()
        compose.onNodeWithText("最近认知活动").assertExists()
        compose.onNodeWithText("有点开心").assertExists()
        compose.onNodeWithTag("status-tab-self").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("自我状态").assertExists()
        compose.onNodeWithText("有点开心").assertExists()
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("记忆库").assertExists()
        compose.onNodeWithText("有点开心").assertExists()

        compose.onNodeWithText("用户喜欢清香乌龙茶").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-detail").assertExists()
        listOf("health", "brain", "self", "memory").forEach {
            compose.onNodeWithTag("status-tab-$it").assertExists()
        }
        compose.onNodeWithText("有点开心").assertExists()
        compose.onNodeWithText("记忆详情").assertExists()
        compose.onAllNodesWithText("返回记忆列表")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-detail").assertDoesNotExist()
        compose.onNodeWithText("记忆库").assertExists()
    }

    @Test
    fun `health brain self values empty state and theme switch stay real`() {
        val driver = StatusDriver()
        var surfaceLuminance = 0f
        compose.setContent {
            NeriTheme(driver.dark.value, false, false, "885522", uiStyle = driver.style.value, animateColors = false) {
                val surface = MaterialTheme.colorScheme.surface
                SideEffect { surfaceLuminance = surface.luminance() }
                StatusHost(driver)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("92%").assertExists()
        compose.onNodeWithText("+0.30").assertExists()
        assertTrue(compose.onAllNodesWithText("困意").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("当前时段").assertExists()
        val lightLuminance = surfaceLuminance
        driver.dark.value = true
        compose.waitForIdle()
        assertTrue("dark surface should be darker", surfaceLuminance < lightLuminance)
        compose.onNodeWithText("身心状态").assertExists()
        driver.style.value = UiStyle.Clean
        compose.waitForIdle()
        compose.onNodeWithText("身心状态").assertExists()

        compose.onNodeWithTag("status-tab-brain").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("43%").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("0.30").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("进一步查看").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("预测及预测核对").assertExists()
        compose.onNodeWithTag("status-tab-self").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("80%").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("我在学着把关心说出口。").assertExists()
        compose.onNodeWithText("联系需求").assertExists()
        compose.onNodeWithText("进一步查看").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("被动稳态需求").performScrollTo().assertExists()
    }

    @Test
    fun `empty character data uses explicit empty states in every module`() {
        val driver = StatusDriver(emptyStatusFixture())
        setStatus(driver)
        compose.onNodeWithText("还没有身心状态记录").assertExists()
        compose.onNodeWithTag("status-tab-brain").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("还没有认知状态记录").assertExists()
        compose.onNodeWithTag("status-tab-self").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("还没有自我状态记录").assertExists()
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("当前 Scope 还没有有效记忆").assertExists()
    }

    @Test
    fun `memory search filter paging and in-place detail show sources and related records`() {
        val driver = StatusDriver()
        driver.limit.intValue = 1
        setStatus(driver)
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("记忆库").assertExists()
        compose.onNodeWithText("当前有效 3", substring = true).assertExists()
        compose.onNodeWithText("加载更多（已显示 1 / 3）").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        compose.onNodeWithText("用户最近在学日语").assertExists()

        compose.onNodeWithTag("status-memory-search").performTextInput("日语")
        compose.waitForIdle()
        compose.onNodeWithText("用户最近在学日语").assertExists()
        compose.onNodeWithText("用户喜欢清香乌龙茶").assertDoesNotExist()
        compose.onNodeWithContentDescription("清空搜索").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("status-filter-类型-preference").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("用户最近在学日语").assertExists()
        compose.onNodeWithText("用户喜欢清香乌龙茶").assertDoesNotExist()

        compose.onNodeWithTag("status-filter-类型-all").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-search").performTextInput("不存在")
        compose.waitForIdle()
        compose.onNodeWithText("没有找到匹配“不存在”的记忆").assertExists()
        compose.onNodeWithText("清除筛选").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("用户喜欢清香乌龙茶").assertExists()

        compose.onNodeWithTag("status-memory-search").performTextInput("清香")
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-card-mem-status-a").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-detail").assertExists()
        assertTrue(compose.onAllNodesWithText("我最近很喜欢清香乌龙茶", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("一起聊到喜欢的茶和日常分享", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("用户最近在学日语", substring = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("可确认的情绪体验关联").assertExists()
        compose.onNodeWithText("进一步查看", substring = true).assertDoesNotExist()
        compose.onNodeWithText("确认记忆").assertDoesNotExist()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("编辑").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(600L)
        compose.onNodeWithText("编辑记忆").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.mainClock.advanceTimeBy(600L)
        compose.onNodeWithText("编辑记忆").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun `candidate confirm edit save and erase success or failure refresh detail and list`() {
        val driver = StatusDriver()
        setStatus(driver)
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-card-mem-status-b").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("确认记忆").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("mem-status-b"), driver.confirmed)
        compose.onNodeWithText("确认记忆").assertDoesNotExist()
        compose.onNodeWithText("这条记忆已确认，不显示候选确认操作。").assertExists()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("编辑").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(600L)
        compose.onNode(hasSetTextAction()).performTextReplacement("用户最近开始学习日语语法")
        compose.onNodeWithText("保存").performClick()
        compose.mainClock.advanceTimeBy(600L)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(listOf("mem-status-b"), driver.updated)
        compose.onNodeWithText("编辑记忆").assertDoesNotExist()
        assertTrue(compose.onAllNodesWithText("用户最近开始学习日语语法", substring = true).fetchSemanticsNodes().isNotEmpty())

        driver.eraseFailure = HerStateCommitResult.PersistFailed(IllegalStateException("磁盘写入失败"))
        compose.onNodeWithText("删除记忆（精准 ERASURE）").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("删除这条记忆？").assertExists()
        compose.onNodeWithText("确认删除").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("保存失败，原数据未修改：磁盘写入失败").assertExists()
        compose.onNodeWithTag("status-memory-detail").assertExists()
        assertTrue(driver.erased.isEmpty())
        assertTrue(driver.state.value.memories.any { it.id == "mem-status-b" })

        driver.eraseFailure = null
        compose.onNodeWithText("删除记忆（精准 ERASURE）").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("确认删除").performClick()
        compose.waitForIdle()
        assertEquals(listOf("mem-status-b"), driver.erased)
        compose.onNodeWithTag("status-memory-detail").assertDoesNotExist()
        compose.onNodeWithText("用户最近开始学习日语语法").assertDoesNotExist()
        assertTrue(driver.state.value.memories.none { it.id == "mem-status-b" })
    }

    @Test
    fun `no source state and failed search expose honest empty and retry states`() {
        val driver = StatusDriver()
        setStatus(driver)
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        driver.searchFailure.value = true
        compose.waitForIdle()
        compose.onNodeWithText("加载记忆失败：模拟读取失败").assertExists()
        compose.onNodeWithText("重试").performClick()
        compose.waitForIdle()
        assertEquals(1, driver.retries.intValue)
        compose.onNodeWithText("记忆记录").assertExists()

        compose.onNodeWithTag("status-memory-card-mem-status-no-source").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("暂无已记录且当前 Scope 可访问的来源消息或事件。").performScrollTo().assertExists()
        compose.onNodeWithText("暂无可确认的情绪体验关联。").performScrollTo().assertExists()
        compose.onNodeWithText("没有记录到关联记忆。").performScrollTo().assertExists()
    }

    @Test
    fun `font scale layout keeps all four tabs inside narrow root`() {
        val driver = StatusDriver()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                    StatusHost(driver)
                }
            }
        }
        compose.waitForIdle()
        val root = compose.onNodeWithTag("status-center").fetchSemanticsNode().boundsInRoot
        listOf("health", "brain", "self", "memory").forEach { id ->
            val node = compose.onNodeWithTag("status-tab-$id")
            node.assertExists()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("tab $id left inside root", bounds.left >= root.left - 1f)
            assertTrue("tab $id right inside root", bounds.right <= root.right + 1f)
        }
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("记忆库").assertExists()
        compose.onNodeWithTag("status-center").assertExists()
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrologueHerStatusCenterNarrowComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `small phone uses adaptive stack without horizontal clipping and opens memory detail`() {
        val driver = StatusDriver()
        compose.setContent {
            NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                StatusHost(driver)
            }
        }
        compose.waitForIdle()
        val root = compose.onNodeWithTag("status-center").fetchSemanticsNode().boundsInRoot
        listOf("health", "brain", "self", "memory").forEach { id ->
            val node = compose.onNodeWithTag("status-tab-$id")
            node.assertExists()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("narrow tab $id fits width", bounds.left >= root.left - 1f && bounds.right <= root.right + 1f)
        }
        compose.onNodeWithTag("status-tab-memory").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("记忆库").assertExists()
        val search = compose.onNodeWithTag("status-memory-search")
        search.performScrollTo()
        val searchBounds = search.fetchSemanticsNode().boundsInRoot
        assertTrue(searchBounds.left >= root.left - 1f && searchBounds.right <= root.right + 1f)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(10)
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-card-mem-status-a").performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        compose.waitForIdle()
        compose.onNodeWithTag("status-memory-detail").assertExists()
        compose.onAllNodesWithText("返回记忆列表").fetchSemanticsNodes().isNotEmpty().let(::assertTrue)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("有点开心").fetchSemanticsNodes().isNotEmpty())
    }
}
