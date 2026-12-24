package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerStatusUiTest {
    @Test
    fun `health brain self and left values bind real fields and mark unsupported ones`() {
        val fixture = herStatusFixture()
        val graph = buildHerStatusGraph(fixture.state, fixture.access, fixture.now)
        assertNotNull(graph)
        val ui = buildHerStatusCenterUi(
            fixture.state, fixture.access, graph, emptyList(), fixture.now
        )
        assertFalse(ui.accessDenied)
        assertEquals(fixture.scopeId, ui.scopeId)

        assertEquals("不错", ui.health.mood.label)
        val health = ui.health.metrics.associateBy { it.label }
        assertEquals("92%", health.getValue("精力").value)
        assertEquals("8%", health.getValue("疲劳").value)
        assertEquals("+0.30", health.getValue("心境变化").value)
        assertFalse(health.getValue("困意").available)
        assertEquals("—", health.getValue("困意").value)
        val joy = ui.health.emotions.first { it.key == "喜" }
        assertEquals(0.5f, joy.current, 0.0001f)
        assertEquals(0.2f, joy.fast, 0.0001f)
        assertEquals(0.3f, joy.tail, 0.0001f)
        assertTrue(ui.health.bodyClock.any { it.label == "最近休息" && it.available })
        assertTrue(ui.health.bodyClock.any { it.label == "困意" && !it.available })
        assertTrue(ui.health.bodyClock.any { it.label == "当前时段" && it.value.isNotBlank() })

        val brain = ui.brain.metrics.associateBy { it.label }
        assertEquals("43%", brain.getValue("注意力").value)
        assertEquals("75%", brain.getValue("记忆可得性").value)
        assertEquals("25%", brain.getValue("思考负荷").value)
        assertEquals("0.30", brain.getValue("预测误差").value)
        assertEquals("75%", ui.brain.activities.first { it.label == "记忆检索" }.value)
        assertFalse(ui.brain.activities.first { it.label == "理解把握" }.available)
        assertEquals("1 项 · 最大 30%", ui.brain.activities.first { it.label == "认知冲突" }.value)
        assertTrue(ui.brain.recentAvailable)
        assertTrue(ui.brain.recentDescription.isNotBlank())
        assertTrue(ui.brain.recentTime != "未记录")
        assertTrue(ui.brain.details.any { group -> group.lines.any { "FOK" in it } })
        assertTrue(ui.brain.details.any { group -> group.title == "预测及预测核对" })

        val self = ui.self.metrics.associateBy { it.label }
        assertEquals("80%", self.getValue("自主感").value)
        assertEquals("70%", self.getValue("关系稳定感").value)
        assertEquals("65%", self.getValue("情绪调节").value)
        assertEquals("60%", self.getValue("预测把握").value)
        assertEquals("70%", ui.self.tendencies.first { it.label == "自我一致性" }.value)
        assertTrue(ui.self.reflection.available)
        assertEquals("我在学着把关心说出口。", ui.self.reflection.content)
        assertTrue(ui.self.reflection.sourceLabel.contains("一起聊到喜欢的茶"))
        assertEquals(listOf("联系需求", "被理解需求", "新奇需求"), ui.self.needs.map { it.label })
        assertTrue(ui.self.needs.first { it.key == "contact" }.statusLabel == "高于基线")
        assertTrue(ui.self.needs.first { it.key == "understood" }.statusLabel == "接近基线")
        assertTrue(ui.self.details.any { group -> group.title.startsWith("被动稳态需求") && group.lines.any { "休息需求" in it } })

        assertEquals(3, ui.memory.accessibleTotal)
        assertEquals(3, ui.memory.activeCount)
        assertEquals(1, ui.memory.pendingCount)
        assertEquals(2, ui.memory.confirmedCount)
        assertEquals(3, ui.left.memoryCount)
        assertEquals(3, ui.left.graphNodeCount)
        assertNull(ui.left.thoughtCount)
        assertEquals("不错".let { "有点开心" }, ui.left.headline)
        assertTrue(ui.left.recentFeeling.available)
        assertTrue(ui.left.recentFeeling.summary.contains("喜悦"))
        assertEquals("我最近很喜欢清香乌龙茶", ui.left.recentFeeling.sourceExcerpt)
        assertEquals("用户 · 本地对话", ui.left.recentFeeling.sourceLabel)
    }

    @Test
    fun `missing data scope access and boundary values have explicit empty or denied states`() {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val access = (
            resolveScopeInState(base, base.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val empty = buildHerStatusCenterUi(base, access, null, emptyList(), 1_700_000_000_000L)
        assertFalse(empty.accessDenied)
        assertFalse(empty.health.available)
        assertFalse(empty.brain.available)
        assertFalse(empty.self.available)
        assertTrue(empty.memory.available)
        assertEquals(0, empty.memory.accessibleTotal)
        assertFalse(empty.left.recentFeeling.available)
        assertEquals(0, empty.left.memoryCount)
        assertEquals(0, empty.left.graphNodeCount)

        val denied = buildHerStatusCenterUi(base, access.copy(scopeId = ""), null, emptyList())
        assertTrue(denied.accessDenied)
        assertTrue(denied.left.accessDenied)
        assertFalse(denied.health.available)
        assertTrue(denied.memory.accessibleTotal == 0)
        assertTrue(denied.left.activityLabel == "不可访问")

        val fixture = herStatusFixture()
        val scope = fixture.state.cognition.scopes.getValue(fixture.scopeId)
        val fullEnergy = scope.copy(
            emotion = scope.emotion.copy(ruminationLoad = 0f, pent = emptyMap()),
            selfModel = scope.selfModel.copy(
                knowledge = HerKnowledgeCalibration(),
                predictions = emptyList(),
                conflicts = emptyList()
            )
        )
        val fullState = fixture.state.copy(
            cognition = fixture.state.cognition.copy(
                scopes = fixture.state.cognition.scopes + (fixture.scopeId to fullEnergy)
            )
        )
        val fullUi = buildHerStatusCenterUi(fullState, fixture.access, null, emptyList(), fixture.now)
        assertEquals("100%", fullUi.health.metrics.first { it.label == "精力" }.value)
        assertEquals("0%", fullUi.health.metrics.first { it.label == "疲劳" }.value)
        assertFalse(fullUi.brain.metrics.first { it.label == "记忆可得性" }.available)
        assertFalse(fullUi.brain.metrics.first { it.label == "预测误差" }.available)
        assertTrue(fullUi.brain.activities.first { it.label == "认知冲突" }.value == "0 项")
    }

    @Test
    fun `memory search covers full current scope with filters pagination and L0 runtime`() {
        val fixture = herStatusFixture()
        fun page(
            query: String = "",
            kind: String = HER_MEMORY_FILTER_ALL,
            layer: String = HER_STATUS_LAYER_ALL,
            status: String = HER_MEMORY_FILTER_ALL,
            limit: Int = HER_STATUS_MEMORY_PAGE_SIZE,
            reflex: List<HerReflexEntry> = emptyList()
        ) = buildHerStatusMemoryPage(
            fixture.state, fixture.access,
            HerStatusMemoryQuery(query, kind, layer, status), limit, reflex, fixture.now
        )

        assertEquals(listOf("mem-status-a"), page(query = "清香").items.map { it.id })
        assertEquals(listOf("mem-status-b"), page(query = "日语").items.map { it.id })
        assertEquals(0, page(query = "文本不存在").total)
        assertEquals(listOf("mem-status-b"), page(kind = "preference").items.map { it.id })
        assertEquals(listOf("mem-status-a"), page(layer = HER_MEMORY_LAYER_L2).items.map { it.id })
        assertEquals(listOf("mem-status-b"), page(status = HER_MEMORY_FILTER_PENDING).items.map { it.id })
        val firstPage = page(limit = 1)
        assertEquals(3, firstPage.total)
        assertEquals(1, firstPage.items.size)
        assertEquals(2, page(limit = 2).items.size)
        assertTrue(page(kind = "preference").items.none { it.id == "mem-status-other" })

        val reflex = HerReflexEntry(
            id = "reflex-status-1", scopeId = fixture.scopeId,
            content = "刚刚想起要问她今天过得怎么样",
            at = fixture.now - 1_000L,
            sourceType = HER_REFLEX_SOURCE_CONTEXT
        )
        val l0 = page(layer = HER_MEMORY_LAYER_L0, reflex = listOf(reflex))
        assertEquals(HER_MEMORY_LAYER_L0, l0.layer)
        assertTrue(l0.runtimeEntries.any { it.content == reflex.content })
        assertTrue(l0.runtimeTotal >= 1)
        val l0Filtered = page(query = "刚刚想起", layer = HER_MEMORY_LAYER_L0, reflex = listOf(reflex))
        assertEquals(1, l0Filtered.runtimeTotal)
        assertEquals(reflex.content, l0Filtered.runtimeEntries.single().content)
        assertTrue(page(layer = HER_MEMORY_LAYER_L0, status = HER_MEMORY_FILTER_CONFIRMED).runtimeEntries.isEmpty())

        val forged = fixture.access.copy(scopeId = "")
        val denied = buildHerStatusMemoryPage(
            fixture.state, forged, HerStatusMemoryQuery(), HER_STATUS_MEMORY_PAGE_SIZE,
            emptyList(), fixture.now
        )
        assertTrue(denied.denied)
        assertEquals(0, denied.total)
        assertTrue(denied.items.isEmpty())
    }

    @Test
    fun `memory detail keeps sources graph emotion links and capability flags scoped`() {
        val fixture = herStatusFixture()
        val graph = buildHerStatusGraph(fixture.state, fixture.access, fixture.now)
        val detail = buildHerStatusMemoryDetail(
            fixture.state, fixture.access, "mem-status-a", graph, fixture.now
        )
        assertNotNull(detail)
        detail!!
        assertEquals("用户喜欢清香乌龙茶", detail.memory.content)
        assertEquals("观察记忆", detail.layerTitle)
        assertEquals("事实", detail.typeLabel)
        assertEquals("已确认", detail.statusLabel)
        assertEquals(listOf("msg-source-1", "msg-source-2"), detail.sourceMessages.map { it.id })
        assertEquals("我最近很喜欢清香乌龙茶", detail.sourceMessages.first().content)
        assertEquals(listOf("evt-status-1"), detail.sourceEvents.map { it.id })
        assertTrue(detail.relatedMemories.any { it.memory.id == "mem-status-b" })
        assertEquals(1, detail.emotionLinks.size)
        assertTrue(detail.emotionLinks.single().dims.any { it.first == "喜悦" })
        assertTrue(detail.graphNodeCount >= 2)
        assertTrue(detail.graphEdgeCount >= 1)
        assertTrue(detail.canModify)
        assertFalse(detail.canConfirm)
        assertTrue(detail.canErase)
        assertTrue(detail.sourceNote.contains("来源消息 2 条"))
        assertTrue(detail.sourceNote.contains("来源事件 1 条"))

        val pending = buildHerStatusMemoryDetail(
            fixture.state, fixture.access, "mem-status-b", graph, fixture.now
        )!!
        assertTrue(pending.canConfirm)
        assertEquals(listOf("msg-source-2"), pending.sourceMessages.map { it.id })

        val noSource = buildHerStatusMemoryDetail(
            fixture.state, fixture.access, "mem-status-no-source", graph, fixture.now
        )!!
        assertTrue(noSource.sourceMessages.isEmpty())
        assertTrue(noSource.sourceEvents.isEmpty())
        assertTrue(noSource.emotionLinks.isEmpty())
        assertFalse(noSource.canConfirm)

        assertNull(buildHerStatusMemoryDetail(fixture.state, fixture.access, "mem-status-other", graph, fixture.now))
        assertNull(buildHerStatusMemoryDetail(fixture.state, fixture.access.copy(scopeId = ""), "mem-status-a", graph, fixture.now))
        assertNull(buildHerStatusMemoryDetail(fixture.state, fixture.access, "missing-memory", graph, fixture.now))
    }

    @Test
    fun `view model clears stale scope results and exposes load failure`() = runTest {
        val fixture = herStatusFixture()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val vm = PrologueHerStatusViewModel { state, access, query, limit, reflex, now ->
            calls++
            if (calls == 1) {
                started.complete(Unit)
                gate.await()
            }
            buildHerStatusMemoryPage(state, access, query, limit, reflex, now)
        }
        vm.onScopeBinding(fixture.scopeId)
        val oldJob = launch {
            vm.search(fixture.state, fixture.access, HerStatusMemoryQuery("清香"))
        }
        started.await()
        assertTrue(vm.searchState.loading)
        vm.onScopeBinding(fixture.otherScopeId)
        assertEquals(fixture.otherScopeId, vm.searchState.scopeId)
        assertTrue(vm.searchState.page.items.isEmpty())
        gate.complete(Unit)
        oldJob.join()
        assertEquals(fixture.otherScopeId, vm.searchState.scopeId)
        assertFalse(vm.searchState.loading)
        assertTrue(vm.searchState.page.items.isEmpty())

        val failing = PrologueHerStatusViewModel { _, _, _, _, _, _ ->
            throw IllegalStateException("磁盘读取失败")
        }
        failing.onScopeBinding(fixture.scopeId)
        failing.search(fixture.state, fixture.access, HerStatusMemoryQuery())
        assertTrue(failing.searchState.failed)
        assertEquals("磁盘读取失败", failing.searchState.errorMessage)
        assertTrue(failing.searchState.page.items.isEmpty())
        failing.clear()
        assertFalse(failing.searchState.failed)
    }

    @Test
    fun `portrait image field round trips through encrypted state export and import`() {
        val fixture = herStatusFixture()
        val state = fixture.state.copy(
            persona = fixture.state.persona.copy(portraitBase64 = "portrait-base64-test")
        )
        val exported = PrologueHerExportMapper.toExport(state)
        assertEquals("portrait-base64-test", exported.data.persona.portraitBase64)
        val target = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val imported = PrologueHerExportMapper.fromExport(exported, target)
        assertEquals("portrait-base64-test", imported.persona.portraitBase64)
        assertEquals("portrait-base64-test", state.persona.portraitBase64)

        val legacy = PrologueHerMigration.parseStateRaw(
            """{"schemaVersion":1,"persona":{"name":"旧角色"}}"""
        )
        assertEquals("", legacy.persona.portraitBase64)
        assertEquals("旧角色", legacy.persona.name)
    }

    @Test
    fun `health exposes current scope unknown actions for manual review`() {
        val fixture = herStatusFixture()
        val unknown = HerActionIntent(
            id = "act-status-unknown",
            scopeId = fixture.scopeId,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_UNKNOWN,
            summary = "等待确认的主动消息",
            sourceIntentionId = "intent-status-unknown",
            updatedAt = fixture.now,
            unknownGovernance = HerUnknownGovernance(
                since = fixture.now,
                capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
                reviewState = HER_UNKNOWN_REVIEW_NONE
            ),
            revision = 1L
        )
        val state = fixture.state.copy(
            behavior = fixture.state.behavior.copy(intents = mapOf(unknown.id to unknown))
        )
        val ui = buildHerStatusCenterUi(state, fixture.access, null, emptyList(), fixture.now)
        val item = ui.health.unknownActions.single()
        assertEquals("act-status-unknown", item.actionId)
        assertEquals("intent-status-unknown", item.intentionId)
        assertEquals(HER_UNKNOWN_CAPACITY_ACTIVE, item.capacityState)
        assertEquals(HER_UNKNOWN_REVIEW_NONE, item.reviewState)
    }

}
