package moe.ouom.neriplayer.receipt

import android.content.Context

/** Safe runtime facade; all sensitive implementations stay in trusted-core. */
interface HerReceiptRuntimeApi {
    /** Issues an opaque core-owned handle; returns null when role/scope/permissions are rejected. */
    fun acquireAccess(request: HerAccessRequest): HerAccessHandle?

    /** Validates a handle, including expiry, epoch and invalidation state in trusted-core. */
    fun isAccessValid(handle: HerAccessHandle): Boolean

    /** Invalidates every outstanding handle after a trusted restore/epoch rotation. */
    fun invalidateAllAccess()

    /** Executes one whitelisted business typed command under a core-validated access handle. */
    suspend fun execute(handle: HerAccessHandle, command: HerReceiptCommand): HerReceiptCommandResult

    /** Returns a read-only core-owned State snapshot; null on invalid handle/unavailable state. */
    suspend fun snapshot(handle: HerAccessHandle): com.dsh.unzip.ui.her.HerState?
}

/** Fixed-FQCN, process-singleton, fail-closed reflection access to trusted-core. */
object HerReceiptRuntimeAccess {
    private const val BOOTSTRAP_FQCN = "moe.ouom.neriplayer.receipt.core.TrustedReceiptCoreBootstrap"

    @Volatile
    private var cached: HerReceiptRuntimeApi? = null

    fun get(context: Context): HerReceiptRuntimeApi {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: resolve(context).also { cached = it }
        }
    }

    private fun resolve(context: Context): HerReceiptRuntimeApi {
        return try {
            val appContext = context.applicationContext ?: context
            val bootstrap = Class.forName(BOOTSTRAP_FQCN)
            val create = bootstrap.getMethod("create", Context::class.java)
            val created = create.invoke(null, appContext) as? HerReceiptRuntimeApi
            created ?: UnavailableRuntimeApi
        } catch (_: Throwable) {
            UnavailableRuntimeApi
        }
    }

    private object UnavailableRuntimeApi : HerReceiptRuntimeApi {
        override fun acquireAccess(request: HerAccessRequest): HerAccessHandle? = null
        override fun isAccessValid(handle: HerAccessHandle): Boolean = false
        override fun invalidateAllAccess() = Unit
        override suspend fun execute(handle: HerAccessHandle, command: HerReceiptCommand) =
            HerReceiptCommandResult(accepted = false, error = "runtime_unavailable")
        override suspend fun snapshot(handle: HerAccessHandle) = null
    }
}
