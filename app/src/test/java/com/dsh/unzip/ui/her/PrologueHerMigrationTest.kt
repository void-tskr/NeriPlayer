package com.dsh.unzip.ui.her

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

        assertEquals(HER_SCHEMA_VERSION, state.schemaVersion)
    }
}
