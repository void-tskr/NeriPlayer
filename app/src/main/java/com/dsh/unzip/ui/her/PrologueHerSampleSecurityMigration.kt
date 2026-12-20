package com.dsh.unzip.ui.her

/**
 * Stage 3B migration: Schema 4 -> 5. It never creates provenance evidence and
 * never trusts pre-Stage3B sample security fields.
 */
internal object PrologueHerSampleSecurityMigration {
    fun needed(state: HerState): Boolean =
        state.schemaVersion < HER_STAGE3B_SCHEMA_VERSION

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_STAGE3A_SCHEMA_VERSION) {
            "Stage 3B requires Schema 4, got ${state.schemaVersion}"
        }
        check(state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION) {
            "Stage 3B requires completed Stage 3A migration"
        }
        val normalized = state.dialogueSamples.map { sample ->
            sample.copy(
                sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                privacyStatus = HER_PRIVACY_UNKNOWN,
                reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                reviewedAt = null,
                reviewedBy = null,
                reviewBasis = null,
                provenanceStatus = HER_PROVENANCE_UNKNOWN,
                provenanceEvidenceId = null,
                scopeId = "",
                characterInstanceId = state.characterInstanceId.takeIf { it.isNotBlank() }
            )
        }
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_SAMPLE_SECURITY,
            fromSchema = HER_STAGE3A_SCHEMA_VERSION,
            toSchema = HER_STAGE3B_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = state.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "samplesNormalized=${normalized.size}",
            quarantineCount = 0
        )
        return state.copy(
            schemaVersion = HER_STAGE3B_SCHEMA_VERSION,
            lastMigrationId = migrationId,
            migrationAudits = (state.migrationAudits + audit).takeLast(100),
            dialogueSamples = normalized,
            sampleEvidence = emptyList(),
            stateRevision = state.stateRevision + 1,
            identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
        )
    }
}

internal fun normalizeImportedState(state: HerState): HerState =
    state.copy(
        schemaVersion = HER_SCHEMA_VERSION,
        dialogueSamples = state.dialogueSamples.map { sample ->
            sample.copy(
                source = HER_SAMPLE_SOURCE_IMPORT,
                sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                privacyStatus = HER_PRIVACY_UNKNOWN,
                reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                reviewedAt = null,
                reviewedBy = null,
                reviewBasis = null,
                provenanceStatus = HER_PROVENANCE_UNKNOWN,
                provenanceEvidenceId = null,
                scopeId = "",
                characterInstanceId = state.characterInstanceId.takeIf { it.isNotBlank() }
            )
        },
        sampleEvidence = emptyList(),
        qqInbox = emptyList(),
        qqOutbox = emptyList(),
        qqGatewaySession = null
    )
