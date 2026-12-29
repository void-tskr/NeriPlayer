package moe.ouom.neriplayer.receipt.integration

import moe.ouom.neriplayer.receipt.HerAccessHandle
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerReceiptCommand
import moe.ouom.neriplayer.receipt.HerReceiptCommandResult
import moe.ouom.neriplayer.receipt.HerReceiptRuntimeApi
import com.dsh.unzip.ui.her.HerState

/** Test-only ServiceLoader fixture; production Bootstrap must not discover or use it. */
class FakeReceiptRuntimeProvider : HerReceiptRuntimeApi {
    override fun acquireAccess(request: HerAccessRequest): HerAccessHandle? = null
    override fun isAccessValid(handle: HerAccessHandle): Boolean = false
    override fun invalidateAllAccess() = Unit
    override suspend fun execute(handle: HerAccessHandle, command: HerReceiptCommand) =
        HerReceiptCommandResult(false, error = "fake_provider")
    override suspend fun snapshot(handle: HerAccessHandle): HerState? = null
}
