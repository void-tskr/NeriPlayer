package com.dsh.unzip.ui.her

import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerExportDtoTest {
    @Test
    fun `export to import roundtrip downgrades approved sample and drops evidence`() = runTest {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val private = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "exported-sample",
            userText = "u",
            herText = "h",
            characterInstanceId = base.characterInstanceId,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS,
            scopeId = private.id,
            reviewStatus = HER_SAMPLE_REVIEW_APPROVED,
            reviewedAt = 1L,
            reviewedBy = "owner",
            reviewBasis = "approved before export",
            provenanceStatus = HER_PROVENANCE_VERIFIED,
            provenanceEvidenceId = "ev-export"
        )
        val state = base.copy(
            persona = HerPersona(name = "导入角色"),
            messages = listOf(HerChatMessage(content = "导出消息")),
            memories = listOf(HerMemory(content = "导出记忆")),
            dialogueSamples = listOf(sample),
            sampleEvidence = listOf(
                HerSampleProvenanceEvidence(
                    evidenceId = "ev-export",
                    sampleId = sample.id,
                    characterInstanceId = base.characterInstanceId,
                    scopeId = private.id,
                    sourceType = HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION,
                    sourceRef = "create",
                    contentSha256 = sampleContentSha256(sample),
                    createdAt = 1L,
                    createdBy = "owner"
                )
            )
        )
        val zip = java.io.ByteArrayOutputStream()
        assertTrue(PrologueHerStore.exportZip(null, state, zip))
        val imported = PrologueHerStore.importZip(
            null,
            java.io.ByteArrayInputStream(zip.toByteArray())
        ) ?: error("import failed")

        assertEquals("导入角色", imported.persona.name)
        assertEquals(1, imported.messages.size)
        assertEquals(1, imported.memories.size)
        val importedSample = imported.dialogueSamples.single()
        assertEquals("u", importedSample.userText)
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, importedSample.sampleClass)
        assertEquals(HER_PRIVACY_UNKNOWN, importedSample.privacyStatus)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, importedSample.reviewStatus)
        assertEquals(HER_SAMPLE_SOURCE_IMPORT, importedSample.source)
        assertEquals(HER_PROVENANCE_UNKNOWN, importedSample.provenanceStatus)
        assertEquals(null, importedSample.provenanceEvidenceId)
        assertTrue(imported.sampleEvidence.isEmpty())
        val access = (
            resolveScopeInState(
                imported,
                imported.characterInstanceId,
                HER_CHANNEL_LOCAL,
                HER_LOCAL_EXTERNAL_ID
            ) as HerScopeResolution.Granted
            ).access
        assertFalse(PrologueHerSamplePolicy().isEligibleForInjection(imported, access, importedSample))
    }

    @Test
    fun `export allowlist excludes identity permissions scopes and quarantine`() {
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(
                persona = HerPersona(name = "导出角色"),
                messages = listOf(HerChatMessage(content = "可导出内容")),
                quarantine = listOf(
                    HerQuarantineRecord(
                        originalType = "message",
                        originalId = "q",
                        originalJson = "{}",
                        reason = "test"
                    )
                )
            )
        )
        val json = Gson().toJson(PrologueHerExportMapper.toExport(state))

        assertTrue(json.contains("导出角色"))
        assertTrue(json.contains("可导出内容"))
        assertFalse(json.contains("ownerUserId"))
        assertFalse(json.contains("characterInstanceId"))
        assertFalse(json.contains("externalAccountId"))
        assertFalse(json.contains("channelId"))
        assertFalse(json.contains("scopeId"))
        assertFalse(json.contains("quarantine"))
        assertFalse(json.contains("migrationAudits"))
        assertFalse(json.contains("quarantineId"))
    }
}
