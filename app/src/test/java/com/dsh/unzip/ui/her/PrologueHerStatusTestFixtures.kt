package com.dsh.unzip.ui.her

internal data class HerStatusFixture(
    val state: HerState,
    val access: HerAccessContext,
    val scopeId: String,
    val otherScopeId: String,
    val now: Long
)

internal fun herStatusFixture(): HerStatusFixture {
    val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    val characterId = base.characterInstanceId
    val owner = base.identity.ownerUserId
    val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
    val channel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
    val otherScope = HerScope(
        id = "scope-other-status",
        type = HER_SCOPE_TYPE_PRIVATE,
        characterInstanceId = characterId,
        ownerUserId = owner
    )
    val now = 1_700_000_000_000L
    val memA = HerMemory(
        id = "mem-status-a",
        kind = "fact",
        content = "用户喜欢清香乌龙茶",
        importance = 4,
        confidence = 0.9f,
        userConfirmed = true,
        scopeId = scope.id,
        sourceMessageId = "msg-source-1",
        sourceMessageIds = listOf("msg-source-1", "msg-source-2"),
        sourceChannelId = channel.id,
        sourceConversationId = channel.id,
        layer = HER_MEMORY_LAYER_L2,
        lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
        provenanceStatus = HER_PROVENANCE_VERIFIED,
        proposalId = "prop-status-a",
        createdAt = now - 10_000L,
        updatedAt = now - 5_000L,
        occurredAt = now - 12_000L
    )
    val memB = HerMemory(
        id = "mem-status-b",
        kind = "preference",
        content = "用户最近在学日语",
        importance = 3,
        confidence = 0.72f,
        userConfirmed = false,
        scopeId = scope.id,
        sourceMessageIds = listOf("msg-source-2"),
        sourceChannelId = channel.id,
        sourceConversationId = channel.id,
        layer = HER_MEMORY_LAYER_L1,
        lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
        sourceNature = HER_MEMORY_SOURCE_MODEL_INFERENCE,
        provenanceStatus = HER_PROVENANCE_UNAVAILABLE,
        createdAt = now - 9_000L,
        updatedAt = now - 4_000L
    )
    val memNoSource = HerMemory(
        id = "mem-status-no-source",
        kind = "fact",
        content = "没有来源的普通确认事实",
        importance = 2,
        confidence = 0.65f,
        userConfirmed = true,
        scopeId = scope.id,
        layer = HER_MEMORY_LAYER_L1,
        lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
        provenanceStatus = HER_PROVENANCE_UNKNOWN,
        createdAt = now - 8_000L,
        updatedAt = now - 3_000L
    )
    val otherMemory = HerMemory(
        id = "mem-status-other",
        kind = "fact",
        content = "用户喜欢清香乌龙茶",
        userConfirmed = true,
        scopeId = otherScope.id,
        layer = HER_MEMORY_LAYER_L2,
        lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
        createdAt = now - 7_000L,
        updatedAt = now - 2_000L
    )
    val messages = listOf(
        HerChatMessage(
            id = "msg-source-1", role = "user",
            content = "我最近很喜欢清香乌龙茶", createdAt = now - 12_000L,
            scopeId = scope.id, channelId = channel.id, conversationId = channel.id,
            provenanceStatus = HER_PROVENANCE_VERIFIED
        ),
        HerChatMessage(
            id = "msg-source-2", role = "assistant",
            content = "我也喜欢分享日常茶事", createdAt = now - 11_000L,
            scopeId = scope.id, channelId = channel.id, conversationId = channel.id,
            provenanceStatus = HER_PROVENANCE_VERIFIED
        )
    )
    val event = HerEvent(
        id = "evt-status-1",
        summary = "一起聊到喜欢的茶和日常分享",
        importance = 4,
        scopeId = scope.id,
        sourceMessageIds = listOf("msg-source-1", "msg-source-2"),
        sourceChannelId = channel.id,
        sourceConversationId = channel.id,
        lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
        provenanceStatus = HER_PROVENANCE_VERIFIED,
        createdAt = now - 10_000L,
        updatedAt = now - 9_000L,
        occurredAt = now - 12_000L
    )
    val proposal = HerMemoryProposal(
        id = "prop-status-a",
        scopeId = scope.id,
        targetMemoryId = memA.id,
        operation = HER_MEMORY_PROPOSAL_OP_CREATE,
        layer = HER_MEMORY_LAYER_L2,
        kind = "fact",
        content = memA.content,
        sourceMessageIds = listOf("msg-source-1", "msg-source-2"),
        sourceEventIds = listOf(event.id),
        sourceChannelId = channel.id,
        sourceConversationId = channel.id,
        governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
        evidenceSummary = "多次对话共同支持",
        createdAt = now - 10_000L,
        decidedAt = now - 9_000L
    )
    val evidence = HerMemoryEvidence(
        id = "evd-status-1",
        sourceId = "msg-source-1",
        scopeId = scope.id,
        channelId = channel.id,
        conversationId = channel.id,
        role = "user",
        occurredAt = now - 12_000L,
        excerpt = "我最近很喜欢清香乌龙茶",
        memoryIds = listOf(memA.id),
        eventIds = listOf(event.id),
        createdAt = now - 10_000L
    )
    val cognitionScope = HerCognitionScopeState(
        scopeId = scope.id,
        emotion = HerEmotionState(
            dims = mapOf("喜" to 0.5f, "感激" to 0.25f, "忧" to 0.1f),
            fastDims = mapOf("喜" to 0.2f, "感激" to 0.05f),
            mood = 0.4f,
            drift = 0.2f,
            ruminationLoad = 0.2f,
            pent = mapOf("忧" to 0.1f),
            lastTickAt = now
        ),
        neurochem = HerNeurochemState(),
        psyche = HerPsycheState(
            cares = listOf(HerCareItem(text = "茶", weight = 0.5f, valence = 0.6f, count = 2, at = now)),
            reframeSkill = 0.65f,
            lastTickAt = now
        ),
        selfModel = HerSelfModelState(
            agency = mapOf(
                "care" to HerAgencyBelief(name = "care", label = "照顾", expected = 0.8f, count = 2, hit = 1)
            ),
            agencyLog = listOf(HerAgencyLogEntry(text = "这次倾听说得不错", at = now - 1_500L, id = "agency-1")),
            needs = HerNeedsState(
                contactLevel = 0.6f,
                understoodLevel = 0.4f,
                novelty = 0.2f,
                setpoints = mapOf("contact" to 0.2f, "understood" to 0.3f, "novelty" to 0.1f),
                lastNeedsAt = now - 2_000L,
                lastOffsets = mapOf("contact" to 0.4f, "understood" to 0.1f, "novelty" to 0.1f)
            ),
            knowledge = HerKnowledgeCalibration(
                bias = 0.1f, count = 2, right = 1,
                lastText = "清香乌龙茶", lastFok = 0.75f, lastGot = true, lastAt = now - 600L
            ),
            predictions = listOf(
                HerSelfPrediction(
                    id = "pred-status-1", kind = "feel", emotion = "喜", text = "喜",
                    sure = 0.7f, signal = 0.7f, done = "right", checkedAt = now - 800L,
                    at = now - 5_000L, due = now - 1_000L, say = "会觉得开心"
                ),
                HerSelfPrediction(
                    id = "pred-status-2", kind = "feel", emotion = "喜", text = "喜",
                    sure = 0.6f, signal = 0.6f, done = null,
                    at = now - 900L, due = now + 3_000L, say = "还会继续开心"
                )
            ),
            conflicts = listOf(
                HerCognitiveConflict(
                    label = "想靠近又怕打扰", pull = 0.3f,
                    at = now - 2_000L, advancedAt = now - 1_500L, id = "conflict-status-1"
                )
            ),
            lastTickAt = now
        ),
        memoryLinks = listOf(
            HerEmotionMemoryLink(
                id = "link-status-1", scopeId = scope.id,
                sourceMessageId = "msg-source-1",
                memoryIds = listOf(memA.id), eventIds = listOf(event.id),
                dims = mapOf("喜" to 0.4f, "感激" to 0.2f),
                intensity = 0.4f, confidence = 0.9f,
                createdAt = now - 2_000L, updatedAt = now - 1_000L
            )
        ),
        lastSleepAt = now - 3_600_000L,
        updatedAt = now - 1_000L
    )
    val state = base.copy(
        identity = base.identity.copy(scopes = base.identity.scopes + otherScope),
        messages = messages,
        memories = listOf(memA, memB, memNoSource, otherMemory),
        events = listOf(event),
        reflections = listOf(
            HerReflection(
                id = "ref-status-1", content = "我在学着把关心说出口。",
                periodStart = now - 86_400_000L, periodEnd = now - 3_600_000L,
                sourceMemoryIds = listOf(memA.id), sourceEventIds = listOf(event.id),
                sourceChannelIds = listOf(channel.id),
                scopeId = scope.id, createdAt = now - 3_600_000L,
                provenanceStatus = HER_PROVENANCE_VERIFIED
            )
        ),
        selfVersions = listOf(
            HerSelfVersion(
                id = "self-status-1", content = "我是一个愿意慢慢学习表达的她。",
                scopeId = scope.id, createdAt = now - 7_200_000L,
                sourceMemoryIds = listOf(memA.id), provenanceStatus = HER_PROVENANCE_VERIFIED
            )
        ),
        memoryProposals = listOf(proposal),
        memoryEvidences = listOf(evidence),
        cognition = HerCognitionState(
            scopes = mapOf(
                scope.id to cognitionScope,
                otherScope.id to HerCognitionScopeState(scopeId = otherScope.id, updatedAt = now)
            )
        ),
        dynamicState = base.dynamicState.copy(
            relationship = HerRelationship(familiarity = 60, trust = 72, closeness = 68),
            updatedAt = now - 1_000L
        )
    )
    val access = (
        resolveScopeInState(state, characterId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access
    return HerStatusFixture(state, access, scope.id, otherScope.id, now)
}
