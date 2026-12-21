package com.dsh.unzip.ui.her

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal interface HerStateStorage {
    suspend fun load(): HerStateReadResult
    suspend fun save(state: HerState): Result<Unit>
    suspend fun backup(prefix: String): Result<Unit>
}

internal sealed interface HerStateCommitResult {
    data class Committed(
        val state: HerState,
        val revision: Long
    ) : HerStateCommitResult

    data class Conflict(val currentRevision: Long) : HerStateCommitResult
    data class BackupFailed(val cause: Throwable) : HerStateCommitResult
    data class PersistFailed(val cause: Throwable) : HerStateCommitResult
    data class Unavailable(val readResult: HerStateReadResult) : HerStateCommitResult
    data class TransformFailed(val cause: Throwable) : HerStateCommitResult
    data class PermissionDenied(val reason: String) : HerStateCommitResult
    data class AccessStale(val reason: String, val currentStatus: String? = null) : HerStateCommitResult
}

/**
 * Sole in-process owner of HerState. Controller and Service commit through this object;
 * the store mutex only protects individual file operations, this mutex protects state
 * snapshots and commit ordering.
 */
internal class PrologueHerStateCoordinator(
    private val storage: HerStateStorage
) {
    private val mutex = Mutex()
    private val samplePolicy = PrologueHerSamplePolicy()
    @Volatile private var state: HerState? = null
    @Volatile private var loadResult: HerStateReadResult? = null
    @Volatile private var loaded = false

    suspend fun load(): HerStateReadResult = mutex.withLock {
        loadLocked()
    }

    /** Force a fresh read; used by the Owner after fixing a failed migration externally. */
    suspend fun reload(): HerStateReadResult = mutex.withLock {
        loaded = false
        loadResult = null
        state = null
        loadLocked()
    }

    suspend fun snapshot(): HerStateReadResult = mutex.withLock {
        val result = loadLocked()
        if (result is HerStateReadResult.NotFound) {
            HerStateReadResult.Success(state ?: HerState())
        } else {
            result
        }
    }

    private suspend fun updateInternal(
        access: HerAccessContext,
        reason: String = "management",
        expectedRevision: Long? = null,
        requiredAdminCapabilities: Set<String> = emptySet(),
        transform: (HerState) -> HerState
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        managementAccessFailure(current, access, requiredAdminCapabilities)?.let { return@withLock it }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        val transformed = try {
            transform(current)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error)
        }
        val next = transformed.copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    suspend fun updateSettings(
        access: HerAccessContext,
        reason: String,
        expectedRevision: Long? = null,
        transform: (HerSettings) -> HerSettings
    ): HerStateCommitResult = updateInternal(access, reason, expectedRevision) { state ->
        state.copy(settings = transform(state.settings))
    }

    suspend fun updatePersona(
        access: HerAccessContext,
        reason: String,
        expectedRevision: Long? = null,
        transform: (HerPersona) -> HerPersona
    ): HerStateCommitResult = updateInternal(access, reason, expectedRevision) { state ->
        state.copy(persona = transform(state.persona))
    }

    suspend fun revokeBinding(
        access: HerAccessContext,
        bindingId: String,
        reason: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult = updateInternal(access, "binding.revoke", expectedRevision) { state ->
        val binding = state.identity.bindings.firstOrNull { it.id == bindingId }
            ?: return@updateInternal state
        if (binding.bindingStatus == HER_BINDING_REVOKED) return@updateInternal state
        val now = System.currentTimeMillis()
        state.copy(
            identity = state.identity.copy(
                bindings = state.identity.bindings.map {
                    if (it.id == bindingId) {
                        it.copy(
                            bindingStatus = HER_BINDING_REVOKED,
                            permissionVersion = it.permissionVersion + 1L,
                            revokedAt = now,
                            revokeReason = reason,
                            updatedAt = now
                        )
                    } else it
                },
                bindingAudit = state.identity.bindingAudit + HerBindingAudit(
                    bindingId = bindingId,
                    event = "REVOKED",
                    actor = "local_owner",
                    oldStatus = binding.bindingStatus,
                    newStatus = HER_BINDING_REVOKED,
                    reason = reason,
                    createdAt = now
                )
            )
        )
    }

    suspend fun updateCharacterSamples(
        access: HerAccessContext,
        characterInstanceId: String,
        reason: String,
        expectedRevision: Long? = null,
        transform: (List<HerDialogueSample>) -> List<HerDialogueSample>
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        return updateInternal(access, reason, expectedRevision) { state ->
            check(state.characterInstanceId == characterInstanceId) { "character instance mismatch" }
            val previous = state.dialogueSamples.associateBy { it.id }
            val requested = transform(state.dialogueSamples)
            check(previous.keys.all { id -> requested.any { it.id == id } }) {
                "sample deletion requires deleteCharacterSample"
            }
            check(requested.all {
                it.characterInstanceId == null || it.characterInstanceId == characterInstanceId
            }) { "sample character instance mismatch" }
            var evidence = state.sampleEvidence
            val transformed = requested.map { next ->
                val old = previous[next.id]
                if (old == null) {
                    check(next.sampleClass == HER_SAMPLE_CLASS_UNKNOWN &&
                        next.privacyStatus == HER_PRIVACY_UNKNOWN &&
                        next.reviewStatus == HER_SAMPLE_REVIEW_CANDIDATE &&
                        next.provenanceStatus == HER_PROVENANCE_UNKNOWN &&
                        next.reviewedAt == null && next.reviewedBy == null && next.reviewBasis == null &&
                        next.provenanceEvidenceId == null && next.scopeId.isBlank()
                    ) {
                        "new samples with security classification must use createManualCharacterSample"
                    }
                    next.copy(
                        // Generic writes are never the local-manual creation path.
                        // A caller-supplied manual value is downgraded here.
                        source = if (next.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
                            HER_SAMPLE_SOURCE_GENERIC
                        } else {
                            next.source
                        },
                        characterInstanceId = characterInstanceId,
                        privacyStatus = HER_PRIVACY_UNKNOWN,
                        reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                        reviewedAt = null,
                        reviewedBy = null,
                        reviewBasis = null,
                        provenanceStatus = HER_PROVENANCE_UNKNOWN,
                        provenanceEvidenceId = null,
                        scopeId = ""
                    )
                } else {
                    check(next.characterInstanceId == null || next.characterInstanceId == characterInstanceId) {
                        "sample character instance mismatch"
                    }
                    check(next.characterInstanceId == old.characterInstanceId) { "sample character is management-only" }
                    check(next.source == old.source) { "sample source is management-only" }
                    check(next.sampleClass == old.sampleClass) { "sample class is management-only" }
                    check(next.privacyStatus == old.privacyStatus) { "sample privacy is management-only" }
                    check(next.scopeId == old.scopeId) { "sample scope is management-only" }
                    check(next.reviewStatus == old.reviewStatus &&
                        next.reviewedAt == old.reviewedAt &&
                        next.reviewedBy == old.reviewedBy &&
                        next.reviewBasis == old.reviewBasis
                    ) { "sample review requires reviewCharacterSample" }
                    check(next.provenanceStatus == old.provenanceStatus &&
                        next.provenanceEvidenceId == old.provenanceEvidenceId
                    ) { "sample provenance is system-owned" }
                    val contentChanged = next.userText != old.userText || next.herText != old.herText
                    if (contentChanged) {
                        evidence = evidence.map { item ->
                            if (item.evidenceId == old.provenanceEvidenceId &&
                                item.status == HER_EVIDENCE_STATUS_ACTIVE
                            ) {
                                item.copy(
                                    status = HER_EVIDENCE_STATUS_REVOKED,
                                    revokedAt = System.currentTimeMillis(),
                                    revokedBy = "system",
                                    revokeReason = "sample content changed"
                                ).copySigned(PrologueHerSampleEvidenceRuntime.signer)
                            } else item
                        }
                        next.copy(
                            sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                            privacyStatus = HER_PRIVACY_UNKNOWN,
                            scopeId = "",
                            reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                            reviewedAt = null,
                            reviewedBy = null,
                            reviewBasis = null,
                            provenanceStatus = HER_PROVENANCE_UNKNOWN,
                            provenanceEvidenceId = null
                        )
                    } else next
                }
            }
            val nextState = state.copy(
                dialogueSamples = transformed,
                sampleEvidence = evidence
            )
            val error = validateCharacterSamples(transformed, nextState, characterInstanceId)
            check(error == null) { error ?: "invalid character samples" }
            nextState
        }
    }

    suspend fun createManualCharacterSample(
        access: HerAccessContext,
        reason: String,
        sample: HerDialogueSample,
        expectedRevision: Long? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = reason,
        expectedRevision = expectedRevision,
        requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_CREATE)
    ) { state ->
        check(sample.id !in state.dialogueSamples.map { it.id }) { "sample id already exists" }
        check(sample.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
            "manual sample creation requires a local manual source"
        }
        check(sample.characterInstanceId == null || sample.characterInstanceId == state.characterInstanceId) {
            "sample character instance mismatch"
        }
        val base = sample.copy(
            source = HER_SAMPLE_SOURCE_LOCAL_MANUAL,
            characterInstanceId = state.characterInstanceId,
            reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
            reviewedAt = null,
            reviewedBy = null,
            reviewBasis = null,
            provenanceStatus = HER_PROVENANCE_UNKNOWN,
            provenanceEvidenceId = null
        )
        if (base.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) {
            check(base.scopeId.isBlank() && base.privacyStatus == HER_PRIVACY_UNKNOWN) {
                "unknown sample must not have scope or privacy"
            }
            check(validateCharacterSamples(listOf(base), state, state.characterInstanceId) == null)
            state.copy(dialogueSamples = state.dialogueSamples + base)
        } else {
            check(base.sampleClass in setOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE)) {
                "Stage 3B manual evidence supports only CHARACTER/PRIVATE"
            }
            val evidence = samplePolicy.createOwnerManualEvidence(state, base, System.currentTimeMillis())
            val withEvidence = base.copy(provenanceEvidenceId = evidence.evidenceId)
            val error = validateCharacterSamples(listOf(withEvidence), state.copy(sampleEvidence = state.sampleEvidence + evidence), state.characterInstanceId)
            check(error == null) { error ?: "invalid sample" }
            state.copy(
                dialogueSamples = state.dialogueSamples + withEvidence,
                sampleEvidence = state.sampleEvidence + evidence
            )
        }
    }

    suspend fun classifyCharacterSample(
        access: HerAccessContext,
        characterInstanceId: String,
        sampleId: String,
        sampleClass: String,
        privacyStatus: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        if (sampleClass !in setOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE)) {
            return HerStateCommitResult.PermissionDenied("unsupported manual sample classification")
        }
        return updateInternal(
            access = access,
            reason = "sample.classify",
            expectedRevision = expectedRevision,
            requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_CREATE)
        ) { state ->
            val current = state.dialogueSamples.firstOrNull { it.id == sampleId }
                ?: error("sample not found")
            check(current.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) {
                "only unknown samples can be classified"
            }
            check(current.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL || isImportedSampleSource(current.source)) {
                "only locally created manual or imported samples can be classified"
            }
            check(current.provenanceEvidenceId == null) {
                "unknown sample must not already have provenance"
            }
            val scope = when (sampleClass) {
                HER_SAMPLE_CLASS_CHARACTER -> state.identity.scopes.firstOrNull {
                    it.type == HER_SCOPE_TYPE_CHARACTER &&
                        it.characterInstanceId == state.characterInstanceId
                }
                HER_SAMPLE_CLASS_PRIVATE -> state.identity.scopes.firstOrNull {
                    it.type == HER_SCOPE_TYPE_PRIVATE &&
                        it.characterInstanceId == state.characterInstanceId &&
                        it.ownerUserId == state.identity.ownerUserId
                }
                else -> null
            } ?: error("classification scope unavailable")
            val base = current.copy(
                characterInstanceId = state.characterInstanceId,
                sampleClass = sampleClass,
                privacyStatus = privacyStatus,
                scopeId = scope.id,
                reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                reviewedAt = null,
                reviewedBy = null,
                reviewBasis = null,
                provenanceStatus = HER_PROVENANCE_UNKNOWN,
                provenanceEvidenceId = null
            )
            val evidence = if (current.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
                samplePolicy.createOwnerManualEvidence(state, base, System.currentTimeMillis())
            } else {
                samplePolicy.createOwnerImportedEvidence(state, base, System.currentTimeMillis())
            }
            val classified = base.copy(provenanceEvidenceId = evidence.evidenceId)
            val error = validateCharacterSamples(
                listOf(classified),
                state.copy(sampleEvidence = state.sampleEvidence + evidence),
                characterInstanceId
            )
            check(error == null) { error ?: "invalid classification" }
            state.copy(
                dialogueSamples = state.dialogueSamples.map { if (it.id == sampleId) classified else it },
                sampleEvidence = state.sampleEvidence + evidence
            )
        }
    }

    suspend fun acceptQqInbound(
        access: HerAccessContext,
        receipt: HerQqInboxReceipt,
        seq: Long?,
        session: HerQqGatewaySession? = null
    ): HerQqInboxAdmission {
        var accepted = false
        var duplicate = false
        val result = updateInternal(
            access = access,
            reason = "qq.inbound",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val existing = state.qqInbox.firstOrNull { it.eventId == receipt.eventId }
            val now = System.currentTimeMillis()
            var next = state
            if (existing == null) {
                val candidate = trimQqReliability(next, now)
                check(candidate.qqInbox.size < HER_QQ_INBOX_MAX_RECORDS) {
                    "QQ inbox capacity exceeded"
                }
                accepted = true
                val oversized = receipt.content.length > HER_QQ_INBOX_CONTENT_MAX_CHARS
                next = candidate.copy(
                    qqInbox = candidate.qqInbox + receipt.copy(
                        seq = seq,
                        status = if (oversized) HER_QQ_INBOX_STATUS_FAILED
                        else HER_QQ_INBOX_STATUS_RECEIVED,
                        content = if (oversized) "" else receipt.content,
                        images = if (oversized) emptyList() else receipt.images,
                        error = if (oversized) "inbound content exceeds ${HER_QQ_INBOX_CONTENT_MAX_CHARS} chars"
                        else receipt.error,
                        updatedAt = now
                    )
                )
            } else {
                duplicate = true
            }
            val currentSession = session ?: next.qqGatewaySession
            val updatedSession = when {
                session != null -> session.copy(updatedAt = now)
                seq != null && currentSession != null && currentSession.sessionId.isNotBlank() ->
                    currentSession.copy(
                        lastSeq = maxOf(currentSession.lastSeq ?: seq, seq),
                        updatedAt = now
                    )
                else -> currentSession
            }
            next = trimQqReliability(next.copy(qqGatewaySession = updatedSession), now)
            next
        }
        return HerQqInboxAdmission(
            committed = result is HerStateCommitResult.Committed,
            accepted = accepted && result is HerStateCommitResult.Committed,
            duplicate = duplicate && result is HerStateCommitResult.Committed,
            result = result
        )
    }

    suspend fun recordQqGatewaySession(
        access: HerAccessContext,
        session: HerQqGatewaySession?
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.gateway.session",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state -> state.copy(qqGatewaySession = session) }

    suspend fun recordQqGatewaySeq(
        access: HerAccessContext,
        seq: Long
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.gateway.seq",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val current = state.qqGatewaySession ?: return@updateInternal state
        state.copy(
            qqGatewaySession = current.copy(
                lastSeq = maxOf(current.lastSeq ?: seq, seq),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun markQqInboxStatus(
        access: HerAccessContext,
        eventId: String,
        status: String,
        error: String? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.inbox.status",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val now = System.currentTimeMillis()
        val receipt = state.qqInbox.firstOrNull { it.eventId == eventId }
            ?: return@updateInternal state
        val next = receipt.copy(
            status = status,
            attempts = if (status == HER_QQ_INBOX_STATUS_PROCESSING) {
                receipt.attempts + 1
            } else receipt.attempts,
            updatedAt = now,
            error = error,
            content = if (status == HER_QQ_INBOX_STATUS_COMPLETED ||
                status == HER_QQ_INBOX_STATUS_FAILED
            ) "" else receipt.content,
            images = if (status == HER_QQ_INBOX_STATUS_COMPLETED ||
                status == HER_QQ_INBOX_STATUS_FAILED
            ) emptyList() else receipt.images
        )
        trimQqReliability(
            state.copy(
                qqInbox = state.qqInbox.map { if (it.eventId == eventId) next else it }
            ),
            now
        )
    }

    suspend fun appendQqInboundUserMessage(
        access: HerAccessContext,
        eventId: String,
        message: HerChatMessage
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "qq.inbound.user"
    ) { state, _ ->
        val receipt = state.qqInbox.firstOrNull { it.eventId == eventId }
            ?: error("QQ inbound receipt missing")
        val existingMessage = message.externalMessageId?.let { external ->
            state.messages.firstOrNull {
                it.source == "qq" && it.externalMessageId == external
            }
        }
        if (existingMessage != null) {
            val nextReceipt = receipt.copy(
                userMessageId = receipt.userMessageId ?: existingMessage.id,
                status = HER_QQ_INBOX_STATUS_PROCESSING,
                attempts = receipt.attempts + 1,
                updatedAt = System.currentTimeMillis()
            )
            return@updateWithAccess state.copy(
                qqInbox = state.qqInbox.map {
                    if (it.eventId == eventId) nextReceipt else it
                }
            )
        }
        if (receipt.userMessageId != null) {
            return@updateWithAccess state.copy(
                qqInbox = state.qqInbox.map {
                    if (it.eventId == eventId) receipt.copy(
                        attempts = receipt.attempts + 1,
                        status = HER_QQ_INBOX_STATUS_PROCESSING,
                        updatedAt = System.currentTimeMillis()
                    ) else it
                }
            )
        }
        val nextReceipt = receipt.copy(
            userMessageId = message.id,
            status = HER_QQ_INBOX_STATUS_PROCESSING,
            attempts = receipt.attempts + 1,
            updatedAt = System.currentTimeMillis(),
            error = null,
            content = receipt.content,
            images = receipt.images
        )
        state.withMessage(message).copy(
            qqInbox = state.qqInbox.map { if (it.eventId == eventId) nextReceipt else it }
        )
    }

    suspend fun appendQqPrivateReplyAndOutbox(
        access: HerAccessContext,
        eventId: String,
        reply: HerChatMessage,
        outbox: HerQqOutboxRecord,
        extraTransform: (HerState, HerAccessContext) -> HerState = { state, _ -> state }
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "qq.reply.outbox"
    ) { state, currentAccess ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        val baseState = extraTransform(state, currentAccess)
        val receipt = baseState.qqInbox.firstOrNull { it.eventId == eventId }
        val nextState = if (baseState.qqOutbox.any { it.idempotencyKey == outbox.idempotencyKey }) {
            baseState
        } else {
            check(baseState.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
                "QQ outbox capacity exceeded"
            }
            baseState.copy(qqOutbox = baseState.qqOutbox + outbox)
        }
        val completed = receipt?.copy(
            status = HER_QQ_INBOX_STATUS_COMPLETED,
            updatedAt = System.currentTimeMillis(),
            replyMessageId = reply.id,
            outboxId = outbox.id,
            error = null,
            content = "",
            images = emptyList()
        )
        nextState
            .let { base ->
                if (base.messages.any { it.id == reply.id }) base
                else base.withMessage(reply)
            }
            .let { base ->
                if (completed == null) base
                else base.copy(qqInbox = base.qqInbox.map {
                    if (it.eventId == eventId) completed else it
                })
            }
    }

    suspend fun appendQqGroupReplyAndOutbox(
        access: HerAccessContext,
        eventId: String,
        outbox: HerQqOutboxRecord
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.group.reply.outbox",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        val now = System.currentTimeMillis()
        val nextOutbox = if (state.qqOutbox.any { it.idempotencyKey == outbox.idempotencyKey }) {
            state.qqOutbox
        } else {
            check(state.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
                "QQ outbox capacity exceeded"
            }
            state.qqOutbox + outbox
        }
        val nextInbox = state.qqInbox.map { receipt ->
            if (receipt.eventId == eventId) {
                receipt.copy(
                    status = HER_QQ_INBOX_STATUS_COMPLETED,
                    updatedAt = now,
                    outboxId = outbox.id,
                    error = null,
                    content = "",
                    images = emptyList()
                )
            } else receipt
        }
        trimQqReliability(state.copy(qqOutbox = nextOutbox, qqInbox = nextInbox), now)
    }

    suspend fun appendQqProactiveMessageAndOutbox(
        access: HerAccessContext,
        message: HerChatMessage,
        outbox: HerQqOutboxRecord,
        extraTransform: (HerState, HerAccessContext) -> HerState = { state, _ -> state }
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "qq.proactive.outbox"
    ) { state, currentAccess ->
        check(outbox.content.length <= HER_QQ_OUTBOX_CONTENT_MAX_CHARS) {
            "QQ outbox content exceeds limit"
        }
        if (state.qqOutbox.any { it.idempotencyKey == outbox.idempotencyKey }) {
            return@updateWithAccess state
        }
        val base = extraTransform(state, currentAccess)
        check(base.qqOutbox.size < HER_QQ_OUTBOX_MAX_RECORDS) {
            "QQ outbox capacity exceeded"
        }
        val withOutbox = base.copy(qqOutbox = base.qqOutbox + outbox)
        if (withOutbox.messages.any { it.id == message.id }) withOutbox
        else withOutbox.withMessage(message)
    }

    suspend fun claimQqOutbox(
        access: HerAccessContext,
        id: String
    ): HerQqOutboxClaim {
        var claimed: HerQqOutboxRecord? = null
        val result = updateInternal(
            access = access,
            reason = "qq.outbox.claim",
            requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
        ) { state ->
            val now = System.currentTimeMillis()
            val record = state.qqOutbox.firstOrNull { it.id == id }
            if (record == null ||
                record.status !in setOf(HER_QQ_OUTBOX_STATUS_PENDING, HER_QQ_OUTBOX_STATUS_RETRYABLE) ||
                (record.nextAttemptAt ?: 0L) > now
            ) {
                return@updateInternal state
            }
            if (record.attempts >= HER_QQ_OUTBOX_MAX_ATTEMPTS) {
                return@updateInternal state.copy(
                    qqOutbox = state.qqOutbox.map {
                        if (it.id == id) it.copy(
                            status = HER_QQ_OUTBOX_STATUS_FAILED,
                            updatedAt = now,
                            error = "max delivery attempts reached",
                            content = ""
                        ) else it
                    }
                )
            }
            val next = record.copy(
                status = HER_QQ_OUTBOX_STATUS_SENDING,
                attempts = record.attempts + 1,
                lastAttemptAt = now,
                updatedAt = now,
                error = null
            )
            claimed = next
            trimQqReliability(
                state.copy(qqOutbox = state.qqOutbox.map { if (it.id == id) next else it }),
                now
            )
        }
        return HerQqOutboxClaim(
            committed = result is HerStateCommitResult.Committed,
            record = if (result is HerStateCommitResult.Committed) claimed else null,
            result = result
        )
    }

    suspend fun completeQqOutbox(
        access: HerAccessContext,
        id: String,
        status: String,
        externalMessageId: String? = null,
        error: String? = null,
        retryAfterMs: Long? = null
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.outbox.result",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val now = System.currentTimeMillis()
        val record = state.qqOutbox.firstOrNull { it.id == id }
            ?: return@updateInternal state
        if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) return@updateInternal state
        if (status !in setOf(
                HER_QQ_OUTBOX_STATUS_SENT,
                HER_QQ_OUTBOX_STATUS_RETRYABLE,
                HER_QQ_OUTBOX_STATUS_FAILED,
                HER_QQ_OUTBOX_STATUS_UNKNOWN
            )
        ) return@updateInternal state
        val next = record.copy(
            status = status,
            updatedAt = now,
            sentAt = if (status == HER_QQ_OUTBOX_STATUS_SENT) now else record.sentAt,
            externalMessageId = externalMessageId ?: record.externalMessageId,
            nextAttemptAt = if (status == HER_QQ_OUTBOX_STATUS_RETRYABLE) {
                now + (retryAfterMs ?: (5_000L * (record.attempts.coerceAtLeast(1))))
            } else null,
            error = error,
            content = if (status == HER_QQ_OUTBOX_STATUS_SENT ||
                status == HER_QQ_OUTBOX_STATUS_FAILED ||
                status == HER_QQ_OUTBOX_STATUS_UNKNOWN
            ) "" else record.content
        )
        trimQqReliability(
            state.copy(qqOutbox = state.qqOutbox.map { if (it.id == id) next else it }),
            now
        )
    }

    /**
     * Runtime counterpart to the restart recovery. If a worker claimed SENDING
     * and the completion write never landed, keep it UNKNOWN after a bounded
     * period instead of retrying a maybe-sent message.
     */
    suspend fun recoverStaleQqSending(
        access: HerAccessContext,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.outbox.sending.recover",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val cutoff = now - HER_QQ_OUTBOX_SENDING_STALE_MS
        val next = state.qqOutbox.map { record ->
            if (record.status == HER_QQ_OUTBOX_STATUS_SENDING &&
                (record.lastAttemptAt ?: record.updatedAt) <= cutoff
            ) {
                record.copy(
                    status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                    updatedAt = now,
                    error = "delivery completion missing past timeout",
                    content = ""
                )
            } else record
        }
        trimQqReliability(state.copy(qqOutbox = next), now)
    }

    suspend fun recoverQqReliability(
        access: HerAccessContext
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = "qq.reliability.recover",
        requiredAdminCapabilities = setOf(HER_ADMIN_MANAGE)
    ) { state ->
        val now = System.currentTimeMillis()
        val nextInbox = state.qqInbox.map { receipt ->
            if (receipt.status == HER_QQ_INBOX_STATUS_PROCESSING) {
                receipt.copy(
                    status = HER_QQ_INBOX_STATUS_RETRYABLE,
                    updatedAt = now,
                    error = "recovered after process restart"
                )
            } else receipt
        }
        val nextOutbox = state.qqOutbox.map { record ->
            if (record.status == HER_QQ_OUTBOX_STATUS_SENDING) {
                record.copy(
                    status = HER_QQ_OUTBOX_STATUS_UNKNOWN,
                    updatedAt = now,
                    error = "delivery outcome unknown after process restart"
                )
            } else record
        }
        trimQqReliability(state.copy(qqInbox = nextInbox, qqOutbox = nextOutbox), now)
    }

    suspend fun reviewCharacterSample(
        access: HerAccessContext,
        characterInstanceId: String,
        sampleId: String,
        decision: String,
        basis: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        if (decision !in setOf(HER_SAMPLE_REVIEW_CANDIDATE, HER_SAMPLE_REVIEW_APPROVED, HER_SAMPLE_REVIEW_REJECTED)) {
            return HerStateCommitResult.PermissionDenied("invalid review decision")
        }
        return updateInternal(
            access = access,
            reason = "sample.review",
            expectedRevision = expectedRevision,
            requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_REVIEW)
        ) { state ->
            val current = state.dialogueSamples.firstOrNull { it.id == sampleId }
                ?: error("sample not found")
            val now = System.currentTimeMillis()
            val reviewed = current.copy(
                reviewStatus = decision,
                reviewedAt = now,
                reviewedBy = "local_owner:${state.identity.ownerUserId}",
                reviewBasis = basis.trim()
            )
            val error = validateCharacterSamples(listOf(reviewed), state, characterInstanceId)
            check(error == null) { error ?: "invalid review" }
            state.copy(
                dialogueSamples = state.dialogueSamples.map { if (it.id == sampleId) reviewed else it }
            )
        }
    }

    suspend fun deleteCharacterSample(
        access: HerAccessContext,
        characterInstanceId: String,
        sampleId: String,
        reason: String,
        expectedRevision: Long? = null
    ): HerStateCommitResult {
        if (characterInstanceId != access.characterInstanceId) {
            return HerStateCommitResult.PermissionDenied("character instance mismatch")
        }
        return updateInternal(
            access = access,
            reason = reason,
            expectedRevision = expectedRevision,
            requiredAdminCapabilities = setOf(HER_ADMIN_SAMPLE_CREATE)
        ) { state ->
            val sample = state.dialogueSamples.firstOrNull { it.id == sampleId }
                ?: error("sample not found")
            val now = System.currentTimeMillis()
            val evidence = state.sampleEvidence.map { item ->
                if (item.evidenceId == sample.provenanceEvidenceId &&
                    item.status == HER_EVIDENCE_STATUS_ACTIVE
                ) {
                    item.copy(
                        status = HER_EVIDENCE_STATUS_REVOKED,
                        revokedAt = now,
                        revokedBy = "local_owner:${state.identity.ownerUserId}",
                        revokeReason = "sample deleted"
                    ).copySigned(PrologueHerSampleEvidenceRuntime.signer)
                } else item
            }
            state.copy(
                dialogueSamples = state.dialogueSamples.filterNot { it.id == sampleId },
                sampleEvidence = evidence
            )
        }
    }

    suspend fun recordSampleUsage(
        access: HerAccessContext,
        sampleId: String
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state ?: return@withLock HerStateCommitResult.Unavailable(read)
        when (val validation = validateAccessInState(current, access)) {
            HerAccessValidation.Valid -> Unit
            is HerAccessValidation.Invalid -> return@withLock if (validation.reason.startsWith("stale:")) {
                HerStateCommitResult.AccessStale(validation.reason, validation.currentStatus)
            } else HerStateCommitResult.PermissionDenied(validation.reason)
        }
        val sample = current.dialogueSamples.firstOrNull { it.id == sampleId }
            ?: return@withLock HerStateCommitResult.PermissionDenied("sample not found")
        if (!samplePolicy.isEligibleForInjection(current, access, sample)) {
            return@withLock HerStateCommitResult.PermissionDenied("sample use not authorized")
        }
        val now = System.currentTimeMillis()
        val next = current.copy(
            dialogueSamples = current.dialogueSamples.map {
                if (it.id == sampleId) it.copy(lastUsedAt = now) else it
            },
            stateRevision = current.stateRevision + 1
        )
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    private fun validateCharacterSamples(
        samples: List<HerDialogueSample>,
        state: HerState,
        characterInstanceId: String
    ): String? {
        if (samples.any { it.characterInstanceId != characterInstanceId }) {
            return "sample character instance mismatch"
        }
        return samples.firstNotNullOfOrNull { samplePolicy.validateForStorage(state, it) }
    }

    suspend fun addMemory(
        access: HerAccessContext,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "memory.add",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "memory content is blank" }
        check(state.memories.size < HER_MEMORY_MAX_RECORDS) { "memory capacity exceeded" }
        val memory = HerMemory(
            kind = normalizeMemoryKind(kind),
            content = text.take(300),
            importance = importance.coerceIn(1, 5),
            scopeId = scopeId,
            provenanceStatus = HER_PROVENANCE_UNKNOWN,
            userConfirmed = confirmed,
            createdAt = now,
            updatedAt = now
        )
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, now, "user add"),
            now
        )
        state.copy(
            memories = state.memories + memory,
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun updateMemory(
        access: HerAccessContext,
        id: String,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "memory.update",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val old = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
            ?: error("memory not found")
        check(old.revokedAt == null) { "memory is revoked" }
        val text = content.trim()
        check(text.isNotBlank()) { "memory content is blank" }
        val newKind = normalizeMemoryKind(kind)
        val newImportance = importance.coerceIn(1, 5)
        val contentChanged = text != old.content || newKind != old.kind || newImportance != old.importance
        if (!contentChanged && old.userConfirmed == confirmed) return@updateWithAccess state
        val updated = old.copy(
            content = text.take(300),
            kind = newKind,
            importance = newImportance,
            userConfirmed = confirmed,
            provenanceStatus = if (contentChanged) {
                if (old.sourceMessageIds.isNotEmpty()) HER_PROVENANCE_APPROXIMATE
                else HER_PROVENANCE_UNKNOWN
            } else old.provenanceStatus,
            updatedAt = now
        )
        val action = if (contentChanged) {
            HER_MEMORY_REVISION_ACTION_UPDATE
        } else HER_MEMORY_REVISION_ACTION_CONFIRM
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            updated.toMemoryRevision(action, now, "user edit"),
            now
        )
        state.copy(
            memories = state.memories.map { if (it.id == id) updated else it },
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun confirmMemory(
        access: HerAccessContext,
        id: String,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "memory.confirm",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val old = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
            ?: error("memory not found")
        check(old.revokedAt == null) { "memory is revoked" }
        if (old.userConfirmed == confirmed) return@updateWithAccess state
        val updated = old.copy(userConfirmed = confirmed, updatedAt = now)
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            updated.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CONFIRM, now, "user confirm"),
            now
        )
        state.copy(
            memories = state.memories.map { if (it.id == id) updated else it },
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun revokeMemory(
        access: HerAccessContext,
        id: String,
        reason: String,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "memory.revoke",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val old = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
            ?: error("memory not found")
        if (old.revokedAt != null) return@updateWithAccess state
        val updated = old.copy(revokedAt = now, updatedAt = now)
        val (revisions, audits) = appendMemoryRevision(
            state.memoryRevisions,
            state.memoryRevisionTrimAudits,
            updated.toMemoryRevision(HER_MEMORY_REVISION_ACTION_REVOKE, now, reason),
            now
        )
        state.copy(
            memories = state.memories.map { if (it.id == id) updated else it },
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = audits
        )
    }

    suspend fun recordMemoryExtraction(
        access: HerAccessContext,
        memories: List<HerMemory>,
        events: List<HerEvent>,
        cursorAt: Long?,
        cursorMessageId: String? = null,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "memory.extract",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val existingMemoryTexts = state.memories
            .filter { it.scopeId == scopeId }
            .mapTo(HashSet()) { it.content.trim() }
        val existingEventTexts = state.events
            .filter { it.scopeId == scopeId }
            .mapTo(HashSet()) { it.summary.trim() }
        var nextMemories = state.memories
        var nextEvents = state.events
        var nextRevisions = state.memoryRevisions
        var nextAudits = state.memoryRevisionTrimAudits
        var memorySlots = (HER_MEMORY_MAX_RECORDS - state.memories.size).coerceAtLeast(0)
        var eventSlots = (HER_EVENT_MAX_RECORDS - state.events.size).coerceAtLeast(0)
        for (draft in memories) {
            if (memorySlots <= 0) break
            val content = draft.content.trim()
            if (content.isBlank() || content in existingMemoryTexts) continue
            val rawIds = (draft.sourceMessageIds + listOfNotNull(draft.sourceMessageId)).distinct()
            val source = state.resolveCommitSources(access, rawIds, scopeId)
            val memoryId = if (draft.id.isNotBlank() && state.memories.none { it.id == draft.id }) {
                draft.id
            } else newHerId("mem")
            val memory = draft.copy(
                id = memoryId,
                kind = normalizeMemoryKind(draft.kind),
                content = content.take(300),
                importance = draft.importance.coerceIn(1, 5),
                sourceMessageId = source.primaryMessageId,
                occurredAt = draft.occurredAt,
                scopeId = scopeId,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sourceMessageIds = source.messageIds,
                sources = source.sources,
                extractedAt = draft.extractedAt ?: now,
                provenanceStatus = if (source.messageIds.isNotEmpty()) {
                    HER_PROVENANCE_APPROXIMATE
                } else HER_PROVENANCE_UNKNOWN,
                confidence = draft.confidence.coerceIn(0f, 1f),
                userConfirmed = false,
                supersededBy = null,
                revokedAt = null,
                createdAt = now,
                updatedAt = now
            )
            existingMemoryTexts += content
            nextMemories = nextMemories + memory
            val (revisions, audits) = appendMemoryRevision(
                nextRevisions,
                nextAudits,
                memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, now, "extract"),
                now
            )
            nextRevisions = revisions
            nextAudits = audits
            memorySlots--
        }
        for (draft in events) {
            if (eventSlots <= 0) break
            val summary = draft.summary.trim()
            if (summary.isBlank() || summary in existingEventTexts) continue
            val rawIds = (draft.sourceMessageIds + listOfNotNull(draft.sourceMessageId)).distinct()
            val source = state.resolveCommitSources(access, rawIds, scopeId)
            val eventId = if (draft.id.isNotBlank() && state.events.none { it.id == draft.id }) {
                draft.id
            } else newHerId("evt")
            val event = draft.copy(
                id = eventId,
                occurredAt = draft.occurredAt,
                summary = summary.take(300),
                importance = draft.importance.coerceIn(1, 5),
                sourceMessageId = source.primaryMessageId,
                scopeId = scopeId,
                sourceChannelId = source.channelId,
                sourceConversationId = source.conversationId,
                sourceMessageIds = source.messageIds,
                sources = source.sources,
                extractedAt = draft.extractedAt ?: now,
                provenanceStatus = if (source.messageIds.isNotEmpty()) {
                    HER_PROVENANCE_APPROXIMATE
                } else HER_PROVENANCE_UNKNOWN,
                createdAt = now,
                updatedAt = now
            )
            existingEventTexts += summary
            nextEvents = nextEvents + event
            eventSlots--
        }
        val nextCursors = if (cursorAt != null) {
            val previous = state.memoryExtractionCursors.firstOrNull { it.scopeId == scopeId }
            if (previous.isBeforeExtractionPosition(cursorAt, cursorMessageId.orEmpty())) {
                state.memoryExtractionCursors.filterNot { it.scopeId == scopeId } +
                    HerMemoryExtractionCursor(
                        scopeId = scopeId,
                        lastExtractedMessageAt = cursorAt,
                        lastExtractedMessageId = cursorMessageId,
                        updatedAt = now
                    )
            } else state.memoryExtractionCursors
        } else state.memoryExtractionCursors
        state.copy(
            memories = nextMemories,
            events = nextEvents,
            memoryRevisions = nextRevisions,
            memoryRevisionTrimAudits = nextAudits,
            memoryExtractionCursors = nextCursors
        )
    }

    suspend fun upsertDiary(
        access: HerAccessContext,
        day: String,
        content: String,
        sourceMessageIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "diary.upsert",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "diary content is blank" }
        val resolved = state.resolveCommitSources(access, sourceMessageIds, scopeId)
        val existing = state.diaries.firstOrNull { it.date == day && it.scopeId == scopeId }
        val oldDetails = existing?.sources.orEmpty().ifEmpty {
            existing?.sourceMessageIds.orEmpty().map {
                HerSourceMessageRef(
                    messageId = it,
                    channelId = existing?.sourceChannelId.orEmpty(),
                    conversationId = existing?.sourceConversationId.orEmpty()
                )
            }
        }
        val mergedSources = (oldDetails + resolved.sources).distinctBy { it.messageId }
        val mergedIds = (existing?.sourceMessageIds.orEmpty() + resolved.messageIds).distinct()
        val channelIds = mergedSources.map { it.channelId }.filter { it.isNotBlank() }.distinct()
        val conversationIds = mergedSources.map { it.conversationId }.filter { it.isNotBlank() }.distinct()
        val channelId = when {
            channelIds.size == 1 -> channelIds.single()
            channelIds.isEmpty() -> existing?.sourceChannelId.orEmpty()
            else -> ""
        }
        val conversationId = when {
            conversationIds.size == 1 -> conversationIds.single()
            conversationIds.isEmpty() -> existing?.sourceConversationId.orEmpty()
            else -> ""
        }
        val diary = HerDiary(
            id = existing?.id ?: newHerId("diary"),
            date = day,
            content = text,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            scopeId = scopeId,
            sourceMessageIds = mergedIds,
            sources = mergedSources,
            sourceChannelId = channelId,
            sourceConversationId = conversationId,
            provenanceStatus = if (mergedIds.isNotEmpty()) {
                HER_PROVENANCE_APPROXIMATE
            } else HER_PROVENANCE_UNKNOWN
        )
        state.copy(
            diaries = (state.diaries.filterNot { it.date == day && it.scopeId == scopeId } + diary)
                .sortedByDescending { it.date }
        )
    }

    suspend fun recordSelfVersion(
        access: HerAccessContext,
        content: String,
        note: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        sourceDiaryId: String?,
        sourceMessageIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "self.apply",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "self content is blank" }
        val validMemories = sourceMemoryIds.filter { id ->
            state.memories.any {
                it.id == id && it.scopeId == scopeId &&
                    it.revokedAt == null && it.supersededBy.isNullOrBlank()
            }
        }.distinct()
        val validEvents = sourceEventIds.filter { id ->
            state.events.any { it.id == id && it.scopeId == scopeId }
        }.distinct()
        val validMessages = state.resolveCommitSources(access, sourceMessageIds, scopeId).messageIds
        val validDiaryId = sourceDiaryId?.takeIf { id ->
            state.diaries.any { it.id == id && it.scopeId == scopeId }
        }
        val hasEvidence = validMemories.isNotEmpty() || validEvents.isNotEmpty() ||
            validMessages.isNotEmpty() || validDiaryId != null
        val selfVersion = HerSelfVersion(
            content = text,
            note = note.trim(),
            createdAt = now,
            scopeId = scopeId,
            sourceMemoryIds = validMemories,
            sourceEventIds = validEvents,
            sourceDiaryId = validDiaryId,
            sourceMessageIds = validMessages,
            provenanceStatus = if (hasEvidence) HER_PROVENANCE_APPROXIMATE else HER_PROVENANCE_UNKNOWN
        )
        state.copy(selfVersions = state.selfVersions + selfVersion)
    }

    suspend fun recordReflection(
        access: HerAccessContext,
        periodStart: Long,
        periodEnd: Long,
        content: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = updateWithAccess(
        access = access,
        reason = "reflection.write",
        requiredScopeType = HER_SCOPE_TYPE_PRIVATE
    ) { state, _ ->
        val scopeId = access.scopeId ?: error("missing private scope")
        val text = content.trim()
        check(text.isNotBlank()) { "reflection content is blank" }
        val validMemories = state.memories.filter {
            it.id in sourceMemoryIds && it.scopeId == scopeId &&
                it.revokedAt == null && it.supersededBy.isNullOrBlank()
        }
        val validEvents = state.events.filter {
            it.id in sourceEventIds && it.scopeId == scopeId
        }
        if (validMemories.isEmpty() && validEvents.isEmpty()) return@updateWithAccess state
        val channelIds = (
            validMemories.flatMap { memory ->
                listOf(memory.sourceChannelId) + memory.sources.map { it.channelId }
            } + validEvents.flatMap { event ->
                listOf(event.sourceChannelId) + event.sources.map { it.channelId }
            }
            ).filter { it.isNotBlank() }.distinct()
        val reflection = HerReflection(
            periodStart = periodStart,
            periodEnd = periodEnd,
            content = text,
            sourceMemoryIds = validMemories.map { it.id },
            sourceEventIds = validEvents.map { it.id },
            createdAt = now,
            scopeId = scopeId,
            sourceChannelIds = channelIds,
            provenanceStatus = HER_PROVENANCE_APPROXIMATE
        )
        state.copy(reflections = (state.reflections + reflection).takeLast(30))
    }

    suspend fun updateQuarantine(
        access: HerAccessContext,
        reason: String,
        expectedRevision: Long? = null,
        requiredCapability: String,
        transform: (HerState) -> HerState
    ): HerStateCommitResult = updateInternal(
        access = access,
        reason = reason,
        expectedRevision = expectedRevision,
        requiredAdminCapabilities = setOf(requiredCapability),
        transform = transform
    )

    suspend fun updateWithAccess(
        access: HerAccessContext,
        expectedRevision: Long? = null,
        reason: String,
        requiredScopeType: String? = null,
        transform: (HerState, HerAccessContext) -> HerState
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        when (val validation = validateAccessInState(current, access)) {
            HerAccessValidation.Valid -> Unit
            is HerAccessValidation.Invalid -> {
                return@withLock if (validation.reason.startsWith("stale:")) {
                    HerStateCommitResult.AccessStale(validation.reason, validation.currentStatus)
                } else {
                    HerStateCommitResult.PermissionDenied(validation.reason)
                }
            }
        }
        val channel = current.identity.channels.firstOrNull { it.id == access.channelId }
            ?: return@withLock HerStateCommitResult.AccessStale("channel no longer exists")
        val authorized = when (val resolution = resolveScopeInState(
            current,
            access.characterInstanceId,
            channel.channelType,
            channel.externalAccountId
        )) {
            is HerScopeResolution.Granted -> resolution.access
            else -> return@withLock HerStateCommitResult.AccessStale("access no longer resolves")
        }
        val targetScopeId = authorized.scopeId
        if (targetScopeId == null ||
            authorized.grants.none {
                it.scopeId == targetScopeId && HER_SCOPE_CAPABILITY_WRITE in it.capabilities
            }
        ) {
            return@withLock HerStateCommitResult.PermissionDenied("target scope has no write grant")
        }
        if (requiredScopeType != null) {
            val targetType = current.identity.scopes.firstOrNull { it.id == targetScopeId }?.type
            if (targetType != requiredScopeType) {
                return@withLock HerStateCommitResult.PermissionDenied(
                    "target scope must be $requiredScopeType"
                )
            }
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        val transformed = try {
            transform(current, access)
        } catch (error: Throwable) {
            return@withLock HerStateCommitResult.TransformFailed(error)
        }
        val filled = fillNewRecordScopes(transformed, current, authorized)
        val normalized = filled.markUnavailableCognitionSources(targetScopeId)
        validateOrdinaryScopeWrite(
            current = current,
            transformed = normalized,
            authorizedScopeId = targetScopeId,
            channelType = channel.channelType
        )?.let { reason ->
            return@withLock HerStateCommitResult.PermissionDenied(reason)
        }
        val next = normalized.copy(stateRevision = current.stateRevision + 1)
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state save failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    suspend fun replace(
        access: HerAccessContext,
        reason: String,
        newState: HerState,
        expectedRevision: Long? = null,
        backupPrefix: String? = "import"
    ): HerStateCommitResult = mutex.withLock {
        val read = loadLocked()
        val current = state
        if (current == null) {
            return@withLock HerStateCommitResult.Unavailable(read)
        }
        managementAccessFailure(current, access)?.let { return@withLock it }
        if (newState.characterInstanceId != current.characterInstanceId) {
            return@withLock HerStateCommitResult.PermissionDenied("replace character instance mismatch")
        }
        if (expectedRevision != null && expectedRevision != current.stateRevision) {
            return@withLock HerStateCommitResult.Conflict(current.stateRevision)
        }
        if (backupPrefix != null) {
            val backedUp = withContext(NonCancellable) { storage.backup(backupPrefix) }
            if (backedUp.isFailure) {
                return@withLock HerStateCommitResult.BackupFailed(
                    backedUp.exceptionOrNull() ?: IllegalStateException("backup failed")
                )
            }
        }
        val nextEpoch = maxOf(
            newState.identity.globalEpoch,
            current.identity.globalEpoch + 1L
        )
        val next = newState.copy(
            stateRevision = current.stateRevision + 1,
            identity = newState.identity.copy(globalEpoch = nextEpoch)
        )
        val saved = withContext(NonCancellable) { storage.save(next) }
        if (saved.isFailure) {
            return@withLock HerStateCommitResult.PersistFailed(
                saved.exceptionOrNull() ?: IllegalStateException("state replace failed")
            )
        }
        state = next
        loadResult = HerStateReadResult.Success(next)
        HerStateCommitResult.Committed(next, next.stateRevision)
    }

    fun currentRevision(): Long? = state?.stateRevision

    private suspend fun loadLocked(): HerStateReadResult {
        if (loaded) return loadResult ?: HerStateReadResult.NotFound
        val result = storage.load()
        loadResult = result
        state = when (result) {
            is HerStateReadResult.Success -> result.state
            HerStateReadResult.NotFound -> PrologueHerStateFactory.newLocalState()
            is HerStateReadResult.DecryptionFailed,
            is HerStateReadResult.JsonParseFailed,
            is HerStateReadResult.Corrupted,
            is HerStateReadResult.UnsupportedVersion,
            is HerStateReadResult.MigrationFailed -> null
        }
        loaded = true
        return result
    }
}

private fun managementAccessFailure(
    current: HerState,
    access: HerAccessContext,
    requiredAdminCapabilities: Set<String> = emptySet()
): HerStateCommitResult? {
    return when (val validation = validateAccessInState(current, access)) {
        HerAccessValidation.Valid -> {
            if (!access.canManageOwner()) {
                HerStateCommitResult.PermissionDenied("owner/admin management capability required")
            } else if (requiredAdminCapabilities.any { it !in access.adminCapabilities }) {
                HerStateCommitResult.PermissionDenied("required owner/admin capability missing")
            } else null
        }
        is HerAccessValidation.Invalid -> {
            if (validation.reason.startsWith("stale:")) {
                HerStateCommitResult.AccessStale(validation.reason, validation.currentStatus)
            } else {
                HerStateCommitResult.PermissionDenied(validation.reason)
            }
        }
    }
}

private fun fillNewRecordScopes(
    transformed: HerState,
    current: HerState,
    access: HerAccessContext
): HerState {
    val scopeId = access.scopeId ?: return transformed
    val oldMessageIds = current.messages.mapTo(HashSet()) { it.id }
    val oldMemoryIds = current.memories.mapTo(HashSet()) { it.id }
    val oldEventIds = current.events.mapTo(HashSet()) { it.id }
    val oldDiaryIds = current.diaries.mapTo(HashSet()) { it.id }
    val oldReflectionIds = current.reflections.mapTo(HashSet()) { it.id }
    val oldSelfIds = current.selfVersions.mapTo(HashSet()) { it.id }
    val oldSampleIds = current.dialogueSamples.mapTo(HashSet()) { it.id }
    val oldEvalIds = current.evaluationSamples.mapTo(HashSet()) { it.id }

    return transformed.copy(
        messages = transformed.messages.map {
            if (it.id !in oldMessageIds && it.scopeId.isBlank()) {
                it.copy(
                    scopeId = scopeId,
                    channelId = it.channelId.ifBlank { access.channelId },
                    conversationId = it.conversationId.ifBlank {
                        access.conversationId ?: access.channelId
                    }
                )
            } else it
        },
        memories = transformed.memories.map {
            if (it.id !in oldMemoryIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        events = transformed.events.map {
            if (it.id !in oldEventIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        diaries = transformed.diaries.map {
            if (it.id !in oldDiaryIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        reflections = transformed.reflections.map {
            if (it.id !in oldReflectionIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        selfVersions = transformed.selfVersions.map {
            if (it.id !in oldSelfIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        dialogueSamples = transformed.dialogueSamples.map {
            if (it.id !in oldSampleIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        },
        evaluationSamples = transformed.evaluationSamples.map {
            if (it.id !in oldEvalIds && it.scopeId.isBlank()) it.copy(scopeId = scopeId) else it
        }
    )
}

private fun validateOrdinaryScopeWrite(
    current: HerState,
    transformed: HerState,
    authorizedScopeId: String,
    channelType: String
): String? {
    if (transformed.identity != current.identity) return "identity/binding/epoch fields are management-only"
    if (transformed.characterInstanceId != current.characterInstanceId) return "character instance is management-only"
    if (transformed.schemaVersion != current.schemaVersion) return "schema version is management-only"
    if (transformed.legacyMigrationVersion != current.legacyMigrationVersion) return "legacy migration version is management-only"
    if (transformed.lastMigrationId != current.lastMigrationId) return "last migration id is management-only"
    if (transformed.migrationAudits != current.migrationAudits) return "migration audits are management-only"
    if (transformed.quarantine != current.quarantine) return "quarantine is management-only"
    if (transformed.dialogueSamples != current.dialogueSamples) {
        return "dialogue samples require the owner character sample management API"
    }
    if (transformed.stateRevision != current.stateRevision) return "stateRevision is management-only"
    if (transformed.persona != current.persona) return "persona is management-only"
    if (transformed.settings != current.settings) return "settings are management-only"
    if (transformed.examples != current.examples) return "legacy examples are management-only"
    if (transformed.dynamicState != current.dynamicState && channelType == HER_CHANNEL_QQ_GROUP) {
        return "group scope cannot modify global dynamic/private relationship state"
    }
    val errors = listOf(
        validateScopedList("messages", current.messages, transformed.messages, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memories", current.memories, transformed.memories, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("events", current.events, transformed.events, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("diaries", current.diaries, transformed.diaries, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("reflections", current.reflections, transformed.reflections, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("selfVersions", current.selfVersions, transformed.selfVersions, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memoryRevisions", current.memoryRevisions, transformed.memoryRevisions, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("memoryExtractionCursors", current.memoryExtractionCursors, transformed.memoryExtractionCursors, { it.scopeId }, { it.scopeId }, authorizedScopeId),
        validateScopedList("dialogueSamples", current.dialogueSamples, transformed.dialogueSamples, { it.id }, { it.scopeId }, authorizedScopeId),
        validateScopedList("evaluationSamples", current.evaluationSamples, transformed.evaluationSamples, { it.id }, { it.scopeId }, authorizedScopeId)
    )
    return errors.firstOrNull { it != null }
}

private fun <T> validateScopedList(
    name: String,
    before: List<T>,
    after: List<T>,
    idOf: (T) -> String,
    scopeOf: (T) -> String,
    authorizedScopeId: String
): String? {
    val beforeById = before.associateBy(idOf)
    if (beforeById.size != before.size) return "$name contains duplicate ids"
    val afterById = after.associateBy(idOf)
    if (afterById.size != after.size) return "$name contains duplicate ids"
    for ((id, old) in beforeById) {
        val new = afterById[id]
        if (new == null) {
            if (scopeOf(old) != authorizedScopeId) {
                return "$name cannot delete a record outside authorized scope"
            }
        } else if (new != old) {
            if (scopeOf(old) != authorizedScopeId || scopeOf(new) != authorizedScopeId) {
                return "$name cannot modify a record outside authorized scope"
            }
        }
    }
    for ((id, new) in afterById) {
        if (id !in beforeById && scopeOf(new) != authorizedScopeId) {
            return "$name cannot add a record outside authorized scope"
        }
    }
    return null
}

internal class PrologueHerStoreStateStorage(
    private val context: Context
) : HerStateStorage {
    override suspend fun load(): HerStateReadResult =
        PrologueHerStore.loadState(context)

    override suspend fun save(state: HerState): Result<Unit> =
        PrologueHerStore.saveState(context, state)

    override suspend fun backup(prefix: String): Result<Unit> =
        PrologueHerStore.backupState(context, prefix).map { Unit }
}

internal object PrologueHerRuntime {
    @Volatile private var coordinator: PrologueHerStateCoordinator? = null
    @Volatile private var memoryManager: PrologueHerMemoryManager? = null

    fun coordinator(context: Context): PrologueHerStateCoordinator {
        coordinator?.let { return it }
        val appContext = context.applicationContext ?: context
        return synchronized(this) {
            coordinator ?: PrologueHerStateCoordinator(
                PrologueHerStoreStateStorage(appContext)
            ).also { coordinator = it }
        }
    }

    fun memoryManager(context: Context): PrologueHerMemoryManager {
        memoryManager?.let { return it }
        val sharedCoordinator = coordinator(context)
        return synchronized(this) {
            memoryManager ?: PrologueHerMemoryManager(sharedCoordinator).also { memoryManager = it }
        }
    }
}
