package com.dsh.unzip.ui.her

/**
 * Stage 3A target-set verification. The State summary must attest the exclusion
 * id and target-set digest; one missing record is not enough.
 */
internal fun verifyExclusionTargetSet(
    state: HerState,
    audit: HerMigrationExclusionAudit,
    previousState: HerState? = null,
    exportBytes: ByteArray? = null
): String {
    if (exportBytes == null || sha256Hex(exportBytes) != audit.exportFileSha256) {
        return HER_EXCLUSION_TARGET_UNVERIFIABLE
    }
    if (state.lastMigrationId != audit.migrationId) return HER_EXCLUSION_TARGET_UNVERIFIABLE
    val summary = state.migrationAudits.lastOrNull { it.id == audit.migrationId }
        ?: return HER_EXCLUSION_TARGET_UNVERIFIABLE
    if (audit.exclusionId !in summary.exclusionIds) return HER_EXCLUSION_TARGET_UNVERIFIABLE
    if (summary.excludedTargetSetSha256 != audit.targetSetSha256) return HER_EXCLUSION_TARGET_UNVERIFIABLE
    val targets = audit.targetRecordKeys.map { key ->
        val type = key.substringBefore(':', "")
        val id = key.substringAfter(':', "")
        if (type.isBlank() || id.isBlank()) return HER_EXCLUSION_TARGET_UNVERIFIABLE
        type to id
    }
    if (targets.isEmpty()) return HER_EXCLUSION_TARGET_UNVERIFIABLE
    if (previousState != null && targets.any { !herRecordExistsInState(previousState, it.first, it.second) }) {
        return HER_EXCLUSION_TARGET_UNVERIFIABLE
    }
    val present = targets.count { herRecordExistsInState(state, it.first, it.second) }
    return when (present) {
        0 -> HER_EXCLUSION_TARGET_FULLY_APPLIED
        targets.size -> HER_EXCLUSION_TARGET_NOT_APPLIED
        else -> HER_EXCLUSION_TARGET_PARTIALLY_APPLIED
    }
}

internal fun herRecordExistsInState(state: HerState, type: String, id: String): Boolean = when (type) {
    "message" -> state.messages.any { it.id == id }
    "memory" -> state.memories.any { it.id == id }
    "event" -> state.events.any { it.id == id }
    "diary" -> state.diaries.any { it.id == id }
    "reflection" -> state.reflections.any { it.id == id }
    "selfVersion" -> state.selfVersions.any { it.id == id }
    "sample" -> state.dialogueSamples.any { it.id == id }
    "quarantine" -> state.quarantine.any { it.id == id }
    else -> true
}
