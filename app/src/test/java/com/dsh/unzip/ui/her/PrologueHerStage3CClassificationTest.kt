package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrologueHerStage3CClassificationTest {
    private val signer = object : HerSampleEvidenceSigner {
        override fun sign(payload: ByteArray): ByteArray =
            java.security.MessageDigest.getInstance("SHA-256").digest(payload)
        override fun verify(payload: ByteArray, signature: ByteArray): Boolean =
            sign(payload).contentEquals(signature)
    }

    @Before
    fun setUp() {
        PrologueHerSampleEvidenceRuntime.signer = signer
    }

    @Test
    fun `unknown local sample can be classified then reviewed without replacing evidence`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(id = "s-classify", userText = "u", herText = "h")
        assertTrue(coordinator.createManualCharacterSample(access, "add", sample) is HerStateCommitResult.Committed)
        assertEquals(HER_SAMPLE_SOURCE_LOCAL_MANUAL, snapshot(coordinator).dialogueSamples.single().source)

        val classified = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = sample.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS
        )
        assertTrue(classified is HerStateCommitResult.Committed)
        val afterClassify = snapshot(coordinator)
        val classifiedSample = afterClassify.dialogueSamples.single()
        val evidence = afterClassify.sampleEvidence.single()
        assertEquals(HER_SAMPLE_CLASS_PRIVATE, classifiedSample.sampleClass)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, classifiedSample.reviewStatus)
        assertNotNull(classifiedSample.provenanceEvidenceId)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION, evidence.sourceType)
        assertEquals(HER_PROVENANCE_UNKNOWN, classifiedSample.provenanceStatus)

        val reviewed = coordinator.reviewCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = sample.id,
            decision = HER_SAMPLE_REVIEW_APPROVED,
            basis = "owner local review"
        )
        assertTrue(reviewed is HerStateCommitResult.Committed)
        val afterReview = snapshot(coordinator)
        val reviewedSample = afterReview.dialogueSamples.single()
        assertEquals(classifiedSample.provenanceEvidenceId, reviewedSample.provenanceEvidenceId)
        assertEquals(afterClassify.sampleEvidence, afterReview.sampleEvidence)
        assertEquals(1, afterReview.sampleEvidence.size)
        assertTrue(PrologueHerSamplePolicy().isEligibleForInjection(afterReview, access, reviewedSample))
    }

    @Test
    fun `owner manual evidence cannot verify a sample with imported source`() = runTest {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val private = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "imported-with-evidence",
            userText = "u",
            herText = "h",
            source = HER_SAMPLE_SOURCE_JSONL,
            characterInstanceId = base.characterInstanceId,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS,
            scopeId = private.id,
            reviewStatus = HER_SAMPLE_REVIEW_APPROVED,
            reviewedAt = 1L,
            reviewedBy = "owner",
            reviewBasis = "test"
        )
        val evidence = HerSampleProvenanceEvidence(
            sampleId = sample.id,
            characterInstanceId = base.characterInstanceId,
            scopeId = private.id,
            sourceType = HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION,
            sourceRef = "untrusted",
            contentSha256 = sampleContentSha256(sample),
            createdAt = 1L,
            createdBy = "owner"
        ).copySigned(signer)
        val state = base.copy(
            dialogueSamples = listOf(sample.copy(provenanceEvidenceId = evidence.evidenceId)),
            sampleEvidence = listOf(evidence)
        )

        assertFalse(PrologueHerSamplePolicy().hasValidEvidence(
            state,
            state.dialogueSamples.single()
        ))
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(
            state,
            localAccess(state),
            state.dialogueSamples.single()
        ))
    }

    @Test
    fun `group sample still cannot use owner manual classification`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(id = "s-group", userText = "u", herText = "h")
        assertTrue(coordinator.createManualCharacterSample(access, "add", sample) is HerStateCommitResult.Committed)

        val result = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = sample.id,
            sampleClass = HER_SAMPLE_CLASS_GROUP,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
        )

        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertTrue(snapshot(coordinator).sampleEvidence.isEmpty())
    }

    @Test
    fun `private classification requires a known privacy status`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(id = "s-private-unknown", userText = "u", herText = "h")
        assertTrue(coordinator.createManualCharacterSample(access, "add", sample) is HerStateCommitResult.Committed)

        val result = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = sample.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_UNKNOWN
        )

        assertTrue(result is HerStateCommitResult.TransformFailed)
        assertTrue(snapshot(coordinator).sampleEvidence.isEmpty())
    }

    @Test
    fun `already classified sample cannot be reclassified`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(id = "s-once", userText = "u", herText = "h")
        assertTrue(coordinator.createManualCharacterSample(access, "add", sample) is HerStateCommitResult.Committed)
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, sample.id,
            HER_SAMPLE_CLASS_CHARACTER, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)

        val result = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = sample.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
        )

        assertTrue(result is HerStateCommitResult.TransformFailed)
        assertEquals(1, snapshot(coordinator).sampleEvidence.size)
    }

    @Test
    fun `default generic write cannot create a manual sample`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(id = "generic-default", userText = "u", herText = "h")
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "add") {
            it + sample
        } is HerStateCommitResult.Committed)

        val saved = snapshot(coordinator).dialogueSamples.single()
        assertEquals(HER_SAMPLE_SOURCE_GENERIC, saved.source)
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, saved.id,
            HER_SAMPLE_CLASS_CHARACTER, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.TransformFailed)
    }

    @Test
    fun `explicit manual source through generic write cannot bypass classification guard`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(
            id = "generic-explicit-manual",
            userText = "u",
            herText = "h",
            source = HER_SAMPLE_SOURCE_LOCAL_MANUAL
        )
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "add") {
            it + sample
        } is HerStateCommitResult.Committed)

        val saved = snapshot(coordinator).dialogueSamples.single()
        assertEquals(HER_SAMPLE_SOURCE_GENERIC, saved.source)
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, saved.id,
            HER_SAMPLE_CLASS_CHARACTER, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.TransformFailed)
    }

    @Test
    fun `generic write cannot change an imported sample source to manual`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = PrologueHerSampleImport.parseJsonl(
            "{\"userText\":\"u\",\"herText\":\"h\"}"
        ).single()
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import") {
            it + imported
        } is HerStateCommitResult.Committed)

        val result = coordinator.updateCharacterSamples(access, access.characterInstanceId, "source rewrite") {
            it.map { sample ->
                if (sample.id == imported.id) sample.copy(source = HER_SAMPLE_SOURCE_LOCAL_MANUAL) else sample
            }
        }

        assertTrue(result is HerStateCommitResult.TransformFailed)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, snapshot(coordinator).dialogueSamples.single().source)
    }

    @Test
    fun `generic metadata update preserves lastUsedAt and local manual origin`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(
            id = "local-preserve",
            userText = "u",
            herText = "h",
            source = HER_SAMPLE_SOURCE_LOCAL_MANUAL,
            lastUsedAt = 555L
        )
        assertTrue(coordinator.createManualCharacterSample(access, "add", sample) is HerStateCommitResult.Committed)

        val result = coordinator.updateCharacterSamples(access, access.characterInstanceId, "metadata") {
            it.map { item -> item.copy(tags = listOf("kept")) }
        }

        assertTrue(result is HerStateCommitResult.Committed)
        val saved = snapshot(coordinator).dialogueSamples.single()
        assertEquals(HER_SAMPLE_SOURCE_LOCAL_MANUAL, saved.source)
        assertEquals(555L, saved.lastUsedAt)
        assertEquals(listOf("kept"), saved.tags)
    }

    @Test
    fun `jsonl import with spoofed manual source keeps imported source and can be classified reviewed into prompt`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = PrologueHerSampleImport.parseJsonl(
            "{\"userText\":\"u\",\"herText\":\"h\",\"source\":\"manual\"}"
        ).single()
        assertEquals(HER_SAMPLE_SOURCE_JSONL, imported.source)
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import") {
            it + imported
        } is HerStateCommitResult.Committed)

        val classified = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = imported.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
        )
        assertTrue(classified is HerStateCommitResult.Committed)
        val afterClassify = snapshot(coordinator)
        val classifiedSample = afterClassify.dialogueSamples.single()
        assertEquals(HER_SAMPLE_SOURCE_JSONL, classifiedSample.source)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, afterClassify.sampleEvidence.single().sourceType)
        assertTrue(classifiedSample.provenanceEvidenceId != null)
        val reviewed = coordinator.reviewCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = imported.id,
            decision = HER_SAMPLE_REVIEW_APPROVED,
            basis = "owner reviewed imported sample"
        )
        assertTrue(reviewed is HerStateCommitResult.Committed)
        val afterReview = snapshot(coordinator)
        assertEquals(HER_SAMPLE_REVIEW_APPROVED, afterReview.dialogueSamples.single().reviewStatus)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, afterReview.dialogueSamples.single().source)
        assertEquals(HER_PROVENANCE_VERIFIED, PrologueHerSamplePolicy().effectiveProvenanceStatus(
            afterReview, afterReview.dialogueSamples.single()
        ))
        assertEquals(listOf(imported.id), PrologueHerRetrieval.selectSamples(
            state = afterReview,
            access = access,
            query = "u",
            decision = HerDecision(),
            queryVector = null
        ).map { it.id })
    }

    @Test
    fun `legacy unknown import is classified with import review evidence not manual`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = PrologueHerSampleImport.parseJsonl(
            "{\"user\":\"u\",\"assistant\":\"h\",\"source\":\"manual\"}"
        ).single()
        assertEquals(HER_SAMPLE_SOURCE_LEGACY_UNKNOWN, imported.source)
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import") {
            it + imported
        } is HerStateCommitResult.Committed)

        val classified = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = imported.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
        )

        assertTrue(classified is HerStateCommitResult.Committed)
        val afterClassify = snapshot(coordinator)
        assertEquals(HER_SAMPLE_SOURCE_LEGACY_UNKNOWN, afterClassify.dialogueSamples.single().source)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, afterClassify.sampleEvidence.single().sourceType)
        assertTrue(coordinator.reviewCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = imported.id,
            decision = HER_SAMPLE_REVIEW_APPROVED,
            basis = "owner reviewed legacy import"
        ) is HerStateCommitResult.Committed)
        assertTrue(PrologueHerSamplePolicy().isEligibleForInjection(
            snapshot(coordinator), access, snapshot(coordinator).dialogueSamples.single()
        ))
    }

    @Test
    fun `coordinator reload retries after a failed migration read`() = runTest {
        val expected = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        var calls = 0
        val storage = object : HerStateStorage {
            override suspend fun load(): HerStateReadResult {
                calls++
                return if (calls == 1) {
                    HerStateReadResult.MigrationFailed(
                        from = 3,
                        to = HER_SCHEMA_VERSION,
                        cause = IllegalStateException("failed once")
                    )
                } else {
                    HerStateReadResult.Success(expected)
                }
            }

            override suspend fun save(state: HerState): Result<Unit> = Result.success(Unit)
            override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        }
        val coordinator = PrologueHerStateCoordinator(storage)

        assertTrue(coordinator.load() is HerStateReadResult.MigrationFailed)
        val reloaded = coordinator.reload()

        assertTrue(reloaded is HerStateReadResult.Success)
        assertEquals(expected.characterInstanceId, (reloaded as HerStateReadResult.Success).state.characterInstanceId)
        assertEquals(2, calls)
    }

    @Test
    fun `quarantine UI never offers private scope for legacy qq records`() {
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val group = HerScope(
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = state.characterInstanceId,
            externalGroupId = "group-openid"
        )
        val withGroup = state.copy(identity = state.identity.copy(scopes = state.identity.scopes + group))
        val record = HerQuarantineRecord(
            kind = HER_QUARANTINE_KIND_LEGACY_QQ,
            originalType = "message",
            originalId = "m",
            originalJson = "{}",
            reason = "legacy qq"
        )

        val scopes = quarantineTargetScopes(withGroup, record)

        assertTrue(scopes.none { it.type == HER_SCOPE_TYPE_PRIVATE })
        assertEquals(listOf(HER_SCOPE_TYPE_GROUP), scopes.map { it.type })
    }

    private fun localAccess(state: HerState): HerAccessContext =
        (resolveScopeInState(
            state,
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = snapshot(coordinator)
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private suspend fun snapshot(coordinator: PrologueHerStateCoordinator): HerState =
        (coordinator.snapshot() as HerStateReadResult.Success).state

    private fun bootstrap(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        var savedState: HerState? = null
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(savedState ?: initial)
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun save(state: HerState): Result<Unit> {
            savedState = state
            return Result.success(Unit)
        }
    }
}
