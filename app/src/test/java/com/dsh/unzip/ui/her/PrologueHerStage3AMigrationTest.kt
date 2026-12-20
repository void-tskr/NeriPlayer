package com.dsh.unzip.ui.her

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerStage3AMigrationTest {
    @Test
    fun `legacy local records migrate while qq records are quarantined`() {
        val base = legacyState()
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val qqChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_QQ_PRIVATE }
        val localMessage = HerChatMessage(
            id = "m-local",
            role = "user",
            content = "本地私聊",
            channelId = localChannel.id,
            conversationId = "c-local",
            scopeId = privateScope.id,
            source = "local"
        )
        val qqMessage = HerChatMessage(
            id = "m-qq",
            role = "user",
            content = "旧 QQ 记录",
            channelId = qqChannel.id,
            conversationId = "c-qq",
            scopeId = privateScope.id,
            source = "qq"
        )
        val orphan = HerChatMessage(
            id = "m-orphan",
            role = "user",
            content = "没有渠道",
            scopeId = privateScope.id,
            source = "local"
        )
        val localMemory = HerMemory(id = "mem-local", content = "本地记忆", sourceMessageIds = listOf(localMessage.id))
        val qqMemory = HerMemory(id = "mem-qq", content = "QQ 记忆", sourceMessageIds = listOf(qqMessage.id))
        val sample = HerDialogueSample(
            id = "sample-old",
            userText = "旧样本",
            herText = "旧回复",
            reviewStatus = "approved",
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            scopeId = privateScope.id,
            provenanceStatus = HER_PROVENANCE_VERIFIED
        )
        val state = base.copy(
            messages = listOf(localMessage, qqMessage, orphan),
            memories = listOf(localMemory, qqMemory),
            dialogueSamples = listOf(sample)
        )

        val migrated = PrologueHerLegacyMigration.migrate(state, migrationId = "mig-test", now = 100L)

        assertEquals(HER_STAGE3A_SCHEMA_VERSION, migrated.schemaVersion)
        assertEquals(HER_LEGACY_MIGRATION_VERSION, migrated.legacyMigrationVersion)
        assertEquals("mig-test", migrated.lastMigrationId)
        assertEquals(1, migrated.migrationAudits.size)
        assertEquals(HER_MIGRATION_STATUS_STATE_COMMITTED, migrated.migrationAudits.single().status)
        assertEquals(listOf("m-local"), migrated.messages.map { it.id })
        assertEquals(privateScope.id, migrated.messages.single().scopeId)
        assertTrue(migrated.memories.any { it.id == "mem-local" })
        assertFalse(migrated.memories.any { it.id == "mem-qq" })
        val qqQuarantine = migrated.quarantine.first {
            it.originalType == "message" && it.originalId == "m-qq"
        }
        assertEquals(HER_QUARANTINE_KIND_LEGACY_QQ, qqQuarantine.kind)
        assertTrue(migrated.quarantine.any {
            it.originalType == "message" && it.originalId == "m-orphan"
        })
        assertTrue(migrated.quarantine.any {
            it.originalType == "memory" && it.originalId == "mem-qq"
        })
        val migratedSample = migrated.dialogueSamples.single()
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, migratedSample.sampleClass)
        assertEquals("candidate", migratedSample.reviewStatus)
        assertEquals("", migratedSample.scopeId)
        assertEquals(migrated.characterInstanceId, migratedSample.characterInstanceId)
        assertNotEquals(HER_PROVENANCE_VERIFIED, migratedSample.provenanceStatus)
    }

    @Test
    fun `migration applies an exclusion target set and writes verifiable summary`() {
        val base = legacyState()
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val excludedMessage = HerChatMessage(
            id = "m-excluded",
            content = "目标",
            channelId = localChannel.id,
            conversationId = "c-excluded",
            scopeId = privateScope.id,
            source = "local"
        )
        val keptMessage = excludedMessage.copy(id = "m-kept", content = "保留")
        val state = base.copy(messages = listOf(excludedMessage, keptMessage))
        val exclusion = HerMigrationExclusionAudit(
            exclusionId = "ex-mig",
            migrationId = "mig-ex",
            originalType = "message",
            originalId = excludedMessage.id,
            exportFileSha256 = sha256Hex("export-sha".toByteArray(Charsets.UTF_8)),
            exportVerification = "verified",
            ownerConfirmedAt = 1L,
            reason = "capacity",
            targetRecordKeys = listOf("message:${excludedMessage.id}")
        )

        val migrated = PrologueHerLegacyMigration.migrate(
            state,
            migrationId = "mig-ex",
            now = 100L,
            exclusions = listOf(exclusion)
        )

        assertEquals(listOf("m-kept"), migrated.messages.map { it.id })
        assertEquals(listOf("ex-mig"), migrated.migrationAudits.single().exclusionIds)
        assertEquals(exclusion.targetSetSha256, migrated.migrationAudits.single().excludedTargetSetSha256)
        assertEquals(
            HER_EXCLUSION_TARGET_FULLY_APPLIED,
            verifyExclusionTargetSet(
                migrated,
                exclusion,
                state,
                "export-sha".toByteArray(Charsets.UTF_8)
            )
        )
    }

    @Test
    fun `two legacy qq groups migrate only to their one-to-one scopes`() {
        val base = legacyState()
        val character = base.characterInstanceId
        val scopeA = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = character, externalGroupId = "g-a")
        val scopeB = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = character, externalGroupId = "g-b")
        val channelA = HerChannel(characterInstanceId = character, channelType = HER_CHANNEL_QQ_GROUP, externalAccountId = "g-a")
        val channelB = HerChannel(characterInstanceId = character, channelType = HER_CHANNEL_QQ_GROUP, externalAccountId = "g-b")
        val messageA = HerChatMessage(id = "ma", content = "A", channelId = channelA.id, source = "group")
        val messageB = HerChatMessage(id = "mb", content = "B", channelId = channelB.id, source = "group")
        val state = base.copy(
            identity = base.identity.copy(
                scopes = base.identity.scopes + listOf(scopeA, scopeB),
                channels = base.identity.channels + listOf(channelA, channelB)
            ),
            messages = listOf(messageA, messageB)
        )

        val migrated = PrologueHerLegacyMigration.migrate(state, migrationId = "mig-group", now = 1L)

        assertEquals(scopeA.id, migrated.messages.first { it.id == "ma" }.scopeId)
        assertEquals(scopeB.id, migrated.messages.first { it.id == "mb" }.scopeId)
        assertTrue(migrated.quarantine.none { it.originalType == "message" })
    }

    @Test
    fun `empty externalGroupId scope cannot capture a qq group`() {
        val base = legacyState()
        val character = base.characterInstanceId
        val generic = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = character, externalGroupId = null)
        val channel = HerChannel(characterInstanceId = character, channelType = HER_CHANNEL_QQ_GROUP, externalAccountId = "g-real")
        val message = HerChatMessage(id = "m-generic", content = "group", channelId = channel.id, source = "group")
        val state = base.copy(
            identity = base.identity.copy(
                scopes = base.identity.scopes + generic,
                channels = base.identity.channels + channel
            ),
            messages = listOf(message)
        )

        val migrated = PrologueHerLegacyMigration.migrate(state, migrationId = "mig-generic", now = 1L)

        assertFalse(migrated.messages.any { it.id == "m-generic" })
        assertTrue(migrated.quarantine.any {
            it.originalType == "message" && it.originalId == "m-generic"
        })
    }

    @Test
    fun `duplicate candidate group scopes fail closed`() {
        val base = legacyState()
        val character = base.characterInstanceId
        val first = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = character, externalGroupId = "g-dup")
        val second = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = character, externalGroupId = "g-dup")
        val channel = HerChannel(characterInstanceId = character, channelType = HER_CHANNEL_QQ_GROUP, externalAccountId = "g-dup")
        val message = HerChatMessage(id = "m-dup", content = "group", channelId = channel.id, source = "group")
        val state = base.copy(
            identity = base.identity.copy(
                scopes = base.identity.scopes + listOf(first, second),
                channels = base.identity.channels + channel
            ),
            messages = listOf(message)
        )

        val migrated = PrologueHerLegacyMigration.migrate(state, migrationId = "mig-dup", now = 1L)

        assertFalse(migrated.messages.any { it.id == "m-dup" })
        assertTrue(migrated.quarantine.any { it.reason == "ambiguous_group_scope" })
    }

    @Test
    fun `group channel identity conflict fails closed`() {
        val base = legacyState()
        val character = base.characterInstanceId
        val scope = HerScope(type = HER_SCOPE_TYPE_GROUP, characterInstanceId = character, externalGroupId = "g-one")
        val channel = HerChannel(characterInstanceId = character, channelType = HER_CHANNEL_QQ_GROUP, externalAccountId = "g-two")
        val message = HerChatMessage(id = "m-conflict", content = "group", channelId = channel.id, source = "group")
        val state = base.copy(
            identity = base.identity.copy(
                scopes = base.identity.scopes + scope,
                channels = base.identity.channels + channel
            ),
            messages = listOf(message)
        )

        val migrated = PrologueHerLegacyMigration.migrate(state, migrationId = "mig-conflict", now = 1L)

        assertFalse(migrated.messages.any { it.id == "m-conflict" })
        assertTrue(migrated.quarantine.any {
            it.originalType == "message" && it.originalId == "m-conflict"
        })
    }

    @Test
    fun `legacy state revision and global epoch advance once`() {
        val base = legacyState()
        val migrated = PrologueHerLegacyMigration.migrate(base, migrationId = "mig-rev", now = 100L)
        assertEquals(base.stateRevision + 1, migrated.stateRevision)
        assertEquals(base.identity.globalEpoch + 1, migrated.identity.globalEpoch)
        assertTrue(migrated.identity.bindings.any { it.bindingStatus == HER_BINDING_LEGACY_PENDING })
    }

    @Test
    fun `duplicate character scope is rejected fail closed`() {
        val base = legacyState()
        val characterScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_CHARACTER }
        val duplicate = characterScope.copy(id = "chr-scope-duplicate")
        val broken = base.copy(identity = base.identity.copy(scopes = base.identity.scopes + duplicate))
        val result = runCatching { PrologueHerIdentityBootstrap.ensureLocalIdentity(broken) }
        assertTrue(result.isFailure)
    }

    private fun legacyState(): HerState {
        val ownerSeed = HerState(
            schemaVersion = 3,
            legacyMigrationVersion = 0,
            settings = HerSettings(qq = HerQQConfig(ownerOpenId = "qq-owner"))
        )
        return PrologueHerIdentityBootstrap.ensureLocalIdentity(ownerSeed, now = 1L)
    }
}
