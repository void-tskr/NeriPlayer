package com.dsh.unzip.ui.her

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real AES-GCM test cipher; production still uses Android Keystore PrologueHerCrypto. */
private class AesGcmTestCipher : PrologueHerCipher {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain)
        return byteArrayOf(iv.size.toByte()) + iv + encrypted
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        val ivLength = blob[0].toInt() and 0xFF
        val iv = blob.copyOfRange(1, 1 + ivLength)
        val encrypted = blob.copyOfRange(1 + ivLength, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrologueHerMemoryDiagnosticsStoreTest {
    private lateinit var context: Application
    private lateinit var cipher: AesGcmTestCipher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cipher = AesGcmTestCipher()
        PrologueHerDebugStore.cipher = cipher
        PrologueHerDebugStore.fileDeleter = { it.delete() }
        PrologueHerDebugStore.writeGate = null
        runBlocking {
            PrologueHerDebugStore.clear(context)
            PrologueHerMemoryTrace.clear()
            PrologueHerMemoryReflex.clear()
        }
        PrologueHerDebugStore.writeGate = null
    }

    @After
    fun tearDown() {
        PrologueHerDebugStore.cipher = PrologueHerCrypto
        PrologueHerDebugStore.fileDeleter = { it.delete() }
        PrologueHerDebugStore.writeGate = null
        runBlocking {
            PrologueHerMemoryTrace.clear()
            PrologueHerMemoryReflex.clear()
        }
    }

    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun localAccess(state: HerState): HerAccessContext = (
        resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access

    private fun diagnosticTrace(
        traceId: String,
        scopeId: String,
        memoryId: String,
        content: String,
        messageIds: List<String> = emptyList(),
        startedAt: Long = 1_000L
    ): HerDebugTrace = HerDebugTrace(
        traceId = traceId,
        startedAt = startedAt,
        finishedAt = startedAt + 100L,
        channel = "local",
        status = "completed",
        scopeId = scopeId,
        accessChannelType = HER_CHANNEL_LOCAL,
        accessGranted = true,
        recall = HerDebugRecall(
            memories = listOf(
                HerMemory(
                    id = memoryId, content = content, scopeId = scopeId,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            )
        ),
        recallAudit = HerRecallAudit(
            retrievalExecuted = true, keywordUsed = true,
            recalledMemories = 1,
            memoryHits = listOf(HerRecallMemoryHit(memoryId, scopeId, HER_MEMORY_LAYER_L1, 3, 0.8f, 1.2f))
        ),
        usedMemoryIds = listOf(memoryId),
        contextMessageIds = messageIds
    )

    @Test
    fun `diagnostic traces are encrypted scope filtered correlated and erased idempotently`() = runBlocking {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val otherScope = "other-private-scope"
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + HerScope(
                id = otherScope, type = HER_SCOPE_TYPE_PRIVATE,
                characterInstanceId = base.characterInstanceId,
                ownerUserId = base.identity.ownerUserId
            ))
        )
        val access = localAccess(state)
        val otherAccess = HerAccessContext(
            characterInstanceId = base.characterInstanceId,
            channelId = access.channelId,
            scopeId = otherScope,
            grants = listOf(HerScopeGrant(otherScope, setOf(HER_SCOPE_CAPABILITY_READ)))
        )
        val traceA = diagnosticTrace(
            "trace-store-a", scope, "mem-target", "SECRET-DIAGNOSTIC-CONTENT-A"
        )
        val traceB = diagnosticTrace(
            "trace-store-b", otherScope, "mem-other", "OTHER-SCOPE-DIAGNOSTIC-CONTENT-B",
            startedAt = 2_000L
        )
        assertTrue(PrologueHerDebugStore.record(context, traceA).isSuccess)
        assertTrue(PrologueHerDebugStore.record(context, traceB).isSuccess)

        val debugDir = File(File(context.filesDir, "her"), "debug")
        val encryptedFiles = debugDir.listFiles()?.filter { it.isFile && it.name.endsWith(".enc") }.orEmpty()
        assertEquals(2, encryptedFiles.size)
        encryptedFiles.forEach { file ->
            val raw = file.readBytes().toString(Charsets.UTF_8)
            assertFalse("plaintext leaked in ${file.name}", raw.contains("SECRET-DIAGNOSTIC-CONTENT-A"))
            assertFalse("plaintext leaked in ${file.name}", raw.contains("OTHER-SCOPE-DIAGNOSTIC-CONTENT-B"))
            assertFalse("plaintext leaked in ${file.name}", raw.contains("mem-target"))
        }

        val localList = PrologueHerDebugStore.listForAccess(context, access)
        assertEquals(listOf("trace-store-a"), localList.map { it.traceId })
        assertEquals(scope, localList.single().scopeId)
        val otherList = PrologueHerDebugStore.listForAccess(context, otherAccess)
        assertEquals(listOf("trace-store-b"), otherList.map { it.traceId })
        assertNotNull(PrologueHerDebugStore.loadForAccess(context, "trace-store-a", access))
        assertNull(PrologueHerDebugStore.loadForAccess(context, "trace-store-b", access))
        assertNull(PrologueHerDebugStore.loadForAccess(context, "trace-store-a", otherAccess))

        assertEquals(
            listOf("trace-store-a"),
            PrologueHerDebugStore.relatedTraces(context, access, "mem-target").map { it.traceId }
        )
        assertTrue(PrologueHerDebugStore.relatedTraces(context, access, "mem-other").isEmpty())
        assertTrue(PrologueHerDebugStore.relatedTraces(context, otherAccess, "mem-target").isEmpty())

        val uiLocal = buildHerMemoryRunTraceUi(traceA, state, access, now = 5_000L)
        assertNotNull(uiLocal)
        assertNull(buildHerMemoryRunTraceUi(traceA, state, otherAccess, now = 5_000L))

        // Real erase relation: memory ID removes the related trace and its stored prompt copies.
        val tombstone = HerMemoryErasureTombstone(
            scopeId = scope, memoryId = "mem-target", removedMemoryIds = listOf("mem-target")
        )
        assertTrue(PrologueHerDebugStore.eraseReferences(context, tombstone).isSuccess)
        assertTrue(PrologueHerDebugStore.listForAccess(context, access).isEmpty())
        assertEquals(listOf("trace-store-b"), PrologueHerDebugStore.listForAccess(context, otherAccess).map { it.traceId })
        assertTrue(PrologueHerDebugStore.eraseReferences(context, tombstone).isSuccess)
        assertEquals(listOf("trace-store-b"), PrologueHerDebugStore.listForAccess(context, otherAccess).map { it.traceId })

        // Source message erasure also removes a trace that carried that message context.
        val traceMessage = diagnosticTrace(
            "trace-store-message", scope, "mem-other-2", "MESSAGE-TRACE-SECRET",
            messageIds = listOf("source-message-1"), startedAt = 3_000L
        )
        assertTrue(PrologueHerDebugStore.record(context, traceMessage).isSuccess)
        val messageTombstone = HerMemoryErasureTombstone(
            scopeId = scope, memoryId = "other-memory", sourceMessageIds = listOf("source-message-1")
        )
        assertTrue(PrologueHerDebugStore.eraseReferences(context, messageTombstone).isSuccess)
        assertTrue(PrologueHerDebugStore.listForAccess(context, access).isEmpty())
        assertEquals(1, PrologueHerDebugStore.listForAccess(context, otherAccess).size)

        // L0 reflex and structured trace references are also cleared for that Scope.
        PrologueHerMemoryReflex.remember(scope, "REFLEX-SECRET-CONTENT", 1_000L)
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
            event = "retrieval_completed", scopeId = scope, memoryId = "mem-target",
            reasonCode = "ok", createdAt = 1_000L
        ))
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
            event = "retrieval_completed", scopeId = otherScope, memoryId = "mem-other",
            reasonCode = "ok", createdAt = 1_000L
        ))
        PrologueHerMemoryReflex.clearScope(scope)
        PrologueHerMemoryTrace.eraseReferences(tombstone)
        assertTrue(PrologueHerMemoryReflex.snapshot(scope, 1_000L).isEmpty())
        val remainingTrace = PrologueHerMemoryTrace.snapshot(access)
        assertTrue(remainingTrace.none { it.scopeId == scope && it.memoryId == "mem-target" })
        assertNotNull(PrologueHerMemoryTrace.snapshot(otherAccess).firstOrNull { it.scopeId == otherScope })
    }

    @Test
    fun `queued and delayed old traces are blocked by erasure barrier while other scope survives`() = runBlocking {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val access = localAccess(base)
        val foreignScope = "other-barrier-scope"

        // Queued trace has no start guard: only its recordAsync enqueue sequence
        // predates the barrier, proving queued old writes are dropped.
        val queued = diagnosticTrace(
            "trace-queued-old", scope, "mem-race", "QUEUED-OLD-SECRET", startedAt = 1_000L
        )
        val delayedOld = diagnosticTrace(
            "trace-delayed-old", scope, "mem-unrelated", "DELAYED-OLD-SECRET", startedAt = 2_000L
        )
        delayedOld.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence()
        val foreign = diagnosticTrace(
            "trace-foreign-kept", foreignScope, "mem-foreign", "FOREIGN-KEEP", startedAt = 3_000L
        )
        foreign.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence()
        assertTrue(PrologueHerDebugStore.record(context, foreign).isSuccess)

        val gateEntered = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        PrologueHerDebugStore.writeGate = { trace ->
            if (trace.traceId == "trace-queued-old") {
                gateEntered.complete(Unit)
                releaseGate.await()
            }
        }
        val queuedJob = PrologueHerDebugStore.recordAsync(context, queued)
        withTimeout(5_000L) { gateEntered.await() }

        val tombstone = HerMemoryErasureTombstone(
            scopeId = scope,
            memoryId = "mem-race",
            removedMemoryIds = listOf("mem-race"),
            removedEventIds = listOf("evt-erased"),
            removedProposalIds = listOf("prop-erased"),
            sourceMessageIds = listOf("src-erased")
        )
        val erased = PrologueHerDebugStore.eraseReferences(context, tombstone)
        assertTrue(erased.isSuccess)
        val report = erased.getOrThrow()
        assertEquals(1, report.preservedOtherScope)
        assertEquals(0, report.removedRelated)

        // Release the old queued write after erasure completed: it must be dropped.
        releaseGate.complete(Unit)
        queuedJob.join()
        // A trace created before erasure but recorded after it is also dropped.
        val delayedJob = PrologueHerDebugStore.recordAsync(context, delayedOld)
        delayedJob.join()

        // Stale State snapshots written after the barrier are blocked for every erased ID kind.
        val staleMemory = diagnosticTrace("trace-stale-memory", scope, "mem-race", "STALE-MEMORY", startedAt = 4_000L)
            .also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        val staleEvent = HerDebugTrace(
            traceId = "trace-stale-event", startedAt = 4_001L, scopeId = scope,
            usedEventIds = listOf("evt-erased"),
            writeGuardSequence = PrologueHerDebugStore.nextWriteSequence()
        )
        val staleProposal = HerDebugTrace(
            traceId = "trace-stale-proposal", startedAt = 4_002L, scopeId = scope,
            relatedProposalIds = listOf("prop-erased"),
            writeGuardSequence = PrologueHerDebugStore.nextWriteSequence()
        )
        val staleMessage = HerDebugTrace(
            traceId = "trace-stale-message", startedAt = 4_003L, scopeId = scope,
            relatedSourceMessageIds = listOf("src-erased"),
            writeGuardSequence = PrologueHerDebugStore.nextWriteSequence()
        )
        listOf(staleMemory, staleEvent, staleProposal, staleMessage).forEach { trace ->
            assertTrue(PrologueHerDebugStore.record(context, trace).isSuccess)
        }
        val newTrace = diagnosticTrace(
            "trace-after-erase-ok", scope, "mem-new", "NEW-SCOPE-CONTENT", startedAt = 4_004L
        ).also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        assertTrue(PrologueHerDebugStore.record(context, newTrace).isSuccess)

        val allTraces = PrologueHerDebugStore.list(context).map { it.traceId }.toSet()
        assertFalse(allTraces.contains("trace-queued-old"))
        assertFalse(allTraces.contains("trace-delayed-old"))
        assertFalse(allTraces.contains("trace-stale-memory"))
        assertFalse(allTraces.contains("trace-stale-event"))
        assertFalse(allTraces.contains("trace-stale-proposal"))
        assertFalse(allTraces.contains("trace-stale-message"))
        assertTrue(allTraces.contains("trace-after-erase-ok"))
        assertTrue(allTraces.contains("trace-foreign-kept"))
        assertEquals(listOf("trace-after-erase-ok"), PrologueHerDebugStore.listForAccess(context, access).map { it.traceId })
    }

    @Test
    fun `erasure and clear report delete failure and preserve other scope`() = runBlocking {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val access = localAccess(base)
        val foreignScope = "other-delete-scope"
        val target = diagnosticTrace("trace-del-target", scope, "mem-del", "DELETE-SECRET", startedAt = 1_100L)
            .also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        val foreign = diagnosticTrace("trace-del-foreign", foreignScope, "mem-other", "FOREIGN-KEEP", startedAt = 1_200L)
            .also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        assertTrue(PrologueHerDebugStore.record(context, target).isSuccess)
        assertTrue(PrologueHerDebugStore.record(context, foreign).isSuccess)

        PrologueHerDebugStore.fileDeleter = { file ->
            if (file.name.contains("--trace-del-target--")) false else file.delete()
        }
        val tombstone = HerMemoryErasureTombstone(
            scopeId = scope, memoryId = "mem-del", removedMemoryIds = listOf("mem-del")
        )
        val erased = PrologueHerDebugStore.eraseReferences(context, tombstone)
        assertTrue("delete false must fail erasure", erased.isFailure)
        val failure = erased.exceptionOrNull() as HerDebugErasureException
        assertTrue(failure.report.failures.any { it.contains("trace-del-target") })
        assertTrue(PrologueHerDebugStore.listForAccess(context, access).any { it.traceId == "trace-del-target" })
        assertTrue(PrologueHerDebugStore.list(context).any { it.traceId == "trace-del-foreign" })

        val clearFailed = PrologueHerDebugStore.clearForAccess(context, access)
        assertTrue("delete false must fail clearForAccess", clearFailed.isFailure)
        assertTrue(clearFailed.exceptionOrNull()?.message.orEmpty().contains("clear_scope"))
        assertTrue(PrologueHerDebugStore.listForAccess(context, access).any { it.traceId == "trace-del-target" })
        assertTrue(PrologueHerDebugStore.list(context).any { it.traceId == "trace-del-foreign" })

        PrologueHerDebugStore.fileDeleter = { it.delete() }
        assertTrue(PrologueHerDebugStore.clearForAccess(context, access).isSuccess)
        assertTrue(PrologueHerDebugStore.listForAccess(context, access).isEmpty())
        assertEquals(listOf("trace-del-foreign"), PrologueHerDebugStore.list(context).map { it.traceId })
    }

    @Test
    fun `unparseable target and legacy traces are conservatively removed while other scope is kept`() = runBlocking {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val access = localAccess(base)
        val foreignScope = "other-corrupt-scope"
        val target = diagnosticTrace("trace-corrupt-target", scope, "mem-corrupt", "CORRUPT-SECRET", startedAt = 1_300L)
            .also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        val foreign = diagnosticTrace("trace-corrupt-foreign", foreignScope, "mem-foreign", "FOREIGN-SECRET", startedAt = 1_301L)
            .also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        assertTrue(PrologueHerDebugStore.record(context, target).isSuccess)
        assertTrue(PrologueHerDebugStore.record(context, foreign).isSuccess)

        val dir = File(File(context.filesDir, "her"), "debug")
        val targetFile = dir.listFiles().orEmpty().first { it.name.contains("--trace-corrupt-target--") }
        val foreignFile = dir.listFiles().orEmpty().first { it.name.contains("--trace-corrupt-foreign--") }
        targetFile.writeBytes("not-a-valid-encrypted-trace".toByteArray())
        foreignFile.writeBytes("not-a-valid-encrypted-foreign-trace".toByteArray())
        val legacy = File(dir, "900--trace-corrupt-legacy--normal--completed.enc")
        legacy.writeBytes("not-a-valid-legacy-trace".toByteArray())

        val tombstone = HerMemoryErasureTombstone(scopeId = scope, memoryId = "mem-corrupt")
        val result = PrologueHerDebugStore.eraseReferences(context, tombstone)
        assertTrue(result.isSuccess)
        val report = result.getOrThrow()
        assertEquals(1, report.removedUnparseable)
        assertEquals(1, report.removedUnscoped)
        assertEquals(1, report.preservedOtherScope)
        assertFalse(targetFile.exists())
        assertFalse(legacy.exists())
        assertTrue(foreignFile.exists())
        assertEquals(1, PrologueHerDebugStore.list(context).count { it.traceId == "trace-corrupt-foreign" })
    }


    @Test
    fun `cognition trace reevoked memory reference is cleaned by erasure`() = runBlocking {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val access = localAccess(base)
        val trace = HerDebugTrace(
            traceId = "trace-cognition-only",
            scopeId = scope,
            startedAt = 1_000L,
            finishedAt = 1_100L,
            channel = "local",
            status = "completed",
            cognition = HerCognitionTrace(reevokedMemoryIds = listOf("mem-cog-only"))
        )
        assertTrue(PrologueHerDebugStore.record(context, trace).isSuccess)
        assertNotNull(PrologueHerDebugStore.loadForAccess(context, "trace-cognition-only", access))
        val tombstone = HerMemoryErasureTombstone(
            scopeId = scope, memoryId = "mem-cog-only", removedMemoryIds = listOf("mem-cog-only")
        )
        assertTrue(PrologueHerDebugStore.eraseReferences(context, tombstone).isSuccess)
        assertTrue(PrologueHerDebugStore.listForAccess(context, access).none { it.traceId == "trace-cognition-only" })
    }

    @Test
    fun `proactive trace upsert keeps one file and correlates action and outbox`() = runBlocking {
        val state = baseState()
        val scopeId = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        val trace = HerDebugTrace(
            traceId = "trace-proactive-upsert",
            startedAt = 5_000L,
            channel = "proactive",
            status = "running",
            scopeId = scopeId,
            proactiveActionId = "act-1",
            phases = listOf(HerDebugPhase(name = "proactive_decision", startedAt = 5_000L, success = true))
        )
        assertTrue(PrologueHerDebugStore.upsert(context, trace).isSuccess)
        trace.proactiveOutboxId = "ob-1"
        trace.deliveryId = "ob-1"
        trace.deliveryStatus = HER_QQ_OUTBOX_STATUS_SENT
        trace.status = "completed"
        trace.finishedAt = 6_000L
        trace.phases = trace.phases + HerDebugPhase(name = "proactive_dispatch", startedAt = 5_500L, success = true)
        assertTrue(PrologueHerDebugStore.upsert(context, trace).isSuccess)
        val files = PrologueHerDebugStore.list(context).filter { it.traceId == trace.traceId }
        assertEquals(1, files.size)
        assertEquals("completed", files.single().status)
        val byAction = PrologueHerDebugStore.findProactiveByAction(context, "act-1")
        assertNotNull(byAction)
        assertTrue(byAction!!.phases.any { it.name == "proactive_dispatch" })
        val byOutbox = PrologueHerDebugStore.findProactiveByOutbox(context, "ob-1")
        assertNotNull(byOutbox)
        assertEquals("completed", byOutbox!!.status)
        assertNull(PrologueHerDebugStore.findProactiveByOutbox(context, "missing-outbox"))
    }
}
