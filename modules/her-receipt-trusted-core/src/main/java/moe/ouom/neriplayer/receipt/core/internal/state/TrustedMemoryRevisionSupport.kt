package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_MAX_PER_MEMORY
import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_MAX_RECORDS
import com.dsh.unzip.ui.her.HER_MEMORY_REVISION_TRIM_AUDIT_MAX
import com.dsh.unzip.ui.her.HerMemory
import com.dsh.unzip.ui.her.HerMemoryRevision
import com.dsh.unzip.ui.her.HerMemoryRevisionTrimAudit

internal fun appendMemoryRevision(
    revisions: List<HerMemoryRevision>,
    audits: List<HerMemoryRevisionTrimAudit>,
    revision: HerMemoryRevision,
    now: Long
): Pair<List<HerMemoryRevision>, List<HerMemoryRevisionTrimAudit>> =
    trimMemoryRevisions(revisions + revision, audits, now)

internal fun trimMemoryRevisions(
    revisions: List<HerMemoryRevision>,
    audits: List<HerMemoryRevisionTrimAudit>,
    now: Long,
    maxRecords: Int = HER_MEMORY_REVISION_MAX_RECORDS,
    maxPerMemory: Int = HER_MEMORY_REVISION_MAX_PER_MEMORY,
    maxAudits: Int = HER_MEMORY_REVISION_TRIM_AUDIT_MAX
): Pair<List<HerMemoryRevision>, List<HerMemoryRevisionTrimAudit>> {
    var next = revisions
    var removed = 0
    if (maxPerMemory > 0) {
        val keepIds = next.groupBy { it.memoryId }
            .flatMap { (_, list) -> list.takeLast(maxPerMemory) }
            .mapTo(HashSet()) { it.id }
        if (keepIds.size < next.size) {
            removed += next.size - keepIds.size
            next = next.filter { it.id in keepIds }
        }
    }
    if (maxRecords > 0 && next.size > maxRecords) {
        val keep = next.takeLast(maxRecords)
        removed += next.size - keep.size
        next = keep
    }
    var nextAudits = audits
    if (removed > 0) {
        nextAudits = (nextAudits + HerMemoryRevisionTrimAudit(
            removedCount = removed,
            remainingCount = next.size,
            reason = "revision_cap",
            createdAt = now
        )).takeLast(maxAudits.coerceAtLeast(0))
    }
    return next to nextAudits
}

internal fun HerMemory.toTrustedRevision(action: String, now: Long, reason: String = ""): HerMemoryRevision =
    HerMemoryRevision(
        memoryId = id,
        scopeId = scopeId,
        action = action,
        content = content,
        kind = kind,
        importance = importance,
        sourceMessageId = sourceMessageId,
        sourceMessageIds = sourceMessageIds,
        sourceChannelId = sourceChannelId,
        sourceConversationId = sourceConversationId,
        sources = sources,
        occurredAt = occurredAt,
        extractedAt = extractedAt,
        provenanceStatus = provenanceStatus,
        confidence = confidence,
        userConfirmed = userConfirmed,
        supersededBy = supersededBy,
        revokedAt = revokedAt,
        reason = reason,
        createdAt = now
    )
