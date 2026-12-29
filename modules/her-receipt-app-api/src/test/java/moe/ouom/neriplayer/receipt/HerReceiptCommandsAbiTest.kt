package moe.ouom.neriplayer.receipt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HerReceiptCommandsAbiTest {
    private val commands = listOf(
        UpdateHerSettings::class.java, UpdateHerPersona::class.java, RevokeHerBinding::class.java,
        CreateHerQqPairingSession::class.java, RedeemHerQqPairing::class.java,
        ConfirmHerQqPendingBinding::class.java, RequestHerQqOutboxDispatch::class.java,
        RequestHerLocalDispatch::class.java, RecoverHerQqDispatch::class.java,
        AddHerMemory::class.java, UpdateHerMemory::class.java, ConfirmHerMemory::class.java,
        RevokeHerMemory::class.java, EraseHerMemory::class.java, UpsertHerDiary::class.java,
        RecordHerSelfVersion::class.java, RecordHerReflection::class.java,
        SetHerOutreachOptOut::class.java, SetHerBehaviorEnabled::class.java,
        ReviewHerUnknownByOwner::class.java, RestoreHerFromBackup::class.java,
        SetHerMessageDraft::class.java
    )

    @Test
    fun `typed commands do not expose raw security or delivery truth types`() {
        val forbidden = listOf(
            "HerReceiptEvidence", "HerDispatchBinding", "HerTicketRedeemPort", "HerQqTokenSource",
            "HerState", "HerQqOutboxRecord", "HerExecutionCapability", "HerTransportObservationV2",
            "HerHostLease", "HerReceiptEvidenceV2"
        )
        for (command in commands) {
            for (field in command.declaredFields) {
                val typeName = field.type.name
                assertFalse("$command exposes forbidden ${field.name}:$typeName", forbidden.any { typeName.contains(it) })
            }
            assertTrue(command.simpleName.endsWith("HerReceiptCommand") || command.name.contains("Her"))
        }
    }
}
