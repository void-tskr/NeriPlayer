package moe.ouom.neriplayer.testing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.dsh.unzip.ui.her.HER_CHANNEL_LOCAL
import com.dsh.unzip.ui.her.HER_LOCAL_EXTERNAL_ID
import com.dsh.unzip.ui.her.HerScopeResolution
import com.dsh.unzip.ui.her.HerStateReadResult
import com.dsh.unzip.ui.her.PrologueHerMotivationRuntime
import com.dsh.unzip.ui.her.PrologueHerScopeResolver
import com.dsh.unzip.ui.her.PrologueHerService
import com.dsh.unzip.ui.her.PrologueHerStateCoordinator
import com.dsh.unzip.ui.her.PrologueHerRuntime
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Debug-only, shell-triggered deterministic proactive outreach check.
 * It uses the same AI decision -> Action -> Outbox -> Service QQ pipeline as production;
 * it does not bypass or replace the QQ sender. Excluded from release builds.
 */
class DebugProactiveQqReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val result = JSONObject()
            try {
                val coordinator = PrologueHerRuntime.coordinator(context)
                coordinator.load()
                val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                    ?: error("state unavailable")
                val resolver = PrologueHerScopeResolver(coordinator)
                val access = (resolver.resolve(
                    state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
                ) as? HerScopeResolution.Granted)?.access ?: error("local access unavailable")
                val operation = intent.getStringExtra("operation") ?: "trigger"
                result.put("operation", operation)
                result.put("stateRevision", state.stateRevision)
                if (operation == "status") {
                    val action = state.behavior.intents.values
                        .filter { it.actionType == com.dsh.unzip.ui.her.HER_ACTION_TYPE_OUTREACH_PRIVATE }
                        .maxByOrNull { it.createdAt }
                    val outbox = state.qqOutbox.maxByOrNull { it.createdAt }
                    result.put("actionId", action?.id.orEmpty())
                    result.put("actionStatus", action?.status.orEmpty())
                    result.put("deliveryState", action?.deliveryState.orEmpty())
                    result.put("outboxId", outbox?.id.orEmpty())
                    result.put("outboxStatus", outbox?.status.orEmpty())
                    result.put("externalMessageId", outbox?.externalMessageId.orEmpty())
                    result.put("outboxError", outbox?.error.orEmpty())
                    result.put("targetId", outbox?.targetId.orEmpty())
                } else {
                    val content = intent.getStringExtra("content")?.trim().orEmpty()
                        .ifBlank { "AI 主动消息真机测试" }
                    val reason = intent.getStringExtra("reason")?.trim().orEmpty()
                        .ifBlank { "想和你分享此刻" }
                    val delayMinutes = intent.getIntExtra("delayMinutes", 0)
                    val decision = JSONObject().apply {
                        put("send", true)
                        put("reason", reason)
                        put("delayMinutes", delayMinutes)
                        put("content", content)
                    }.toString()
                    PrologueHerMotivationRuntime.runModelAndLocal(
                        coordinator = coordinator,
                        access = access,
                        aiConfigured = true,
                        generate = { _, _ -> error("debug trigger supplies deterministic content") },
                        decideOutreach = { decision },
                        clock = { System.currentTimeMillis() },
                        localHostContext = context
                    )
                    val after = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                        ?: error("state unavailable after trigger")
                    val action = after.behavior.intents.values
                        .filter { it.actionType == com.dsh.unzip.ui.her.HER_ACTION_TYPE_OUTREACH_PRIVATE }
                        .maxByOrNull { it.createdAt }
                    val outbox = after.qqOutbox.maxByOrNull { it.createdAt }
                    result.put("actionId", action?.id.orEmpty())
                    result.put("actionStatus", action?.status.orEmpty())
                    result.put("deliveryState", action?.deliveryState.orEmpty())
                    result.put("outboxId", outbox?.id.orEmpty())
                    result.put("outboxStatus", outbox?.status.orEmpty())
                    result.put("externalMessageId", outbox?.externalMessageId.orEmpty())
                    result.put("outboxError", outbox?.error.orEmpty())
                    result.put("targetId", outbox?.targetId.orEmpty())
                    result.put("content", content)
                    // Ensure the existing foreground service/QQ client is running; it performs
                    // the normal periodic reliability scan and deliverQqOutbox send.
                    runCatching { ContextCompat.startForegroundService(context, Intent(context, PrologueHerService::class.java)) }
                }
            } catch (t: Throwable) {
                result.put("error", t.message ?: t.javaClass.simpleName)
            }
            val text = result.toString()
            runCatching {
                File(context.filesDir, "her_debug_outreach_result.json").writeText(text)
            }
            runCatching {
                context.getExternalFilesDir(null)?.let { dir ->
                    File(dir, "her_debug_outreach_result.json").writeText(text)
                }
            }
            pending.finish()
        }
    }
}
