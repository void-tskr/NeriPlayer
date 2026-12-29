package com.dsh.unzip.ui.her

public fun HerAccessContext.canReadScope(scopeId: String): Boolean =
    scopeId.isNotBlank() && scopeId != HER_SCOPE_UNRESOLVED && grants.any {
        it.scopeId == scopeId && HER_SCOPE_CAPABILITY_READ in it.capabilities
    }


public fun HerAccessContext.canWriteScope(scopeId: String): Boolean =
    scopeId.isNotBlank() && scopeId != HER_SCOPE_UNRESOLVED && grants.any {
        it.scopeId == scopeId && HER_SCOPE_CAPABILITY_WRITE in it.capabilities
    }


public fun HerAccessContext.canManageOwner(): Boolean =
    HER_ADMIN_MANAGE in adminCapabilities

/** True only when the resolved Access targets an authorized PRIVATE Scope. */

