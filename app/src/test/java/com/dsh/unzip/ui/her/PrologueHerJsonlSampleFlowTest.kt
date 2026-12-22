package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrologueHerJsonlSampleFlowTest {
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
    fun `jsonl import preserves imported source candidate metadata and timestamps`() = runTest {
        val parsed = PrologueHerSampleImport.parseJsonl(
            """{"id":"imported-one","userText":"导入用户","herText":"导入回复","source":"manual","reviewStatus":"approved","sampleClass":"private","privacyStatus":"no_private_facts","scopeId":"forged-scope","createdAt":1712345678901,"updatedAt":1712345679999}"""
        ).single()

        assertEquals("imported-one", parsed.id)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, parsed.source)
        assertEquals("imported_jsonl", parsed.source)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, parsed.reviewStatus)
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, parsed.sampleClass)
        assertEquals(HER_PRIVACY_UNKNOWN, parsed.privacyStatus)
        assertEquals("", parsed.scopeId)
        assertEquals(1712345678901L, parsed.createdAt)
        assertNull(parsed.provenanceEvidenceId)

        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import") {
            it + parsed
        } is HerStateCommitResult.Committed)
        val saved = snapshot(coordinator).dialogueSamples.single()
        assertEquals(HER_SAMPLE_SOURCE_JSONL, saved.source)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, saved.reviewStatus)
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, saved.sampleClass)
        assertEquals(HER_PRIVACY_UNKNOWN, saved.privacyStatus)
        assertEquals("", saved.scopeId)
    }

    @Test
    fun `imported sample classification keeps source and creates import review evidence`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-classify", "sep-user", "sep-reply")

        val classified = coordinator.classifyCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = imported.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS
        )

        assertTrue(classified is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        val saved = state.dialogueSamples.single()
        val evidence = state.sampleEvidence.single()
        assertEquals(HER_SAMPLE_SOURCE_JSONL, saved.source)
        assertEquals(HER_SAMPLE_CLASS_PRIVATE, saved.sampleClass)
        assertEquals(HER_PRIVACY_CONTAINS_PRIVATE_FACTS, saved.privacyStatus)
        assertTrue(saved.scopeId.isNotBlank())
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, saved.reviewStatus)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, evidence.sourceType)
        assertEquals(saved.id, evidence.sampleId)
        assertEquals(saved.scopeId, evidence.scopeId)
        assertEquals(evidence.evidenceId, saved.provenanceEvidenceId)
        assertTrue(evidence.verifySignature(signer))
        assertEquals(HER_PROVENANCE_VERIFIED, PrologueHerSamplePolicy().effectiveProvenanceStatus(state, saved))
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(state, access, saved))
    }

    @Test
    fun `approved imported sample reaches retrieval candidates and final prompt injection`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-approve", "prompt-import-user", "prompt-import-reply")
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_CONTAINS_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_REVIEW_APPROVED, "owner reviewed imported sample"
        ) is HerStateCommitResult.Committed)

        val approved = snapshot(coordinator)
        val approvedSample = approved.dialogueSamples.single()
        assertEquals(HER_SAMPLE_REVIEW_APPROVED, approvedSample.reviewStatus)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, approvedSample.source)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, approved.dialogueSamples.single().source)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, approved.sampleEvidence.single().sourceType)

        val selected = PrologueHerRetrieval.selectSamples(
            state = approved,
            access = access,
            query = "prompt-import-user",
            decision = HerDecision(),
            queryVector = null
        )
        assertEquals(listOf(imported.id), selected.map { it.id })
        assertTrue(PrologueHerSamplePolicy().isEligibleForInjection(approved, access, approvedSample))
        assertTrue(coordinator.recordSampleUsage(access, imported.id) is HerStateCommitResult.Committed)
        assertNotNull(snapshot(coordinator).dialogueSamples.single().lastUsedAt)

        val prompt = PrologueHerAi.buildFormalMessages(
            state = approved,
            query = "prompt-import-user",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = approved.dynamicState,
            recall = HerRecall(),
            samples = selected,
            decision = HerDecision(),
            access = access
        ).first().content
        assertTrue(prompt.contains("以下是说话示例"))
        assertTrue(prompt.contains("prompt-import-user"))
        assertTrue(prompt.contains("prompt-import-reply"))

        val noAccess = PrologueHerAi.buildFormalMessages(
            state = approved,
            query = "prompt-import-user",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = approved.dynamicState,
            recall = HerRecall(),
            samples = selected,
            decision = HerDecision(),
            access = null
        ).first().content
        assertFalse(noAccess.contains("prompt-import-user"))
    }

    @Test
    fun `rejected imported sample never enters retrieval or prompt`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-reject", "reject-user", "reject-reply")
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_REVIEW_REJECTED, "owner rejected imported sample"
        ) is HerStateCommitResult.Committed)

        val state = snapshot(coordinator)
        val saved = state.dialogueSamples.single()
        assertEquals(HER_SAMPLE_REVIEW_REJECTED, saved.reviewStatus)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, saved.source)
        assertNotNull(saved.reviewedAt)
        assertEquals("local_owner:${state.identity.ownerUserId}", saved.reviewedBy)
        assertEquals("owner rejected imported sample", saved.reviewBasis)
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(state, access, saved))
        assertTrue(PrologueHerRetrieval.selectSamples(
            state, access, "reject-user", HerDecision(), null
        ).isEmpty())
        val prompt = PrologueHerAi.buildFormalMessages(
            state = state,
            query = "reject-user",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = state.dialogueSamples,
            decision = HerDecision(),
            access = access
        ).first().content
        assertFalse(prompt.contains("reject-user"))
    }

    @Test
    fun `unreviewed imported sample cannot enter retrieval or prompt`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-candidate", "candidate-user", "candidate-reply")
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)

        val state = snapshot(coordinator)
        val sample = state.dialogueSamples.single()
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, sample.reviewStatus)
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(state, access, sample))
        assertTrue(PrologueHerRetrieval.selectSamples(state, access, "candidate-user", HerDecision(), null).isEmpty())
        val prompt = PrologueHerAi.buildFormalMessages(
            state = state,
            query = "candidate-user",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = state.dialogueSamples,
            decision = HerDecision(),
            access = access
        ).first().content
        assertFalse(prompt.contains("candidate-user"))
    }

    @Test
    fun `unclassified imported sample cannot be approved or retrieved`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-unknown", "unclassified-user", "unclassified-reply")
        val reviewed = coordinator.reviewCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_REVIEW_APPROVED, "no classification"
        )
        assertTrue(reviewed is HerStateCommitResult.TransformFailed)
        val state = snapshot(coordinator)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, state.dialogueSamples.single().reviewStatus)
        assertTrue(state.sampleEvidence.isEmpty())
        assertTrue(PrologueHerRetrieval.selectSamples(state, access, "unclassified-user", HerDecision(), null).isEmpty())
    }

    @Test
    fun `unknown privacy imported sample cannot be classified or retrieved`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-privacy", "privacy-user", "privacy-reply")
        val rejected = coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_UNKNOWN
        )
        assertTrue(rejected is HerStateCommitResult.TransformFailed)
        assertTrue(snapshot(coordinator).sampleEvidence.isEmpty())

        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_REVIEW_APPROVED, "reviewed"
        ) is HerStateCommitResult.Committed)
        val approved = snapshot(coordinator)
        val tampered = approved.copy(
            dialogueSamples = approved.dialogueSamples.map {
                it.copy(privacyStatus = HER_PRIVACY_UNKNOWN)
            }
        )
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(tampered, access, tampered.dialogueSamples.single()))
        assertTrue(PrologueHerRetrieval.selectSamples(tampered, access, "privacy-user", HerDecision(), null).isEmpty())
    }

    @Test
    fun `unknown or unauthorized scope sample cannot enter retrieval`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-scope", "scope-user", "scope-reply")
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_REVIEW_APPROVED, "reviewed"
        ) is HerStateCommitResult.Committed)
        val approved = snapshot(coordinator)
        val unknownScope = approved.copy(
            dialogueSamples = approved.dialogueSamples.map { it.copy(scopeId = "") }
        )
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(
            unknownScope, access, unknownScope.dialogueSamples.single()
        ))
        assertTrue(PrologueHerRetrieval.selectSamples(
            unknownScope, access, "scope-user", HerDecision(), null
        ).isEmpty())

        val privateScope = approved.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val secondScope = HerScope(
            id = "other-private-scope",
            type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = approved.characterInstanceId,
            ownerUserId = approved.identity.ownerUserId
        )
        val stateWithSecondScope = approved.copy(
            identity = approved.identity.copy(scopes = approved.identity.scopes + secondScope)
        )
        val sample = approved.dialogueSamples.single().copy(
            id = "other-scope-sample",
            userText = "unauthorized-scope-user",
            herText = "unauthorized-scope-reply",
            scopeId = secondScope.id,
            provenanceEvidenceId = null
        )
        val evidence = PrologueHerSamplePolicy().createOwnerImportedEvidence(stateWithSecondScope, sample)
        val unauthorized = stateWithSecondScope.copy(
            dialogueSamples = listOf(sample.copy(provenanceEvidenceId = evidence.evidenceId)),
            sampleEvidence = listOf(evidence)
        )
        val unauthorizedSample = unauthorized.dialogueSamples.single()
        assertEquals(HER_SAMPLE_CLASS_PRIVATE, unauthorizedSample.sampleClass)
        assertTrue(PrologueHerSamplePolicy().hasValidEvidence(unauthorized, unauthorizedSample))
        assertEquals(privateScope.id, access.scopeId)
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(unauthorized, access, unauthorizedSample))
        assertTrue(PrologueHerRetrieval.selectSamples(
            unauthorized, access, "unauthorized-scope-user", HerDecision(), null
        ).isEmpty())
    }

    @Test
    fun `negative evaluation sample never enters normal retrieval or prompt`() {
        val base = bootstrap()
        val access = localAccess(base)
        val negative = HerDialogueSample(
            id = "negative-sample",
            userText = "negative-user",
            herText = "negative-reply",
            source = HER_SAMPLE_SOURCE_JSONL,
            reviewStatus = HER_SAMPLE_REVIEW_APPROVED,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
        )
        val state = base.copy(evaluationSamples = listOf(negative))

        assertTrue(PrologueHerRetrieval.selectSamples(
            state, access, "negative-user", HerDecision(), null
        ).isEmpty())
        val prompt = PrologueHerAi.buildFormalMessages(
            state = state,
            query = "negative-user",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = state.evaluationSamples,
            decision = HerDecision(),
            access = access
        ).first().content
        assertFalse(prompt.contains("negative-user"))
    }

    @Test
    fun `historical imported candidate sources can be classified and reviewed without reimport`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val legacySources = listOf(
            HER_SAMPLE_SOURCE_JSONL,
            HER_SAMPLE_SOURCE_JSONL_LEGACY,
            HER_SAMPLE_SOURCE_LEGACY_UNKNOWN,
            HER_SAMPLE_SOURCE_IMPORT,
            HER_SAMPLE_SOURCE_LEGACY_STATE
        )
        val samples = legacySources.mapIndexed { index, source ->
            HerDialogueSample(
                id = "legacy-$index",
                userText = "legacy-user-$index",
                herText = "legacy-reply-$index",
                source = source,
                reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
                sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                privacyStatus = HER_PRIVACY_UNKNOWN
            )
        }
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "legacy-import") {
            it + samples
        } is HerStateCommitResult.Committed)

        samples.forEach { sample ->
            assertTrue(coordinator.classifyCharacterSample(
                access, access.characterInstanceId, sample.id,
                HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
            ) is HerStateCommitResult.Committed)
            assertTrue(coordinator.reviewCharacterSample(
                access, access.characterInstanceId, sample.id,
                HER_SAMPLE_REVIEW_APPROVED, "owner reviewed legacy import"
            ) is HerStateCommitResult.Committed)
        }
        val state = snapshot(coordinator)
        samples.forEachIndexed { index, original ->
            val saved = state.dialogueSamples.first { it.id == original.id }
            assertEquals(legacySources[index], saved.source)
            assertEquals(HER_SAMPLE_REVIEW_APPROVED, saved.reviewStatus)
            assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, state.sampleEvidence.first {
                it.evidenceId == saved.provenanceEvidenceId
            }.sourceType)
            assertTrue(PrologueHerSamplePolicy().isEligibleForInjection(state, access, saved))
        }
        assertTrue(PrologueHerRetrieval.selectSamples(
            state, access, "legacy-user-0", HerDecision(), null
        ).any { it.id == "legacy-0" })
    }

    @Test
    fun `local manual sample flow remains unchanged`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(
            id = "manual-flow",
            userText = "manual-user",
            herText = "manual-reply",
            source = HER_SAMPLE_SOURCE_LOCAL_MANUAL
        )
        assertTrue(coordinator.createManualCharacterSample(access, "add", sample) is HerStateCommitResult.Committed)
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, sample.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, sample.id,
            HER_SAMPLE_REVIEW_APPROVED, "owner manual review"
        ) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        val saved = state.dialogueSamples.single()
        assertEquals(HER_SAMPLE_SOURCE_LOCAL_MANUAL, saved.source)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION, state.sampleEvidence.single().sourceType)
        assertTrue(PrologueHerRetrieval.selectSamples(
            state, access, "manual-user", HerDecision(), null
        ).any { it.id == sample.id })
    }

    @Test
    fun `imported source cannot be rewritten or moved to manual creation`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-rewrite", "rewrite-user", "rewrite-reply")

        val rewrite = coordinator.updateCharacterSamples(access, access.characterInstanceId, "rewrite") {
            it.map { sample ->
                if (sample.id == imported.id) sample.copy(source = HER_SAMPLE_SOURCE_LOCAL_MANUAL) else sample
            }
        }
        assertTrue(rewrite is HerStateCommitResult.TransformFailed)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, snapshot(coordinator).dialogueSamples.single().source)

        val manualAdd = coordinator.createManualCharacterSample(
            access,
            "manual-add",
            imported.copy(id = "manual-copy", sampleClass = HER_SAMPLE_CLASS_PRIVATE, scopeId = "")
        )
        assertTrue(manualAdd is HerStateCommitResult.TransformFailed)
        assertEquals(listOf(imported.id), snapshot(coordinator).dialogueSamples.map { it.id })
    }

    @Test
    fun `review result persists after coordinator reload`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val imported = importSample(coordinator, access, "source-reload", "reload-user", "reload-reply")
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, imported.id,
            HER_SAMPLE_REVIEW_APPROVED, "persisted review"
        ) is HerStateCommitResult.Committed)

        val reloaded = PrologueHerStateCoordinator(storage)
        assertTrue(reloaded.load() is HerStateReadResult.Success)
        val state = snapshot(reloaded)
        val sample = state.dialogueSamples.single()
        assertEquals(HER_SAMPLE_REVIEW_APPROVED, sample.reviewStatus)
        assertEquals(HER_SAMPLE_SOURCE_JSONL, sample.source)
        assertEquals("persisted review", sample.reviewBasis)
        assertNotNull(sample.reviewedAt)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, state.sampleEvidence.single().sourceType)
        val reloadedAccess = localAccess(reloaded)
        assertTrue(PrologueHerRetrieval.selectSamples(
            state, reloadedAccess, "reload-user", HerDecision(), null
        ).any { it.id == imported.id })
    }

    @Test
    fun `twenty imported samples stay candidates and only reviewed samples enter retrieval`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val lines = (1..20).joinToString("\n") { index ->
            """{"id":"batch-$index","userText":"batch-user-$index","herText":"batch-reply-$index","source":"manual","reviewStatus":"approved"}"""
        }
        val parsed = PrologueHerSampleImport.parseJsonl(lines)
        assertEquals(20, parsed.size)
        assertTrue(parsed.all { it.source == HER_SAMPLE_SOURCE_JSONL })
        assertTrue(parsed.all { it.reviewStatus == HER_SAMPLE_REVIEW_CANDIDATE })
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import-20") {
            it + parsed
        } is HerStateCommitResult.Committed)
        val importedState = snapshot(coordinator)
        assertEquals(20, importedState.dialogueSamples.size)
        assertTrue(importedState.dialogueSamples.all { it.reviewStatus == HER_SAMPLE_REVIEW_CANDIDATE })
        assertTrue(importedState.dialogueSamples.all { it.source == HER_SAMPLE_SOURCE_JSONL })
        assertTrue(PrologueHerRetrieval.selectSamples(
            importedState, access, "batch-user-1", HerDecision(), null
        ).isEmpty())

        val first = importedState.dialogueSamples.first()
        assertTrue(coordinator.classifyCharacterSample(
            access, access.characterInstanceId, first.id,
            HER_SAMPLE_CLASS_PRIVATE, HER_PRIVACY_NO_PRIVATE_FACTS
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, first.id,
            HER_SAMPLE_REVIEW_APPROVED, "batch reviewed"
        ) is HerStateCommitResult.Committed)
        val afterOne = snapshot(coordinator)
        assertEquals(19, afterOne.dialogueSamples.count { it.reviewStatus == HER_SAMPLE_REVIEW_CANDIDATE })
        assertEquals(listOf(first.id), PrologueHerRetrieval.selectSamples(
            afterOne, access, "batch-user-1", HerDecision(), null
        ).map { it.id })
    }

    @Test
    fun `legacy curated batch source samples classify persist and stay scope isolated`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val legacySource = "curated_v3_batch04_rewrite1"
        val legacyApproved = HerDialogueSample(
            id = "legacy-curated-approved",
            userText = "legacy-user-approved",
            herText = "legacy-reply-approved",
            source = legacySource,
            scenario = "curated_v3_batch04_rewrite1"
        )
        val legacyRejected = HerDialogueSample(
            id = "legacy-curated-rejected",
            userText = "legacy-user-rejected",
            herText = "legacy-reply-rejected",
            source = legacySource,
            scenario = "curated_v3_batch04_rewrite1"
        )
        val legacyWrongAccess = HerDialogueSample(
            id = "legacy-curated-access",
            userText = "legacy-user-access",
            herText = "legacy-reply-access",
            source = legacySource
        )
        assertTrue(coordinator.updateCharacterSamples(
            access, access.characterInstanceId, "historical-import"
        ) {
            it + listOf(legacyApproved, legacyRejected, legacyWrongAccess)
        } is HerStateCommitResult.Committed)

        val manual = HerDialogueSample(
            id = "manual-restart",
            userText = "manual-user-restart",
            herText = "manual-reply-restart",
            source = HER_SAMPLE_SOURCE_LOCAL_MANUAL
        )
        assertTrue(coordinator.createManualCharacterSample(access, "add", manual) is HerStateCommitResult.Committed)

        val newImported = PrologueHerSampleImport.parseJsonl(
            """{"id":"new-imported-restart","userText":"new-user","herText":"new-reply","source":"$legacySource"}"""
        ).single()
        assertEquals(HER_SAMPLE_SOURCE_JSONL, newImported.source)
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import") {
            it + newImported
        } is HerStateCommitResult.Committed)

        // Wrong character cannot classify a sample even if it knows the sample id.
        val wrongClassify = coordinator.classifyCharacterSample(
            access = access.copy(characterInstanceId = "other-character"),
            characterInstanceId = "other-character",
            sampleId = legacyWrongAccess.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
        )
        assertFalse(wrongClassify is HerStateCommitResult.Committed)

        for (sample in listOf(legacyApproved, legacyRejected, manual, newImported)) {
            assertTrue("classify ${sample.id}", coordinator.classifyCharacterSample(
                access = access,
                characterInstanceId = access.characterInstanceId,
                sampleId = sample.id,
                sampleClass = HER_SAMPLE_CLASS_PRIVATE,
                privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
            ) is HerStateCommitResult.Committed)
        }
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, legacyApproved.id,
            HER_SAMPLE_REVIEW_APPROVED, "legacy curated approved"
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, legacyRejected.id,
            HER_SAMPLE_REVIEW_REJECTED, "legacy curated rejected"
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, manual.id,
            HER_SAMPLE_REVIEW_APPROVED, "manual approved"
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.reviewCharacterSample(
            access, access.characterInstanceId, newImported.id,
            HER_SAMPLE_REVIEW_APPROVED, "new import approved"
        ) is HerStateCommitResult.Committed)

        val reloaded = PrologueHerStateCoordinator(storage)
        assertTrue(reloaded.load() is HerStateReadResult.Success)
        val state = snapshot(reloaded)
        assertEquals(legacySource, state.dialogueSamples.first { it.id == legacyApproved.id }.source)
        assertEquals(legacySource, state.dialogueSamples.first { it.id == legacyRejected.id }.source)
        assertEquals(HER_SAMPLE_REVIEW_APPROVED, state.dialogueSamples.first { it.id == legacyApproved.id }.reviewStatus)
        assertEquals(HER_SAMPLE_REVIEW_REJECTED, state.dialogueSamples.first { it.id == legacyRejected.id }.reviewStatus)
        assertEquals(HER_SAMPLE_REVIEW_APPROVED, state.dialogueSamples.first { it.id == manual.id }.reviewStatus)
        assertEquals(HER_SAMPLE_REVIEW_APPROVED, state.dialogueSamples.first { it.id == newImported.id }.reviewStatus)
        val accessSample = state.dialogueSamples.first { it.id == legacyWrongAccess.id }
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, accessSample.sampleClass)
        assertNull(accessSample.provenanceEvidenceId)
        assertEquals(4, state.sampleEvidence.size)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW, state.sampleEvidence.first {
            it.evidenceId == state.dialogueSamples.first { sample -> sample.id == legacyApproved.id }.provenanceEvidenceId
        }.sourceType)
        assertEquals(HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION, state.sampleEvidence.first {
            it.evidenceId == state.dialogueSamples.first { sample -> sample.id == manual.id }.provenanceEvidenceId
        }.sourceType)
        val policy = PrologueHerSamplePolicy()
        assertTrue(policy.isEligibleForInjection(
            state, access, state.dialogueSamples.first { it.id == legacyApproved.id }
        ))
        assertFalse(policy.isEligibleForInjection(
            state, access, state.dialogueSamples.first { it.id == legacyRejected.id }
        ))
        val retrieved = PrologueHerRetrieval.selectSamples(
            state, access, "legacy-user-approved", HerDecision(), null
        ).map { it.id }
        assertTrue(legacyApproved.id in retrieved)
        assertFalse(legacyRejected.id in retrieved)
        assertTrue(legacyWrongAccess.id !in retrieved)

        // A different private Scope cannot reuse the approved sample.
        val secondScope = HerScope(
            id = "second-private-scope",
            type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = state.characterInstanceId,
            ownerUserId = state.identity.ownerUserId
        )
        val otherAccess = access.copy(
            scopeId = secondScope.id,
            grants = listOf(HerScopeGrant(secondScope.id, setOf(HER_SCOPE_CAPABILITY_READ)))
        )
        val withSecondScope = state.copy(identity = state.identity.copy(scopes = state.identity.scopes + secondScope))
        assertFalse(policy.isEligibleForInjection(
            withSecondScope, otherAccess, withSecondScope.dialogueSamples.first { it.id == legacyApproved.id }
        ))
        assertTrue(PrologueHerRetrieval.selectSamples(
            withSecondScope, otherAccess, "legacy-user-approved", HerDecision(), null
        ).isEmpty())
    }

    @Test
    fun `unproven sample sources remain blocked from classification`() = runTest {
        val base = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(base))
        val access = localAccess(coordinator)
        val blockedSources = listOf(
            HER_SAMPLE_SOURCE_GENERIC,
            "",
            "unknown",
            "unverified",
            "none",
            "unknown_batch",
            "unverified_custom",
            "generic-batch",
            "has space"
        )
        val samples = blockedSources.mapIndexed { index, source ->
            HerDialogueSample(
                id = "blocked-source-$index",
                userText = "blocked-user-$index",
                herText = "blocked-reply-$index",
                source = source
            )
        }
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "blocked-import") {
            it + samples
        } is HerStateCommitResult.Committed)
        samples.forEach { sample ->
            val result = coordinator.classifyCharacterSample(
                access = access,
                characterInstanceId = access.characterInstanceId,
                sampleId = sample.id,
                sampleClass = HER_SAMPLE_CLASS_PRIVATE,
                privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
            )
            assertTrue("source ${sample.source} must stay blocked", result is HerStateCommitResult.TransformFailed)
        }
        val state = snapshot(coordinator)
        assertTrue(state.sampleEvidence.isEmpty())
        assertTrue(state.dialogueSamples.all { it.sampleClass == HER_SAMPLE_CLASS_UNKNOWN })
        assertTrue(state.dialogueSamples.all { it.provenanceEvidenceId == null })

        // Missing source on a loaded historical sample normalizes to unverified generic, never manual.
        val migrated = PrologueHerMigration.migrate(base.copy(
            dialogueSamples = listOf(HerDialogueSample(id = "missing-source", userText = "u", herText = "h"))
                .map { it.copy(source = "") }
        ))
        assertEquals(HER_SAMPLE_SOURCE_GENERIC, migrated.dialogueSamples.single().source)
    }

    @Test
    fun `batch importing 120 samples preserves all content and classification states`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val batch = "curated_v3_batch04_rewrite1"
        val lines = (1..120).joinToString("\n") { index ->
            """{"id":"bulk-$index","userText":"bulk-user-$index","herText":"bulk-reply-$index","scenario":"$batch","source":"$batch","tags":["bulk","tag-$index"],"intensity":4,"rarity":2,"createdAt":${1_710_000_000_000L + index}}"""
        }
        val parsed = PrologueHerSampleImport.parseJsonl(lines)
        assertEquals(120, parsed.size)
        assertTrue(parsed.all { it.source == HER_SAMPLE_SOURCE_JSONL })
        assertTrue(parsed.all { it.reviewStatus == HER_SAMPLE_REVIEW_CANDIDATE })
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import-120") {
            it + parsed
        } is HerStateCommitResult.Committed)
        val imported = snapshot(coordinator)
        assertEquals(120, imported.dialogueSamples.size)
        (1..120).forEach { index ->
            val sample = imported.dialogueSamples.first { it.id == "bulk-$index" }
            assertEquals("bulk-user-$index", sample.userText)
            assertEquals("bulk-reply-$index", sample.herText)
            assertEquals(batch, sample.scenario)
            assertEquals(listOf("bulk", "tag-$index"), sample.tags)
            assertEquals(1_710_000_000_000L + index, sample.createdAt)
            assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, sample.reviewStatus)
            assertEquals(HER_SAMPLE_CLASS_UNKNOWN, sample.sampleClass)
            assertEquals(HER_PRIVACY_UNKNOWN, sample.privacyStatus)
        }
        assertEquals(120, imported.dialogueSamples.map { PrologueHerMigration.sampleKey(it) }.distinct().size)

        imported.dialogueSamples.forEach { sample ->
            assertTrue("classify ${sample.id}", coordinator.classifyCharacterSample(
                access = access,
                characterInstanceId = access.characterInstanceId,
                sampleId = sample.id,
                sampleClass = HER_SAMPLE_CLASS_PRIVATE,
                privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
            ) is HerStateCommitResult.Committed)
        }
        (1..120).forEach { index ->
            val status = if (index <= 60) HER_SAMPLE_REVIEW_APPROVED else HER_SAMPLE_REVIEW_REJECTED
            assertTrue("review bulk-$index", coordinator.reviewCharacterSample(
                access = access,
                characterInstanceId = access.characterInstanceId,
                sampleId = "bulk-$index",
                decision = status,
                basis = "bulk review $status"
            ) is HerStateCommitResult.Committed)
        }
        val reloaded = PrologueHerStateCoordinator(storage)
        assertTrue(reloaded.load() is HerStateReadResult.Success)
        val afterRestart = snapshot(reloaded)
        assertEquals(120, afterRestart.dialogueSamples.size)
        assertEquals(120, afterRestart.sampleEvidence.size)
        assertEquals(60, afterRestart.dialogueSamples.count { it.reviewStatus == HER_SAMPLE_REVIEW_APPROVED })
        assertEquals(60, afterRestart.dialogueSamples.count { it.reviewStatus == HER_SAMPLE_REVIEW_REJECTED })
        assertEquals(120, afterRestart.dialogueSamples.count { it.provenanceEvidenceId != null })
        val sample120 = afterRestart.dialogueSamples.first { it.id == "bulk-120" }
        assertEquals("bulk-user-120", sample120.userText)
        assertEquals("bulk-reply-120", sample120.herText)
        assertEquals(listOf("bulk", "tag-120"), sample120.tags)
        val reloadedAccess = localAccess(reloaded)
        val policy = PrologueHerSamplePolicy()
        val approvedSample = afterRestart.dialogueSamples.first { it.id == "bulk-1" }
        val rejectedSample = afterRestart.dialogueSamples.first { it.id == "bulk-120" }
        assertTrue(policy.isEligibleForInjection(afterRestart, reloadedAccess, approvedSample))
        assertFalse(policy.isEligibleForInjection(afterRestart, reloadedAccess, rejectedSample))
        val retrieved = PrologueHerRetrieval.selectSamples(
            afterRestart, reloadedAccess, "bulk-user-1", HerDecision(), null
        )
        assertTrue(retrieved.isNotEmpty())
        assertTrue(retrieved.all { it.reviewStatus == HER_SAMPLE_REVIEW_APPROVED })
        assertFalse(retrieved.any { it.id == "bulk-120" })
    }

    private suspend fun importSample(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        id: String,
        userText: String,
        herText: String
    ): HerDialogueSample {
        val parsed = PrologueHerSampleImport.parseJsonl(
            """{"id":"$id","userText":"$userText","herText":"$herText","source":"manual","reviewStatus":"approved"}"""
        ).single()
        assertEquals(HER_SAMPLE_SOURCE_JSONL, parsed.source)
        assertTrue(coordinator.updateCharacterSamples(access, access.characterInstanceId, "import") {
            it + parsed
        } is HerStateCommitResult.Committed)
        return parsed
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
