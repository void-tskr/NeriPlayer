package com.dsh.unzip.ui.her

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerMemoryUiTest {
    @Test
    fun `stats use only active memories and count confirmed and pending`() {
        val memories = listOf(
            memory("confirmed-1", confirmed = true, updatedAt = 100L),
            memory("pending-1", confirmed = false, updatedAt = 200L),
            memory("confirmed-2", confirmed = true, updatedAt = 300L),
            memory("pending-2", confirmed = false, updatedAt = 400L),
            memory("revoked", confirmed = true, updatedAt = 500L, revokedAt = 10L),
            memory("superseded", confirmed = true, updatedAt = 600L, supersededBy = "newer")
        )

        assertEquals(4, activeHerMemories(memories).size)
        assertEquals(
            HerMemoryStats(total = 4, confirmed = 2, pending = 2),
            herMemoryStats(memories)
        )
    }

    @Test
    fun `four memory layers describe real connected sources and never plan-only placeholders`() {
        assertEquals(listOf("L3", "L2", "L1", "L0"), HerMemoryLayers.map { it.id })
        assertEquals(4, HerMemoryLayers.size)
        HerMemoryLayers.forEach { layer ->
            assertTrue(layer.title.isNotBlank())
            assertTrue(layer.positioning.isNotBlank())
            assertTrue(layer.sourceDescription.isNotBlank())
            assertTrue(layer.tag.isNotBlank())
            assertFalse(layer.sourceDescription.contains("规划中"))
            assertFalse(layer.sourceDescription.contains("尚未接入"))
            assertFalse(layer.sourceDescription.contains("未来目标"))
        }
        assertEquals("核心记忆", herMemoryLayerById("L3")?.title)
        assertEquals("观察记忆", herMemoryLayerById("L2")?.title)
        assertEquals("经历记忆", herMemoryLayerById("L1")?.title)
        assertEquals("即时记忆", herMemoryLayerById("L0")?.title)
        assertNull(herMemoryLayerById("L4"))
    }

    @Test
    fun `memory filters search kind confirmation status and updatedAt sorting`() {
        val memories = listOf(
            memory("fact-confirmed", content = "喜欢练习日常口语", kind = "fact", confirmed = true, updatedAt = 100L),
            memory("pref-pending", content = "最近在学习日常口语", kind = "preference", confirmed = false, updatedAt = 300L),
            memory("fact-pending", content = "普通事实", kind = "fact", confirmed = false, updatedAt = 200L),
            memory("fact-revoked", content = "喜欢练习日常口语", kind = "fact", confirmed = true, updatedAt = 400L, revokedAt = 1L),
            memory("fact-superseded", content = "最近在学习日语", kind = "fact", confirmed = true, updatedAt = 500L, supersededBy = "x")
        )

        assertEquals(
            listOf("pref-pending", "fact-pending", "fact-confirmed"),
            filterHerMemories(memories, "", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_ALL).map { it.id }
        )
        assertEquals(
            listOf("pref-pending", "fact-confirmed"),
            filterHerMemories(memories, "日常", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_ALL).map { it.id }
        )
        assertEquals(
            listOf("pref-pending", "fact-pending"),
            filterHerMemories(memories, "", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_PENDING).map { it.id }
        )
        assertEquals(
            listOf("fact-confirmed"),
            filterHerMemories(memories, "", "fact", HER_MEMORY_FILTER_CONFIRMED).map { it.id }
        )
        assertEquals(
            listOf("pref-pending"),
            filterHerMemories(memories, "", "preference", HER_MEMORY_FILTER_ALL).map { it.id }
        )
        assertEquals(
            listOf("fact-confirmed"),
            filterHerMemories(memories, "口语", "fact", HER_MEMORY_FILTER_CONFIRMED).map { it.id }
        )
        assertTrue(filterHerMemories(memories, "不存在", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_ALL).isEmpty())
    }

    @Test
    fun `memory layer and detail routes round trip and reject unknown layers`() {
        assertEquals("memory-layer:L3", herMemoryLayerRoute("L3"))
        assertEquals("L3", parseHerMemoryLayerRoute("memory-layer:L3"))
        assertNull(parseHerMemoryLayerRoute("memory-layer:L4"))
        assertNull(parseHerMemoryLayerRoute("memory-detail:mem_1"))

        assertEquals("memory-detail:mem_1", herMemoryDetailRoute("mem_1"))
        assertEquals("mem_1", parseHerMemoryDetailRoute("memory-detail:mem_1"))
        assertNull(parseHerMemoryDetailRoute("memory-detail:"))
        assertNull(parseHerMemoryDetailRoute("examples"))
    }

    @Test
    fun `detail metadata maps real fields and keeps unknown values explicit`() {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val memory = HerMemory(
            id = "detail-memory",
            kind = "intention",
            content = "完整内容",
            importance = 4,
            sourceMessageId = "m1",
            sourceMessageIds = listOf("m2", "m2"),
            sources = listOf(HerSourceMessageRef("m3", localChannel.id, "conv-1")),
            sourceChannelId = localChannel.id,
            sourceConversationId = "conv-1",
            scopeId = privateScope.id,
            provenanceStatus = HER_PROVENANCE_VERIFIED,
            confidence = 0.8f,
            userConfirmed = true,
            createdAt = 1_000L,
            updatedAt = 2_000L,
            occurredAt = 3_000L,
            extractedAt = 4_000L,
            lastUsedAt = 5_000L
        )

        assertEquals("计划", herMemoryKindLabel(memory))
        assertEquals("已确认", herMemoryStatusLabel(memory))
        assertEquals("本地证据有效", herMemoryProvenanceLabel(memory))
        assertEquals(3, herMemorySourceMessageCount(memory))
        assertEquals("本地对话", herMemoryChannelLabel(memory.sourceChannelId, base))
        assertEquals("私人空间", herMemoryScopeLabel(memory.scopeId, base))
        assertEquals("conv-1", herMemoryConversationLabel(memory.sourceConversationId))
        assertEquals("未记录", HER_MEMORY_PRIVACY_NOT_RECORDED)
        assertTrue(formatHerMemoryTime(memory.createdAt)?.isNotBlank() == true)
        assertTrue(formatHerMemoryTime(3_000L)?.isNotBlank() == true)
        assertNull(formatHerMemoryTime(null))
        assertNull(formatHerMemoryTime(0L))

        assertEquals("未知 Scope", herMemoryScopeLabel("", base))
        assertEquals("未知 Scope", herMemoryScopeLabel("missing-scope", base))
        assertEquals("未记录", herMemoryChannelLabel("", base))
        assertEquals("未知渠道", herMemoryChannelLabel("missing-channel", base))
        assertEquals("未记录", herMemoryConversationLabel(""))
        assertEquals("来源未知", herMemoryProvenanceLabel(memory.copy(provenanceStatus = HER_PROVENANCE_UNKNOWN)))
        assertEquals("未知类型", herMemoryKindLabel(memory.copy(kind = "未知类型")))
    }

    @Test
    fun `revoked and superseded memories report their actual state`() {
        assertEquals("待确认", herMemoryStatusLabel(memory("pending", confirmed = false)))
        assertEquals("已确认", herMemoryStatusLabel(memory("confirmed", confirmed = true)))
        assertEquals("已撤销", herMemoryStatusLabel(memory("revoked", confirmed = true, revokedAt = 10L)))
        assertEquals("已被替代", herMemoryStatusLabel(memory("superseded", confirmed = true, supersededBy = "newer")))
    }

    private fun memory(
        id: String,
        content: String = id,
        kind: String = "fact",
        confirmed: Boolean = false,
        updatedAt: Long = 1L,
        revokedAt: Long? = null,
        supersededBy: String? = null
    ) = HerMemory(
        id = id,
        content = content,
        kind = kind,
        userConfirmed = confirmed,
        updatedAt = updatedAt,
        revokedAt = revokedAt,
        supersededBy = supersededBy
    )
}
