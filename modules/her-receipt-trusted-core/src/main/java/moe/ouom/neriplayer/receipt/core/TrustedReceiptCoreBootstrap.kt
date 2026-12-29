package moe.ouom.neriplayer.receipt.core

import android.content.Context
import moe.ouom.neriplayer.receipt.HerAccessHandle
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import moe.ouom.neriplayer.receipt.HerReceiptRuntimeApi
import java.security.SecureRandom

/** Opaque handle value; only this core registry can create/validate a valid instance. */
internal class TrustedAccessHandle internal constructor(
    val role: HerAccessRole,
    val scopeId: String,
    val permissions: Set<String>,
    val epoch: Long,
    val issuedAt: Long,
    val expiresAt: Long
) : HerAccessHandle {
    private val token: Long = SecureRandom().nextLong()
    override fun toString(): String = "HerAccessHandle(opaque)"
}

internal class TrustedAccessRegistry(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = 5 * 60 * 1000L
) {
    private val handles = HashMap<HerAccessHandle, TrustedAccessHandle>()
    private var epoch: Long = 1L

    @Synchronized
    fun acquire(request: HerAccessRequest): HerAccessHandle? {
        if (request.scopeId.isBlank()) return null
        val allowed = when (request.role) {
            HerAccessRole.BUSINESS -> BUSINESS_PERMISSIONS
            HerAccessRole.OWNER -> OWNER_PERMISSIONS
            HerAccessRole.SYSTEM -> OWNER_PERMISSIONS
        }
        if (!allowed.containsAll(request.permissions)) return null
        val now = clock()
        val handle = TrustedAccessHandle(
            role = request.role,
            scopeId = request.scopeId,
            permissions = request.permissions.toSet(),
            epoch = epoch,
            issuedAt = now,
            expiresAt = now + ttlMs
        )
        handles[handle] = handle
        pruneLocked(now)
        return handle
    }

    @Synchronized
    fun isValid(handle: HerAccessHandle?): Boolean {
        if (handle == null) return false
        val record = handles[handle] ?: return false
        if (record.epoch != epoch) return false
        if (clock() > record.expiresAt) return false
        return true
    }

    @Synchronized
    fun authorize(handle: HerAccessHandle?, permission: String): Boolean {
        if (!isValid(handle)) return false
        val record = handles[handle] ?: return false
        return permission in record.permissions
    }

    @Synchronized
    fun invalidateAll() {
        handles.clear()
        epoch += 1L
    }

    @Synchronized
    fun currentEpoch(): Long = epoch

    private fun pruneLocked(now: Long) {
        val dead = handles.values.filter { it.epoch != epoch || now > it.expiresAt }.map { it as HerAccessHandle }
        dead.forEach { handles.remove(it) }
    }

    private companion object {
        val BUSINESS_PERMISSIONS = setOf("state.read", "state.write", "dispatch.request", "unknown.review")
        val OWNER_PERMISSIONS = BUSINESS_PERMISSIONS + setOf("access.owner", "restore.request", "audit.read")
    }
}

internal class TrustedReceiptCoreRuntimeApi internal constructor(
    private val access: TrustedAccessRegistry
) : HerReceiptRuntimeApi {
    override fun acquireAccess(request: HerAccessRequest): HerAccessHandle? = access.acquire(request)
    override fun isAccessValid(handle: HerAccessHandle): Boolean = access.isValid(handle)
    override fun invalidateAllAccess() = access.invalidateAll()
}

public final class TrustedReceiptCoreBootstrap private constructor() {
    public companion object {
        @JvmStatic
        public fun create(context: Context): HerReceiptRuntimeApi {
            val appContext = context.applicationContext ?: context
            return Holder.instance(appContext)
        }
    }

    private object Holder {
        @Volatile
        private var instance: HerReceiptRuntimeApi? = null

        fun instance(context: Context): HerReceiptRuntimeApi {
            val current = instance
            if (current != null) return current
            return synchronized(this) {
                val existing = instance
                if (existing != null) {
                    existing
                } else {
                    val created = TrustedReceiptCoreRuntimeApi(TrustedAccessRegistry())
                    instance = created
                    created
                }
            }
        }
    }
}
