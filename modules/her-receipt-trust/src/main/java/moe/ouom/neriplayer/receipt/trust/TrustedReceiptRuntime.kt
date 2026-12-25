package moe.ouom.neriplayer.receipt.trust

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntime
import moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntimeFactory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Trust-module implementation. The HMAC key, signing function, HTTP/notification
 * transport calls and Evidence construction are private to this module. App code
 * can only request a dispatch with a Coordinator ticket; it cannot submit a
 * receipt/result object and have it signed.
 */
class TrustedReceiptRuntime internal constructor(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build(),
    private val notificationSink: (HerDispatchBinding) -> Boolean = { false }
) : HerTrustedReceiptRuntime {
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }

    override fun verify(evidence: HerReceiptEvidence?, now: Long): Boolean {
        if (evidence == null) return false
        val adapterId = evidence.receiptAdapterId ?: return false
        if (adapterId !in activeAdapters) return false
        if (evidence.trustedSource !in allowedSources.getValue(adapterId)) return false
        if (evidence.evidenceRef.isBlank() || evidence.relatedActionIntentId.isNullOrBlank()) return false
        if (evidence.relatedTargetId.isNullOrBlank()) return false
        if (!validTime(evidence.observedAt, now)) return false
        val handle = evidence.receiptHandle ?: return false
        val expected = sign(evidence)
        return MessageDigest.isEqual(handle.toByteArray(), expected.toByteArray())
    }

    override suspend fun dispatchQq(ticket: HerDispatchTicket, port: HerTicketRedeemPort): Boolean {
        val binding = port.redeemDispatch(ticket) ?: return false
        val result = sendQq(binding)
        val success = result.first in setOf("SENT", "FAILED")
        if (!success) {
            port.completeDispatch(ticket, HerReceiptOutcome.UNKNOWN, null, result.second, result.third)
            return false
        }
        val evidence = issue(
            adapterId = QQ_ADAPTER,
            trustedSource = "qq_platform_receipt",
            externalMessageId = result.second,
            evidenceRef = result.second ?: "qq-receipt-${ticket.value.take(12)}",
            observedAt = System.currentTimeMillis(),
            binding = binding,
            now = System.currentTimeMillis()
        )
        val outcome = if (result.first == "SENT") HerReceiptOutcome.SENT else HerReceiptOutcome.FAILED
        return port.completeDispatch(ticket, outcome, evidence, result.second, result.third)
    }

    override suspend fun dispatchLocal(ticket: HerDispatchTicket, port: HerTicketRedeemPort): Boolean {
        val binding = port.redeemDispatch(ticket) ?: return false
        val accepted = runCatching {
            val context = binding.hostContext
            if (context != null) {
                val manager = context.getSystemService(android.app.NotificationManager::class.java)
                    ?: return@runCatching false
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
            } else {
                notificationSink(binding)
            }
        }.getOrDefault(false)
        if (!accepted) {
            port.completeDispatch(ticket, HerReceiptOutcome.UNKNOWN, null, null, "local_host_not_accepted")
            return false
        }
        val evidence = issue(
            adapterId = LOCAL_ADAPTER,
            trustedSource = "local_notification_host",
            externalMessageId = null,
            evidenceRef = "local-host:${binding.localMessageId ?: binding.actionIntentId}",
            observedAt = System.currentTimeMillis(),
            binding = binding,
            now = System.currentTimeMillis()
        ) ?: return false
        return port.completeDispatch(ticket, HerReceiptOutcome.ACCEPTED, evidence, null, null)
    }

    private suspend fun sendQq(binding: HerDispatchBinding): Triple<String, String?, String?> =
        withContext(Dispatchers.IO) {
            if (binding.appId.isBlank() || binding.targetId.isBlank() ||
                (binding.accessToken.isNullOrBlank() && binding.appSecret.isBlank())
            ) {
                return@withContext Triple("FAILED", null, "missing QQ credentials or target")
            }
            val token = binding.accessToken?.takeIf { it.isNotBlank() } ?: fetchToken(binding)
                ?: return@withContext Triple("UNKNOWN", null, "token unavailable")
            val path = if (binding.targetKind == "group") "/v2/groups/${binding.targetId}/messages"
            else "/v2/users/${binding.targetId}/messages"
            val body = JSONObject()
                .put("content", binding.content)
                .put("msg_type", 0)
                .put("msg_seq", binding.messageSeq)
                .apply { binding.replyToMsgId?.takeIf { it.isNotBlank() }?.let { put("msg_id", it) } }
                .toString()
            val request = Request.Builder()
                .url(binding.apiBaseUrl.trimEnd('/') + path)
                .header("Authorization", "QQBot $token")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            val response = runCatching { http.newCall(request).execute() }.getOrNull()
                ?: return@withContext Triple("UNKNOWN", null, "transport exception")
            response.use {
                val text = it.body?.string().orEmpty()
                if (!it.isSuccessful) {
                    return@withContext Triple("FAILED", null, "http ${it.code}: ${text.take(200)}")
                }
                val id = runCatching { JSONObject(text).optString("id") }.getOrNull()?.takeIf { v -> v.isNotBlank() }
                return@withContext Triple("SENT", id, null)
            }
        }

    private fun fetchToken(binding: HerDispatchBinding): String? = runCatching {
        val body = JSONObject()
            .put("appId", binding.appId)
            .put("clientSecret", binding.appSecret)
            .toString()
        val request = Request.Builder()
            .url("https://bots.qq.com/app/getAppAccessToken")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            JSONObject(response.body?.string().orEmpty()).optString("access_token").takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun issue(
        adapterId: String,
        trustedSource: String,
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        binding: HerDispatchBinding,
        now: Long
    ): HerReceiptEvidence? {
        if (adapterId !in activeAdapters) return null
        if (!validTime(observedAt, now)) return null
        val unsigned = HerReceiptEvidence(
            trustedSource = trustedSource,
            externalMessageId = externalMessageId,
            evidenceRef = evidenceRef,
            observedAt = observedAt,
            relatedActionIntentId = binding.actionIntentId,
            relatedOutboxId = binding.outboxId,
            relatedLocalMessageId = binding.localMessageId,
            relatedTargetId = binding.targetId,
            sessionRef = "trusted:${binding.scopeId}:${binding.dispatchRevision}",
            receiptAdapterId = adapterId,
            receiptHandle = null
        )
        return unsigned.copy(receiptHandle = sign(unsigned))
    }

    private fun validTime(observedAt: Long, now: Long): Boolean =
        observedAt > 0L && observedAt <= now + 5L * 60_000L && now - observedAt <= 30L * 24L * 60L * 60_000L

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
            QQ_ADAPTER to setOf("qq_platform", "qq_platform_receipt"),
            LOCAL_ADAPTER to setOf("local_notification_host", "controlled_adapter")
        )
        internal fun revoke(adapterId: String) { activeAdapters.remove(adapterId) }
        internal fun restore(adapterId: String) { activeAdapters.add(adapterId) }
        fun createProduction(notificationSink: (HerDispatchBinding) -> Boolean): HerTrustedReceiptRuntime =
            TrustedReceiptRuntime(notificationSink = notificationSink)
    }
}

/** Creates a fresh runtime/key per call; a business-created runtime can never verify under the Service runtime key. */
class TrustedReceiptRuntimeFactoryProvider : HerTrustedReceiptRuntimeFactory {
    override fun create(notificationSink: (HerDispatchBinding) -> Boolean): HerTrustedReceiptRuntime =
        TrustedReceiptRuntime(notificationSink = notificationSink)
}
