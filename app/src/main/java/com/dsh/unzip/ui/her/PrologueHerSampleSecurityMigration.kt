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

private fun importedSourceProvenance(hasSource: Boolean): String =
    if (hasSource) HER_PROVENANCE_UNAVAILABLE else HER_PROVENANCE_UNKNOWN

internal fun normalizeImportedState(state: HerState): HerState =
    state.copy(
        schemaVersion = HER_SCHEMA_VERSION,
        memories = state.memories.map { memory ->
            val hasSource = memory.sourceMessageIds.isNotEmpty() ||
                !memory.sourceMessageId.isNullOrBlank()
            memory.copy(provenanceStatus = importedSourceProvenance(hasSource))
        },
        events = state.events.map { event ->
            val hasSource = event.sourceMessageIds.isNotEmpty() ||
                !event.sourceMessageId.isNullOrBlank()
            event.copy(provenanceStatus = importedSourceProvenance(hasSource))
        },
        diaries = state.diaries.map { diary ->
            diary.copy(
                provenanceStatus = importedSourceProvenance(diary.sourceMessageIds.isNotEmpty())
            )
        },
        selfVersions = state.selfVersions.map { self ->
            val hasSource = self.sourceMemoryIds.isNotEmpty() ||
                self.sourceEventIds.isNotEmpty() ||
                self.sourceMessageIds.isNotEmpty() ||
                self.sourceDiaryId != null
            self.copy(provenanceStatus = importedSourceProvenance(hasSource))
        },
        reflections = state.reflections.map { reflection ->
            val hasSource = reflection.sourceMemoryIds.isNotEmpty() ||
                reflection.sourceEventIds.isNotEmpty()
            reflection.copy(provenanceStatus = importedSourceProvenance(hasSource))
        },
        memoryRevisions = state.memoryRevisions.map { revision ->
            val hasSource = revision.sourceMessageIds.isNotEmpty() ||
                !revision.sourceMessageId.isNullOrBlank()
            revision.copy(provenanceStatus = importedSourceProvenance(hasSource))
        },
        memoryExtractionCursors = emptyList(),
        memoryRevisionTrimAudits = emptyList(),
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
    ).let { PrologueHerScopeIntegrity.isolateUnresolvedScopes(it) }
