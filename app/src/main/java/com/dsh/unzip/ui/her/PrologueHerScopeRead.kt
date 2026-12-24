package com.dsh.unzip.ui.her

/**
 * Read-side capability helpers. Every query helper validates the AccessContext
 * against the current State before returning data; blank, unresolved, stale or
 * forged Scopes never mean global access.
 */
internal fun HerAccessContext.canReadScope(scopeId: String): Boolean =
    scopeId.isNotBlank() && scopeId != HER_SCOPE_UNRESOLVED && grants.any {
        it.scopeId == scopeId && HER_SCOPE_CAPABILITY_READ in it.capabilities
    }

internal fun HerAccessContext.canWriteScope(scopeId: String): Boolean =
    scopeId.isNotBlank() && scopeId != HER_SCOPE_UNRESOLVED && grants.any {
        it.scopeId == scopeId && HER_SCOPE_CAPABILITY_WRITE in it.capabilities
    }

internal fun HerAccessContext.canManageOwner(): Boolean =
    HER_ADMIN_MANAGE in adminCapabilities

/** True only when the resolved Access targets an authorized PRIVATE Scope. */
internal fun HerState.isPrivateAccess(access: HerAccessContext?): Boolean {
    if (access == null) return false
    val scopeId = access.scopeId?.takeIf { it.isNotBlank() } ?: return false
    if (!access.canReadScope(scopeId)) return false
    if (validateAccessInState(this, access) !is HerAccessValidation.Valid) return false
    return identity.scopes.any {
        it.id == scopeId &&
            it.type == HER_SCOPE_TYPE_PRIVATE &&
            it.characterInstanceId == characterInstanceId &&
            it.ownerUserId == identity.ownerUserId
    }
}

private fun HerState.authorizedScopeId(
    access: HerAccessContext,
    requirePrivateOwnerScope: Boolean = false
): String? {
    val scopeId = access.scopeId?.trim().orEmpty()
    if (scopeId.isBlank() || !access.canReadScope(scopeId)) return null
    if (validateAccessInState(this, access) !is HerAccessValidation.Valid) return null
    val scope = resolvedScope(scopeId) ?: return null
    if (requirePrivateOwnerScope && (
            scope.type != HER_SCOPE_TYPE_PRIVATE ||
                scope.ownerUserId != identity.ownerUserId
            )
    ) return null
    return scopeId
}

private fun HerState.authorizedReadableScopeIds(access: HerAccessContext): Set<String> {
    if (validateAccessInState(this, access) !is HerAccessValidation.Valid) return emptySet()
    return access.grants
        .filter { HER_SCOPE_CAPABILITY_READ in it.capabilities && it.scopeId.isNotBlank() }
        .map { it.scopeId }
        .filter { resolvedScope(it) != null }
        .toSet()
}

internal fun HerState.readableMemories(access: HerAccessContext): List<HerMemory> {
    val scopes = authorizedReadableScopeIds(access)
    if (scopes.isEmpty()) return emptyList()
    return memories.filter { it.scopeId in scopes && access.canReadScope(it.scopeId) }
}

internal fun HerState.readableEvents(access: HerAccessContext): List<HerEvent> {
    val scopes = authorizedReadableScopeIds(access)
    if (scopes.isEmpty()) return emptyList()
    return events.filter { it.scopeId in scopes && access.canReadScope(it.scopeId) }
}

internal fun HerState.scopedMemories(access: HerAccessContext): List<HerMemory> {
    val scopeId = authorizedScopeId(access) ?: return emptyList()
    return memories.filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
}

internal fun HerState.scopedEvents(access: HerAccessContext): List<HerEvent> {
    val scopeId = authorizedScopeId(access) ?: return emptyList()
    return events.filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
}

internal fun HerState.scopedDiaries(access: HerAccessContext): List<HerDiary> {
    val scopeId = authorizedScopeId(access, requirePrivateOwnerScope = true) ?: return emptyList()
    return diaries.filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
}

internal fun HerState.scopedSelfVersions(access: HerAccessContext): List<HerSelfVersion> {
    val scopeId = authorizedScopeId(access, requirePrivateOwnerScope = true) ?: return emptyList()
    return selfVersions.filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
}

internal fun HerState.scopedReflections(access: HerAccessContext): List<HerReflection> {
    val scopeId = authorizedScopeId(access, requirePrivateOwnerScope = true) ?: return emptyList()
    return reflections.filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
}

internal fun HerState.scopedDialogueSamples(access: HerAccessContext): List<HerDialogueSample> {
    val scopeId = authorizedScopeId(access) ?: return emptyList()
    return dialogueSamples.filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
}

/**
 * Short-term chat context: validated Access, exact authorized Scope, channel first,
 * then optional conversation. Records without resolved readable Scope are never included.
 */
internal fun HerState.contextMessages(access: HerAccessContext): List<HerChatMessage> {
    val scopeId = authorizedScopeId(access) ?: return emptyList()
    val channelId = access.channelId.takeIf { it.isNotBlank() } ?: return emptyList()
    val conversationId = access.conversationId?.takeIf { it.isNotBlank() } ?: channelId
    return messages.filter { message ->
        message.scopeId == scopeId && access.canReadScope(message.scopeId) &&
            message.channelId.isNotBlank() && message.channelId == channelId &&
            (conversationId.isBlank() || message.conversationId == conversationId) &&
            PrologueHerMotivationEngine.isVisibleChatMessage(message.deliveryStatus)
    }
}

/**
 * Generation inputs for private diary/self/extraction/reflection use exactly the
 * authorized Scope, never a readable-union. This prevents other Scopes (including
 * character/group material) being promoted into a private memory.
 */
internal fun HerState.scopedMessages(access: HerAccessContext): List<HerChatMessage> {
    val scopeId = authorizedScopeId(access) ?: return emptyList()
    return messages.filter {
        it.scopeId == scopeId && access.canReadScope(it.scopeId) &&
            PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus)
    }
}

/**
 * Debug/trace context is never populated until an AccessContext has been resolved
 * and validated against State. A missing, stale or unresolvable AccessContext
 * therefore yields an empty list.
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

/** Clear exactly one authorized channel/conversation in one Scope, never another Scope. */
internal fun HerState.clearContextMessages(access: HerAccessContext): HerState {
    val ids = contextMessages(access).map { it.id }.toSet()
    if (ids.isEmpty()) return this
    return copy(messages = messages.filterNot { it.id in ids })
}
