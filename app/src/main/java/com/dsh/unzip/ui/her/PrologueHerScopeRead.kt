package com.dsh.unzip.ui.her

/**
 * Read-side capability helpers. All callers must pass an AccessContext that was
 * resolved/validated for the current State; blank scopes never mean global access.
 */
internal fun HerAccessContext.canReadScope(scopeId: String): Boolean =
    scopeId.isNotBlank() && grants.any {
        it.scopeId == scopeId && HER_SCOPE_CAPABILITY_READ in it.capabilities
    }

internal fun HerAccessContext.canWriteScope(scopeId: String): Boolean =
    scopeId.isNotBlank() && grants.any {
        it.scopeId == scopeId && HER_SCOPE_CAPABILITY_WRITE in it.capabilities
    }

internal fun HerAccessContext.canManageOwner(): Boolean =
    HER_ADMIN_MANAGE in adminCapabilities

/** True only when the resolved Access targets an authorized PRIVATE Scope. */
internal fun HerState.isPrivateAccess(access: HerAccessContext?): Boolean {
    if (access == null) return false
    val scopeId = access.scopeId ?: return false
    if (!access.canReadScope(scopeId)) return false
    if (validateAccessInState(this, access) !is HerAccessValidation.Valid) return false
    return identity.scopes.any {
        it.id == scopeId &&
            it.type == HER_SCOPE_TYPE_PRIVATE &&
            it.characterInstanceId == characterInstanceId &&
            it.ownerUserId == identity.ownerUserId
    }
}

internal fun HerState.readableMemories(access: HerAccessContext): List<HerMemory> =
    memories.filter { access.canReadScope(it.scopeId) }

internal fun HerState.readableEvents(access: HerAccessContext): List<HerEvent> =
    events.filter { access.canReadScope(it.scopeId) }

internal fun HerState.scopedMemories(access: HerAccessContext): List<HerMemory> =
    memories.filter { it.scopeId == access.scopeId && access.canReadScope(it.scopeId) }

internal fun HerState.scopedEvents(access: HerAccessContext): List<HerEvent> =
    events.filter { it.scopeId == access.scopeId && access.canReadScope(it.scopeId) }

internal fun HerState.scopedDiaries(access: HerAccessContext): List<HerDiary> =
    diaries.filter { it.scopeId == access.scopeId && access.canReadScope(it.scopeId) }

internal fun HerState.scopedSelfVersions(access: HerAccessContext): List<HerSelfVersion> =
    selfVersions.filter { it.scopeId == access.scopeId && access.canReadScope(it.scopeId) }

internal fun HerState.scopedReflections(access: HerAccessContext): List<HerReflection> =
    reflections.filter { it.scopeId == access.scopeId && access.canReadScope(it.scopeId) }

internal fun HerState.scopedDialogueSamples(access: HerAccessContext): List<HerDialogueSample> =
    dialogueSamples.filter { it.scopeId == access.scopeId && access.canReadScope(it.scopeId) }

/**
 * Short-term chat context: channel first, then optional conversation. A non-empty
 * AccessContext.conversationId narrows within the channel; otherwise the channel
 * defaults to one conversation. Records without a readable Scope are never included.
 */
internal fun HerState.contextMessages(access: HerAccessContext): List<HerChatMessage> {
    val conversationId = access.conversationId?.takeIf { it.isNotBlank() } ?: access.channelId
    return messages.filter { message ->
        access.canReadScope(message.scopeId) &&
            message.channelId == access.channelId &&
            (conversationId.isBlank() || message.conversationId == conversationId)
    }
}

/**
 * Generation inputs for private diary/self/extraction/reflection use exactly the
 * authorized Scope, never a readable-union. This prevents other Scopes (including
 * character/group material) being promoted into a private memory.
 */
internal fun HerState.scopedMessages(access: HerAccessContext): List<HerChatMessage> =
    messages.filter {
        it.scopeId == access.scopeId && access.canReadScope(it.scopeId)
    }

/**
 * Debug/trace context is never populated until an AccessContext has been resolved.
 * A missing, stale or unresolvable AccessContext therefore yields an empty list.
 */
internal fun debugContextBefore(
    state: HerState,
    access: HerAccessContext?
): List<HerDebugMessage> {
    if (access == null) return emptyList()
    if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return emptyList()
    return state.contextMessages(access)
        .takeLast(HER_CHAT_CONTEXT_TURNS)
        .map { it.toDebugMessage() }
}

/** Clear exactly one authorized channel/conversation, never the shared private Scope. */
internal fun HerState.clearContextMessages(access: HerAccessContext): HerState {
    val ids = contextMessages(access).map { it.id }.toSet()
    return copy(messages = messages.filterNot { it.id in ids })
}
