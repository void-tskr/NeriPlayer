package moe.ouom.neriplayer.receipt.core.internal.pairing

import com.dsh.unzip.ui.her.*

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Outcome of a local owner request to start a QQ private pairing session. */
internal sealed interface HerPairingCreateOutcome {
    data class Created(
        val session: HerBindingSession,
        val secretCode: String,
        val command: String,
        /** True when an existing valid OPEN session was reused and its secret was rotated. */
        val reissued: Boolean = false
    ) : HerPairingCreateOutcome

    data class Rejected(
        val reason: String,
        val retryAfterMs: Long? = null
    ) : HerPairingCreateOutcome
}

/** Returns the deterministic valid OPEN session that a create request would reissue. */
internal fun validOpenPairingSession(state: HerState, now: Long): HerBindingSession? {
    val identity = state.identity
    val ownerId = identity.ownerUserId ?: return null
    val characterId = state.characterInstanceId
    return identity.bindingSessions
        .filter {
            it.characterInstanceId == characterId && it.ownerUserId == ownerId &&
                it.status == HER_PAIRING_SESSION_OPEN && it.expiresAt > now &&
                it.attempts < it.maxAttempts && it.lockedAt == null
        }
        .maxWithOrNull(compareBy<HerBindingSession> { it.createdAt }.thenBy { it.id })
}

