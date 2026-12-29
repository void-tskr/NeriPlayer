package moe.ouom.neriplayer.receipt.trust

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOperation
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceOutcome
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceReasonCode
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceTargetKind
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceV2Codec
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerEvidenceVerification
import moe.ouom.neriplayer.receipt.core.internal.evidence.HerReceiptEvidenceV2
import moe.ouom.neriplayer.receipt.core.internal.host.HerExecutionCapability
import moe.ouom.neriplayer.receipt.core.internal.host.HerFileHostJournal
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostJournal
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostJournalReplay
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostLifecycleRecord
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostAttachResult
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostBeginResult
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostDispatchBinding
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostIssueResult
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostLease
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostRedeemResult
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostTicket
import moe.ouom.neriplayer.receipt.core.internal.host.HerHostTicketRegistry
import moe.ouom.neriplayer.receipt.core.internal.host.HerInMemoryHostJournal
import moe.ouom.neriplayer.receipt.core.internal.host.HerTransportObservationV2
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/**
 * Trust-module implementation. The HMAC key, signing function, HTTP/notification
 * transport calls and Evidence construction are private to this module. App code
 * only requests dispatch with a Coordinator ticket; the port is fixed at creation
 * by the app's production bridge, never supplied by a caller per operation.
 */
