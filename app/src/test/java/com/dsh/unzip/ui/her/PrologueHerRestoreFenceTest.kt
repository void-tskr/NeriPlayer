package com.dsh.unzip.ui.her

import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerRestoreFenceTest {
    @Test
    fun `restore fences epoch sanitizes trusted delivery fields and preserves non delivery state`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val oldEpoch = state0.identity.globalEpoch
        val restored = state0.copy(
            persona = state0.persona.copy(name = "restored-persona"),
            qqOutbox = listOf(
                HerQqOutboxRecord(
                    idempotencyKey = "import-outbox",
                    targetKind = "private",
                    targetId = "target-1",
                    content = "hello",
                    status = HER_QQ_OUTBOX_STATUS_SENT,
                    externalMessageId = "platform-message-1",
                    sentAt = 123L,
                    sourceActionIntentId = "act-1"
                )
            ),
            messages = listOf(
                HerChatMessage(
                    id = "assistant-message",
                    role = "assistant",
                    content = "hello",
                    deliveryStatus = HerChatMessageDeliveryStatus.SENT,
                    externalMessageId = "platform-message-1",
                    sourceActionIntentId = "act-1"
                ),
                HerChatMessage(id = "inbound", role = "user", content = "preserved", source = "qq")
            )
        )
        val result = coordinator.restoreWithFence(
            access = access,
            reason = "test-restore",
            newState = restored,
            expectedRevision = state0.stateRevision,
            backupPrefix = null
        )
        assertTrue(result is HerStateCommitResult.Committed)
        val committed = (result as HerStateCommitResult.Committed).state
        assertEquals(oldEpoch + 1L, committed.identity.globalEpoch)
        assertEquals("restored-persona", committed.persona.name)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, committed.qqOutbox.single().status)
        assertNull(committed.qqOutbox.single().externalMessageId)
        assertNull(committed.qqOutbox.single().sentAt)
        val assistant = committed.messages.first { it.id == "assistant-message" }
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, assistant.deliveryStatus)
        assertNull(assistant.externalMessageId)
        assertNull(assistant.sourceActionIntentId)
        val inbound = committed.messages.first { it.id == "inbound" }
        assertEquals("preserved", inbound.content)
        assertNull(storage.marker)
    }

    @Test
    fun `restore refuses unresolved in flight state without closing the gate`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val unresolved = state0.copy(
            qqOutbox = listOf(
                HerQqOutboxRecord(
                    idempotencyKey = "inflight",
                    targetKind = "private",
                    targetId = "target-1",
                    content = "hello",
                    status = HER_QQ_OUTBOX_STATUS_SENDING
                )
            )
        )
        val result = coordinator.restoreWithFence(
            access = access,
            reason = "must-refuse",
            newState = unresolved,
            backupPrefix = null
        )
        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals("restore_requires_recovery", (result as HerStateCommitResult.PermissionDenied).reason)
        assertTrue(storage.savedStates.isEmpty())
        // Gate is re-opened after a pre-marker refusal: a subsequent valid restore succeeds.
        val retry = coordinator.restoreWithFence(
            access = access,
            reason = "retry",
            newState = state0.copy(persona = state0.persona.copy(name = "retry")),
            backupPrefix = null
        )
        assertTrue(retry is HerStateCommitResult.Committed)
    }

    @Test
    fun `marker write failure aborts before epoch and reopens admission gate`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        storage.failMarker = true
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val result = coordinator.restoreWithFence(
            access = access,
            reason = "marker-fail",
            newState = state0.copy(persona = state0.persona.copy(name = "no-commit")),
            backupPrefix = null
        )
        assertTrue(result is HerStateCommitResult.PersistFailed)
        assertNull(storage.marker)
        val after = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(state0.identity.globalEpoch, after.identity.globalEpoch)
        storage.failMarker = false
        val retry = coordinator.restoreWithFence(
            access = access,
            reason = "marker-fixed",
            newState = state0.copy(persona = state0.persona.copy(name = "committed")),
            backupPrefix = null
        )
        assertTrue(retry is HerStateCommitResult.Committed)
    }

    @Test
    fun `state commit failure after marker keeps gate closed and restart fails closed`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        storage.failSave = true
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val failed = coordinator.restoreWithFence(
            access = access,
            reason = "save-fail",
            newState = state0.copy(persona = state0.persona.copy(name = "not-committed")),
            backupPrefix = null
        )
        assertTrue(failed is HerStateCommitResult.PersistFailed)
        assertNotNull(storage.marker)
        assertTrue(storage.marker!!.stateEpoch > state0.identity.globalEpoch)
        val second = coordinator.restoreWithFence(
            access = access,
            reason = "blocked",
            newState = state0,
            backupPrefix = null
        )
        assertTrue(second is HerStateCommitResult.PermissionDenied)
        // Restart: marker exists while loaded State epoch is still old -> fail closed.
        val restarted = PrologueHerStateCoordinator(storage)
        val loaded = restarted.snapshot() as HerStateReadResult.Success
        assertEquals(state0.identity.globalEpoch, loaded.state.identity.globalEpoch)
        assertTrue(storage.marker != null)
        val restartedAccess = localAccess(restarted)
        val denied = restarted.restoreWithFence(
            access = restartedAccess,
            reason = "blocked",
            newState = loaded.state,
            backupPrefix = null
        )
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
        assertEquals("restore_fence_closed", (denied as HerStateCommitResult.PermissionDenied).reason)
    }

    @Test
    fun `loaded State carrying marker epoch reconciles committed restore and reopens gate`() = runTest {
        val initial = bootstrap()
        val targetEpoch = initial.identity.globalEpoch + 1L
        val storage = FenceStorage(initial.copy(identity = initial.identity.copy(globalEpoch = targetEpoch)))
        storage.marker = HerRestoreFenceMarker(
            restoreId = "r1",
            phase = "STATE_COMMIT_INTENT",
            stateEpoch = targetEpoch,
            startedAt = 1L
        )
        val coordinator = PrologueHerStateCoordinator(storage)
        coordinator.load()
        assertNull(storage.marker)
        // A local owner mutation succeeds after reconciliation.
        val access = localAccess(coordinator)
        val updated = coordinator.updateWithAccess(access, reason = "recovered") { state, _ ->
            state.copy(memories = state.memories + HerMemory(content = "after-recovery"))
        }
        assertTrue(updated is HerStateCommitResult.Committed)
    }

    @Test
    fun `concurrent restores linearize to one epoch commit`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val results = (1..8).map { index ->
            async {
                coordinator.restoreWithFence(
                    access = access,
                    reason = "concurrent-$index",
                    newState = state0.copy(persona = state0.persona.copy(name = "p-$index")),
                    backupPrefix = null
                )
            }
        }.awaitAll()
        assertEquals(1, results.count { it is HerStateCommitResult.Committed })
        assertEquals(1, storage.savedStates.size)
    }


    @Test
    fun `forced restore first persists unresolved current attempts as unknown then commits sanitized state`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val unresolved = state0.copy(
            qqOutbox = listOf(
                HerQqOutboxRecord(
                    idempotencyKey = "forced", targetKind = "private", targetId = "target",
                    content = "maybe sent", status = HER_QQ_OUTBOX_STATUS_SENDING
                )
            )
        )
        // Seed current unresolved attempt without using a Ticket (simulates unresolved State at restart).
        assertTrue(coordinator.replace(access, "seed-unresolved", unresolved) is HerStateCommitResult.Committed)
        storage.savedStates.clear()
        val access2 = localAccess(coordinator)
        val beforeRestore = (coordinator.snapshot() as HerStateReadResult.Success).state
        val restored = beforeRestore.copy(
            persona = state0.persona.copy(name = "forced-restored")
        )
        val result = coordinator.restoreWithFence(
            access = access2,
            reason = "forced-restore",
            newState = restored,
            backupPrefix = null,
            force = true
        )
        assertTrue(result is HerStateCommitResult.Committed)
        // First persisted disposition must be UNKNOWN, never a synthetic SENT/FAILED.
        val disposition = storage.savedStates.first()
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, disposition.qqOutbox.single().status)
        assertEquals("restore_forced_disposition", disposition.qqOutbox.single().error)
        val committed = (result as HerStateCommitResult.Committed).state
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, committed.qqOutbox.single().status)
        assertEquals("forced-restored", committed.persona.name)
        assertEquals(beforeRestore.identity.globalEpoch + 1L, committed.identity.globalEpoch)
        assertNull(storage.marker)
    }

    @Test
    fun `default restore still refuses unresolved current attempts without force`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val unresolved = state0.copy(
            qqOutbox = listOf(
                HerQqOutboxRecord(
                    idempotencyKey = "default-refuse", targetKind = "private", targetId = "target",
                    content = "maybe sent", status = HER_QQ_OUTBOX_STATUS_SENDING
                )
            )
        )
        val seeded = coordinator.replace(access, "seed-current", unresolved)
        assertTrue(seeded is HerStateCommitResult.Committed)
        val access2 = localAccess(coordinator)
        val result = coordinator.restoreWithFence(
            access = access2, reason = "no-force",
            newState = (coordinator.snapshot() as HerStateReadResult.Success).state,
            backupPrefix = null
        )
        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals("restore_requires_recovery", (result as HerStateCommitResult.PermissionDenied).reason)
    }


    @Test
    fun `restore marker stages advance intent disposition epoch marker completion in order`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val unresolved = state0.copy(
            qqOutbox = listOf(
                HerQqOutboxRecord(
                    idempotencyKey = "phase-order", targetKind = "private", targetId = "target",
                    content = "maybe sent", status = HER_QQ_OUTBOX_STATUS_SENDING
                )
            )
        )
        assertTrue(coordinator.replace(access, "seed-phase-order", unresolved) is HerStateCommitResult.Committed)
        storage.savedStates.clear()
        val access2 = localAccess(coordinator)
        val before = (coordinator.snapshot() as HerStateReadResult.Success).state
        val result = coordinator.restoreWithFence(
            access = access2, reason = "phase-order",
            newState = before.copy(persona = state0.persona.copy(name = "phase-ok")),
            backupPrefix = null, force = true
        )
        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals("INTENT", storage.markerPhases[0])
        assertEquals("DISPOSITION", storage.markerPhases[1])
        assertTrue("EPOCH_MARKER" in storage.markerPhases)
        assertEquals("COMPLETED", storage.markerPhases.last())
        assertTrue(storage.markerPhases.indexOf("EPOCH_MARKER") < storage.markerPhases.indexOf("COMPLETED"))
    }


    @Test
    fun `owner can recover interrupted restore without restoring old ticket or success state`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val unresolved = state0.copy(
            qqOutbox = listOf(HerQqOutboxRecord(
                idempotencyKey = "interrupted", targetKind = "private", targetId = "target",
                content = "maybe sent", status = HER_QQ_OUTBOX_STATUS_SENDING
            ))
        )
        assertTrue(coordinator.replace(access, "seed-interrupted", unresolved) is HerStateCommitResult.Committed)
        storage.failSave = true
        storage.savedStates.clear()
        val access2 = localAccess(coordinator)
        val failed = coordinator.restoreWithFence(
            access = access2, reason = "interrupted",
            newState = unresolved.copy(persona = state0.persona.copy(name = "new")),
            backupPrefix = null, force = true
        )
        assertTrue(failed is HerStateCommitResult.PersistFailed)
        assertNotNull(storage.marker)
        storage.failSave = false
        val restarted = PrologueHerStateCoordinator(storage)
        val loaded = restarted.snapshot() as HerStateReadResult.Success
        val restartedAccess = localAccess(restarted)
        val recovered = restarted.recoverInterruptedRestore(restartedAccess)
        assertTrue(recovered is HerStateCommitResult.Committed)
        val committed = (recovered as HerStateCommitResult.Committed).state
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, committed.qqOutbox.single().status)
        assertEquals("restore_forced_disposition", committed.qqOutbox.single().error)
        assertEquals(storage.marker, null)
        val after = localAccess(restarted)
        assertTrue(restarted.updateWithAccess(after, reason = "post-recovery") { state, _ ->
            state.copy(memories = state.memories + HerMemory(content = "recovered"))
        } is HerStateCommitResult.Committed)
    }

    @Test
    fun `restore refuses host replay unresolved outbox even when state gate alone would allow`() = runTest {
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val state0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val outbox = HerQqOutboxRecord(
            id = "out-host",
            idempotencyKey = "idem-host",
            targetKind = "private",
            targetId = "target-host",
            content = "host",
            status = HER_QQ_OUTBOX_STATUS_UNKNOWN
        )
        assertTrue(
            coordinator.replace(access, "seed-host-outbox", state0.copy(qqOutbox = listOf(outbox)))
                is HerStateCommitResult.Committed
        )
        val freshAccess = localAccess(coordinator)
        val savesBeforeRestore = storage.savedStates.size
        val now = System.currentTimeMillis()
        val file = java.io.File.createTempFile("her-host-restore", ".bin")
        file.delete()
        fun writeFrame(writer: (java.io.DataOutputStream) -> Unit) {
            val body = java.io.ByteArrayOutputStream()
            val data = java.io.DataOutputStream(body)
            data.writeByte(3)
            writer(data)
            data.flush()
            val bytes = body.toByteArray()
            java.io.FileOutputStream(file, true).use { out ->
                val framed = java.io.DataOutputStream(out)
                framed.writeInt(bytes.size)
                framed.write(bytes)
            }
        }
        fun str(data: java.io.DataOutputStream, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            data.writeInt(bytes.size)
            data.write(bytes)
        }
        for (event in listOf("ISSUED", "REDEEMED")) {
            writeFrame { data ->
                str(data, event)
                str(data, "ticket-host")
                str(data, "attempt:host")
                str(data, "fp-host")
                str(data, "")
                data.writeLong(now)
                str(data, "")
                str(data, "out-host")
                str(data, "target-host")
                str(data, "scope-host")
                data.writeLong(1L)
            }
        }
        val key = "moe.ouom.neriplayer.receipt.host.journal.path"
        val previous = System.getProperty(key)
        System.setProperty(key, file.absolutePath)
        try {
            PrologueHerStateCoordinator.rotateProductionRuntimeForTest()
            val denied = coordinator.restoreWithFence(
                access = freshAccess,
                reason = "host-replay-block",
                newState = state0.copy(persona = state0.persona.copy(name = "should-not-restore")),
                backupPrefix = null
            )
            assertTrue(denied is HerStateCommitResult.PermissionDenied)
            assertEquals("restore_requires_recovery", (denied as HerStateCommitResult.PermissionDenied).reason)
            assertEquals(savesBeforeRestore, storage.savedStates.size)
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
            PrologueHerStateCoordinator.rotateProductionRuntimeForTest()
            file.delete()
        }
    }

    @Test
    fun `ticket store restore admission is atomic and blocks old ticket redemption`() = runTest {
        val store = moe.ouom.neriplayer.receipt.HerDispatchTicketStore()
        assertTrue(store.tryBeginRestore())
        // Blocked store rejects redemption/completion and new issuance.
        assertFalse(store.tryBeginRestore())
        store.openAfterRestore()
        assertTrue(store.tryBeginRestore())
        assertEquals(0, store.clearForRestore())
        store.openAfterRestore()
        assertTrue(store.tryBeginRestore())
    }

    @Test
    fun `restore admission refuses while a consumed ticket is in settlement occupancy`() = runTest {
        val store = moe.ouom.neriplayer.receipt.HerDispatchTicketStore()
        val initial = bootstrap()
        val storage = FenceStorage(initial)
        val coordinator = PrologueHerStateCoordinator(storage, store)
        val access = localAccess(coordinator)
        val binding = moe.ouom.neriplayer.receipt.HerDispatchBinding(
            actionIntentId = "act-settle",
            outboxId = "out-settle",
            localMessageId = "msg-settle",
            targetId = "target-settle",
            scopeId = "scope-settle",
            dispatchRevision = 1L,
            content = "hello",
            targetKind = "private"
        )
        val ticket = store.issue(binding)
        assertNotNull(store.redeem(ticket) { _, _ -> true })
        val handle = store.beginSettlement(ticket)
        assertNotNull(handle)
        assertEquals(1, store.settlingCountForTest())
        val denied = coordinator.restoreWithFence(
            access = access,
            reason = "race-while-settling",
            newState = initial.copy(persona = initial.persona.copy(name = "should-not-commit")),
            backupPrefix = null
        )
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
        assertEquals("restore_requires_recovery", (denied as HerStateCommitResult.PermissionDenied).reason)
        assertEquals(initial.identity.globalEpoch, (coordinator.snapshot() as HerStateReadResult.Success).state.identity.globalEpoch)
        assertTrue(initial.persona.name == (coordinator.snapshot() as HerStateReadResult.Success).state.persona.name)
        assertTrue(store.finishSettlement(handle!!))
        val committed = coordinator.restoreWithFence(
            access = access,
            reason = "after-settlement-finish",
            newState = initial.copy(persona = initial.persona.copy(name = "restored")),
            backupPrefix = null
        )
        assertTrue(committed is HerStateCommitResult.Committed)
        val finalState = (committed as HerStateCommitResult.Committed).state
        assertEquals(initial.identity.globalEpoch + 1L, finalState.identity.globalEpoch)
        assertEquals("restored", finalState.persona.name)
        assertEquals(0, store.settlingCountForTest())
    }

    private fun bootstrap(): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private class FenceStorage(initial: HerState) : HerStateStorage {
        var state: HerState = initial
        var loadResult: HerStateReadResult = HerStateReadResult.Success(initial)
        var marker: HerRestoreFenceMarker? = null
        var failSave: Boolean = false
        var failMarker: Boolean = false
        val savedStates = mutableListOf<HerState>()
        val markerPhases = mutableListOf<String>()

        override suspend fun load(): HerStateReadResult = loadResult

        override suspend fun save(state: HerState): Result<Unit> {
            if (failSave) return Result.failure(IOException("injected save failure"))
            this.state = state
            loadResult = HerStateReadResult.Success(state)
            savedStates += state
            return Result.success(Unit)
        }

        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)

        override suspend fun writeRestoreFence(marker: HerRestoreFenceMarker): Result<Unit> {
            if (failMarker) return Result.failure(IOException("injected marker failure"))
            this.marker = marker
            markerPhases += marker.phase
            return Result.success(Unit)
        }

        override suspend fun readRestoreFence(): Result<HerRestoreFenceMarker?> = Result.success(marker)

        override suspend fun clearRestoreFence(): Result<Unit> {
            marker = null
            return Result.success(Unit)
        }
    }
}
