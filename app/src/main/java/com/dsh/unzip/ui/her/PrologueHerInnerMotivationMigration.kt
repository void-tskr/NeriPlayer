package com.dsh.unzip.ui.her

/**
 * Schema 11 (1.7.1) -> 12 (1.8.0) migration. Adds safe, empty 1.8 state and
 * migrates old proactive settings without fabricating history. The legacy
 * activeDailyLimit is written ONCE to the role-level budget; per-Scope channel
 * budgets are only per-channel caps and never multiply the role-level total.
 */
internal object PrologueHerInnerMotivationMigration {
    fun needed(state: HerState): Boolean = state.schemaVersion < HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION) {
            "Inner motivation migration requires Schema 11, got ${state.schemaVersion}"
        }
        val old = state.settings
        val oldLimit = old.activeDailyLimit.coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT)
        val oldQqEffective = old.activeEnabled && old.qq.activeEnabled
        val dayKey = java.time.Instant.ofEpochMilli(now)
            .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        val privateScopes = state.identity.scopes.filter {
            it.type == HER_SCOPE_TYPE_PRIVATE && it.characterInstanceId == state.characterInstanceId
        }
        val scopes = privateScopes.associate { scope ->
            scope.id to HerBehaviorScopeState(
                scopeId = scope.id,
                scheduler = HerBehaviorScopeSchedulerState(
                    scopeId = scope.id,
                    localNotificationBudget = HerChannelBudgetState(
                        channel = HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION,
                        outreachDayKey = dayKey,
                        dailyLimit = oldLimit,
                        attemptDayKey = dayKey,
                        retryDayKey = dayKey
                    ),
                    qqPrivateBudget = HerChannelBudgetState(
                        channel = HER_OUTREACH_CHANNEL_QQ_PRIVATE,
                        outreachDayKey = dayKey,
                        dailyLimit = minOf(oldLimit, HER_BEHAVIOR_DEFAULT_QQ_LIMIT),
                        attemptDayKey = dayKey,
                        retryDayKey = dayKey
                    )
                )
            )
        }
        val migrationState = if (old.activeEnabled) {
            HerBehaviorMigrationState.LEGACY_ON_PENDING_CONFIRMATION
        } else {
            HerBehaviorMigrationState.LEGACY_OFF
        }
        val migrated = state.copy(
            schemaVersion = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
            settings = old.copy(
                activeEnabled = old.activeEnabled,
                qq = old.qq.copy(activeEnabled = oldQqEffective),
                behaviorEnabled = false,
                behaviorDailyGenerationLimit = old.behaviorDailyGenerationLimit
                    .coerceIn(1, HER_BEHAVIOR_MAX_DAILY_LIMIT),
                globalDailyLimit = oldLimit,
                localNotificationDailyLimit = oldLimit,
                qqPrivateDailyLimit = minOf(oldLimit, HER_BEHAVIOR_DEFAULT_QQ_LIMIT),
                localNotificationCooldownMinutes = null,
                qqPrivateCooldownMinutes = null
            ),
            characterBody = HerCharacterBodyState(
                sleep = HerSleepPressureState(
                    pressure = 0.0,
                    mode = HerSleepMode.AWAKE,
                    lastAdvancedAt = now,
                    revision = 0L
                ),
                episodes = emptyList(),
                lastUpdatedAt = now
            ),
            motivation = HerMotivationState(
                desires = emptyList(),
                boredom = privateScopes.associate { it.id to HerBoredomState(scopeId = it.id, lastAdvancedAt = now) },
                novelty = privateScopes.associate { it.id to HerNoveltyState(scopeId = it.id, lastAdvancedAt = now) },
                intentions = emptyList(),
                cursors = emptyMap(),
                lastDriveFrame = null,
                lastAdvancedAt = now
            ),
            behavior = HerBehaviorState(
                migrationState = migrationState,
                roleGlobalOutreachBudget = HerGlobalOutreachBudgetState(
                    globalOutreachDayKey = dayKey,
                    globalDailyLimit = oldLimit,
                    globalOutreachCountToday = 0,
                    globalReservedCountToday = 0,
                    lastGlobalOutreachAt = null,
                    lastGlobalOutreachIntentId = null,
                    globalCooldownUntil = null,
                    revision = 0L
                ),
                scopes = scopes,
                intents = emptyMap(),
                history = emptyList(),
                scheduler = HerBehaviorSchedulerState(lastTickAt = now, nextWakeAt = null)
            ),
            lastMigrationId = migrationId,
            migrationAudits = (state.migrationAudits + HerMigrationAudit(
                id = migrationId,
                kind = HER_MIGRATION_KIND_INNER_MOTIVATION,
                fromSchema = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                toSchema = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                fromLegacyVersion = state.legacyMigrationVersion,
                toLegacyVersion = state.legacyMigrationVersion,
                status = HER_MIGRATION_STATUS_STATE_COMMITTED,
                backupRef = backupRef,
                startedAt = startedAt,
                completedAt = now,
                counts = "scopes=${privateScopes.size},roleGlobalBudgetCopies=1,channelBudgets=${privateScopes.size * 2},intents=0,episodes=0,unknownGovernance=0",
                quarantineCount = 0
            )).takeLast(100),
            stateRevision = state.stateRevision + 1,
            identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
        )
        return PrologueHerMotivationNormalize.normalize(migrated)
    }
}
