package com.dsh.unzip.ui.her

import com.google.gson.Gson
import com.google.gson.GsonBuilder

internal data class HerQuarantineStats(
    val recordCount: Int,
    val originalBytes: Long,
    val previewBytes: Long,
    val oldestAt: Long?,
    val kindCounts: Map<String, Int>,
    val reasonCounts: Map<String, Int>,
    val nearLimit: Boolean
)

/**
 * Stage 3A quarantine operations. It only manipulates quarantine through the Owner
 * management transaction on the Coordinator; quarantine is never a Scope.
 */
internal class PrologueHerQuarantineManager(
    private val coordinator: PrologueHerStateCoordinator
) {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val resolver = PrologueHerScopeResolver(coordinator)

    suspend fun list(access: HerAccessContext): List<HerQuarantineRecord>? {
        if (!authorized(access, HER_ADMIN_QUARANTINE_REVIEW)) return null
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return null
        return state.quarantine
    }

    suspend fun stats(access: HerAccessContext): HerQuarantineStats? {
        val records = list(access) ?: return null
        return HerQuarantineStats(
            recordCount = records.size,
            originalBytes = records.sumOf { it.originalJsonBytes },
            previewBytes = records.sumOf { it.preview.toByteArray(Charsets.UTF_8).size.toLong() },
            oldestAt = records.minOfOrNull { it.createdAt },
            kindCounts = records.groupingBy { it.kind }.eachCount(),
            reasonCounts = records.groupingBy { it.reason }.eachCount(),
            nearLimit = records.size >= HER_QUARANTINE_TOTAL_MAX_RECORDS ||
                records.sumOf { it.originalJsonBytes } >= HER_QUARANTINE_TOTAL_MAX_BYTES
        )
    }

    suspend fun exportRecoveryTarget(
        access: HerAccessContext,
        originalType: String,
        originalId: String,
        migrationId: String? = null,
        exclusionId: String? = null
    ): String? {
        if (!authorized(access, HER_ADMIN_QUARANTINE_REVIEW)) return null
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return null
        val record = state.quarantine.firstOrNull {
            it.originalType == originalType && it.originalId == originalId && it.originalJson.isNotBlank()
        }
        val json = when (originalType) {
            "message" -> state.messages.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "memory" -> state.memories.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "event" -> state.events.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "diary" -> state.diaries.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "reflection" -> state.reflections.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "selfVersion" -> state.selfVersions.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "sample" -> state.dialogueSamples.firstOrNull { it.id == originalId }?.let { gson.toJson(it) }
            "quarantine" -> record?.originalJson
            else -> null
        } ?: record?.originalJson ?: return null
        val bytes = json.toByteArray(Charsets.UTF_8)
        return gson.toJson(
            HerRecoveryTargetExport(
                originalType = originalType,
                originalId = originalId,
                originalJson = json,
                originalJsonSha256 = sha256Hex(bytes),
                originalJsonBytes = bytes.size.toLong(),
                migrationId = migrationId,
                exclusionId = exclusionId
            )
        )
    }

    suspend fun restore(
        access: HerAccessContext,
        quarantineId: String,
        targetScopeId: String,
        reason: String
    ): HerStateCommitResult {
        if (!authorized(access, HER_ADMIN_QUARANTINE_RESTORE)) {
            return HerStateCommitResult.PermissionDenied("quarantine restore capability missing")
        }
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: return HerStateCommitResult.PermissionDenied("state unavailable")
        val record = state.quarantine.firstOrNull { it.id == quarantineId }
            ?: return HerStateCommitResult.PermissionDenied("quarantine record not found")
        if (record.status == HER_QUARANTINE_STATUS_DELETED || record.status == HER_QUARANTINE_STATUS_PURGED) {
            return HerStateCommitResult.PermissionDenied("quarantine record is not restorable")
        }
        val targetScope = state.identity.scopes.firstOrNull { it.id == targetScopeId }
            ?: return HerStateCommitResult.PermissionDenied("target scope not found")
        val integrityError = verifyOriginal(record)
        if (integrityError != null) {
            return HerStateCommitResult.PermissionDenied("quarantine integrity failed: $integrityError")
        }
        val restoreError = validateRestore(state, record, targetScope)
        if (restoreError != null) {
            return HerStateCommitResult.PermissionDenied(restoreError)
        }
        return coordinator.updateQuarantine(
            access = access,
            reason = reason,
            requiredCapability = HER_ADMIN_QUARANTINE_RESTORE
        ) { current ->
            val currentRecord = current.quarantine.firstOrNull { it.id == quarantineId }
                ?: return@updateQuarantine current
            val target = current.identity.scopes.firstOrNull { it.id == targetScopeId }
                ?: return@updateQuarantine current
            if (validateRestore(current, currentRecord, target) != null) return@updateQuarantine current
            val nextRecord = currentRecord.copy(
                status = HER_QUARANTINE_STATUS_RESTORED,
                restoredAt = System.currentTimeMillis(),
                restoredToScopeId = targetScopeId,
                originalJson = "",
                preview = ""
            )
            val base = current.copy(
                quarantine = current.quarantine.map { if (it.id == quarantineId) nextRecord else it }
            )
            applyRestore(base, currentRecord, target)
        }
    }

    suspend fun softDelete(
        access: HerAccessContext,
        quarantineId: String,
        reason: String
    ): HerStateCommitResult {
        if (!authorized(access, HER_ADMIN_QUARANTINE_REVIEW)) {
            return HerStateCommitResult.PermissionDenied("quarantine review capability missing")
        }
        return coordinator.updateQuarantine(
            access = access,
            reason = reason,
            requiredCapability = HER_ADMIN_QUARANTINE_REVIEW
        ) { current ->
            val now = System.currentTimeMillis()
            current.copy(
                quarantine = current.quarantine.map {
                    if (it.id == quarantineId) {
                        it.copy(status = HER_QUARANTINE_STATUS_DELETED, deletedAt = now)
                    } else it
                }
            )
        }
    }

    suspend fun purge(
        access: HerAccessContext,
        quarantineId: String,
        reason: String
    ): HerStateCommitResult {
        if (!authorized(access, HER_ADMIN_QUARANTINE_REVIEW)) {
            return HerStateCommitResult.PermissionDenied("quarantine review capability missing")
        }
        return coordinator.updateQuarantine(
            access = access,
            reason = reason,
            requiredCapability = HER_ADMIN_QUARANTINE_REVIEW
        ) { current ->
            val now = System.currentTimeMillis()
            current.copy(
                quarantine = current.quarantine.map {
                    if (it.id == quarantineId) {
                        it.copy(
                            status = HER_QUARANTINE_STATUS_PURGED,
                            purgedAt = now,
                            originalJson = "",
                            preview = "",
                            originalJsonBytes = 0L
                        )
                    } else it
                }
            )
        }
    }

    private suspend fun authorized(access: HerAccessContext, capability: String): Boolean {
        if (!access.canManageOwner() || capability !in access.adminCapabilities) return false
        return resolver.validateAccess(access) is HerAccessValidation.Valid
    }

    private fun verifyOriginal(record: HerQuarantineRecord): String? {
        if (record.originalJsonFormatVersion != HER_QUARANTINE_ORIGINAL_JSON_FORMAT_VERSION) {
            return "unsupported original json format"
        }
        val bytes = record.originalJson.toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() != record.originalJsonBytes) return "byte count mismatch"
        if (sha256Hex(bytes) != record.originalJsonSha256) return "sha256 mismatch"
        return null
    }

    private fun validateRestore(
        state: HerState,
        record: HerQuarantineRecord,
        target: HerScope
    ): String? {
        if (target.characterInstanceId != state.characterInstanceId) return "target character mismatch"
        if (record.characterInstanceId != null &&
            record.characterInstanceId != state.characterInstanceId
        ) return "record character mismatch"
        if (record.kind == HER_QUARANTINE_KIND_LEGACY_QQ &&
            target.type == HER_SCOPE_TYPE_PRIVATE
        ) {
            // Stage 3A has no independent historical ownership evidence yet.
            return "legacy qq cannot restore to private"
        }
        return when (record.originalType) {
            "message" -> {
                val message = runCatching { gson.fromJson(record.originalJson, HerChatMessage::class.java) }.getOrNull()
                    ?: return "message decode failed"
                if (target.type != HER_SCOPE_TYPE_PRIVATE && target.type != HER_SCOPE_TYPE_GROUP) {
                    return "message target type invalid"
                }
                val channel = state.identity.channels.firstOrNull { it.id == message.channelId }
                    ?: return "message channel missing"
                if (channel.characterInstanceId != state.characterInstanceId) return "message channel character mismatch"
                if (target.type == HER_SCOPE_TYPE_GROUP) {
                    if (channel.channelType != HER_CHANNEL_QQ_GROUP) return "message not from group channel"
                    if (target.externalGroupId != null && target.externalGroupId != channel.externalAccountId) {
                        return "message group scope mismatch"
                    }
                } else if (channel.channelType != HER_CHANNEL_LOCAL &&
                    channel.channelType != HER_CHANNEL_QQ_PRIVATE
                ) {
                    return "message not from private channel"
                }
                if (state.messages.any { it.id == message.id }) return "message id already exists"
                null
            }
            "memory" -> {
                val memory = runCatching { gson.fromJson(record.originalJson, HerMemory::class.java) }.getOrNull()
                    ?: return "memory decode failed"
                if (state.memories.any { it.id == memory.id }) return "memory id already exists"
                sourceMessagesValid(state, memory.sourceMessageId, memory.sourceMessageIds, target.id)
            }
            "event" -> {
                val event = runCatching { gson.fromJson(record.originalJson, HerEvent::class.java) }.getOrNull()
                    ?: return "event decode failed"
                if (state.events.any { it.id == event.id }) return "event id already exists"
                sourceMessagesValid(state, event.sourceMessageId, event.sourceMessageIds, target.id)
            }
            "diary" -> {
                if (target.type != HER_SCOPE_TYPE_PRIVATE) return "diary target must be private"
                val diary = runCatching { gson.fromJson(record.originalJson, HerDiary::class.java) }.getOrNull()
                    ?: return "diary decode failed"
                if (state.diaries.any { it.id == diary.id }) return "diary id already exists"
                sourceMessagesValid(state, null, diary.sourceMessageIds, target.id)
            }
            "reflection" -> {
                if (target.type != HER_SCOPE_TYPE_PRIVATE) return "reflection target must be private"
                val reflection = runCatching { gson.fromJson(record.originalJson, HerReflection::class.java) }.getOrNull()
                    ?: return "reflection decode failed"
                if (state.reflections.any { it.id == reflection.id }) return "reflection id already exists"
                sourceMemoryEventsValid(state, reflection.sourceMemoryIds, reflection.sourceEventIds, target.id)
            }
            "selfVersion" -> {
                if (target.type != HER_SCOPE_TYPE_PRIVATE) return "selfVersion target must be private"
                val self = runCatching { gson.fromJson(record.originalJson, HerSelfVersion::class.java) }.getOrNull()
                    ?: return "selfVersion decode failed"
                if (state.selfVersions.any { it.id == self.id }) return "selfVersion id already exists"
                sourceMemoryEventsValid(state, self.sourceMemoryIds, self.sourceEventIds, target.id)
            }
            "sample" -> {
                if (target.type != HER_SCOPE_TYPE_PRIVATE &&
                    target.type != HER_SCOPE_TYPE_CHARACTER &&
                    target.type != HER_SCOPE_TYPE_GROUP
                ) return "sample target type invalid"
                val sample = runCatching { gson.fromJson(record.originalJson, HerDialogueSample::class.java) }.getOrNull()
                    ?: return "sample decode failed"
                if (state.dialogueSamples.any { it.id == sample.id }) return "sample id already exists"
                null
            }
            else -> "unsupported original type"
        }
    }

    private fun sourceMessagesValid(
        state: HerState,
        legacyId: String?,
        ids: List<String>,
        targetScopeId: String
    ): String? {
        val all = (listOfNotNull(legacyId) + ids).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (all.isEmpty()) return "sourceMessageIds missing"
        val sources = all.map { id -> state.messages.firstOrNull { it.id == id } ?: return "source message missing" }
        if (sources.any { it.scopeId != targetScopeId }) return "source message scope mismatch"
        return null
    }

    private fun sourceMemoryEventsValid(
        state: HerState,
        memoryIds: List<String>,
        eventIds: List<String>,
        targetScopeId: String
    ): String? {
        if (memoryIds.isEmpty() && eventIds.isEmpty()) return "memory/event source missing"
        for (id in memoryIds) {
            val memory = state.memories.firstOrNull { it.id == id } ?: return "source memory missing"
            if (memory.scopeId != targetScopeId) return "source memory scope mismatch"
        }
        for (id in eventIds) {
            val event = state.events.firstOrNull { it.id == id } ?: return "source event missing"
            if (event.scopeId != targetScopeId) return "source event scope mismatch"
        }
        return null
    }

    private fun applyRestore(base: HerState, record: HerQuarantineRecord, target: HerScope): HerState =
        when (record.originalType) {
            "message" -> {
                val value = gson.fromJson(record.originalJson, HerChatMessage::class.java)
                base.copy(messages = base.messages + value.copy(scopeId = target.id))
            }
            "memory" -> {
                val value = gson.fromJson(record.originalJson, HerMemory::class.java)
                base.copy(memories = base.memories + value.copy(scopeId = target.id))
            }
            "event" -> {
                val value = gson.fromJson(record.originalJson, HerEvent::class.java)
                base.copy(events = base.events + value.copy(scopeId = target.id))
            }
            "diary" -> {
                val value = gson.fromJson(record.originalJson, HerDiary::class.java)
                base.copy(diaries = base.diaries + value.copy(scopeId = target.id))
            }
            "reflection" -> {
                val value = gson.fromJson(record.originalJson, HerReflection::class.java)
                base.copy(reflections = base.reflections + value.copy(scopeId = target.id))
            }
            "selfVersion" -> {
                val value = gson.fromJson(record.originalJson, HerSelfVersion::class.java)
                base.copy(selfVersions = base.selfVersions + value.copy(scopeId = target.id))
            }
            "sample" -> {
                val value = gson.fromJson(record.originalJson, HerDialogueSample::class.java)
                base.copy(
                    dialogueSamples = base.dialogueSamples + value.copy(
                        scopeId = "",
                        sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                        reviewStatus = "candidate",
                        provenanceStatus = HER_PROVENANCE_UNKNOWN,
                        characterInstanceId = base.characterInstanceId
                    )
                )
            }
            else -> base
        }
}
