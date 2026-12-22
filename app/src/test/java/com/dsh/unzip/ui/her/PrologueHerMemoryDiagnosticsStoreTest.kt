package com.dsh.unzip.ui.her

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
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
        runBlocking {
            PrologueHerDebugStore.clear(context)
            PrologueHerMemoryTrace.clear()
            PrologueHerMemoryReflex.clear()
        }
    }

    @After
    fun tearDown() {
        PrologueHerDebugStore.cipher = PrologueHerCrypto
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
}
