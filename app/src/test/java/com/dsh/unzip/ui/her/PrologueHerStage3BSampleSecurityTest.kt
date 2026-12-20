package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrologueHerStage3BSampleSecurityTest {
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
    fun `owner creates private sample evidence, reviews it, and it reaches prompt`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state = snapshot(coordinator)
        val private = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "s-manual",
            userText = "sample user",
            herText = "sample reply",
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS,
            scopeId = private.id
        )

        val created = coordinator.createManualCharacterSample(access, "create", sample)
        assertTrue(created is HerStateCommitResult.Committed)
        val afterCreate = snapshot(coordinator)
        val createdSample = afterCreate.dialogueSamples.single()
        val evidence = afterCreate.sampleEvidence.single()
        assertNotNull(createdSample.provenanceEvidenceId)
        assertTrue(evidence.verifySignature(signer))
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, createdSample.reviewStatus)

        val approved = coordinator.reviewCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = createdSample.id,
            decision = HER_SAMPLE_REVIEW_APPROVED,
            basis = "owner reviewed source"
        )
        assertTrue(approved is HerStateCommitResult.Committed)
        val afterReview = snapshot(coordinator)
        val reviewed = afterReview.dialogueSamples.single()
        assertNotNull(reviewed.reviewedAt)
        assertEquals("local_owner:${afterReview.identity.ownerUserId}", reviewed.reviewedBy)
        assertEquals("owner reviewed source", reviewed.reviewBasis)
        assertEquals(HER_PROVENANCE_UNKNOWN, reviewed.provenanceStatus)

        val selected = PrologueHerRetrieval.selectSamples(
            state = afterReview,
            access = access,
            query = "sample",
            decision = HerDecision(),
            queryVector = null
        )
        assertTrue(coordinator.recordSampleUsage(access, "s-manual") is HerStateCommitResult.Committed)
        val afterUsage = snapshot(coordinator)
        assertNotNull(afterUsage.dialogueSamples.single().lastUsedAt)
        assertEquals(listOf("s-manual"), selected.map { it.id })

        val prompt = PrologueHerAi.buildFormalMessages(
            state = afterReview,
            query = "sample",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = afterReview.dynamicState,
            recall = HerRecall(),
            samples = selected,
            decision = HerDecision(),
            access = access
        )
        assertTrue(prompt.first().content.contains("sample user"))
        assertTrue(prompt.first().content.contains("sample reply"))

        val noAccess = PrologueHerAi.buildFormalMessages(
            state = afterReview,
            query = "sample",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = afterReview.dynamicState,
            recall = HerRecall(),
            samples = selected,
            decision = HerDecision(),
            access = null
        )
        assertFalse(noAccess.first().content.contains("sample user"))
    }

    @Test
    fun `evidence tampering removes sample from prompt and lastUsedAt path`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state = snapshot(coordinator)
        val private = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "s-tamper",
            userText = "sample user",
            herText = "sample reply",
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS,
            scopeId = private.id
        )
        assertTrue(coordinator.createManualCharacterSample(access, "create", sample) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, "s-tamper", HER_SAMPLE_REVIEW_APPROVED, "reviewed"
        ) is HerStateCommitResult.Committed)
        val valid = snapshot(coordinator)
        val invalid = valid.copy(
            sampleEvidence = valid.sampleEvidence.map { it.copy(signature = "tampered") }
        )

        assertEquals(emptyList<HerDialogueSample>(), PrologueHerRetrieval.selectSamples(
            invalid, access, "sample", HerDecision(), null
        ))
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(invalid, access, invalid.dialogueSamples.single()))
        val tamperedCoordinator = PrologueHerStateCoordinator(FakeStorage(invalid))
        assertTrue(
            tamperedCoordinator.recordSampleUsage(access, "s-tamper") is HerStateCommitResult.PermissionDenied
        )
    }

    @Test
    fun `changing sample class or privacy invalidates evidence digest`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state = snapshot(coordinator)
        val private = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "s-digest",
            userText = "u",
            herText = "h",
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS,
            scopeId = private.id
        )
        coordinator.createManualCharacterSample(access, "create", sample)
        coordinator.reviewCharacterSample(
            access, access.characterInstanceId, "s-digest", HER_SAMPLE_REVIEW_APPROVED, "reviewed"
        )
        val valid = snapshot(coordinator)
        val evidence = valid.sampleEvidence.single()
        val validSample = valid.dialogueSamples.single()

        val changedClass = valid.copy(
            dialogueSamples = listOf(validSample.copy(sampleClass = HER_SAMPLE_CLASS_CHARACTER))
        )
        val changedPrivacy = valid.copy(
            dialogueSamples = listOf(validSample.copy(privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS))
        )

        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(changedClass, access, changedClass.dialogueSamples.single()))
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(changedPrivacy, access, changedPrivacy.dialogueSamples.single()))
        assertEquals(
            sampleContentSha256(validSample),
            evidence.contentSha256
        )
        assertTrue(sampleContentSha256(changedClass.dialogueSamples.single()) != evidence.contentSha256)
        assertTrue(sampleContentSha256(changedPrivacy.dialogueSamples.single()) != evidence.contentSha256)
    }

    @Test
    fun `group and cross character manual evidence are rejected`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val state = snapshot(coordinator)
        val group = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = state.characterInstanceId, externalGroupId = "g")
        val groupState = state.copy(identity = state.identity.copy(scopes = state.identity.scopes + group))
        val groupStorage = FakeStorage(groupState)
        val groupCoordinator = PrologueHerStateCoordinator(groupStorage)
        val groupAccess = localAccess(groupCoordinator)
        val groupSample = HerDialogueSample(
            sampleClass = HER_SAMPLE_CLASS_GROUP,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS,
            scopeId = group.id
        )
        assertTrue(groupCoordinator.createManualCharacterSample(groupAccess, "create", groupSample) is HerStateCommitResult.TransformFailed)

        val private = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val cross = HerDialogueSample(
            characterInstanceId = "other-character",
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS,
            scopeId = private.id
        )
        assertTrue(coordinator.createManualCharacterSample(access, "create", cross) is HerStateCommitResult.TransformFailed)
    }

    @Test
    fun `import normalization downgrades approved samples and strips evidence`() {
        val base = bootstrap()
        val private = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "imported",
            characterInstanceId = base.characterInstanceId,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS,
            scopeId = private.id,
            reviewStatus = HER_SAMPLE_REVIEW_APPROVED,
            reviewedAt = 1L,
            reviewedBy = "owner",
            reviewBasis = "old import",
            provenanceStatus = HER_PROVENANCE_VERIFIED,
            provenanceEvidenceId = "old-evidence"
        )
        val normalized = normalizeImportedState(base.copy(dialogueSamples = listOf(sample)))

        assertEquals(HER_SCHEMA_VERSION, normalized.schemaVersion)
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, normalized.dialogueSamples.single().sampleClass)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, normalized.dialogueSamples.single().reviewStatus)
        assertEquals(HER_PROVENANCE_UNKNOWN, normalized.dialogueSamples.single().provenanceStatus)
        assertEquals(HER_SAMPLE_SOURCE_IMPORT, normalized.dialogueSamples.single().source)
        assertEquals(null, normalized.dialogueSamples.single().provenanceEvidenceId)
        assertTrue(normalized.sampleEvidence.isEmpty())
    }

    @Test
    fun `sample JSONL import never preserves approved`() {
        val sample = PrologueHerSampleImport.parseJsonl(
            "{\"userText\":\"u\",\"herText\":\"h\",\"reviewStatus\":\"approved\"}"
        ).single()

        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, sample.reviewStatus)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, sample.source)
    }

    @Test
    fun `review cannot grant unknown sample approval or overwrite provenance`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(id = "unknown-sample")
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "add") { it + sample } is HerStateCommitResult.Committed)
        val result = coordinator.reviewCharacterSample(
            access, access.characterInstanceId, "unknown-sample", HER_SAMPLE_REVIEW_APPROVED, "no source"
        )
        assertTrue(result is HerStateCommitResult.TransformFailed)
    }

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

    @Test
    fun `normalizing imported state drops durable qq transport tombstones`() {
        val normalized = normalizeImportedState(
            HerState(
                qqInbox = listOf(
                    HerQqInboxReceipt(
                        eventId = "e", msgId = "m", kind = HER_QQ_KIND_PRIVATE,
                        conversationKey = "private:o", senderOpenId = "o", content = "x"
                    )
                ),
                qqOutbox = listOf(
                    HerQqOutboxRecord(
                        idempotencyKey = "k", targetKind = HER_QQ_KIND_PRIVATE,
                        targetId = "o", content = "x"
                    )
                ),
                qqGatewaySession = HerQqGatewaySession("s", "wss://r", 3L)
            )
        )

        assertTrue(normalized.qqInbox.isEmpty())
        assertTrue(normalized.qqOutbox.isEmpty())
        assertEquals(null, normalized.qqGatewaySession)
        assertEquals(HER_SCHEMA_VERSION, normalized.schemaVersion)
    }
}
