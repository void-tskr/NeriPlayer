package com.dsh.unzip.ui.her

/** Deterministic normalization for 1.8 character body, motivation and behavior state. */
internal object PrologueHerMotivationNormalize {
    fun normalize(state: HerState, now: Long = System.currentTimeMillis()): HerState {
        val privateIds = state.identity.scopes
            .filter { it.type == HER_SCOPE_TYPE_PRIVATE && it.characterInstanceId == state.characterInstanceId }
            .map { it.id }
            .toSet()
        val settings = state.settings.copy(
            behaviorDailyGenerationLimit = state.settings.behaviorDailyGenerationLimit
                .coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
            globalDailyLimit = state.settings.globalDailyLimit
                .coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
            localNotificationDailyLimit = state.settings.localNotificationDailyLimit
                .coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
            qqPrivateDailyLimit = state.settings.qqPrivateDailyLimit
                .coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT)
        )
        val body = normalizeBody(state.characterBody, now)
        val motivation = normalizeMotivation(state.motivation, privateIds, now)
        val behavior = normalizeBehavior(state.behavior, privateIds, settings, now)
        val messages = state.messages.map { message ->
            @Suppress("USELESS_ELVIS")
            val status = message.deliveryStatus ?: HerChatMessageDeliveryStatus.NORMAL
            message.copy(
                deliveryStatus = status,
                deliveryUpdatedAt = message.deliveryUpdatedAt?.takeIf { it > 0L }
            )
        }
        val base = state.copy(
            settings = settings,
            characterBody = body,
            motivation = motivation,
            behavior = behavior,
            messages = messages
        )
        return PrologueHerCognition.normalize(base)
    }

    private fun normalizeBody(body: HerCharacterBodyState, now: Long): HerCharacterBodyState {
        val sleep = body.sleep
        val pressure = if (sleep.pressure.isFinite()) sleep.pressure.coerceIn(0.0, 1.0) else 0.0
        val last = if (sleep.lastAdvancedAt > 0L) sleep.lastAdvancedAt else now
        val episodes = body.episodes
            .filter { it.startedAt > 0L && it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedBy { it.startedAt }
            .let { list ->
                val cutoff = now - HER_SLEEP_TERMINAL_RETENTION_MS
                val active = list.filter { it.endedAt == null }
                val terminal = list.filter { it.endedAt != null && (it.endedAt ?: 0L) >= cutoff }
                (active + terminal).sortedBy { it.startedAt }.takeLast(HER_SLEEP_MAX_EPISODES)
            }
        val sleepStarted = sleep.sleepStartedAt?.takeIf { it > 0L && sleep.mode == HerSleepMode.ASLEEP }
        return body.copy(
            schemaVersion = HER_BODY_SCHEMA_VERSION,
            sleep = sleep.copy(
                pressure = pressure,
                lastAdvancedAt = last,
                lastMonotonicAt = sleep.lastMonotonicAt?.takeIf { it >= 0L },
                sleepStartedAt = sleepStarted,
                lastWakeAt = sleep.lastWakeAt?.takeIf { it > 0L },
                revision = sleep.revision.coerceAtLeast(0L)
            ),
            episodes = episodes,
            sleepMaintenance = body.sleepMaintenance
                .filter { it.id.isNotBlank() && it.episodeId.isNotBlank() }
                .distinctBy { it.id }
                .takeLast(HER_SLEEP_MAINT_MAX_RECORDS)
                .map { it.copy(revision = it.revision.coerceAtLeast(0L)) },
            lastUpdatedAt = body.lastUpdatedAt.coerceAtLeast(0L)
        )
    }

    private fun normalizeMotivation(
        motivation: HerMotivationState,
        privateIds: Set<String>,
        now: Long
    ): HerMotivationState {
        val desires = motivation.desires
            .filter { it.id.isNotBlank() && it.scopeId in privateIds }
            .distinctBy { it.id }
            .map { desire ->
                val evidence = desire.evidence
                    .filter { it.id.isNotBlank() && (it.scopeId.isBlank() || it.scopeId == desire.scopeId) }
                    .distinctBy { it.id }
                    .takeLast(HER_DESIRE_MAX_EVIDENCE)
                desire.copy(
                    proposition = desire.proposition.take(600),
                    normalizedKey = desire.normalizedKey.ifBlank { normalizeTopicKey(desire.proposition) },
                    intensity = if (desire.intensity.isFinite()) desire.intensity.coerceIn(0f, 1f) else 0.3f,
                    evidence = evidence,
                    activationCount = desire.activationCount.coerceAtLeast(0),
                    reinforcementCount = desire.reinforcementCount.coerceAtLeast(0),
                    revision = desire.revision.coerceAtLeast(0L)
                )
            }
            .groupBy { it.scopeId }
            .flatMap { (_, list) ->
                list.sortedWith(compareByDescending<HerDesire> { it.intensity }.thenBy { it.createdAt })
                    .take(HER_DESIRE_MAX_TOTAL_PER_SCOPE)
            }
        val boredom = privateIds.associateWith { scopeId ->
            val raw = motivation.boredom[scopeId] ?: HerBoredomState(scopeId = scopeId, lastAdvancedAt = now)
            raw.copy(
                scopeId = scopeId,
                level = if (raw.level.isFinite()) raw.level.coerceIn(0.0, HER_BOREDOM_MAX) else HER_BOREDOM_BASELINE,
                engagement = if (raw.engagement.isFinite()) raw.engagement.coerceIn(0.0, 1.0) else 0.5,
                lastAdvancedAt = if (raw.lastAdvancedAt > 0L) raw.lastAdvancedAt else now,
                revision = raw.revision.coerceAtLeast(0L)
            )
        }
        val novelty = privateIds.associateWith { scopeId ->
            val raw = motivation.novelty[scopeId] ?: HerNoveltyState(scopeId = scopeId, lastAdvancedAt = now)
            raw.copy(
                scopeId = scopeId,
                level = if (raw.level.isFinite()) raw.level.coerceIn(0.0, HER_NOVELTY_MAX) else 0.2,
                stimuli = raw.stimuli
                    .filter { it.id.isNotBlank() && it.fingerprint.isNotBlank() }
                    .distinctBy { it.fingerprint }
                    .takeLast(HER_NOVELTY_MAX_STIMULI),
                lastAdvancedAt = if (raw.lastAdvancedAt > 0L) raw.lastAdvancedAt else now,
                revision = raw.revision.coerceAtLeast(0L)
            )
        }
        val intentions = motivation.intentions
            .filter { it.id.isNotBlank() && it.scopeId in privateIds }
            .distinctBy { it.id }
            .map { it.copy(
                summary = it.summary.take(600),
                normalizedTopicKey = it.normalizedTopicKey.ifBlank { normalizeTopicKey(it.summary) },
                priority = if (it.priority.isFinite()) it.priority.coerceIn(0f, 1f) else 0.5f,
                motivationStrength = if (it.motivationStrength.isFinite()) it.motivationStrength.coerceIn(0f, 1f) else 0.5f,
                revision = it.revision.coerceAtLeast(0L)
            ) }
            .sortedBy { it.createdAt }
            .takeLast(HER_MAX_TOTAL_INTENTIONS)
        val cursors = motivation.cursors.filterKeys { it in privateIds }
        return motivation.copy(
            schemaVersion = HER_MOTIVATION_SCHEMA_VERSION,
            desires = desires,
            boredom = boredom,
            novelty = novelty,
            intentions = intentions,
            cursors = cursors,
            lastAdvancedAt = motivation.lastAdvancedAt.coerceAtLeast(0L)
        )
    }

    private fun normalizeBehavior(
        behavior: HerBehaviorState,
        privateIds: Set<String>,
        settings: HerSettings,
        now: Long
    ): HerBehaviorState {
        val day = localDayKey(now)
        val scopes = privateIds.associateWith { scopeId ->
            val raw = behavior.scopes[scopeId] ?: HerBehaviorScopeState(scopeId = scopeId)
            raw.copy(
                scopeId = scopeId,
                scheduler = raw.scheduler.copy(
                    scopeId = scopeId,
                    localNotificationBudget = normalizeChannelBudget(
                        raw.scheduler.localNotificationBudget,
                        HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION,
                        settings.localNotificationDailyLimit,
                        day
                    ),
                    qqPrivateBudget = normalizeChannelBudget(
                        raw.scheduler.qqPrivateBudget,
                        HER_OUTREACH_CHANNEL_QQ_PRIVATE,
                        settings.qqPrivateDailyLimit,
                        day
                    ),
                    generationCountToday = raw.scheduler.generationCountToday.coerceAtLeast(0)
                )
            )
        }
        val intents = behavior.intents
            .filter { it.value.scopeId in privateIds && it.key.isNotBlank() }
            .mapValues { (id, raw) ->
                var action = raw.copy(
                    id = id,
                    generatedContent = raw.generatedContent.take(8_000),
                    summary = raw.summary.take(600),
                    topicKey = raw.topicKey.ifBlank { normalizeTopicKey(raw.summary) },
                    attemptCount = raw.attemptCount.coerceAtLeast(0),
                    retryCount = raw.retryCount.coerceAtLeast(0),
                    revision = raw.revision.coerceAtLeast(0L)
                )
                if (action.status == HER_ACTION_STATUS_UNKNOWN) {
                    val rawGov = action.unknownGovernance ?: HerUnknownGovernance(
                        since = action.updatedAt.takeIf { it > 0L } ?: now,
                        retentionDeadlineAt = (action.updatedAt.takeIf { it > 0L } ?: now) + HER_UNKNOWN_RETENTION_MS,
                        capacityState = HER_UNKNOWN_CAPACITY_ACTIVE,
                        nextCheckAt = (action.updatedAt.takeIf { it > 0L } ?: now) + HER_UNKNOWN_RETENTION_MS
                    )
                    // Malformed/legacy UNKNOWN with empty capacity must not block forever.
                    // Promote to ACTIVE using the existing timestamps so the original retention
                    // deadline is honored instead of starting a fresh 72h cycle.
                    val g = if (rawGov.capacityState == HER_UNKNOWN_CAPACITY_NONE) {
                        val since = rawGov.since.takeIf { it > 0L }
                            ?: action.updatedAt.takeIf { it > 0L } ?: now
                        val deadline = rawGov.retentionDeadlineAt.takeIf { it > 0L }
                            ?: (since + HER_UNKNOWN_RETENTION_MS)
                        rawGov.copy(
                            since = since,
                            retentionDeadlineAt = deadline,
                            nextCheckAt = rawGov.nextCheckAt?.takeIf { it > 0L } ?: deadline,
                            capacityState = HER_UNKNOWN_CAPACITY_ACTIVE
                        )
                    } else rawGov
                    action = action.copy(unknownGovernance = g.copy(
                        audit = g.audit.takeLast(HER_MAX_UNKNOWN_AUDIT),
                        checkCount = g.checkCount.coerceAtLeast(0)
                    ))
                } else if (action.unknownGovernance != null &&
                    action.unknownGovernance?.capacityState == HER_UNKNOWN_CAPACITY_NONE &&
                    action.unknownGovernance?.reviewState == HER_UNKNOWN_REVIEW_NONE
                ) {
                    // Preserve resolved UNKNOWN governance/audit on terminal actions; only drop empty legacy data.
                    action = action.copy(unknownGovernance = null)
                }
                action
            }
            .toMap()
        // Recompute reserved counts from authoritative active reservations; never refund confirmed.
        val activeReservations = intents.values.filter {
            it.budgetReservation?.state == HER_BUDGET_RESERVED
        }
        val reservedByChannel = activeReservations.groupBy { it.scopeId to (it.budgetReservation?.channel ?: "") }
        val globalReserved = activeReservations.count { it.budgetReservation?.globalDayKey == day }
        val globalConfirmed = behavior.roleGlobalOutreachBudget.globalOutreachCountToday.coerceAtLeast(0)
        val globalLimit = settings.globalDailyLimit.coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT)
        val normalizedScopes = scopes.mapValues { (scopeId, scope) ->
            val localKey = scopeId to HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION
            val qqKey = scopeId to HER_OUTREACH_CHANNEL_QQ_PRIVATE
            val nextLocal = scope.scheduler.localNotificationBudget.copy(
                reservedCountToday = (reservedByChannel[localKey]?.count { it.budgetReservation?.channelDayKey == day } ?: 0)
                    .coerceAtMost((scope.scheduler.localNotificationBudget.dailyLimit - scope.scheduler.localNotificationBudget.outreachCountToday).coerceAtLeast(0))
            )
            val nextQq = scope.scheduler.qqPrivateBudget.copy(
                reservedCountToday = (reservedByChannel[qqKey]?.count { it.budgetReservation?.channelDayKey == day } ?: 0)
                    .coerceAtMost((scope.scheduler.qqPrivateBudget.dailyLimit - scope.scheduler.qqPrivateBudget.outreachCountToday).coerceAtLeast(0))
            )
            scope.copy(scheduler = scope.scheduler.copy(
                localNotificationBudget = if (nextLocal == scope.scheduler.localNotificationBudget) scope.scheduler.localNotificationBudget
                    else nextLocal.copy(revision = scope.scheduler.localNotificationBudget.revision + 1),
                qqPrivateBudget = if (nextQq == scope.scheduler.qqPrivateBudget) scope.scheduler.qqPrivateBudget
                    else nextQq.copy(revision = scope.scheduler.qqPrivateBudget.revision + 1)
            ))
        }
        val rawGlobal = behavior.roleGlobalOutreachBudget
        val nextGlobal = rawGlobal.copy(
            globalOutreachDayKey = rawGlobal.globalOutreachDayKey.ifBlank { day },
            globalDailyLimit = globalLimit,
            globalOutreachCountToday = globalConfirmed,
            globalReservedCountToday = globalReserved.coerceAtMost((globalLimit - globalConfirmed).coerceAtLeast(0))
        )
        val global = if (nextGlobal == rawGlobal) rawGlobal else nextGlobal.copy(revision = rawGlobal.revision + 1)
        val history = behavior.history.takeLast(HER_MAX_ACTION_HISTORY)
        return behavior.copy(
            schemaVersion = HER_BEHAVIOR_SCHEMA_VERSION,
            roleGlobalOutreachBudget = global,
            scopes = normalizedScopes,
            intents = intents,
            history = history,
            scheduler = behavior.scheduler.copy(
                lastTickAt = behavior.scheduler.lastTickAt.coerceAtLeast(0L),
                revision = behavior.scheduler.revision.coerceAtLeast(0L)
            )
        )
    }

    private fun normalizeChannelBudget(
        raw: HerChannelBudgetState,
        channel: String,
        limit: Int,
        day: String
    ): HerChannelBudgetState {
        val next = raw.copy(
            channel = channel,
            outreachDayKey = raw.outreachDayKey.ifBlank { day },
            dailyLimit = limit,
            outreachCountToday = raw.outreachCountToday.coerceAtLeast(0),
            reservedCountToday = raw.reservedCountToday.coerceAtLeast(0),
            attemptCountToday = raw.attemptCountToday.coerceAtLeast(0),
            retryCountToday = raw.retryCountToday.coerceAtLeast(0),
            attemptDayKey = raw.attemptDayKey.ifBlank { day },
            retryDayKey = raw.retryDayKey.ifBlank { day }
        )
        return if (next == raw) raw else next.copy(revision = raw.revision + 1)
    }
}

internal fun localDayKey(now: Long): String =
    java.time.Instant.ofEpochMilli(now)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
        .toString()

internal fun normalizeTopicKey(text: String): String =
    text.trim().lowercase()
        .replace(Regex("[\\s\\p{Punct}，。！？、；：\"'“”‘’（）()【】\\[\\]{}]+"), "")
        .take(96)

internal fun HerState.isPrivateScope(scopeId: String): Boolean =
    identity.scopes.any { it.id == scopeId && it.type == HER_SCOPE_TYPE_PRIVATE }
