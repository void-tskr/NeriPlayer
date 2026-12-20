package com.dsh.unzip.ui.her

import com.google.gson.Gson
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerExportDtoTest {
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
