package com.dsh.unzip.ui.her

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

