package com.dsh.unzip.ui.her

/**
 * Stable, explicit Scope identity and isolation helpers.
 *
 * Unresolved legacy records are never assigned to private/group data by default:
 * blank ownership is kept under an explicit non-resolvable marker so it cannot be
 * read, searched, aggregated or deleted as part of a real Scope. Non-blank unknown
 * IDs are preserved verbatim (original ownership) and remain unreachable until an
 * explicit migration maps them.
 */
internal const val HER_SCOPE_UNRESOLVED = "scope:unresolved"

internal fun HerScope.hasStableIdentity(): Boolean =
    id.isNotBlank() && id != HER_SCOPE_UNRESOLVED && characterInstanceId.isNotBlank() && when (type) {
        HER_SCOPE_TYPE_CHARACTER -> true
        HER_SCOPE_TYPE_PRIVATE -> !ownerUserId.isNullOrBlank()
        HER_SCOPE_TYPE_GROUP -> !externalGroupId.isNullOrBlank()
        else -> false
    }

/** Canonical identity key (not an unstable raw conversation ID). */
internal fun HerScope.stableIdentityKey(): String? = if (!hasStableIdentity()) null else when (type) {
    HER_SCOPE_TYPE_CHARACTER -> "character|$characterInstanceId"
    HER_SCOPE_TYPE_PRIVATE -> "private|$characterInstanceId|$ownerUserId"
    HER_SCOPE_TYPE_GROUP -> "group|$characterInstanceId|$externalGroupId"
    else -> null
}

internal fun HerChannel.stableIdentityKey(): String? {
    if (id.isBlank() || characterInstanceId.isBlank() || channelType.isBlank() || externalAccountId.isBlank()) {
        return null
    }
    if (channelType !in setOf(HER_CHANNEL_LOCAL, HER_CHANNEL_QQ_PRIVATE, HER_CHANNEL_QQ_GROUP)) return null
    if (channelType == HER_CHANNEL_LOCAL && externalAccountId != HER_LOCAL_EXTERNAL_ID) return null
    return "$characterInstanceId|$channelType|$externalAccountId"
}

internal fun HerState.resolvedScope(scopeId: String?): HerScope? {
    val id = scopeId?.trim().orEmpty()
    if (id.isBlank() || id == HER_SCOPE_UNRESOLVED) return null
    val matches = identity.scopes.filter {
        it.id == id && it.characterInstanceId == characterInstanceId && it.hasStableIdentity()
    }
    return matches.singleOrNull()
}

internal fun HerState.isResolvedScopeId(scopeId: String?): Boolean = resolvedScope(scopeId) != null

internal fun HerState.isPrivateOwnerScopeId(scopeId: String?): Boolean {
    val scope = resolvedScope(scopeId) ?: return false
    return scope.type == HER_SCOPE_TYPE_PRIVATE && scope.ownerUserId == identity.ownerUserId
}

internal fun HerState.scopeMatchesChannel(
    scopeId: String?,
    channelId: String?,
    requireActiveBinding: Boolean = true
): Boolean {
    val scope = resolvedScope(scopeId) ?: return false
    val channel = identity.channels.firstOrNull {
        it.id == channelId && it.characterInstanceId == characterInstanceId
    } ?: return false
    if (channel.externalAccountId.isBlank()) return false
    if (channel.channelType == HER_CHANNEL_LOCAL &&
        channel.externalAccountId != HER_LOCAL_EXTERNAL_ID
    ) return false
    val bindings = identity.bindings.filter {
        it.channelId == channel.id && it.characterInstanceId == characterInstanceId &&
            it.scopeId == scope.id &&
            (if (requireActiveBinding) it.bindingStatus == HER_BINDING_ACTIVE
            else it.bindingStatus != HER_BINDING_REVOKED)
    }
    if (bindings.isEmpty()) return false
    return when (channel.channelType) {
        HER_CHANNEL_LOCAL, HER_CHANNEL_QQ_PRIVATE ->
            scope.type == HER_SCOPE_TYPE_PRIVATE &&
                scope.ownerUserId == identity.ownerUserId &&
                bindings.any { it.userId == identity.ownerUserId }
        HER_CHANNEL_QQ_GROUP ->
            scope.type == HER_SCOPE_TYPE_GROUP &&
                !scope.externalGroupId.isNullOrBlank() &&
                scope.externalGroupId == channel.externalAccountId &&
                bindings.any { it.userId == null }
        else -> false
    }
}

