package com.dsh.unzip.ui.her

internal object PrologueHerSampleEvidenceRuntime {
    @Volatile
    internal var signer: HerSampleEvidenceSigner = HerSampleEvidenceKeystoreSigner
}

internal class PrologueHerSamplePolicy(
    private val signer: HerSampleEvidenceSigner = PrologueHerSampleEvidenceRuntime.signer
) {
    fun effectiveProvenanceStatus(state: HerState, sample: HerDialogueSample): String =
        if (hasValidEvidence(state, sample)) HER_PROVENANCE_VERIFIED else HER_PROVENANCE_UNKNOWN

    fun hasValidEvidence(state: HerState, sample: HerDialogueSample): Boolean {
        val evidenceId = sample.provenanceEvidenceId?.takeIf { it.isNotBlank() } ?: return false
        val evidence = state.sampleEvidence.firstOrNull { it.evidenceId == evidenceId } ?: return false
        if (evidence.status != HER_EVIDENCE_STATUS_ACTIVE) return false
        if (evidence.evidenceVersion != HER_EVIDENCE_VERSION) return false
        if (evidence.sampleId != sample.id) return false
        if (evidence.characterInstanceId != sample.characterInstanceId) return false
        if (evidence.scopeId.isBlank() || evidence.scopeId != sample.scopeId) return false
        if (evidence.contentSha256 != sampleContentSha256(sample)) return false
        when (evidence.sourceType) {
            HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION -> {
                if (sample.source != HER_SAMPLE_SOURCE_LOCAL_MANUAL) return false
            }
            HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW -> {
                if (!isImportedSampleSource(sample.source)) return false
            }
            else -> return false
        }
        return evidence.verifySignature(signer)
    }

    fun validateForStorage(state: HerState, sample: HerDialogueSample): String? {
        val character = state.characterInstanceId
        if (sample.characterInstanceId != character) return "sample character instance mismatch"
        if (sample.sampleClass !in setOf(
                HER_SAMPLE_CLASS_CHARACTER,
                HER_SAMPLE_CLASS_PRIVATE,
                HER_SAMPLE_CLASS_GROUP,
                HER_SAMPLE_CLASS_UNKNOWN
            )
        ) return "invalid sample class"
        if (sample.privacyStatus !in setOf(
                HER_PRIVACY_UNKNOWN,
                HER_PRIVACY_NO_PRIVATE_FACTS,
                HER_PRIVACY_CONTAINS_PRIVATE_FACTS
            )
        ) return "invalid sample privacy status"
        if (sample.reviewStatus !in setOf(
                HER_SAMPLE_REVIEW_CANDIDATE,
                HER_SAMPLE_REVIEW_APPROVED,
                HER_SAMPLE_REVIEW_REJECTED
            )
        ) return "invalid sample review status"
        val scope = sample.scopeId.takeIf { it.isNotBlank() }?.let { id ->
            state.identity.scopes.firstOrNull { it.id == id }
        }
        when (sample.sampleClass) {
            HER_SAMPLE_CLASS_UNKNOWN -> {
                if (sample.scopeId.isNotBlank()) return "unknown sample must not have scope"
                if (sample.privacyStatus != HER_PRIVACY_UNKNOWN) return "unknown sample privacy must be unknown"
                if (sample.reviewStatus == HER_SAMPLE_REVIEW_APPROVED) return "unknown sample cannot be approved"
                if (sample.provenanceEvidenceId != null) return "unknown sample cannot have evidence"
            }
            HER_SAMPLE_CLASS_CHARACTER -> {
                if (scope == null || scope.type != HER_SCOPE_TYPE_CHARACTER ||
                    scope.characterInstanceId != character
                ) return "character sample scope invalid"
                if (sample.privacyStatus != HER_PRIVACY_NO_PRIVATE_FACTS) {
                    return "character sample must not contain private facts"
                }
                if (!hasValidEvidence(state, sample)) return "character sample requires valid evidence"
            }
            HER_SAMPLE_CLASS_PRIVATE -> {
                if (scope == null || scope.type != HER_SCOPE_TYPE_PRIVATE ||
                    scope.characterInstanceId != character ||
                    scope.ownerUserId != state.identity.ownerUserId
                ) return "private sample scope invalid"
                if (sample.privacyStatus == HER_PRIVACY_UNKNOWN) return "private sample privacy unknown"
                if (!hasValidEvidence(state, sample)) return "private sample requires valid evidence"
            }
            HER_SAMPLE_CLASS_GROUP -> {
                if (scope == null || scope.type != HER_SCOPE_TYPE_GROUP ||
                    scope.characterInstanceId != character ||
                    scope.externalGroupId.isNullOrBlank()
                ) return "group sample scope invalid"
                if (sample.privacyStatus != HER_PRIVACY_NO_PRIVATE_FACTS) {
                    return "group sample must not contain private facts"
                }
                // Stage 3B has no trusted GROUP provenance source.
                if (!hasValidEvidence(state, sample)) return "group sample requires valid evidence"
                val evidence = state.sampleEvidence.firstOrNull {
                    it.evidenceId == sample.provenanceEvidenceId
                } ?: return "group sample evidence missing"
                if (evidence.sourceType == HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION ||
                    evidence.sourceType == HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW
                ) {
                    return "group sample requires a trusted group provenance source"
                }
            }
        }
        if (sample.reviewStatus == HER_SAMPLE_REVIEW_APPROVED) {
            if (sample.reviewedAt == null || sample.reviewedBy.isNullOrBlank() ||
                sample.reviewBasis.isNullOrBlank()
            ) return "approved sample requires review audit"
            if (sample.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) return "unknown sample cannot be approved"
            if (effectiveProvenanceStatus(state, sample) != HER_PROVENANCE_VERIFIED) {
                return "approved sample requires verified provenance"
            }
        }
        return null
    }

    fun isEligibleForInjection(
        state: HerState,
        access: HerAccessContext,
        sample: HerDialogueSample
    ): Boolean {
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return false
        if (access.characterInstanceId != state.characterInstanceId) return false
        if (validateForStorage(state, sample) != null) return false
        if (sample.reviewStatus != HER_SAMPLE_REVIEW_APPROVED) return false
        if (sample.userText.isBlank() || sample.herText.isBlank()) return false
        if (sample.sampleClass == HER_SAMPLE_CLASS_UNKNOWN) return false
        if (sample.privacyStatus == HER_PRIVACY_UNKNOWN) return false
        if (effectiveProvenanceStatus(state, sample) != HER_PROVENANCE_VERIFIED) return false
        val channel = state.identity.channels.firstOrNull { it.id == access.channelId } ?: return false
        val scope = sample.scopeId.takeIf { it.isNotBlank() }?.let { id ->
            state.identity.scopes.firstOrNull { it.id == id }
        } ?: return false
        if (!access.canReadScope(scope.id)) return false
        when (sample.sampleClass) {
            HER_SAMPLE_CLASS_PRIVATE -> {
                if (channel.channelType !in setOf(HER_CHANNEL_LOCAL, HER_CHANNEL_QQ_PRIVATE)) return false
                if (scope.id != access.scopeId) return false
            }
            HER_SAMPLE_CLASS_GROUP -> {
                if (channel.channelType != HER_CHANNEL_QQ_GROUP) return false
                if (scope.id != access.scopeId) return false
                if (scope.externalGroupId.isNullOrBlank() ||
                    scope.externalGroupId != channel.externalAccountId
                ) return false
            }
            HER_SAMPLE_CLASS_CHARACTER -> {
                if (channel.channelType !in setOf(HER_CHANNEL_LOCAL, HER_CHANNEL_QQ_PRIVATE)) return false
            }
            else -> return false
        }
        return true
    }

    fun isEligibleForVectorBuild(state: HerState, sample: HerDialogueSample): Boolean {
        if (validateForStorage(state, sample) != null) return false
        if (sample.reviewStatus != HER_SAMPLE_REVIEW_APPROVED) return false
        if (effectiveProvenanceStatus(state, sample) != HER_PROVENANCE_VERIFIED) return false
        if (sample.userText.isBlank() || sample.herText.isBlank()) return false
        val scope = state.identity.scopes.firstOrNull { it.id == sample.scopeId } ?: return false
        val active = state.identity.bindings.any {
            it.scopeId == scope.id && it.bindingStatus == HER_BINDING_ACTIVE &&
                it.characterInstanceId == state.characterInstanceId
        }
        // CHARACTER samples are usable through a validated channel; require at
        // least one active binding that grants the character's scope.
        return if (sample.sampleClass == HER_SAMPLE_CLASS_CHARACTER) {
            state.identity.bindings.any {
                it.characterInstanceId == state.characterInstanceId &&
                    it.bindingStatus == HER_BINDING_ACTIVE
            }
        } else active
    }

    fun createOwnerManualEvidence(
        state: HerState,
        sample: HerDialogueSample,
        now: Long = System.currentTimeMillis()
    ): HerSampleProvenanceEvidence {
        require(sample.sampleClass in setOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE)) {
            "owner manual evidence is only available for CHARACTER or PRIVATE"
        }
        require(sample.source == HER_SAMPLE_SOURCE_LOCAL_MANUAL) {
            "owner manual evidence is only available for locally created samples"
        }
        val evidence = HerSampleProvenanceEvidence(
            sampleId = sample.id,
            characterInstanceId = sample.characterInstanceId.orEmpty(),
            scopeId = sample.scopeId,
            sourceType = HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION,
            sourceRef = newHerId("sample-create"),
            contentSha256 = sampleContentSha256(sample),
            createdAt = now,
            createdBy = "local_owner:${state.identity.ownerUserId}"
        )
        return evidence.copySigned(signer)
    }

    /**
     * Records the Owner's classification/review of an imported sample without changing
     * its original source. The evidence type is intentionally distinct from manual
     * creation and remains bound to the sample's original imported source.
     */
    fun createOwnerImportedEvidence(
        state: HerState,
        sample: HerDialogueSample,
        now: Long = System.currentTimeMillis()
    ): HerSampleProvenanceEvidence {
        require(sample.source != HER_SAMPLE_SOURCE_LOCAL_MANUAL && isImportedSampleSource(sample.source)) {
            "owner import evidence is only available for imported sample sources"
        }
        require(sample.sampleClass in setOf(HER_SAMPLE_CLASS_CHARACTER, HER_SAMPLE_CLASS_PRIVATE)) {
            "owner import evidence is only available for CHARACTER or PRIVATE"
        }
        val evidence = HerSampleProvenanceEvidence(
            sampleId = sample.id,
            characterInstanceId = sample.characterInstanceId.orEmpty(),
            scopeId = sample.scopeId,
            sourceType = HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW,
            sourceRef = "${sample.source}:${newHerId("sample-import-review")}",
            contentSha256 = sampleContentSha256(sample),
            createdAt = now,
            createdBy = "local_owner:${state.identity.ownerUserId}"
        )
        return evidence.copySigned(signer)
    }
}
