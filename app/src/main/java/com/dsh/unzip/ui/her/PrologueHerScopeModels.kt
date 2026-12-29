package com.dsh.unzip.ui.her

internal const val HER_SCOPE_TYPE_CHARACTER = "character"
internal const val HER_SCOPE_TYPE_PRIVATE = "private"
internal const val HER_SCOPE_TYPE_GROUP = "group"

internal const val HER_CHANNEL_LOCAL = "local"
internal const val HER_CHANNEL_QQ_PRIVATE = "qq_private"
internal const val HER_CHANNEL_QQ_GROUP = "qq_group"

internal const val HER_BINDING_ACTIVE = "active"
internal const val HER_BINDING_PENDING = "pending_verification"
internal const val HER_BINDING_PENDING_ACTIVATION = "pending_activation"
internal const val HER_BINDING_LEGACY_PENDING = "legacy_pending_verification"
internal const val HER_BINDING_SUSPENDED = "suspended"
internal const val HER_BINDING_REVOKED = "revoked"

internal const val HER_SCOPE_CAPABILITY_READ = "read"
internal const val HER_SCOPE_CAPABILITY_WRITE = "write"

internal const val HER_ADMIN_QUARANTINE_REVIEW = "quarantine_review"
internal const val HER_ADMIN_QUARANTINE_RESTORE = "quarantine_restore"
internal const val HER_ADMIN_MANAGE = "owner_manage"

internal const val HER_PROVENANCE_VERIFIED = "verified"
internal const val HER_PROVENANCE_LEGACY_QQ_UNVERIFIED = "legacy_qq_unverified"
internal const val HER_PROVENANCE_APPROXIMATE = "approximate"
internal const val HER_PROVENANCE_UNKNOWN = "unknown"
internal const val HER_PROVENANCE_QUARANTINED = "quarantined"
internal const val HER_PROVENANCE_UNAVAILABLE = "source_unavailable"

internal const val HER_SAMPLE_CLASS_CHARACTER = "character"
internal const val HER_SAMPLE_CLASS_PRIVATE = "private"
internal const val HER_SAMPLE_CLASS_CANDIDATE = "candidate"
internal const val HER_SAMPLE_CLASS_QUARANTINE = "quarantine"
internal const val HER_SAMPLE_CLASS_GROUP = "group"
internal const val HER_SAMPLE_CLASS_UNKNOWN = "unknown"

internal const val HER_LOCAL_EXTERNAL_ID = "local_device"
internal const val HER_PAIRING_SESSION_OPEN = "open"
internal const val HER_PAIRING_SESSION_CONSUMED = "consumed"
internal const val HER_PAIRING_SESSION_EXPIRED = "expired"
internal const val HER_PAIRING_SESSION_LOCKED = "locked"
internal const val HER_PAIRING_SESSION_CANCELLED = "cancelled"
internal const val HER_PAIRING_MAX_OPEN_SESSIONS = 3
internal const val HER_PAIRING_MAX_CREATIONS_PER_HOUR = 5
internal const val HER_PAIRING_TTL_MS = 10 * 60 * 1000L
internal const val HER_PAIRING_REISSUE_WINDOW_MS = 10 * 60 * 1000L
internal const val HER_PAIRING_REISSUE_MAX = 5
internal const val HER_PAIRING_REISSUE_MIN_INTERVAL_MS = 3_000L
internal const val HER_PAIRING_CHANNEL_WINDOW_MS = 15 * 60 * 1000L
internal const val HER_PAIRING_CHANNEL_MAX_FAILS = 10
internal const val HER_PAIRING_CHANNEL_LOCK_MS = 30 * 60 * 1000L
internal const val HER_PAIRING_GLOBAL_WINDOW_MS = 5 * 60 * 1000L
internal const val HER_PAIRING_GLOBAL_MAX_FAILS = 100
internal const val HER_PAIRING_GLOBAL_LOCK_MS = 5 * 60 * 1000L
internal const val HER_QQ_PAIRING_VERIFICATION_METHOD = "pairing_code+local_owner_confirmation"
internal const val HER_QQ_PAIRING_PENDING_METHOD = "pairing_code"