class TrustedReceiptRuntime internal constructor(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).build(),
    private val port: HerTicketRedeemPort,
    private val notificationSink: ((HerDispatchBinding) -> Boolean)? = null
) {
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val keyEpoch: Long = 1L
    private val hostJournal = createHostJournal()
    private val hostRegistry = HerHostTicketRegistry(hostJournal)
    private var hostJournalRecovered = false
    private var hostReplayChecked = false
    private var hostReplayFailed = false
    private var hostReplayBlockAll = false
    private var hostReplayRequirements: List<HostReplayRequirement> = emptyList()
    private data class HostStart(val ticket: HerHostTicket, val capability: HerExecutionCapability)
    private data class QqResult(
        val outcome: HerReceiptOutcome,
        val externalId: String? = null,
        val detail: String? = null,
        val retryAfterMs: Long? = null,
        val resultCode: Int? = null
    )

    fun verify(evidence: HerReceiptEvidence?, now: Long): Boolean {
        if (evidence == null) return false
        val adapterId = evidence.receiptAdapterId ?: return false
        if (adapterId !in activeAdapters) return false
        if (evidence.trustedSource !in allowedSources.getValue(adapterId)) return false
        if (evidence.evidenceRef.isBlank() || evidence.relatedActionIntentId.isNullOrBlank()) return false
        if (evidence.relatedTargetId.isNullOrBlank()) return false
        if (adapterId == QQ_ADAPTER) {
            val external = evidence.externalMessageId
            if (external.isNullOrBlank() || evidence.evidenceRef != external) return false
        } else if (adapterId == LOCAL_ADAPTER) {
            if (evidence.externalMessageId != null) return false
            if (!evidence.evidenceRef.startsWith("local-host-submitted:")) return false
        }
        if (!validTime(evidence.observedAt, now)) return false
        val token = evidence.receiptHandle ?: return false
        // Production accepts only the Evidence v2 signed schema; legacy HMAC strings fail decode.
        val v2 = HerEvidenceV2Codec.decodeSigned(token) ?: return false
        if (HerEvidenceV2Codec.verify(v2, key, keyEpoch, now) !is HerEvidenceVerification.Valid) return false
        if (v2.adapterId != adapterId || v2.trustedSource != evidence.trustedSource) return false
        if (v2.dispatchAttemptId != evidence.sessionRef) return false
        if (v2.actionIntentId != evidence.relatedActionIntentId) return false
        if (v2.outboxId != evidence.relatedOutboxId) return false
        if (v2.localMessageId != evidence.relatedLocalMessageId) return false
        if (v2.targetId != evidence.relatedTargetId) return false
        if (v2.observedAt != evidence.observedAt) return false
        if (v2.evidenceRef != evidence.evidenceRef) return false
        if (v2.externalPlatformMessageId != evidence.externalMessageId) return false
        return true
    }

    suspend fun hostRecoveryRequirements(): List<String> {
        if (!ensureHostJournalReplay()) return listOf("BLOCK_ALL")
        if (hostReplayBlockAll) return listOf("BLOCK_ALL")
        return hostReplayRequirements.map { requirement ->
            listOf(
                requirement.attemptId, requirement.actionIntentId, requirement.outboxId,
                requirement.targetId, requirement.scopeId,
                requirement.dispatchRevision.toString(), requirement.fingerprint
            ).joinToString("|")
        }
    }

    suspend fun recordEpochFence(epoch: Long): Boolean {
        val record = moe.ouom.neriplayer.receipt.core.internal.host.HerHostLifecycleRecord(
            event = "EPOCH_FENCE",
            ticketIdHash = "epoch-fence",
            dispatchAttemptId = "",
            bindingFingerprint = epoch.toString(),
            reason = "restore_epoch_fence",
            recordedAt = System.currentTimeMillis()
        )
        return hostJournal.appendLifecycle(record).isSuccess
    }

    suspend fun dispatchQq(ticket: Any): Boolean {
        val binding = port.redeemDispatch(ticket) ?: return false
        val attempt = attemptIdFor(ticketAttemptId(ticket), QQ_ADAPTER, binding)
        val hostStart = startHost(attempt, QQ_ADAPTER, binding)
            ?: return port.completeDispatch(
                ticket, HerReceiptOutcome.UNKNOWN, null, null, "host_ticket_failed"
            )
        // Hard total transport budget: 20s token + 30s HTTP + 20s refresh + 30s retry = 100s.
        val result = try {
            // Real transport timers must use real time (not a TestCoroutineScheduler's
            // virtual clock), so the network loop runs on Dispatchers.IO.
            withContext(Dispatchers.IO) {
                withTimeout(100_000L) { sendQq(binding) }
            }
        } catch (_: TimeoutCancellationException) {
            QqResult(HerReceiptOutcome.UNKNOWN, detail = "transport_timeout_100s")
        } catch (e: CancellationException) {
            // Once START_MARKER/Ticket is redeemed, cancellation never means not-sent.
            // Persist conservative UNKNOWN through the fixed port before propagating.
            withContext(NonCancellable) {
                val observedAt = System.currentTimeMillis()
                val lease = hostObservationLease(
                    hostStart, HerEvidenceOutcome.UNKNOWN, observedAt, null, null, false
                )
                val completed = port.completeDispatch(
                    ticket, HerReceiptOutcome.UNKNOWN, null, null, "transport_cancelled"
                )
                if (lease != null) {
                    hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
                }
            }
            throw e
        }
        val observedAt = System.currentTimeMillis()
        val hostOutcome = when (result.outcome) {
            HerReceiptOutcome.SENT -> HerEvidenceOutcome.SENT
            HerReceiptOutcome.ACCEPTED -> HerEvidenceOutcome.ACCEPTED
            HerReceiptOutcome.RETRYABLE -> HerEvidenceOutcome.RETRYABLE
            HerReceiptOutcome.UNKNOWN -> HerEvidenceOutcome.UNKNOWN
            HerReceiptOutcome.FAILED -> HerEvidenceOutcome.FAILED
            HerReceiptOutcome.REJECTED -> HerEvidenceOutcome.REJECTED
        }
        val lease = hostObservationLease(
            hostStart, hostOutcome, observedAt,
            result.externalId, result.resultCode, result.outcome == HerReceiptOutcome.SENT
        )
            ?: return port.completeDispatch(
                ticket, HerReceiptOutcome.UNKNOWN, null, null, "host_observation_failed"
            )
        if (result.outcome == HerReceiptOutcome.SENT) {
            val id = result.externalId?.takeIf { it.isNotBlank() } ?: return false
            val evidence = issue(
                adapterId = QQ_ADAPTER,
                trustedSource = "qq_platform_receipt",
                externalMessageId = id,
                evidenceRef = id,
                observedAt = observedAt,
                binding = binding,
                now = System.currentTimeMillis(),
                dispatchAttemptId = attempt,
                resultCode = result.resultCode,
                hostTicketId = hostStart.ticket.ticketId,
                hostLease = lease
            )
            if (evidence == null) {
                val completed = port.completeDispatch(
                    ticket, HerReceiptOutcome.UNKNOWN, null, null, "evidence_issue_failed"
                )
                hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
                return completed
            }
            val completed = port.completeDispatch(
                ticket, result.outcome, evidence, id, result.detail, result.retryAfterMs
            )
            hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
            return completed
        }
        val completed = port.completeDispatch(
            ticket, result.outcome, null, result.externalId, result.detail, result.retryAfterMs
        )
        hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
        return completed
    }

    private data class HostReplayRequirement(
        val attemptId: String,
        val fingerprint: String,
        val actionIntentId: String,
        val outboxId: String,
        val targetId: String,
        val scopeId: String,
        val dispatchRevision: Long
    )

    private data class HostReplayAnalysis(
        val blockAll: Boolean = false,
        val unresolved: List<HostReplayRequirement> = emptyList(),
        val corrupt: Boolean = false
    )

    private fun analyzeHostReplay(replay: HerHostJournalReplay): HostReplayAnalysis {
        val fenceRecords = replay.lifecycles.filter { it.event == "EPOCH_FENCE" }
        val hasSequence = fenceRecords.any { it.sequence > 0L } ||
            replay.lifecycles.any { it.sequence > 0L } ||
            replay.observations.any { it.sequence > 0L } ||
            replay.recoveries.any { it.sequence > 0L }
        val lastFenceSequence = fenceRecords.maxOfOrNull { it.sequence } ?: Long.MIN_VALUE
        val lastFenceAt = fenceRecords.maxOfOrNull { it.recordedAt } ?: Long.MIN_VALUE
        fun beforeFence(sequence: Long, recordedAt: Long): Boolean =
            if (hasSequence) sequence <= lastFenceSequence else recordedAt <= lastFenceAt
        data class Attempt(
            val state: String,
            val fingerprint: String,
            val actionIntentId: String,
            val outboxId: String,
            val targetId: String,
            val scopeId: String,
            val dispatchRevision: Long,
            val attemptId: String
        )
        val states = LinkedHashMap<String, Attempt>()
        fun key(ticketHash: String, attempt: String) = "$ticketHash\u0000$attempt"
        fun attempt(event: HerHostLifecycleRecord, state: String) = Attempt(
            state, event.bindingFingerprint, event.actionIntentId, event.outboxId,
            event.targetId, event.scopeId, event.dispatchRevision, event.dispatchAttemptId
        )
        for (event in replay.lifecycles) {
            if (event.event == "EPOCH_FENCE") continue
            if (beforeFence(event.sequence, event.recordedAt)) continue
            val k = key(event.ticketIdHash, event.dispatchAttemptId)
            val current = states[k]
            when (event.event) {
                "ISSUED" -> {
                    if (current != null) return HostReplayAnalysis(corrupt = true)
                    states[k] = attempt(event, "ISSUED")
                }
                "REDEEMED" -> {
                    if (current?.state != "ISSUED") return HostReplayAnalysis(corrupt = true)
                    states[k] = attempt(event, "REDEEMED")
                }
                "OBSERVATION_READY" -> {
                    if (current?.state != "REDEEMED") return HostReplayAnalysis(corrupt = true)
                    states[k] = attempt(event, "OBSERVATION_READY")
                }
                "SETTLED" -> {
                    if (current?.state != "REDEEMED" && current?.state != "OBSERVATION_READY") {
                        return HostReplayAnalysis(corrupt = true)
                    }
                    states[k] = attempt(event, "SETTLED")
                }
                else -> return HostReplayAnalysis(corrupt = true)
            }
        }
        val unresolved = mutableListOf<HostReplayRequirement>()
        var blockAll = false
        fun add(state: Attempt) {
            if (state.fingerprint.isBlank() && state.actionIntentId.isBlank()) {
                blockAll = true
            } else {
                unresolved += HostReplayRequirement(
                    state.attemptId, state.fingerprint, state.actionIntentId, state.outboxId,
                    state.targetId, state.scopeId, state.dispatchRevision
                )
            }
        }
        for ((_, state) in states) {
            // ISSUED without REDEEMED never crossed the transport boundary and may be expired.
            if (state.state != "REDEEMED") continue
            add(state)
        }
        for (observation in replay.observations) {
            if (beforeFence(observation.sequence, observation.recordedAt)) continue
            val k = key(observation.ticketIdHash, observation.dispatchAttemptId)
            val state = states[k]
            if (state?.state == "SETTLED") continue
            if (state == null || state.state == "ISSUED") {
                blockAll = true
            } else if (state.state != "SETTLED") {
                add(state)
            }
        }
        for (recovery in replay.recoveries) {
            if (beforeFence(recovery.sequence, recovery.recordedAt)) continue
            val k = key(recovery.ticketIdHash, recovery.dispatchAttemptId)
            val state = states[k]
            if (state?.state == "SETTLED") continue
            if (state == null || state.state == "ISSUED") {
                blockAll = true
            } else if (state.state != "SETTLED") {
                add(state)
            }
        }
        return HostReplayAnalysis(blockAll, unresolved)
    }

    private suspend fun ensureHostJournalReplay(): Boolean {
        if (hostReplayChecked) return !hostReplayFailed
        hostReplayChecked = true
        val journal = hostJournal as? HerFileHostJournal
        if (journal != null && journal.recoverTail().isFailure) {
            hostReplayFailed = true
            return false
        }
        val replay = hostJournal.readReplay().getOrElse {
            hostReplayFailed = true
            return false
        }
        val analysis = analyzeHostReplay(replay)
        if (analysis.corrupt) {
            hostReplayFailed = true
            return false
        }
        hostReplayBlockAll = analysis.blockAll
        hostReplayRequirements = analysis.unresolved
        return true
    }

    private suspend fun startHost(
        attempt: String,
        adapterId: String,
        binding: HerDispatchBinding
    ): HostStart? {
        if (!ensureHostJournalReplay()) return null
        val qq = adapterId == QQ_ADAPTER
        val operation = if (!qq) HerEvidenceOperation.LOCAL_NOTIFICATION
        else if (binding.targetKind == "group") HerEvidenceOperation.QQ_GROUP else HerEvidenceOperation.QQ_PRIVATE
        val targetKind = if (!qq) HerEvidenceTargetKind.LOCAL_NOTIFICATION_HOST
        else if (binding.targetKind == "group") HerEvidenceTargetKind.QQ_GROUP else HerEvidenceTargetKind.QQ_PRIVATE
        val scopeId = binding.scopeId.ifBlank { "legacy:scope:${binding.targetId}" }
        val bindingId = if (qq) "binding:$scopeId:${binding.targetId}" else null
        val hostBinding = HerHostDispatchBinding(
            dispatchAttemptId = attempt,
            operation = operation,
            actionIntentId = binding.actionIntentId.ifBlank { "legacy:action" },
            outboxId = if (qq) binding.outboxId?.takeIf { it.isNotBlank() } ?: "legacy:outbox:${binding.actionIntentId}" else null,
            localMessageId = binding.localMessageId,
            targetKind = targetKind,
            targetId = binding.targetId,
            bindingId = bindingId,
            scopeId = scopeId,
            authorizedRevision = binding.dispatchRevision,
            requestFingerprint = requestFingerprint(binding)
        )
        val fingerprint = hostBinding.requestFingerprint.joinToString("") { "%02x".format(it) }
        val blockedByIdentity = hostReplayRequirements.any { req ->
            if (req.actionIntentId.isNotBlank()) {
                req.actionIntentId == hostBinding.actionIntentId &&
                    req.outboxId == hostBinding.outboxId.orEmpty() &&
                    req.targetId == hostBinding.targetId &&
                    req.scopeId == hostBinding.scopeId &&
                    req.dispatchRevision == hostBinding.authorizedRevision
            } else {
                req.fingerprint == fingerprint
            }
        }
        if (hostReplayBlockAll || blockedByIdentity) {
            return null
        }
        val issued = hostRegistry.issue(hostBinding) as? HerHostIssueResult.Issued ?: return null
        val redeemed = hostRegistry.redeem(issued.ticket.ticketId) as? HerHostRedeemResult.Redeemed ?: return null
        return HostStart(issued.ticket, redeemed.capability)
    }

    private suspend fun hostObservationLease(
        start: HostStart,
        outcome: HerEvidenceOutcome,
        observedAt: Long,
        externalId: String?,
        resultCode: Int?,
        platformResponse: Boolean
    ): HerHostLease? {
        val cap = start.capability
        val observation = HerTransportObservationV2(
            observationId = java.util.UUID.randomUUID().toString(),
            operation = cap.operation,
            dispatchAttemptId = cap.dispatchAttemptId,
            requestFingerprint = cap.requestFingerprint,
            observedAt = observedAt,
            outcome = outcome,
            platformResponse = platformResponse,
            resultCode = resultCode,
            externalPlatformMessageId = externalId,
            resultDigest = sha256("${cap.dispatchAttemptId}|${outcome.name}|$observedAt|${externalId.orEmpty()}"),
            responseClass = when (outcome) {
                HerEvidenceOutcome.SENT, HerEvidenceOutcome.ACCEPTED -> 2
                HerEvidenceOutcome.RETRYABLE -> 4
                else -> 0
            },
            tokenRefreshCount = 0,
            requestAttemptCount = 1
        )
        val attached = hostRegistry.attachObservation(cap, observation)
        if (attached !is HerHostAttachResult.Attached && attached !is HerHostAttachResult.Idempotent) {
            return null
        }
        val begun = hostRegistry.beginCompleting(start.ticket.ticketId)
        return (begun as? HerHostBeginResult.LeaseCreated)?.lease
    }

    private fun ticketAttemptId(ticket: Any): String = runCatching {
        val method = ticket.javaClass.methods.firstOrNull {
            it.name.startsWith("getDispatchAttemptId") && it.parameterTypes.isEmpty()
        } ?: return@runCatching ""
        method.isAccessible = true
        method.invoke(ticket) as? String ?: ""
    }.getOrDefault("")

    private fun attemptIdFor(raw: String, adapterId: String, binding: HerDispatchBinding): String =
        raw.takeIf { it.matches(Regex("attempt:[A-Za-z0-9_-]{43}")) }
            ?: "attempt:" + b64(sha256("$adapterId\u0000${binding.scopeId}\u0000${binding.actionIntentId}\u0000${binding.targetId}"))

    private fun requestFingerprint(binding: HerDispatchBinding): ByteArray = sha256(
        "${binding.apiBaseUrl}|${binding.targetKind}|${binding.targetId}|${binding.messageSeq}|" +
            "${binding.replyToMsgId.orEmpty()}|${binding.content}"
    )

    suspend fun dispatchLocal(ticket: Any): Boolean {
        val binding = port.redeemDispatch(ticket) ?: return false
        currentCoroutineContext().ensureActive()
        val attempt = attemptIdFor(ticketAttemptId(ticket), LOCAL_ADAPTER, binding)
        val hostStart = startHost(attempt, LOCAL_ADAPTER, binding)
            ?: return port.completeDispatch(ticket, HerReceiptOutcome.UNKNOWN, null, null, "host_ticket_failed")
        val rejected: String?
        val submitted: Boolean
        try {
            submitted = if (notificationSink != null) {
                notificationSink.invoke(binding)
            } else {
                val context = binding.hostContext ?: return finishHostedLocal(
                    hostStart, ticket, HerReceiptOutcome.UNKNOWN, null, "local_host_context_missing"
                )
                val manager = context.getSystemService(android.app.NotificationManager::class.java)
                    ?: return finishHostedLocal(
                        hostStart, ticket, HerReceiptOutcome.UNKNOWN, null, "local_host_manager_missing"
                    )
                val channelId = "prologue_her_messages"
                manager.createNotificationChannel(
                    android.app.NotificationChannel(
                        channelId, "Prologue", android.app.NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
                val notification = android.app.Notification.Builder(context, channelId)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(binding.notificationTitle.ifBlank { "Prologue" })
                    .setContentText(binding.notificationText)
                    .build()
                manager.notify((binding.localMessageId ?: binding.actionIntentId).hashCode(), notification)
                true
            }
            rejected = null
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                finishHostedLocal(hostStart, ticket, HerReceiptOutcome.UNKNOWN, null, "local_host_cancelled")
            }
            throw e
        } catch (e: SecurityException) {
            return finishHostedLocal(
                hostStart, ticket, HerReceiptOutcome.REJECTED, null,
                e.message ?: "local_host_permission_denied"
            )
        } catch (e: Throwable) {
            return finishHostedLocal(
                hostStart, ticket, HerReceiptOutcome.UNKNOWN, null,
                e.message ?: "local_host_exception"
            )
        }
        if (!submitted) {
            return finishHostedLocal(
                hostStart, ticket, HerReceiptOutcome.REJECTED, null, "local_host_not_accepted"
            )
        }
        val observedAt = System.currentTimeMillis()
        val lease = hostObservationLease(
            hostStart, HerEvidenceOutcome.ACCEPTED, observedAt, null, null, false
        ) ?: return port.completeDispatch(
            ticket, HerReceiptOutcome.UNKNOWN, null, null, "host_observation_failed"
        )
        val evidence = issue(
            adapterId = LOCAL_ADAPTER,
            trustedSource = "local_notification_host",
            externalMessageId = null,
            evidenceRef = "local-host-submitted:$attempt",
            observedAt = observedAt,
            binding = binding,
            now = System.currentTimeMillis(),
            dispatchAttemptId = attempt,
            hostTicketId = hostStart.ticket.ticketId,
            hostLease = lease
        )
        if (evidence == null) {
            val completed = port.completeDispatch(
                ticket, HerReceiptOutcome.UNKNOWN, null, null, "evidence_issue_failed"
            )
            hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
            return completed
        }
        val completed = port.completeDispatch(ticket, HerReceiptOutcome.ACCEPTED, evidence, null, null)
        hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
        return completed
    }

    private suspend fun finishHostedLocal(
        start: HostStart,
        ticket: Any,
        outcome: HerReceiptOutcome,
        evidence: HerReceiptEvidence?,
        detail: String?
    ): Boolean {
        val observedAt = System.currentTimeMillis()
        val hostOutcome = when (outcome) {
            HerReceiptOutcome.SENT -> HerEvidenceOutcome.SENT
            HerReceiptOutcome.ACCEPTED -> HerEvidenceOutcome.ACCEPTED
            HerReceiptOutcome.RETRYABLE -> HerEvidenceOutcome.RETRYABLE
            HerReceiptOutcome.UNKNOWN -> HerEvidenceOutcome.UNKNOWN
            HerReceiptOutcome.FAILED -> HerEvidenceOutcome.FAILED
            HerReceiptOutcome.REJECTED -> HerEvidenceOutcome.REJECTED
        }
        val lease = hostObservationLease(start, hostOutcome, observedAt, null, null, false)
        val completed = port.completeDispatch(ticket, outcome, evidence, null, detail)
        if (lease != null) {
            hostRegistry.applyCoordinatorResult(lease, committed = completed, now = System.currentTimeMillis())
        }
        // Rejection/exception/missing-context paths never report transport acceptance.
        return false
    }

    private suspend fun sendQq(binding: HerDispatchBinding): QqResult {
        if (binding.appId.isBlank() || binding.targetId.isBlank() ||
            (binding.appSecret.isBlank() && binding.tokenSource == null)
        ) {
            return QqResult(HerReceiptOutcome.FAILED, detail = "missing QQ credentials or target")
        }
        if (binding.content.isBlank()) {
            return QqResult(HerReceiptOutcome.FAILED, detail = "invalid QQ message")
        }
        val token = withTimeoutOrNull(20_000L) { acquireToken(binding, force = false) }
            ?: return QqResult(HerReceiptOutcome.RETRYABLE, detail = "token unavailable or timeout")
        var first: Response = try {
            withTimeoutOrNull(30_000L) { execute(buildSendRequest(binding, token)) }
                ?: return QqResult(HerReceiptOutcome.UNKNOWN, detail = "http_timeout")
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return QqResult(HerReceiptOutcome.UNKNOWN, detail = e.message ?: "transport exception")
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            return QqResult(HerReceiptOutcome.UNKNOWN, detail = e.message ?: "transport exception")
        }
        var response = first
        if (response.code == 401) {
            response.close()
            val refreshed = withTimeoutOrNull(20_000L) { acquireToken(binding, force = true) }
                ?: return QqResult(HerReceiptOutcome.RETRYABLE, detail = "token refresh failed or timeout")
            response = try {
                withTimeoutOrNull(30_000L) { execute(buildSendRequest(binding, refreshed)) }
                    ?: return QqResult(HerReceiptOutcome.UNKNOWN, detail = "http_retry_timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                return QqResult(HerReceiptOutcome.UNKNOWN, detail = e.message ?: "retry transport exception")
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                return QqResult(HerReceiptOutcome.UNKNOWN, detail = e.message ?: "retry transport exception")
            }
        }
        response.use { res ->
            currentCoroutineContext().ensureActive()
            val code = res.code
            val text = runCatching { withContext(Dispatchers.IO) { res.body?.string().orEmpty() } }
                .getOrDefault("")
            if (code in 200..299) {
                val id = runCatching { JSONObject(text).optString("id") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: return QqResult(HerReceiptOutcome.UNKNOWN, detail = "response missing id")
                return QqResult(HerReceiptOutcome.SENT, externalId = id, resultCode = code)
            }
            if (code == 429 || code >= 500) {
                val retryAfter = res.header("Retry-After")?.trim()?.toLongOrNull()
                    ?.coerceAtLeast(0L)?.times(1000L)
                return QqResult(
                    HerReceiptOutcome.RETRYABLE,
                    detail = "http $code: ${text.take(160)}",
                    retryAfterMs = retryAfter
                )
            }
            if (code == 401) {
                return QqResult(HerReceiptOutcome.FAILED, detail = "unauthorized after token refresh")
            }
            return QqResult(HerReceiptOutcome.FAILED, detail = "http $code: ${text.take(160)}")
        }
    }

    private fun buildSendRequest(binding: HerDispatchBinding, token: String): Request {
        val path = if (binding.targetKind == "group") "/v2/groups/${binding.targetId}/messages"
        else "/v2/users/${binding.targetId}/messages"
        val body = JSONObject()
            .put("content", binding.content)
            .put("msg_type", 0)
            .put("msg_seq", binding.messageSeq)
            .apply { binding.replyToMsgId?.takeIf { it.isNotBlank() }?.let { put("msg_id", it) } }
            .toString()
        return Request.Builder()
            .url(binding.apiBaseUrl.trimEnd('/') + path)
            .header("Authorization", "QQBot $token")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
    }

    private suspend fun acquireToken(binding: HerDispatchBinding, force: Boolean): String? {
        currentCoroutineContext().ensureActive()
        binding.tokenSource?.let { source ->
            val value = try {
                source.token(force)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (!value.isNullOrBlank()) return value
        }
        return fetchToken(binding, force)
    }

    private suspend fun fetchToken(binding: HerDispatchBinding, force: Boolean): String? {
        val body = JSONObject()
            .put("appId", binding.appId)
            .put("clientSecret", binding.appSecret)
            .toString()
        val request = Request.Builder()
            .url(binding.apiBaseUrl.trimEnd('/') + "/app/getAppAccessToken")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            val response = execute(request)
            response.use { res ->
                if (!res.isSuccessful) return null
                val json = JSONObject(res.body?.string().orEmpty())
                if (json.optInt("code", 0) != 0) return null
                json.optString("access_token").takeIf { it.isNotBlank() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private suspend fun execute(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) continuation.resume(response)
                    else response.close()
                }
            })
        }

    private fun issue(
        adapterId: String,
        trustedSource: String,
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        binding: HerDispatchBinding,
        now: Long,
        dispatchAttemptId: String = "",
        resultCode: Int? = null,
        hostTicketId: String? = null,
        hostLease: HerHostLease? = null
    ): HerReceiptEvidence? {
        if (adapterId !in activeAdapters) return null
        if (!validTime(observedAt, now)) return null
        if (evidenceRef.isBlank()) return null
        val qq = adapterId == QQ_ADAPTER
        if (qq && (externalMessageId.isNullOrBlank() || evidenceRef != externalMessageId)) return null
        val attempt = attemptIdFor(dispatchAttemptId, adapterId, binding)
        val operation = if (!qq) HerEvidenceOperation.LOCAL_NOTIFICATION
        else if (binding.targetKind == "group") HerEvidenceOperation.QQ_GROUP else HerEvidenceOperation.QQ_PRIVATE
        val targetKind = if (!qq) HerEvidenceTargetKind.LOCAL_NOTIFICATION_HOST
        else if (binding.targetKind == "group") HerEvidenceTargetKind.QQ_GROUP else HerEvidenceTargetKind.QQ_PRIVATE
        val actionId = binding.actionIntentId.ifBlank { "legacy:action" }
        val outboxId = if (qq) binding.outboxId?.takeIf { it.isNotBlank() } ?: "legacy:outbox:$actionId" else null
        val scopeId = binding.scopeId.ifBlank { "legacy:scope:${binding.targetId}" }
        val bindingId = if (qq) "binding:$scopeId:${binding.targetId}" else null
        val startedAt = observedAt
        val issuedAt = maxOf(now, observedAt)
        val resultDigest = sha256("${externalMessageId.orEmpty()}|$adapterId|$trustedSource|$observedAt")
        val requestFingerprint = sha256(
            "${binding.apiBaseUrl}|${binding.targetKind}|${binding.targetId}|${binding.messageSeq}|" +
                "${binding.replyToMsgId.orEmpty()}|${binding.content}"
        )
        val unsigned = HerReceiptEvidenceV2(
            keyId = "",
            keyEpoch = keyEpoch,
            operation = operation,
            adapterId = adapterId,
            trustedSource = trustedSource,
            dispatchAttemptId = attempt,
            actionIntentId = actionId,
            outboxId = outboxId,
            localMessageId = binding.localMessageId,
            targetKind = targetKind,
            targetId = binding.targetId,
            bindingId = bindingId,
            scopeId = scopeId,
            authorizedRevision = binding.dispatchRevision,
            authorizedAt = startedAt,
            transportStartedAt = startedAt,
            observedAt = observedAt,
            outcome = if (qq) HerEvidenceOutcome.SENT else HerEvidenceOutcome.ACCEPTED,
            platformResponse = qq,
            resultCode = if (qq) (resultCode ?: 200) else null,
            externalPlatformMessageId = if (qq) externalMessageId else null,
            resultDigest = resultDigest,
            contentDigest = sha256(binding.content),
            requestFingerprint = requestFingerprint,
            ticketIdHash = hostTicketId?.let { sha256("her:ticket-v2\u0000$it") } ?: sha256("ticket:$attempt"),
            ticketLeaseIdHash = hostLease?.leaseId?.let { sha256("her:lease-v2\u0000$it") } ?: sha256("lease:$attempt"),
            settlementTxIdHash = hostLease?.settlementTxId?.let { sha256("her:tx-v2\u0000$it") } ?: sha256("tx:$attempt"),
            transportObservationDigest = sha256("observation:$attempt|$observedAt|${externalMessageId.orEmpty()}"),
            ticketDeadlineAt = startedAt + HerEvidenceV2Codec.TICKET_DEADLINE_MS,
            messageSeq = if (qq) binding.messageSeq.toLong() else null,
            replyToPlatformMessageId = if (qq) binding.replyToMsgId?.takeIf { it.isNotBlank() } else null,
            outcomeReasonCode = if (qq) HerEvidenceReasonCode.QQ_PLATFORM_ACCEPTED else HerEvidenceReasonCode.LOCAL_ACCEPTED_NOT_SEEN,
            evidenceRef = evidenceRef,
            sessionRef = attempt,
            issuedAt = 0L,
            expiresAt = 0L
        )
        val signed = try {
            HerEvidenceV2Codec.sign(unsigned, key, keyEpoch, issuedAt)
        } catch (_: Throwable) {
            return null
        }
        return HerReceiptEvidence(
            trustedSource = trustedSource,
            externalMessageId = signed.externalPlatformMessageId,
            evidenceRef = signed.evidenceRef,
            observedAt = signed.observedAt,
            relatedActionIntentId = binding.actionIntentId,
            relatedOutboxId = binding.outboxId,
            relatedLocalMessageId = binding.localMessageId,
            relatedTargetId = binding.targetId,
            sessionRef = signed.dispatchAttemptId,
            receiptAdapterId = adapterId,
            receiptHandle = HerEvidenceV2Codec.encodeSigned(signed)
        )
    }

    private fun sha256(value: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))

    private fun b64(value: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value)

    private fun validTime(observedAt: Long, now: Long): Boolean {
        if (observedAt <= 0L) return false
        // Design TTL: evidence is not accepted indefinitely (old implementation allowed 30 days).
        if (now - observedAt > 5L * 60_000L) return false
        // Small future skew allowance, not 5 minutes.
        if (observedAt - now > 30_000L) return false
        return true
    }

    private fun sign(evidence: HerReceiptEvidence): String {
        val canonical = listOf(
            evidence.trustedSource, evidence.externalMessageId.orEmpty(), evidence.evidenceRef,
            evidence.observedAt.toString(), evidence.relatedActionIntentId.orEmpty(),
            evidence.relatedOutboxId.orEmpty(), evidence.relatedLocalMessageId.orEmpty(),
            evidence.relatedTargetId.orEmpty(), evidence.sessionRef.orEmpty(),
            evidence.receiptAdapterId.orEmpty()
        ).joinToString("\u001f")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(canonical.toByteArray()))
    }

    companion object {
        internal const val QQ_ADAPTER = "qq_gateway_adapter"
        internal const val LOCAL_ADAPTER = "local_host_adapter"
        private val activeAdapters = mutableSetOf(QQ_ADAPTER, LOCAL_ADAPTER)
        private val allowedSources = mapOf(
            QQ_ADAPTER to setOf("qq_platform_receipt"),
            LOCAL_ADAPTER to setOf("local_notification_host")
        )
        internal fun revoke(adapterId: String) { activeAdapters.remove(adapterId) }
        internal fun restore(adapterId: String) { activeAdapters.add(adapterId) }
    }
}

/**
 * Fixed production bootstrap. There is no ServiceLoader/provider lookup and no
 * caller-supplied Factory: the app obtains one runtime through this exact class.
 * R8 keep rules preserve this class and the create(Context-free port) method.
 */
class TrustedReceiptRuntimeBootstrap private constructor() {
    companion object {
        @JvmStatic
        fun create(port: HerTicketRedeemPort): Any =
            TrustedReceiptRuntime(port = port)
    }
}


private fun createHostJournal(): HerHostJournal {
    val path = System.getProperty("moe.ouom.neriplayer.receipt.host.journal.path")?.trim().orEmpty()
    if (path.isEmpty()) return HerInMemoryHostJournal()
    return runCatching { HerFileHostJournal(java.io.File(path)) }.getOrElse { HerInMemoryHostJournal() }
}