/** Human-readable duration used for TTL and rate-limit cooldown display. */
internal fun herPairingWaitText(durationMs: Long): String {
    val totalSeconds = ((durationMs.coerceAtLeast(0L) + 999L) / 1000L).coerceAtLeast(1L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return if (minutes > 0L) "$minutes 分 $seconds 秒" else "$seconds 秒"
}

/** Maps machine pairing failure codes to clear Chinese messages; never exposes raw rate limit codes. */
internal fun herPairingFailureMessage(reason: String, retryAfterMs: Long? = null): String {
    val wait = retryAfterMs?.takeIf { it > 0L }?.let { "，请约 ${herPairingWaitText(it)} 后再试" }.orEmpty()
    return when (reason) {
        "rate_limited:creation" -> "一小时内创建配对命令次数已达上限$wait"
        "rate_limited:open_sessions" -> "有效配对会话已达到同时 3 个的上限$wait"
        "rate_limited:reissue" -> "重新签发命令过于频繁$wait"
        "rate_limited" -> "尝试过于频繁$wait"
        "local_owner_unavailable", "local_owner_required" -> "需要有效的本地业主权限才能管理 QQ 配对"
        "owner_unavailable" -> "本地业主信息尚未初始化"
        "private_scope_unavailable" -> "当前私人空间不可用，无法生成配对命令"
        "persist_failed" -> "保存配对会话失败，旧命令仍然有效，请稍后重试"
        else -> "暂时无法生成配对命令，请稍后重试"
    }
}

/** Outcome of consuming a QQ `PAIR <sessionToken> <secretCode>` message. */
internal sealed interface HerPairingRedeemOutcome {
    data class PendingActivation(
        val bindingId: String,
        val channelId: String,
        val maskedOpenId: String
    ) : HerPairingRedeemOutcome

    data class Rejected(val reason: String) : HerPairingRedeemOutcome
}

internal data class HerParsedQqPairCommand(
    val sessionToken: String,
    val secretCode: String
)

internal const val HER_QQ_PAIR_COMMAND_PREFIX = "PAIR"

internal fun isHerQqPairCommand(content: String): Boolean {
    val first = content.trim().split(Regex("\\s+"), limit = 2).firstOrNull().orEmpty()
    return first.equals(HER_QQ_PAIR_COMMAND_PREFIX, ignoreCase = true)
}

internal fun parseHerQqPairCommand(content: String): HerParsedQqPairCommand? {
    val parts = content.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (parts.size != 3) return null
    if (!parts[0].equals(HER_QQ_PAIR_COMMAND_PREFIX, ignoreCase = true)) return null
    val token = parts[1]
    val code = parts[2]
    if (token.length !in 8..128 || code.length !in 16..128) return null
    val allowed = Regex("^[A-Za-z0-9_-]+$")
    if (!allowed.matches(token) || !allowed.matches(code)) return null
    return HerParsedQqPairCommand(token, code)
}

internal fun maskHerOpenId(openId: String): String {
    val value = openId.trim()
    if (value.isEmpty()) return "（空）"
    return if (value.length <= 8) "***${value.takeLast(2)}"
    else "${value.take(4)}…${value.takeLast(4)}"
}

/**
 * Pure pairing protocol logic. It never persists the secret code: only an
 * HMAC-SHA256 hash with a random per-session salt is stored in State. The
 * session token is public locator data and never sufficient for activation.
 */
internal object PrologueHerQqPairing {
    private val random = SecureRandom()

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun fromHex(value: String): ByteArray? {
        if (value.length % 2 != 0) return null
        return try {
            ByteArray(value.length / 2) { i -> value.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun newSessionToken(): String = hex(ByteArray(16).also(random::nextBytes))
    internal fun newSecretCode(): String = hex(ByteArray(20).also(random::nextBytes))

    internal fun hashSecret(code: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val digest = mac.doFinal(code.toByteArray(StandardCharsets.UTF_8))
        return "hmac-sha256:${hex(salt)}:${hex(digest)}"
    }

    internal fun verifySecret(storedHash: String, rawCode: String): Boolean {
        val parts = storedHash.split(":")
        if (parts.size != 3 || parts[0] != "hmac-sha256") return false
        val salt = fromHex(parts[1]) ?: return false
        val expected = fromHex(parts[2]) ?: return false
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val actual = mac.doFinal(rawCode.toByteArray(StandardCharsets.UTF_8))
        return MessageDigest.isEqual(expected, actual)
    }

    private fun sha256Hex(value: String): String = hex(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
    )

    internal fun throttleBucketKey(characterInstanceId: String, openId: String): String =
        "sha256:${sha256Hex("qq_private|$characterInstanceId|$openId")}"

    private fun pruneThrottles(
        throttles: List<HerPairingThrottle>,
        characterInstanceId: String,
        now: Long
    ): List<HerPairingThrottle> {
        val kept = throttles.filter { throttle ->
            if (throttle.characterInstanceId != characterInstanceId) return@filter true
            val locked = throttle.lockedUntil?.let { it > now } == true
            locked || now - throttle.windowStartAt <= 24L * 60 * 60 * 1000L
        }
        return if (kept.size == throttles.size) throttles else kept.drop(maxOf(0, kept.size - 200))
    }

    private fun bumpThrottle(
        identity: HerIdentityState,
        characterInstanceId: String,
        bucketType: String,
        bucketKey: String,
        now: Long,
        windowMs: Long,
        maxFails: Int,
        lockMs: Long
    ): HerIdentityState {
        val throttles = identity.pairingThrottles
        val existing = throttles.firstOrNull {
            it.characterInstanceId == characterInstanceId && it.bucketType == bucketType &&
                it.bucketKey == bucketKey
        }
        if (existing?.lockedUntil?.let { it > now } == true) return identity
        val newWindow = existing == null || now - existing.windowStartAt >= windowMs
        val windowStart = if (newWindow) now else existing!!.windowStartAt
        val attempts = if (newWindow) 1 else existing!!.attempts + 1
        val lockedUntil = if (attempts >= maxFails) now + lockMs else null
        val updated = HerPairingThrottle(
            id = if (newWindow || existing == null) newHerId("thr") else existing.id,
            characterInstanceId = characterInstanceId,
            bucketType = bucketType,
            bucketKey = bucketKey,
            windowStartAt = windowStart,
            attempts = attempts,
            lockedUntil = lockedUntil,
            updatedAt = now
        )
        return identity.copy(
            pairingThrottles = if (existing == null) throttles + updated
            else throttles.map { if (it.id == existing.id && it.bucketType == bucketType && it.bucketKey == bucketKey) updated else it }
        )
    }

    private fun isLocked(
        identity: HerIdentityState,
        characterInstanceId: String,
        bucketType: String,
        bucketKey: String,
        now: Long
    ): Boolean = identity.pairingThrottles.any {
        it.characterInstanceId == characterInstanceId && it.bucketType == bucketType &&
            it.bucketKey == bucketKey && (it.lockedUntil ?: 0L) > now
    }

    private fun recordFailure(
        identity: HerIdentityState,
        characterInstanceId: String,
        channelBucket: String,
        now: Long
    ): HerIdentityState {
        var next = bumpThrottle(
            identity, characterInstanceId, "qq_channel", channelBucket, now,
            HER_PAIRING_CHANNEL_WINDOW_MS, HER_PAIRING_CHANNEL_MAX_FAILS, HER_PAIRING_CHANNEL_LOCK_MS
        )
        next = bumpThrottle(
            next, characterInstanceId, "qq_global", "global", now,
            HER_PAIRING_GLOBAL_WINDOW_MS, HER_PAIRING_GLOBAL_MAX_FAILS, HER_PAIRING_GLOBAL_LOCK_MS
        )
        return next
    }

    private fun reissueBucket(
        identity: HerIdentityState,
        characterId: String,
        ownerId: String
    ): HerPairingThrottle? = identity.pairingThrottles.firstOrNull {
        it.characterInstanceId == characterId && it.bucketType == "qq_reissue" &&
            it.bucketKey == ownerId
    }

    private fun reissueRetryAfterMs(
        identity: HerIdentityState,
        session: HerBindingSession,
        characterId: String,
        ownerId: String,
        now: Long
    ): Long? {
        val intervalWait = session.lastReissuedAt?.let {
            (it + HER_PAIRING_REISSUE_MIN_INTERVAL_MS - now).takeIf { remaining -> remaining > 0L }
        }
        val bucket = reissueBucket(identity, characterId, ownerId)
        val windowWait = if (bucket != null &&
            now - bucket.windowStartAt < HER_PAIRING_REISSUE_WINDOW_MS &&
            bucket.attempts >= HER_PAIRING_REISSUE_MAX
        ) {
            bucket.windowStartAt + HER_PAIRING_REISSUE_WINDOW_MS - now
        } else null
        return listOfNotNull(intervalWait, windowWait).maxOrNull()?.coerceAtLeast(1L)
    }

    private fun recordReissue(
        identity: HerIdentityState,
        characterId: String,
        ownerId: String,
        now: Long
    ): HerIdentityState {
        val existing = reissueBucket(identity, characterId, ownerId)
        val newWindow = existing == null || now - existing.windowStartAt >= HER_PAIRING_REISSUE_WINDOW_MS
        val updated = HerPairingThrottle(
            id = if (newWindow || existing == null) newHerId("thr") else existing.id,
            characterInstanceId = characterId,
            bucketType = "qq_reissue",
            bucketKey = ownerId,
            windowStartAt = if (newWindow) now else existing!!.windowStartAt,
            attempts = if (newWindow) 1 else existing!!.attempts + 1,
            lockedUntil = null,
            updatedAt = now
        )
        return identity.copy(
            pairingThrottles = if (existing == null) {
                identity.pairingThrottles + updated
            } else {
                identity.pairingThrottles.map {
                    if (it.characterInstanceId == characterId && it.bucketType == "qq_reissue" &&
                        it.bucketKey == ownerId
                    ) updated else it
                }
            }
        )
    }

    /** Create or reissue a pairing session; requires a validated local-owner management AccessContext. */
    fun createSession(
        state: HerState,
        actorChannelId: String?,
        now: Long
    ): Pair<HerState, HerPairingCreateOutcome> {
        val identity = state.identity
        val ownerId = identity.ownerUserId ?: return state to HerPairingCreateOutcome.Rejected("owner_unavailable")
        val actorChannel = identity.channels.firstOrNull { it.id == actorChannelId }
        if (actorChannel?.channelType != HER_CHANNEL_LOCAL) {
            return state to HerPairingCreateOutcome.Rejected("local_owner_required")
        }
        val characterId = state.characterInstanceId
        val privateScope = identity.scopes.singleOrNull {
            it.characterInstanceId == characterId && it.type == HER_SCOPE_TYPE_PRIVATE &&
                it.ownerUserId == ownerId && it.hasStableIdentity()
        }
            ?: return state to HerPairingCreateOutcome.Rejected("private_scope_unavailable")

        val normalizedSessions = identity.bindingSessions.map { session ->
            if (session.status == HER_PAIRING_SESSION_OPEN && session.expiresAt <= now) {
                session.copy(status = HER_PAIRING_SESSION_EXPIRED)
            } else session
        }
        val reusedSession = validOpenPairingSession(
            state.copy(identity = identity.copy(bindingSessions = normalizedSessions)),
            now
        )
        if (reusedSession != null) {
            val reissueWait = reissueRetryAfterMs(identity, reusedSession, characterId, ownerId, now)
            if (reissueWait != null) {
                return state to HerPairingCreateOutcome.Rejected("rate_limited:reissue", reissueWait)
            }
            val secret = newSecretCode()
            val rotated = reusedSession.copy(
                codeHash = hashSecret(secret),
                lastReissuedAt = now
            )
            val rotatedSessions = normalizedSessions.map {
                if (it.id == reusedSession.id) rotated else it
            }
            var rotatedIdentity = identity.copy(bindingSessions = rotatedSessions)
            rotatedIdentity = recordReissue(rotatedIdentity, characterId, ownerId, now)
            return state.copy(identity = rotatedIdentity) to HerPairingCreateOutcome.Created(
                session = rotated,
                secretCode = secret,
                command = "PAIR ${rotated.sessionToken} $secret",
                reissued = true
            )
        }
        val openCount = normalizedSessions.count {
            it.characterInstanceId == characterId && it.ownerUserId == ownerId &&
                it.status == HER_PAIRING_SESSION_OPEN && it.expiresAt > now
        }
        if (openCount >= HER_PAIRING_MAX_OPEN_SESSIONS) {
            val earliestExpiry = normalizedSessions.filter {
                it.characterInstanceId == characterId && it.ownerUserId == ownerId &&
                    it.status == HER_PAIRING_SESSION_OPEN && it.expiresAt > now
            }.minOfOrNull { it.expiresAt } ?: now
            val retryAfter = (earliestExpiry - now).coerceAtLeast(1L)
            return state to HerPairingCreateOutcome.Rejected("rate_limited:open_sessions", retryAfter)
        }
        val recentSessions = normalizedSessions.filter {
            it.characterInstanceId == characterId && it.ownerUserId == ownerId &&
                it.createdAt > now - 60L * 60L * 1000L
        }
        if (recentSessions.size >= HER_PAIRING_MAX_CREATIONS_PER_HOUR) {
            val earliestCreated = recentSessions.minOf { it.createdAt }
            val retryAfter = (earliestCreated + 60L * 60L * 1000L - now).coerceAtLeast(1L)
            return state to HerPairingCreateOutcome.Rejected("rate_limited:creation", retryAfter)
        }

        val legacyTarget = identity.bindings.filter { binding ->
            binding.characterInstanceId == characterId && binding.scopeId == privateScope.id &&
                binding.bindingStatus == HER_BINDING_LEGACY_PENDING &&
                identity.channels.any {
                    it.id == binding.channelId && it.characterInstanceId == characterId &&
                        it.channelType == HER_CHANNEL_QQ_PRIVATE
                }
        }.singleOrNull()

        val token = newSessionToken()
        val secret = newSecretCode()
        val session = HerBindingSession(
            sessionToken = token,
            codeHash = hashSecret(secret),
            status = HER_PAIRING_SESSION_OPEN,
            characterInstanceId = characterId,
            targetScopeId = privateScope.id,
            ownerUserId = ownerId,
            targetBindingId = legacyTarget?.id,
            expiresAt = now + HER_PAIRING_TTL_MS,
            maxAttempts = 5,
            createdAt = now
        )
        val nextIdentity = identity.copy(
            bindingSessions = (normalizedSessions + session).filterIndexed { index, item ->
                index >= (normalizedSessions + session).size - 100 || item.status == HER_PAIRING_SESSION_OPEN ||
                    now - item.createdAt <= 7L * 24 * 60 * 60 * 1000L
            },
            pairingThrottles = pruneThrottles(identity.pairingThrottles, characterId, now)
        )
        return state.copy(identity = nextIdentity) to HerPairingCreateOutcome.Created(
            session = session,
            secretCode = secret,
            command = "PAIR $token $secret"
        )
    }

    /** Consume a QQ private pairing command. Never exposes private data on failure. */
    fun redeem(
        state: HerState,
        rawContent: String,
        externalAccountId: String,
        now: Long
    ): Pair<HerState, HerPairingRedeemOutcome> {
        val identity = state.identity
        val characterId = state.characterInstanceId
        val openId = externalAccountId.trim()
        val channelBucket = throttleBucketKey(characterId, openId)
        var nextIdentity = identity.copy(
            pairingThrottles = pruneThrottles(identity.pairingThrottles, characterId, now)
        )
        fun reject(reason: String): Pair<HerState, HerPairingRedeemOutcome> =
            state.copy(identity = nextIdentity) to HerPairingRedeemOutcome.Rejected(reason)
        fun rejectWithThrottle(reason: String): Pair<HerState, HerPairingRedeemOutcome> {
            nextIdentity = recordFailure(nextIdentity, characterId, channelBucket, now)
            return state.copy(identity = nextIdentity) to HerPairingRedeemOutcome.Rejected(reason)
        }
        if (openId.isBlank()) return reject("sender_missing")
        if (isLocked(nextIdentity, characterId, "qq_channel", channelBucket, now) ||
            isLocked(nextIdentity, characterId, "qq_global", "global", now)
        ) return reject("rate_limited")
        val parsed = parseHerQqPairCommand(rawContent)
            ?: return rejectWithThrottle("invalid_command")
        val session = nextIdentity.bindingSessions.firstOrNull { it.sessionToken == parsed.sessionToken }
            ?: return rejectWithThrottle("session_not_found")
        if (session.characterInstanceId != characterId || session.ownerUserId != identity.ownerUserId) {
            return rejectWithThrottle("session_not_found")
        }
        when (session.status) {
            HER_PAIRING_SESSION_CONSUMED -> return reject("already_consumed")
            HER_PAIRING_SESSION_CANCELLED -> return reject("cancelled")
            HER_PAIRING_SESSION_LOCKED -> return reject("locked")
            HER_PAIRING_SESSION_EXPIRED -> return reject("expired")
        }
        if (session.expiresAt <= now) {
            nextIdentity = nextIdentity.copy(bindingSessions = nextIdentity.bindingSessions.map {
                if (it.id == session.id) it.copy(status = HER_PAIRING_SESSION_EXPIRED) else it
            })
            return rejectWithThrottle("expired")
        }
        if (session.attempts >= session.maxAttempts) {
            nextIdentity = nextIdentity.copy(bindingSessions = nextIdentity.bindingSessions.map {
                if (it.id == session.id) it.copy(status = HER_PAIRING_SESSION_LOCKED, lockedAt = now) else it
            })
            return reject("locked")
        }
        if (!verifySecret(session.codeHash, parsed.secretCode)) {
            val attempts = session.attempts + 1
            val locked = attempts >= session.maxAttempts
            val updatedSession = session.copy(
                attempts = attempts,
                status = if (locked) HER_PAIRING_SESSION_LOCKED else HER_PAIRING_SESSION_OPEN,
                lockedAt = if (locked) now else session.lockedAt
            )
            nextIdentity = recordFailure(nextIdentity, characterId, channelBucket, now).copy(
                bindingSessions = nextIdentity.bindingSessions.map {
                    if (it.id == session.id) updatedSession else it
                },
                bindingAudit = nextIdentity.bindingAudit + HerBindingAudit(
                    bindingId = session.targetBindingId ?: session.id,
                    event = "FAILED_VERIFICATION",
                    actor = "qq_pairing",
                    oldStatus = session.status,
                    newStatus = updatedSession.status,
                    reason = "invalid_code",
                    createdAt = now
                )
            )
            return state.copy(identity = nextIdentity) to HerPairingRedeemOutcome.Rejected("invalid_code")
        }

        val ownerId = identity.ownerUserId
            ?: return rejectWithThrottle("target_mismatch")
        val privateScope = nextIdentity.scopes.singleOrNull {
            it.id == session.targetScopeId && it.characterInstanceId == characterId &&
                it.type == HER_SCOPE_TYPE_PRIVATE && it.ownerUserId == ownerId && it.hasStableIdentity()
        } ?: return rejectWithThrottle("target_mismatch")

        val channels = nextIdentity.channels
        val bindings = nextIdentity.bindings
        val targetBinding = session.targetBindingId?.let { targetId ->
            val candidate = bindings.firstOrNull { it.id == targetId && it.characterInstanceId == characterId }
                ?: return rejectWithThrottle("target_mismatch")
            if (candidate.bindingStatus !in setOf(HER_BINDING_LEGACY_PENDING, HER_BINDING_PENDING)) {
                return reject("conflict")
            }
            val channel = channels.firstOrNull { it.id == candidate.channelId }
                ?: return rejectWithThrottle("target_mismatch")
            if (channel.characterInstanceId != characterId || channel.channelType != HER_CHANNEL_QQ_PRIVATE ||
                channel.externalAccountId != openId || candidate.userId != ownerId ||
                candidate.scopeId != privateScope.id
            ) return rejectWithThrottle("target_mismatch")
            val otherNonRevoked = bindings.count {
                it.channelId == channel.id && it.id != candidate.id && it.bindingStatus != HER_BINDING_REVOKED
            }
            if (otherNonRevoked > 0) return reject("conflict")
            candidate to channel
        }

        val existingChannel = targetBinding?.second ?: run {
            val matchingChannels = channels.filter {
                it.characterInstanceId == characterId && it.channelType == HER_CHANNEL_QQ_PRIVATE &&
                    it.externalAccountId == openId
            }
            if (matchingChannels.size > 1) return reject("conflict")
            matchingChannels.singleOrNull()
        }

        val reusableBinding: HerChannelBinding? = targetBinding?.first ?: run {
            val channel = existingChannel ?: return@run null
            val channelBindings = bindings.filter {
                it.channelId == channel.id && it.characterInstanceId == characterId
            }
            val nonRevoked = channelBindings.filter { it.bindingStatus != HER_BINDING_REVOKED }
            if (nonRevoked.size > 1) return reject("conflict")
            val current = nonRevoked.singleOrNull() ?: return@run null
            if (current.bindingStatus !in setOf(HER_BINDING_LEGACY_PENDING, HER_BINDING_PENDING)) {
                return reject("conflict")
            }
            current
        }
        if (reusableBinding != null &&
            (reusableBinding.scopeId != privateScope.id || reusableBinding.userId != ownerId)
        ) return reject("conflict")

        val channel = existingChannel ?: HerChannel(
            characterInstanceId = characterId,
            channelType = HER_CHANNEL_QQ_PRIVATE,
            externalAccountId = openId,
            createdAt = now,
            updatedAt = now,
            lastSeenAt = now
        )
        val updatedChannels = if (existingChannel == null) channels + channel else channels.map {
            if (it.id == channel.id) it.copy(updatedAt = now, lastSeenAt = now) else it
        }
        val updatedBinding = if (reusableBinding != null) {
            reusableBinding.copy(
                channelId = channel.id,
                characterInstanceId = characterId,
                scopeId = privateScope.id,
                userId = ownerId,
                bindingStatus = HER_BINDING_PENDING_ACTIVATION,
                verificationMethod = HER_QQ_PAIRING_PENDING_METHOD,
                codeVerifiedAt = now,
                verifiedAt = null,
                verifiedBy = null,
                permissionVersion = reusableBinding.permissionVersion + 1L,
                updatedAt = now,
                revokedAt = null,
                revokeReason = null
            )
        } else HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = characterId,
            scopeId = privateScope.id,
            userId = ownerId,
            bindingStatus = HER_BINDING_PENDING_ACTIVATION,
            verificationMethod = HER_QQ_PAIRING_PENDING_METHOD,
            codeVerifiedAt = now,
            permissionVersion = 1L,
            createdAt = now,
            updatedAt = now
        )
        val updatedBindings = if (reusableBinding != null) {
            bindings.map { if (it.id == reusableBinding.id) updatedBinding else it }
        } else bindings + updatedBinding
        val updatedSession = session.copy(
            status = HER_PAIRING_SESSION_CONSUMED,
            usedAt = now,
            usedByChannelId = channel.id
        )
        val updatedSessions = nextIdentity.bindingSessions.map {
            if (it.id == session.id) updatedSession else it
        }
        val audit = HerBindingAudit(
            bindingId = updatedBinding.id,
            event = "PAIRING_VERIFIED",
            actor = "qq_pairing",
            oldStatus = reusableBinding?.bindingStatus,
            newStatus = HER_BINDING_PENDING_ACTIVATION,
            reason = "code_verified",
            createdAt = now
        )
        nextIdentity = nextIdentity.copy(
            channels = updatedChannels,
            bindings = updatedBindings,
            bindingSessions = updatedSessions,
            bindingAudit = nextIdentity.bindingAudit + audit,
            pairingThrottles = nextIdentity.pairingThrottles.filterNot {
                it.characterInstanceId == characterId && it.bucketType == "qq_channel" &&
                    it.bucketKey == channelBucket
            }
        )
        return state.copy(identity = nextIdentity) to HerPairingRedeemOutcome.PendingActivation(
            bindingId = updatedBinding.id,
            channelId = channel.id,
            maskedOpenId = maskHerOpenId(openId)
        )
    }

    /** Local owner confirms the actual QQ channel identity matched by the code. */
    fun confirm(
        state: HerState,
        actorChannelId: String?,
        bindingId: String,
        now: Long
    ): Pair<HerState, String?> {
        val identity = state.identity
        val ownerId = identity.ownerUserId ?: return state to "owner_unavailable"
        val actorChannel = identity.channels.firstOrNull { it.id == actorChannelId }
        if (actorChannel?.channelType != HER_CHANNEL_LOCAL) return state to "local_owner_required"
        val binding = identity.bindings.firstOrNull {
            it.id == bindingId && it.characterInstanceId == state.characterInstanceId
        } ?: return state to "binding_not_found"
        if (binding.bindingStatus != HER_BINDING_PENDING_ACTIVATION || binding.codeVerifiedAt == null) {
            return state to "binding_not_pending_activation"
        }
        val channel = identity.channels.firstOrNull {
            it.id == binding.channelId && it.characterInstanceId == state.characterInstanceId
        } ?: return state to "channel_not_found"
        if (channel.channelType != HER_CHANNEL_QQ_PRIVATE || channel.externalAccountId.isBlank()) {
            return state to "channel_mismatch"
        }
        val scope = identity.scopes.singleOrNull {
            it.id == binding.scopeId && it.characterInstanceId == state.characterInstanceId &&
                it.type == HER_SCOPE_TYPE_PRIVATE && it.ownerUserId == ownerId && it.hasStableIdentity()
        } ?: return state to "scope_mismatch"
        if (binding.userId != ownerId) return state to "owner_mismatch"
        val updated = binding.copy(
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = HER_QQ_PAIRING_VERIFICATION_METHOD,
            verifiedAt = now,
            verifiedBy = "local_owner",
            permissionVersion = binding.permissionVersion + 1L,
            updatedAt = now
        )
        val nextIdentity = identity.copy(
            channels = identity.channels.map {
                if (it.id == channel.id) it.copy(lastSeenAt = now, updatedAt = now) else it
            },
            bindings = identity.bindings.map { if (it.id == updated.id) updated else it },
            bindingAudit = identity.bindingAudit + HerBindingAudit(
                bindingId = updated.id,
                event = "ACTIVATED",
                actor = "local_owner",
                oldStatus = binding.bindingStatus,
                newStatus = HER_BINDING_ACTIVE,
                reason = "local_owner_confirmed_${scope.id}",
                createdAt = now
            )
        )
        return state.copy(identity = nextIdentity) to null
    }
}