internal data class HerUser(
    val id: String = newHerId("user"),
    val displayName: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

internal data class HerScope(
    val id: String = newHerId("scope"),
    val type: String,
    val characterInstanceId: String = "",
    val ownerUserId: String? = null,
    val externalGroupId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

internal data class HerChannel(
    val id: String = newHerId("chan"),
    val characterInstanceId: String = "",
    val channelType: String,
    val externalAccountId: String = "",
    val externalDisplayName: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long? = null
)

internal data class HerChannelBinding(
    val id: String = newHerId("bind"),
    val channelId: String,
    val characterInstanceId: String = "",
    val scopeId: String,
    val userId: String? = null,
    val bindingStatus: String = HER_BINDING_PENDING,
    val verificationMethod: String? = null,
    val codeVerifiedAt: Long? = null,
    val verifiedAt: Long? = null,
    val verifiedBy: String? = null,
    val permissionVersion: Long = 1L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val revokedAt: Long? = null,
    val revokeReason: String? = null
)

internal data class HerBindingAudit(
    val id: String = newHerId("baudit"),
    val bindingId: String,
    val event: String,
    val actor: String,
    val oldStatus: String? = null,
    val newStatus: String? = null,
    val reason: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerBindingSession(
    val id: String = newHerId("bsess"),
    val sessionToken: String = newHerId("sess"),
    val codeHash: String,
    val status: String = "open",
    val characterInstanceId: String = "",
    val targetScopeId: String,
    val ownerUserId: String,
    val targetBindingId: String? = null,
    val expiresAt: Long,
    val attempts: Int = 0,
    val maxAttempts: Int = 5,
    val usedAt: Long? = null,
    val usedByChannelId: String? = null,
    val lockedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** Last time this OPEN session received a fresh secret (token/TTL/attempts unchanged). */
    val lastReissuedAt: Long? = null
)

internal data class HerPairingThrottle(
    val id: String = newHerId("thr"),
    val characterInstanceId: String,
    val bucketType: String,
    val bucketKey: String,
    val windowStartAt: Long,
    val attempts: Int = 0,
    val lockedUntil: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

internal data class HerIdentityState(
    val ownerUserId: String? = null,
    val users: List<HerUser> = emptyList(),
    val scopes: List<HerScope> = emptyList(),
    val channels: List<HerChannel> = emptyList(),
    val bindings: List<HerChannelBinding> = emptyList(),
    val bindingAudit: List<HerBindingAudit> = emptyList(),
    val bindingSessions: List<HerBindingSession> = emptyList(),
    val pairingThrottles: List<HerPairingThrottle> = emptyList(),
    val globalEpoch: Long = 0L
)

internal data class HerScopeGrant(
    val scopeId: String,
    val capabilities: Set<String> = emptySet()
)

internal data class HerAccessContext(
    val characterInstanceId: String,
    val channelId: String = "",
    val conversationId: String? = null,
    val bindingId: String? = null,
    val userId: String? = null,
    val scopeId: String? = null,
    val bindingStatus: String = "",
    val bindingPermissionVersion: Long = 0L,
    val globalEpoch: Long = 0L,
    val issuedAt: Long = 0L,
    val grants: List<HerScopeGrant> = emptyList(),
    val adminCapabilities: Set<String> = emptySet()
)

internal sealed interface HerScopeResolution {
    data class Granted(val access: HerAccessContext) : HerScopeResolution
    data class Unbound(val reason: String) : HerScopeResolution
    data class PendingVerification(val bindingId: String) : HerScopeResolution
    data class PendingActivation(val bindingId: String) : HerScopeResolution
    data class Suspended(val bindingId: String, val reason: String?) : HerScopeResolution
    data class Revoked(val bindingId: String, val reason: String?) : HerScopeResolution
    data class Denied(val reason: String) : HerScopeResolution
}

internal sealed interface HerAccessValidation {
    data object Valid : HerAccessValidation
    data class Invalid(
        val reason: String,
        val currentStatus: String? = null
    ) : HerAccessValidation
}

/**
 * Local-device bootstrap. Idempotent: repeated calls reuse the existing character,
 * owner, character/private scopes, local channel/binding, and any legacy QQ binding.
 * It never creates an ACTIVE QQ private binding.
 */
internal object PrologueHerIdentityBootstrap {
    fun ensureLocalIdentity(state: HerState, now: Long = System.currentTimeMillis()): HerState {
        val identity = state.identity
        val initial = identity.ownerUserId == null || state.characterInstanceId.isBlank()
        val characterId = state.characterInstanceId.ifBlank { newHerId("chr") }
        val ownerId = identity.ownerUserId ?: newHerId("user")

        val users = identity.users.toMutableList()
        if (users.none { it.id == ownerId }) {
            users += HerUser(id = ownerId, displayName = "本地业主", createdAt = now, updatedAt = now)
        }

        val scopes = identity.scopes.toMutableList()
        val characterScopes = scopes.filter {
            it.type == HER_SCOPE_TYPE_CHARACTER && it.characterInstanceId == characterId
        }
        check(characterScopes.size <= 1) { "duplicate CHARACTER Scope for character $characterId" }
        if (characterScopes.isEmpty()) {
            scopes += HerScope(
                type = HER_SCOPE_TYPE_CHARACTER,
                characterInstanceId = characterId,
                createdAt = now,
                updatedAt = now
            )
        }
        val privateScope = scopes.firstOrNull {
            it.type == HER_SCOPE_TYPE_PRIVATE && it.ownerUserId == ownerId &&
                it.characterInstanceId == characterId
        } ?: HerScope(
            type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = characterId,
            ownerUserId = ownerId,
            createdAt = now,
            updatedAt = now
        ).also { scopes += it }

        val channels = identity.channels.toMutableList()
        val existingLocalChannel = channels.firstOrNull {
            it.characterInstanceId == characterId && it.channelType == HER_CHANNEL_LOCAL
        }
        val localChannel = if (existingLocalChannel != null &&
            existingLocalChannel.externalAccountId.isBlank()
        ) {
            existingLocalChannel.copy(
                externalAccountId = HER_LOCAL_EXTERNAL_ID,
                updatedAt = now
            ).also { fixed ->
                channels[channels.indexOf(existingLocalChannel)] = fixed
            }
        } else existingLocalChannel ?: HerChannel(
            characterInstanceId = characterId,
            channelType = HER_CHANNEL_LOCAL,
            externalAccountId = HER_LOCAL_EXTERNAL_ID,
            externalDisplayName = "本地设备",
            createdAt = now,
            updatedAt = now,
            lastSeenAt = now
        ).also { channels += it }

        val bindings = identity.bindings.toMutableList()
        val audits = identity.bindingAudit.toMutableList()
        val localActive = bindings.firstOrNull {
            it.channelId == localChannel.id && it.bindingStatus == HER_BINDING_ACTIVE
        }
        if (localActive == null) {
            val binding = HerChannelBinding(
                channelId = localChannel.id,
                characterInstanceId = characterId,
                scopeId = privateScope.id,
                userId = ownerId,
                bindingStatus = HER_BINDING_ACTIVE,
                verificationMethod = "local_owner_setup",
                verifiedAt = now,
                verifiedBy = "local_owner",
                permissionVersion = 1L,
                createdAt = now,
                updatedAt = now
            )
            bindings += binding
            audits += HerBindingAudit(
                bindingId = binding.id,
                event = "CREATED",
                actor = "system",
                newStatus = HER_BINDING_ACTIVE,
                reason = "local_owner_setup",
                createdAt = now
            )
        }

        val ownerOpenId = state.settings.qq.ownerOpenId.trim()
        if (ownerOpenId.isNotEmpty()) {
            val qqChannel = channels.firstOrNull {
                it.characterInstanceId == characterId &&
                    it.channelType == HER_CHANNEL_QQ_PRIVATE &&
                    it.externalAccountId == ownerOpenId
            } ?: HerChannel(
                characterInstanceId = characterId,
                channelType = HER_CHANNEL_QQ_PRIVATE,
                externalAccountId = ownerOpenId,
                createdAt = now,
                updatedAt = now
            ).also { channels += it }
            val existingBinding = bindings.any { it.channelId == qqChannel.id }
            if (!existingBinding) {
                val legacy = HerChannelBinding(
                    channelId = qqChannel.id,
                    characterInstanceId = characterId,
                    scopeId = privateScope.id,
                    userId = ownerId,
                    bindingStatus = HER_BINDING_LEGACY_PENDING,
                    verificationMethod = "legacy_owner_openid",
                    permissionVersion = 1L,
                    createdAt = now,
                    updatedAt = now
                )
                bindings += legacy
                audits += HerBindingAudit(
                    bindingId = legacy.id,
                    event = "LEGACY_IMPORTED",
                    actor = "migration",
                    newStatus = HER_BINDING_LEGACY_PENDING,
                    reason = "old ownerOpenId requires re-pairing",
                    createdAt = now
                )
            }
        }

        val updatedIdentity = identity.copy(
            ownerUserId = ownerId,
            users = users,
            scopes = scopes,
            channels = channels,
            bindings = bindings,
            bindingAudit = audits,
            globalEpoch = if (initial) identity.globalEpoch + 1L else identity.globalEpoch
        )
        return state.copy(
            characterInstanceId = characterId,
            identity = updatedIdentity
        )
    }
}

internal class PrologueHerScopeResolver(
    private val coordinator: PrologueHerStateCoordinator
) {
    suspend fun resolve(
        characterInstanceId: String,
        channelType: String,
        externalAccountId: String
    ): HerScopeResolution {
        val state = when (val result = coordinator.snapshot()) {
            is HerStateReadResult.Success -> result.state
            else -> return HerScopeResolution.Denied("state unavailable")
        }
        return resolveScopeInState(state, characterInstanceId, channelType, externalAccountId)
    }

    suspend fun validateAccess(access: HerAccessContext): HerAccessValidation {
        val state = when (val result = coordinator.snapshot()) {
            is HerStateReadResult.Success -> result.state
            else -> return HerAccessValidation.Invalid("state unavailable")
        }
        return validateAccessInState(state, access)
    }

    fun canRead(access: HerAccessContext, scopeId: String): Boolean =
        access.grants.any {
            it.scopeId == scopeId && HER_SCOPE_CAPABILITY_READ in it.capabilities
        }

    fun canWrite(access: HerAccessContext, scopeId: String): Boolean =
        access.grants.any {
            it.scopeId == scopeId && HER_SCOPE_CAPABILITY_WRITE in it.capabilities
        }
}

internal fun resolveScopeInState(
    state: HerState,
    characterInstanceId: String,
    channelType: String,
    externalAccountId: String
): HerScopeResolution {
    if (characterInstanceId.isBlank() || characterInstanceId != state.characterInstanceId) {
        return HerScopeResolution.Denied("character instance mismatch")
    }
    val channel: HerChannel = when (channelType) {
        HER_CHANNEL_LOCAL -> {
            if (externalAccountId != HER_LOCAL_EXTERNAL_ID) {
                return HerScopeResolution.Denied("local channel identity mismatch")
            }
            val local = state.identity.channels.filter {
                it.characterInstanceId == characterInstanceId &&
                    it.channelType == HER_CHANNEL_LOCAL &&
                    it.externalAccountId == HER_LOCAL_EXTERNAL_ID
            }
            when {
                local.isEmpty() -> return HerScopeResolution.Unbound("local channel not found")
                local.size > 1 -> return HerScopeResolution.Denied("ambiguous local channel identity")
                else -> local.single()
            }
        }
        HER_CHANNEL_QQ_PRIVATE, HER_CHANNEL_QQ_GROUP -> {
            if (externalAccountId.isBlank()) {
                return HerScopeResolution.Denied("external channel identity missing")
            }
            val matching = state.identity.channels.filter {
                it.characterInstanceId == characterInstanceId &&
                    it.channelType == channelType &&
                    it.externalAccountId == externalAccountId
            }
            when {
                matching.isEmpty() -> return HerScopeResolution.Unbound("channel not found")
                matching.size > 1 -> return HerScopeResolution.Denied("ambiguous channel identity")
                else -> matching.single()
            }
        }
        else -> return HerScopeResolution.Denied("unknown channel type")
    }
    if (channel.characterInstanceId != characterInstanceId ||
        channel.externalAccountId.isBlank() ||
        channel.stableIdentityKey() == null
    ) {
        return HerScopeResolution.Denied("channel identity incomplete")
    }
    val channelBindings = state.identity.bindings.filter { it.channelId == channel.id }
    if (channelBindings.isEmpty()) return HerScopeResolution.Unbound("binding not found")
    if (channelBindings.count { it.bindingStatus != HER_BINDING_REVOKED } > 1) {
        return HerScopeResolution.Denied("multiple non-revoked bindings")
    }
    val binding = channelBindings.maxByOrNull { it.updatedAt }
        ?: return HerScopeResolution.Unbound("binding not found")
    when (binding.bindingStatus) {
        HER_BINDING_ACTIVE -> Unit
        HER_BINDING_PENDING ->
            return HerScopeResolution.PendingVerification(binding.id)
        HER_BINDING_PENDING_ACTIVATION ->
            return HerScopeResolution.PendingActivation(binding.id)
        HER_BINDING_LEGACY_PENDING ->
            return HerScopeResolution.PendingVerification(binding.id)
        HER_BINDING_SUSPENDED ->
            return HerScopeResolution.Suspended(binding.id, binding.revokeReason)
        HER_BINDING_REVOKED ->
            return HerScopeResolution.Revoked(binding.id, binding.revokeReason)
        else -> return HerScopeResolution.Denied("unknown binding status")
    }
    if (binding.characterInstanceId != characterInstanceId) {
        return HerScopeResolution.Denied("binding character mismatch")
    }
    val scopeMatches = state.identity.scopes.filter { it.id == binding.scopeId }
    if (scopeMatches.size != 1) {
        return HerScopeResolution.Denied(
            if (scopeMatches.isEmpty()) "scope not found" else "ambiguous scope identity"
        )
    }
    val scope = scopeMatches.single()
    if (scope.characterInstanceId != characterInstanceId) {
        return HerScopeResolution.Denied("scope character mismatch")
    }
    if (!scope.hasStableIdentity()) {
        return HerScopeResolution.Denied("scope identity incomplete")
    }
    when (channelType) {
        HER_CHANNEL_LOCAL, HER_CHANNEL_QQ_PRIVATE -> {
            if (scope.type != HER_SCOPE_TYPE_PRIVATE) return HerScopeResolution.Denied("not private scope")
            if (binding.userId == null || binding.userId != state.identity.ownerUserId ||
                scope.ownerUserId != binding.userId
            ) {
                return HerScopeResolution.Denied("private scope owner mismatch")
            }
            if (channelType == HER_CHANNEL_QQ_PRIVATE &&
                (binding.verificationMethod != "pairing_code+local_owner_confirmation" ||
                    binding.codeVerifiedAt == null || binding.verifiedAt == null)
            ) {
                return HerScopeResolution.Denied("qq binding not verified")
            }
        }
        HER_CHANNEL_QQ_GROUP -> {
            if (scope.type != HER_SCOPE_TYPE_GROUP || binding.userId != null) {
                return HerScopeResolution.Denied("group scope mismatch")
            }
            if (scope.ownerUserId != null) {
                return HerScopeResolution.Denied("group scope owner must be empty")
            }
            if (scope.externalGroupId.isNullOrBlank() ||
                scope.externalGroupId != channel.externalAccountId
            ) {
                return HerScopeResolution.Denied("group identity mismatch")
            }
            val sameIdentityScopes = state.identity.scopes.filter {
                it.characterInstanceId == characterInstanceId &&
                    it.type == HER_SCOPE_TYPE_GROUP &&
                    it.externalGroupId == scope.externalGroupId
            }
            if (sameIdentityScopes.size != 1) {
                return HerScopeResolution.Denied("ambiguous group scope identity")
            }
        }
        else -> return HerScopeResolution.Denied("unknown channel type")
    }

    val characterScopes = state.identity.scopes.filter {
        it.characterInstanceId == characterInstanceId && it.type == HER_SCOPE_TYPE_CHARACTER
    }
    if (characterScopes.size > 1) {
        return HerScopeResolution.Denied("ambiguous character scope identity")
    }
    val characterScope = characterScopes.singleOrNull()
    val grants = buildList {
        if (characterScope != null) {
            add(HerScopeGrant(characterScope.id, setOf(HER_SCOPE_CAPABILITY_READ)))
        }
        add(
            HerScopeGrant(
                scope.id,
                setOf(HER_SCOPE_CAPABILITY_READ, HER_SCOPE_CAPABILITY_WRITE)
            )
        )
    }
    val adminCapabilities = if (channelType == HER_CHANNEL_LOCAL) {
        setOf(
            HER_ADMIN_QUARANTINE_REVIEW,
            HER_ADMIN_QUARANTINE_RESTORE,
            HER_ADMIN_MANAGE,
            HER_ADMIN_SAMPLE_REVIEW,
            HER_ADMIN_SAMPLE_CREATE
        )
    } else {
        emptySet()
    }
    return HerScopeResolution.Granted(
        HerAccessContext(
            characterInstanceId = characterInstanceId,
            channelId = channel.id,
            bindingId = binding.id,
            userId = binding.userId,
            scopeId = scope.id,
            bindingStatus = binding.bindingStatus,
            bindingPermissionVersion = binding.permissionVersion,
            globalEpoch = state.identity.globalEpoch,
            issuedAt = System.currentTimeMillis(),
            grants = grants,
            adminCapabilities = adminCapabilities
        )
    )
}

internal fun validateAccessInState(
    state: HerState,
    access: HerAccessContext
): HerAccessValidation {
    if (access.characterInstanceId != state.characterInstanceId) {
        return HerAccessValidation.Invalid("character instance mismatch")
    }
    val accessScopeId = access.scopeId?.trim().orEmpty()
    if (accessScopeId.isBlank() || accessScopeId == HER_SCOPE_UNRESOLVED) {
        return HerAccessValidation.Invalid("missing scope")
    }
    if (access.channelId.isBlank()) {
        return HerAccessValidation.Invalid("missing channel identity")
    }
    val channel = state.identity.channels.firstOrNull { it.id == access.channelId }
        ?: return HerAccessValidation.Invalid("channel not found")
    val binding = state.identity.bindings.firstOrNull { it.id == access.bindingId }
        ?: return HerAccessValidation.Invalid("binding not found")
    if (binding.channelId != channel.id) {
        return HerAccessValidation.Invalid("binding channel mismatch")
    }
    if (binding.bindingStatus != HER_BINDING_ACTIVE) {
        return HerAccessValidation.Invalid("stale: binding not active", binding.bindingStatus)
    }
    if (binding.permissionVersion != access.bindingPermissionVersion) {
        return HerAccessValidation.Invalid("stale: permissionVersion changed", binding.bindingStatus)
    }
    if (state.identity.globalEpoch != access.globalEpoch) {
        return HerAccessValidation.Invalid("stale: globalEpoch changed", binding.bindingStatus)
    }
    val expected = when (
        val resolution = resolveScopeInState(
            state,
            access.characterInstanceId,
            channel.channelType,
            channel.externalAccountId
        )
    ) {
        is HerScopeResolution.Granted -> resolution.access
        else -> return HerAccessValidation.Invalid("stale: access no longer resolves")
    }
    if (!access.conversationId.isNullOrBlank() &&
        state.messages.none {
            it.conversationId == access.conversationId && it.channelId == access.channelId &&
                it.scopeId == accessScopeId && access.canReadScope(it.scopeId)
        }
    ) {
        return HerAccessValidation.Invalid("conversation does not belong to channel scope")
    }
    if (expected.bindingId != access.bindingId ||
        expected.scopeId != access.scopeId ||
        expected.userId != access.userId ||
        expected.channelId != access.channelId ||
        expected.bindingPermissionVersion != access.bindingPermissionVersion ||
        expected.globalEpoch != access.globalEpoch ||
        expected.adminCapabilities != access.adminCapabilities ||
        expected.grants.toSet() != access.grants.toSet()
    ) {
        return HerAccessValidation.Invalid("access context mismatch")
    }
    return HerAccessValidation.Valid
}
