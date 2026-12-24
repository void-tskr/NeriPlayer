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
    fun `export v4 preserves memory revision history while downgrading imported sources`() = runTest {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val private = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val memory = HerMemory(
            id = "exported-memory",
            content = "当前内容",
            scopeId = private.id,
            sourceMessageIds = listOf("external-source"),
            provenanceStatus = HER_PROVENANCE_APPROXIMATE,
            userConfirmed = true
        )
        val state = base.copy(
            memories = listOf(memory),
            memoryRevisions = listOf(
                memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create"),
                memory.copy(content = "旧内容").toMemoryRevision(HER_MEMORY_REVISION_ACTION_UPDATE, 2L, "update")
            )
        )
        val zip = java.io.ByteArrayOutputStream()
        assertTrue(PrologueHerStore.exportZip(null, state, zip))
        val imported = PrologueHerStore.importZip(
            null,
            java.io.ByteArrayInputStream(zip.toByteArray())
        ) ?: error("import failed")

        assertEquals(HER_SCHEMA_VERSION, imported.schemaVersion)
        val importedMemory = imported.memories.single()
        assertEquals("exported-memory", importedMemory.id)
        assertEquals("当前内容", importedMemory.content)
        assertTrue(importedMemory.userConfirmed)
        assertEquals(HER_PROVENANCE_UNAVAILABLE, importedMemory.provenanceStatus)
        assertEquals(listOf("external-source"), importedMemory.sourceMessageIds)
        assertEquals(2, imported.memoryRevisions.size)
        assertEquals(listOf("create", "update"), imported.memoryRevisions.map { it.action })
        assertTrue(imported.memoryRevisions.all { it.provenanceStatus == HER_PROVENANCE_UNAVAILABLE })
        assertTrue(imported.memoryExtractionCursors.isEmpty())
    }

    @Test
    fun `old export without memory revisions gets an import baseline and no verified source`() = runTest {
        val file = HerExportFile(
            exportVersion = 3,
            data = HerExportData(
                memories = listOf(
                    HerExportMemory(
                        kind = "fact",
                        content = "旧导出记忆",
                        importance = 3,
                        occurredAt = null,
                        confidence = 1f,
                        userConfirmed = true,
                        createdAt = 1L,
                        updatedAt = 2L
                    )
                )
            )
        )
        val imported = PrologueHerExportMapper.fromExport(file)
        val memory = imported.memories.single()
        assertEquals(HER_PROVENANCE_UNKNOWN, memory.provenanceStatus)
        assertEquals(1, imported.memoryRevisions.size)
        assertEquals(HER_MEMORY_REVISION_ACTION_IMPORT_BASELINE, imported.memoryRevisions.single().action)
        assertEquals(memory.id, imported.memoryRevisions.single().memoryId)
        assertEquals("旧导出记忆", imported.memoryRevisions.single().content)
    }

    @Test
    fun `export allowlist excludes identity permissions and quarantine while keeping scope map`() {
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
        assertFalse(json.contains("provenanceEvidenceId"))
        assertFalse(json.contains("quarantine"))
        assertFalse(json.contains("migrationAudits"))
        assertFalse(json.contains("quarantineId"))
    }

    @Test
    fun `export hides non-visible proactive messages and import resets visibility`() {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val messages = listOf(
            HerChatMessage(id = "m-normal", role = "user", content = "normal", scopeId = scope.id),
            HerChatMessage(
                id = "m-sent", role = "assistant", content = "sent", scopeId = scope.id,
                deliveryStatus = HerChatMessageDeliveryStatus.SENT
            ),
            HerChatMessage(
                id = "m-pending", role = "assistant", content = "pending", scopeId = scope.id,
                deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
                sourceActionIntentId = "act-hidden", outboxId = "out-hidden"
            ),
            HerChatMessage(
                id = "m-unknown", role = "assistant", content = "unknown", scopeId = scope.id,
                deliveryStatus = HerChatMessageDeliveryStatus.UNKNOWN
            ),
            HerChatMessage(
                id = "m-failed", role = "assistant", content = "failed", scopeId = scope.id,
                deliveryStatus = HerChatMessageDeliveryStatus.FAILED
            )
        )
        val exported = PrologueHerExportMapper.toExport(base.copy(messages = messages))
        assertEquals(listOf("m-normal", "m-sent"), exported.data.messages.map { it.id })
        val imported = PrologueHerExportMapper.fromExport(exported, base)
        assertEquals(2, imported.messages.size)
        assertTrue(imported.messages.all { it.deliveryStatus == HerChatMessageDeliveryStatus.NORMAL })
        assertTrue(imported.messages.all { it.sourceActionIntentId == null && it.outboxId == null })
    }

}
