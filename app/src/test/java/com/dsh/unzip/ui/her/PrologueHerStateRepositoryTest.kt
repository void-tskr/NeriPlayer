package com.dsh.unzip.ui.her

import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class PrologueHerStateRepositoryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val cipher = XorCipher()
    private val stateFile get() = File(temp.root, "state.enc")
    private val backupDir get() = File(temp.root, "backup")
    private val repo by lazy { PrologueHerStateRepository(stateFile, backupDir, cipher) }

    @Test
    fun `missing state is NotFound`() = runTest {
        assertTrue(repo.load() is HerStateReadResult.NotFound)
    }

    @Test
    fun `save and load preserves revision and content`() = runTest {
        val state = HerState(stateRevision = 7, persona = HerPersona(name = "阿序"))
        repo.save(state).getOrThrow()

        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals(7L, loaded.state.stateRevision)
        assertEquals("阿序", loaded.state.persona.name)
    }

    @Test
    fun `prepared state write reuses the exact encrypted bytes`() = runTest {
        val captured = ArrayList<ByteArray>()
        val repo = PrologueHerStateRepository(
            stateFile = stateFile,
            backupDir = backupDir,
            cipher = cipher,
            writer = { file, bytes ->
                captured += bytes
                file.writeBytes(bytes)
            }
        )
        val state = HerState(stateRevision = 9, persona = HerPersona(name = "复用"))
        val prepared = repo.prepareStateWrite(state)

        repo.savePreparedBlocking(prepared)

        assertEquals(1, captured.size)
        assertArrayEquals(prepared.encryptedBytes, captured.single())
        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals(9L, loaded.state.stateRevision)
        assertEquals("复用", loaded.state.persona.name)
    }

    @Test
    fun `corrupt ciphertext does not overwrite original`() = runTest {
        stateFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        val before = stateFile.readBytes()

        assertTrue(repo.load() is HerStateReadResult.JsonParseFailed)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `decrypt failure is reported and original remains`() = runTest {
        stateFile.writeBytes("not encrypted".toByteArray())
        val before = stateFile.readBytes()
        val throwing = PrologueHerStateRepository(
            stateFile,
            backupDir,
            object : PrologueHerCipher {
                override fun encrypt(plain: ByteArray): ByteArray = plain
                override fun decrypt(blob: ByteArray): ByteArray = error("keystore unavailable")
            }
        )

        assertTrue(throwing.load() is HerStateReadResult.DecryptionFailed)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `invalid json is reported and original remains`() = runTest {
        writeEncrypted("{not valid json")
        val before = stateFile.readBytes()

        assertTrue(repo.load() is HerStateReadResult.JsonParseFailed)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `non object root is categorized as general corruption`() = runTest {
        writeEncrypted("[]")
        val before = stateFile.readBytes()

        assertTrue(repo.load() is HerStateReadResult.Corrupted)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `newer schema is rejected without rewriting`() = runTest {
        writeState(HerState(schemaVersion = HER_SCHEMA_VERSION + 1))
        val before = stateFile.readBytes()

        val result = repo.load()
        assertTrue(result is HerStateReadResult.UnsupportedVersion)
        assertEquals(HER_SCHEMA_VERSION + 1, (result as HerStateReadResult.UnsupportedVersion).version)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `started migration is resumed without creating or overwriting migration id`() = runTest {
        writeState(HerState(schemaVersion = 3, legacyMigrationVersion = 0))
        val auditStore = PrologueHerMigrationAuditStore(
            journalFile = File(temp.root, "migration.enc"),
            cipher = cipher
        )
        auditStore.begin("started-id", 3, 4, null, 1L).getOrThrow()
        val repository = PrologueHerStateRepository(
            stateFile = stateFile,
            backupDir = backupDir,
            cipher = cipher,
            migrationAuditStore = auditStore
        )

        val result = repository.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        val journal = auditStore.read().getOrThrow()
        assertEquals(HER_MIGRATION_STATUS_COMPLETED, journal.current?.status)
        // Schema 8 -> 9 -> 10 -> 11 chain ends with the 1.7.1 Inner World migration; the
        // Phase 6 memory-governance audit and earlier started audit are retained.
        assertEquals(HER_MIGRATION_KIND_INNER_MOTIVATION, journal.current?.kind)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, journal.current?.fromSchema)
        assertEquals(HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION, journal.current?.toSchema)
        assertTrue(journal.history.any {
            it.id == "started-id" && it.toSchema == HER_STAGE3A_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
                it.fromSchema == HER_PHASE5_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE6_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_COGNITION &&
                it.fromSchema == HER_PHASE6_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION
        })
        assertEquals(journal.current?.id, result.state.lastMigrationId)
    }

    @Test
    fun `started committed current with old state is not overwritten`() = runTest {
        writeState(HerState(schemaVersion = 3, legacyMigrationVersion = 0))
        val auditStore = PrologueHerMigrationAuditStore(
            journalFile = File(temp.root, "migration.enc"),
            cipher = cipher
        )
        val started = auditStore.begin("committed-current", 3, 4, null, 1L).getOrThrow()
        auditStore.markStateCommitted(started).getOrThrow()
        val before = stateFile.readBytes()
        val repository = PrologueHerStateRepository(
            stateFile = stateFile,
            backupDir = backupDir,
            cipher = cipher,
            migrationAuditStore = auditStore
        )

        val result = repository.load()

        assertTrue(result is HerStateReadResult.MigrationFailed)
        assertArrayEquals(before, stateFile.readBytes())
        assertEquals("committed-current", auditStore.read().getOrThrow().current?.id)
    }

    @Test
    fun `schema4 with stage3a marker runs only sample security migration`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_STAGE3A_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
                dialogueSamples = listOf(
                    HerDialogueSample(
                        id = "old-approved",
                        reviewStatus = HER_SAMPLE_REVIEW_APPROVED,
                        provenanceStatus = HER_PROVENANCE_VERIFIED
                    )
                )
            )
        )

        val result = repo.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        assertEquals(HER_SCHEMA_VERSION, result.state.schemaVersion)
        val sample = result.state.dialogueSamples.single()
        assertEquals(HER_SAMPLE_CLASS_UNKNOWN, sample.sampleClass)
        assertEquals(HER_SAMPLE_REVIEW_CANDIDATE, sample.reviewStatus)
        assertEquals(HER_PROVENANCE_UNKNOWN, sample.provenanceStatus)
        assertTrue(result.state.sampleEvidence.isEmpty())
        val journal = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        ).read().getOrThrow()
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_SAMPLE_SECURITY &&
                it.fromSchema == HER_STAGE3A_SCHEMA_VERSION &&
                it.toSchema == HER_STAGE3B_SCHEMA_VERSION &&
                it.fromLegacyVersion == 1 && it.toLegacyVersion == 1
        })
        assertEquals(HER_MIGRATION_KIND_INNER_MOTIVATION, journal.current?.kind)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, journal.current?.fromSchema)
        assertEquals(HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION, journal.current?.toSchema)
        assertEquals(1, journal.current?.fromLegacyVersion)
        assertEquals(1, journal.current?.toLegacyVersion)
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
                it.fromSchema == HER_PHASE5_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE6_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_COGNITION &&
                it.fromSchema == HER_PHASE6_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION
        })
    }

    @Test
    fun `schema5 runs phase4 migration and preserves earlier audits`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_STAGE3B_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
                qqInbox = listOf(
                    HerQqInboxReceipt(
                        eventId = "old-event",
                        msgId = "old-msg",
                        kind = HER_QQ_KIND_PRIVATE,
                        conversationKey = "private:old",
                        senderOpenId = "old",
                        content = "must not carry over"
                    )
                ),
                qqOutbox = listOf(
                    HerQqOutboxRecord(
                        idempotencyKey = "old",
                        targetKind = HER_QQ_KIND_PRIVATE,
                        targetId = "old",
                        content = "must not carry over"
                    )
                ),
                qqGatewaySession = HerQqGatewaySession("old-session", "wss://old", 10L)
            )
        )

        val result = repo.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        assertEquals(HER_SCHEMA_VERSION, result.state.schemaVersion)
        assertTrue(result.state.qqInbox.isEmpty())
        assertTrue(result.state.qqOutbox.isEmpty())
        assertEquals(null, result.state.qqGatewaySession)
        val journal = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        ).read().getOrThrow()
        assertEquals(HER_MIGRATION_KIND_INNER_MOTIVATION, journal.current?.kind)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, journal.current?.fromSchema)
        assertEquals(HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION, journal.current?.toSchema)
        assertEquals(1, journal.current?.fromLegacyVersion)
        assertEquals(1, journal.current?.toLegacyVersion)
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
                it.fromSchema == HER_PHASE5_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE6_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_COGNITION &&
                it.fromSchema == HER_PHASE6_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION
        })
    }

    @Test
    fun `phase4 backup failure leaves schema5 state untouched`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_STAGE3B_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION
            )
        )
        backupDir.writeText("not a directory")
        val before = stateFile.readBytes()

        val result = repo.load()

        assertTrue(result is HerStateReadResult.MigrationFailed)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `schema6 runs phase5 migration with baseline revisions and preserves data`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_PHASE4_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
                messages = listOf(
                    HerChatMessage(
                        id = "m1",
                        content = "源消息",
                        scopeId = "private-scope",
                        channelId = "local-channel",
                        conversationId = "local-channel"
                    )
                ),
                memories = listOf(
                    HerMemory(
                        id = "old-with-source",
                        content = "有来源旧记忆",
                        scopeId = "private-scope",
                        sourceMessageIds = listOf("m1"),
                        provenanceStatus = HER_PROVENANCE_APPROXIMATE
                    ),
                    HerMemory(
                        id = "old-no-source",
                        content = "无来源旧记忆",
                        scopeId = "private-scope",
                        provenanceStatus = HER_PROVENANCE_UNKNOWN
                    )
                )
            )
        )

        val result = repo.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        assertEquals(HER_SCHEMA_VERSION, result.state.schemaVersion)
        assertEquals(2, result.state.memories.size)
        assertEquals(listOf("m1"), result.state.memories.first { it.id == "old-with-source" }.sourceMessageIds)
        assertTrue(result.state.memories.first { it.id == "old-no-source" }.sourceMessageIds.isEmpty())
        assertEquals(2, result.state.memoryRevisions.size)
        assertTrue(result.state.memoryRevisions.all {
            it.action == HER_MEMORY_REVISION_ACTION_MIGRATION_BASELINE
        })
        assertEquals("有来源旧记忆", result.state.memoryRevisions.first { it.memoryId == "old-with-source" }.content)
        assertEquals("无来源旧记忆", result.state.memoryRevisions.first { it.memoryId == "old-no-source" }.content)
        assertTrue(result.state.memoryExtractionCursors.isEmpty())
        val journal = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        ).read().getOrThrow()
        assertEquals(HER_MIGRATION_KIND_INNER_MOTIVATION, journal.current?.kind)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, journal.current?.fromSchema)
        assertEquals(HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION, journal.current?.toSchema)
        assertEquals(1, journal.current?.fromLegacyVersion)
        assertEquals(1, journal.current?.toLegacyVersion)
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
                it.fromSchema == HER_PHASE5_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE6_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_COGNITION &&
                it.fromSchema == HER_PHASE6_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION
        })
        assertFalse(journal.history.any {
            it.kind == HER_MIGRATION_KIND_LEGACY ||
                it.kind == HER_MIGRATION_KIND_SAMPLE_SECURITY ||
                it.kind == HER_MIGRATION_KIND_QQ_RELIABILITY
        })
    }

    @Test
    fun `phase5 backup failure leaves schema6 state untouched`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_PHASE4_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
                memories = listOf(HerMemory(id = "m", content = "old"))
            )
        )
        backupDir.writeText("not a directory")
        val before = stateFile.readBytes()

        val result = repo.load()

        assertTrue(result is HerStateReadResult.MigrationFailed)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `phase5 write failure leaves schema6 state and records failed audit`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_PHASE4_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
                memories = listOf(HerMemory(id = "m", content = "old"))
            )
        )
        val auditStore = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        )
        var writes = 0
        val repository = PrologueHerStateRepository(
            stateFile = stateFile,
            backupDir = backupDir,
            cipher = cipher,
            writer = { file, bytes ->
                writes++
                if (writes == 2) error("injected phase5 state write failure")
                PrologueHerAtomicFile.writeBlocking(file, bytes)
            },
            migrationAuditStore = auditStore
        )
        val before = stateFile.readBytes()

        val result = repository.load()

        assertTrue(result is HerStateReadResult.MigrationFailed)
        assertArrayEquals(before, stateFile.readBytes())
        val current = auditStore.read().getOrThrow().current!!
        assertEquals(HER_MIGRATION_STATUS_FAILED, current.status)
        assertEquals(HER_MIGRATION_KIND_MEMORY_COGNITION, current.kind)
        assertEquals(HER_PHASE4_SCHEMA_VERSION, current.fromSchema)
        assertEquals(HER_PHASE5_SCHEMA_VERSION, current.toSchema)
    }

    @Test
    fun `migration backs up before writing`() = runTest {
        writeState(HerState(schemaVersion = 1))

        val result = repo.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        assertEquals(HER_SCHEMA_VERSION, result.state.schemaVersion)
        assertTrue(backupDir.listFiles().orEmpty().any { it.name.startsWith("state-migrate-") })
        assertTrue(File(temp.root, "migration.enc").isFile)
        assertTrue(File(temp.root, "migration-history").listFiles().orEmpty().isNotEmpty())
    }

    @Test
    fun `stage3b started migration resumes with legacy 1 to 1`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_STAGE3A_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION
            )
        )
        val auditStore = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        )
        auditStore.begin(
            migrationId = "stage3b-started",
            fromSchema = HER_STAGE3A_SCHEMA_VERSION,
            toSchema = HER_STAGE3B_SCHEMA_VERSION,
            backupRef = null,
            startedAt = 1L,
            kind = HER_MIGRATION_KIND_SAMPLE_SECURITY,
            fromLegacyVersion = 1,
            toLegacyVersion = 1
        ).getOrThrow()
        val repository = PrologueHerStateRepository(
            stateFile = stateFile,
            backupDir = backupDir,
            cipher = cipher,
            migrationAuditStore = auditStore
        )

        val result = repository.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        val journal = auditStore.read().getOrThrow()
        val current = journal.current!!
        assertEquals(HER_MIGRATION_KIND_INNER_MOTIVATION, current.kind)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, current.fromSchema)
        assertEquals(HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION, current.toSchema)
        assertEquals(HER_MIGRATION_STATUS_COMPLETED, current.status)
        assertTrue(journal.history.any { it.id == "stage3b-started" })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
                it.fromSchema == HER_PHASE5_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE6_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_COGNITION &&
                it.fromSchema == HER_PHASE6_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION
        })
        assertEquals(1, current.fromLegacyVersion)
        assertEquals(1, current.toLegacyVersion)
    }

    @Test
    fun `stage3b failure after begin records legacy 1 to 1`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_STAGE3A_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION
            )
        )
        val auditStore = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        )
        var writes = 0
        val repository = PrologueHerStateRepository(
            stateFile = stateFile,
            backupDir = backupDir,
            cipher = cipher,
            writer = { file, bytes ->
                writes++
                if (writes == 2) error("injected state write failure")
                PrologueHerAtomicFile.writeBlocking(file, bytes)
            },
            migrationAuditStore = auditStore
        )
        val before = stateFile.readBytes()

        val result = repository.load()

        assertTrue(result is HerStateReadResult.MigrationFailed)
        assertArrayEquals(before, stateFile.readBytes())
        val current = auditStore.read().getOrThrow().current!!
        assertEquals(HER_MIGRATION_STATUS_FAILED, current.status)
        assertEquals(HER_MIGRATION_KIND_SAMPLE_SECURITY, current.kind)
        assertEquals(1, current.fromLegacyVersion)
        assertEquals(1, current.toLegacyVersion)
    }

    @Test
    fun `stage3b backup failure leaves schema4 state untouched`() = runTest {
        writeState(
            HerState(
                schemaVersion = HER_STAGE3A_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION
            )
        )
        backupDir.writeText("not a directory")
        val before = stateFile.readBytes()

        val result = repo.load()

        assertTrue(result is HerStateReadResult.MigrationFailed)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `stage3a and stage3b audits are retained independently`() = runTest {
        writeState(HerState(schemaVersion = 1))

        val result = repo.load() as HerStateReadResult.Success

        assertEquals(HER_SCHEMA_VERSION, result.state.schemaVersion)
        val journal = PrologueHerMigrationAuditStore(
            File(temp.root, "migration.enc"), cipher = cipher
        ).read().getOrThrow()
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_LEGACY && it.toSchema == HER_STAGE3A_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_SAMPLE_SECURITY && it.fromSchema == HER_STAGE3A_SCHEMA_VERSION &&
                it.toSchema == HER_STAGE3B_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_QQ_RELIABILITY &&
                it.fromSchema == HER_STAGE3B_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE4_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
                it.fromSchema == HER_PHASE5_SCHEMA_VERSION &&
                it.toSchema == HER_PHASE6_SCHEMA_VERSION
        })
        assertTrue(journal.history.any {
            it.kind == HER_MIGRATION_KIND_COGNITION &&
                it.fromSchema == HER_PHASE6_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION
        })
        assertEquals(HER_MIGRATION_KIND_INNER_MOTIVATION, journal.current?.kind)
    }

    @Test
    fun `backup can restore overwritten state`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "旧版本"))).getOrThrow()
        val backup = repo.backup("test").getOrThrow()!!
        repo.save(HerState(persona = HerPersona(name = "新版本"))).getOrThrow()

        repo.restore(backup).getOrThrow()

        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals("旧版本", loaded.state.persona.name)
    }

    @Test
    fun `invalid restore leaves current state intact`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "当前"))).getOrThrow()
        val bad = File(temp.root, "bad-backup.enc").apply { writeBytes("broken".toByteArray()) }

        assertTrue(repo.restore(bad).isFailure)

        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals("当前", loaded.state.persona.name)
    }

    @Test
    fun `backup returns null when no state exists`() = runTest {
        assertTrue(repo.backup("empty").isSuccess)
        assertEquals(null, repo.backup("empty").getOrThrow())
        assertFalse(stateFile.exists())
    }

    @Test
    fun `backup larger than maxBackupBytes is rejected without retaining it`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "大状态"))).getOrThrow()
        val limited = PrologueHerStateRepository(
            stateFile,
            backupDir,
            cipher,
            maxBackupBytes = stateFile.length() - 1
        )

        assertTrue(limited.backup("too-big").isFailure)
        assertFalse(backupDir.listFiles().orEmpty().any { it.name.startsWith("too-big-") })
    }

    @Test
    fun `existing single backup over maxBackupBytes is removed during trim`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "小状态"))).getOrThrow()
        val limit = stateFile.length()
        val limited = PrologueHerStateRepository(
            stateFile,
            backupDir,
            cipher,
            maxBackupBytes = limit
        )
        limited.backup("ok").getOrThrow()
        val huge = File(backupDir, "huge.enc").apply {
            writeBytes(ByteArray((limit + 1).toInt()))
            setLastModified(System.currentTimeMillis() + 1_000L)
        }

        limited.backup("again").getOrThrow()

        assertFalse(huge.exists())
    }

    @Test
    fun `failed restore keeps original and safety backup`() = runTest {
        var failTargetWrite = false
        val writer: (File, ByteArray) -> Unit = { file, bytes ->
            if (failTargetWrite && file == stateFile) throw IOException("injected restore write failure")
            PrologueHerAtomicFile.writeBlocking(file, bytes)
        }
        val failingRepo = PrologueHerStateRepository(
            stateFile,
            backupDir,
            cipher,
            writer = writer
        )
        failingRepo.save(HerState(persona = HerPersona(name = "旧状态"))).getOrThrow()
        val backup = failingRepo.backup("test").getOrThrow()!!
        failingRepo.save(HerState(persona = HerPersona(name = "当前状态"))).getOrThrow()

        failTargetWrite = true
        assertTrue(failingRepo.restore(backup).isFailure)

        val loaded = failingRepo.load() as HerStateReadResult.Success
        assertEquals("当前状态", loaded.state.persona.name)
        val safety = backupDir.listFiles().orEmpty()
            .firstOrNull { it.name.startsWith("restore-safety-") }
        assertTrue(safety != null)
        val safetyLoaded = PrologueHerStateRepository(safety!!, backupDir, cipher)
            .load() as HerStateReadResult.Success
        assertEquals("当前状态", safetyLoaded.state.persona.name)
    }

    @Test
    fun `legacy tmp rollback reports pending recovery and keeps valid state file`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "有效"))).getOrThrow()
        val before = stateFile.readBytes()
        val legacy = File(temp.root, ".state.enc.rollback.legacy.tmp")
        legacy.writeBytes("partial".toByteArray())

        val result = repo.load()

        assertTrue(result is HerStateReadResult.Corrupted)
        assertTrue((result as HerStateReadResult.Corrupted).cause is PrologueHerRollbackRecoveryPendingException)
        assertTrue(result.describeFailure().startsWith("回滚恢复待处理"))
        assertArrayEquals(before, stateFile.readBytes())
        assertTrue(legacy.exists())
    }

    @Test
    fun `load recovers a leftover rollback before reading state`() = runTest {
        val newBytes = cipher.encrypt(
            Gson().toJson(HerState(persona = HerPersona(name = "新"))).toByteArray(Charsets.UTF_8)
        )
        stateFile.writeBytes(newBytes)
        val rollback = File(temp.root, ".state.enc.rollback.crash.bak").apply {
            writeBytes(
                cipher.encrypt(
                    Gson().toJson(HerState(persona = HerPersona(name = "旧"))).toByteArray(Charsets.UTF_8)
                )
            )
        }
        val meta = File(temp.root, ".state.enc.rollback.crash.meta").apply {
            writeText("expectedSha256=${sha256Hex(newBytes)}\n")
        }

        val loaded = repo.load() as HerStateReadResult.Success

        assertEquals("新", loaded.state.persona.name)
        assertFalse(rollback.exists())
        assertFalse(meta.exists())
    }

    @Test
    fun `interrupted state commit journal reconciles committed and aborted intents`() = runTest {
        val legacyRepo = PrologueHerStateRepository(
            stateFile, backupDir, cipher,
            writer = { file, bytes -> PrologueHerAtomicFile.writeBlocking(file, bytes) }
        )
        legacyRepo.save(HerState(stateRevision = 1, persona = HerPersona(name = "base"))).getOrThrow()
        val next = legacyRepo.prepareStateWrite(HerState(stateRevision = 2, persona = HerPersona(name = "next")))
        val journal = File(temp.root, "state_commit.journal")
        val tx = "tx-recover-1"
        journal.appendText(
            "INTENT\t$tx\t2\t${sha256Hex(stateFile.readBytes())}\t${sha256Hex(next.encryptedBytes)}\n"
        )
        stateFile.writeBytes(next.encryptedBytes)
        val loaded = legacyRepo.load() as HerStateReadResult.Success
        assertEquals(2L, loaded.state.stateRevision)
        assertTrue(journal.readText().contains("COMMITTED\t$tx\t${sha256Hex(next.encryptedBytes)}\trecovered"))

        val txAbort = "tx-recover-2"
        val absent = legacyRepo.prepareStateWrite(HerState(stateRevision = 3, persona = HerPersona(name = "absent")))
        journal.appendText(
            "INTENT\t$txAbort\t3\t${sha256Hex(stateFile.readBytes())}\t${sha256Hex(absent.encryptedBytes)}\n"
        )
        val still = legacyRepo.load() as HerStateReadResult.Success
        assertEquals(2L, still.state.stateRevision)
        assertTrue(journal.readText().contains("ABORTED\t$txAbort\trecovered"))
    }

    @Test
    fun `restore writes committed unified state store journal entry`() = runTest {
        repo.save(HerState(stateRevision = 1, persona = HerPersona(name = "one"))).getOrThrow()
        val backup = repo.backupBlocking("manual").getOrThrow()!!
        repo.save(HerState(stateRevision = 2, persona = HerPersona(name = "two"))).getOrThrow()
        repo.restoreBlocking(backup)
        val restored = repo.load() as HerStateReadResult.Success
        assertEquals(1L, restored.state.stateRevision)
        val journal = File(temp.root, "state_commit.journal").readText()
        assertTrue(journal.contains("COMMIT_INTENT|"))
        assertTrue(journal.contains("COMMIT_COMPLETE|"))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun writeState(state: HerState) {
        writeEncrypted(Gson().toJson(state))
    }

    private fun writeEncrypted(plain: String) {
        stateFile.writeBytes(cipher.encrypt(plain.toByteArray(Charsets.UTF_8)))
    }

    private class XorCipher(private val key: Int = 0x5A) : PrologueHerCipher {
        override fun encrypt(plain: ByteArray): ByteArray =
            ByteArray(plain.size) { index -> (plain[index].toInt() xor key).toByte() }

        override fun decrypt(blob: ByteArray): ByteArray =
            ByteArray(blob.size) { index -> (blob[index].toInt() xor key).toByte() }
    }
}
