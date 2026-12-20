package com.dsh.unzip.ui.her

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerMigrationTest {
    @Test
    fun `invalid json throws instead of returning empty state`() {
        assertThrows(IllegalArgumentException::class.java) {
            PrologueHerMigration.parseState("{broken")
        }
    }

    @Test
    fun `non object root throws`() {
        assertThrows(IllegalArgumentException::class.java) {
            PrologueHerMigration.parseState("[]")
        }
    }

    @Test
    fun `raw parse preserves schema before migration`() {
        val raw = PrologueHerMigration.parseStateRaw(Gson().toJson(HerState(schemaVersion = 1)))

        assertEquals(1, raw.schemaVersion)
    }

    @Test
    fun `parse state migrates to current schema`() {
        val state = PrologueHerMigration.parseState(Gson().toJson(HerState(schemaVersion = 1)))

        assertEquals(HER_STAGE3A_SCHEMA_VERSION, state.schemaVersion)
    }

    @Test
    fun `schema 2 migration creates local owner and legacy pending qq binding`() {
        val old = HerState(
            schemaVersion = 2,
            settings = HerSettings(qq = HerQQConfig(ownerOpenId = "legacy-openid"))
        )

        val migrated = PrologueHerMigration.migrate(old)

        assertEquals(4, migrated.schemaVersion)
        assertTrue(migrated.characterInstanceId.isNotBlank())
        assertTrue(migrated.identity.ownerUserId != null)
        assertTrue(migrated.identity.scopes.any { it.type == HER_SCOPE_TYPE_PRIVATE })
        assertTrue(migrated.identity.channels.any { it.channelType == HER_CHANNEL_LOCAL })
        assertTrue(migrated.identity.bindings.any { it.bindingStatus == HER_BINDING_ACTIVE })
        assertTrue(migrated.identity.bindings.any {
            it.bindingStatus == HER_BINDING_LEGACY_PENDING
        })
        assertTrue(migrated.identity.bindings.none {
            it.bindingStatus == HER_BINDING_ACTIVE &&
                migrated.identity.channels.first { channel -> channel.id == it.channelId }
                    .channelType == HER_CHANNEL_QQ_PRIVATE
        })
    }

    @Test
    fun `local identity bootstrap is idempotent`() {
        val once = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val twice = PrologueHerIdentityBootstrap.ensureLocalIdentity(once)

        assertEquals(once.characterInstanceId, twice.characterInstanceId)
        assertEquals(once.identity.ownerUserId, twice.identity.ownerUserId)
        assertEquals(once.identity.bindings.size, twice.identity.bindings.size)
        assertEquals(once.identity.scopes.size, twice.identity.scopes.size)
        assertEquals(once.identity.globalEpoch, twice.identity.globalEpoch)
    }
}