/**
 * Explicit isolation for records with no ownership. Only blank IDs are rewritten
 * to the non-resolvable marker; unknown non-blank IDs stay unchanged. Array sizes
 * and record contents are preserved, and repeated application is idempotent.
 */
internal fun HerState.isolateUnresolvedScopes(): HerState {
    fun unresolved(scopeId: String): String =
        if (scopeId.isBlank()) HER_SCOPE_UNRESOLVED else scopeId
    val next = copy(
        messages = messages.map { it.copy(scopeId = unresolved(it.scopeId)) },
        memories = memories.map { it.copy(scopeId = unresolved(it.scopeId)) },
        events = events.map { it.copy(scopeId = unresolved(it.scopeId)) },
        diaries = diaries.map { it.copy(scopeId = unresolved(it.scopeId)) },
        reflections = reflections.map { it.copy(scopeId = unresolved(it.scopeId)) },
        selfVersions = selfVersions.map { it.copy(scopeId = unresolved(it.scopeId)) },
        memoryRevisions = memoryRevisions.map { it.copy(scopeId = unresolved(it.scopeId)) },
        memoryProposals = memoryProposals.map {
            if (it.scopeId.isBlank()) it.copy(scopeId = HER_SCOPE_UNRESOLVED) else it
        },
        memoryEvidences = memoryEvidences.map {
            if (it.scopeId.isBlank()) it.copy(scopeId = HER_SCOPE_UNRESOLVED) else it
        },
        eventRevisions = eventRevisions.map { it.copy(scopeId = unresolved(it.scopeId)) },
        memoryExtractionCursors = memoryExtractionCursors.map {
            if (it.scopeId.isBlank()) it.copy(scopeId = HER_SCOPE_UNRESOLVED) else it
        },
        memoryErasureTombstones = memoryErasureTombstones.map {
            if (it.scopeId.isBlank()) it.copy(scopeId = HER_SCOPE_UNRESOLVED) else it
        }
    )
    return next
}

/** Storage/management-boundary integrity check; legacy unresolved records remain isolated. */
internal fun HerState.scopeIntegrityFailure(): String? {
    val scopes = identity.scopes
    if (scopes.any { it.id.isBlank() }) return "blank scope id in identity"
    if (scopes.map { it.id }.toSet().size != scopes.size) return "duplicate scope id in identity"
    if (scopes.any { it.id == HER_SCOPE_UNRESOLVED }) return "reserved unresolved scope id in identity"
    fun recordFailure(name: String, scopeIds: List<String>, requirePrivate: Boolean = false,
                      channelIds: List<String>? = null): String? {
        scopeIds.forEachIndexed { index, raw ->
            val scopeId = raw.trim()
            if (scopeId.isBlank()) return "$name contains record without scope"
            if (scopeId == HER_SCOPE_UNRESOLVED) return@forEachIndexed
            val scope = resolvedScope(scopeId) ?: return@forEachIndexed // preserved unknown ownership, inaccessible
            if (requirePrivate && scope.type != HER_SCOPE_TYPE_PRIVATE) {
                return "$name requires private scope"
            }
            val channelId = channelIds?.getOrNull(index)
            if (channelId != null && channelId.isNotBlank() &&
                !scopeMatchesChannel(scopeId, channelId, requireActiveBinding = false)
            ) return "$name channel scope mismatch"
        }
        return null
    }
    recordFailure("messages", messages.map { it.scopeId }, channelIds = messages.map { it.channelId })?.let { return it }
    recordFailure("memories", memories.map { it.scopeId })?.let { return it }
    recordFailure("events", events.map { it.scopeId })?.let { return it }
    recordFailure("memoryRevisions", memoryRevisions.map { it.scopeId })?.let { return it }
    recordFailure("memoryProposals", memoryProposals.map { it.scopeId })?.let { return it }
    recordFailure("memoryEvidences", memoryEvidences.map { it.scopeId })?.let { return it }
    recordFailure("eventRevisions", eventRevisions.map { it.scopeId })?.let { return it }
    recordFailure("diaries", diaries.map { it.scopeId }, requirePrivate = true)?.let { return it }
    recordFailure("reflections", reflections.map { it.scopeId }, requirePrivate = true)?.let { return it }
    recordFailure("selfVersions", selfVersions.map { it.scopeId }, requirePrivate = true)?.let { return it }
    recordFailure("memoryExtractionCursors", memoryExtractionCursors.map { it.scopeId }, requirePrivate = true)?.let { return it }
    return null
}
