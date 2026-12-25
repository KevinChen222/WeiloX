package com.amplayer.navidrome.migration

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.migration.SourceServerIdRemapper
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.server.LegacyMigrationUiBridge
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Room-backed implementation of [LegacyDatabaseRemapper] delegating to [SourceServerIdRemapper].
 */
@Singleton
class RoomLegacyDatabaseRemapper @Inject constructor(
    private val remapper: SourceServerIdRemapper,
) : LegacyDatabaseRemapper {

    override suspend fun remapServerId(
        oldServerId: ServerId,
        newServerId: ServerId,
        oldOfflineDirPrefix: String,
        newOfflineDirPrefix: String,
    ): Result<Unit> = runSuspendCatching {
        remapper.remapServerIdInDatabase(
            oldServerId = oldServerId,
            newServerId = newServerId,
            oldOfflineDirPrefix = oldOfflineDirPrefix,
            newOfflineDirPrefix = newOfflineDirPrefix,
        )
        Unit
    }

    override suspend fun markOfflineFilesRelocated(
        oldServerId: ServerId,
        completedAtEpochMs: Long,
    ) {
        remapper.markOfflineFilesRelocated(
            oldServerId = oldServerId,
            completedAtEpochMs = completedAtEpochMs,
        )
    }

    override suspend fun listPendingOfflineRelocations(): List<PendingOfflineRelocation> =
        remapper.listPendingOfflineRelocations().map { ledger ->
            PendingOfflineRelocation(
                oldServerId = ServerId(ledger.oldServerId),
                newServerId = ServerId(ledger.newServerId),
                startedAtEpochMs = ledger.startedAtEpochMs,
            )
        }
}

/**
 * Bridges [LegacySubsonicMigrationCoordinator] into the UI & ADB automation [LegacyMigrationUiBridge].
 *
 * Uses a single eager collector so synchronous `.value` reads in [com.amplayer.navidrome.automation.AppAutomationStateProvider]
 * and [com.amplayer.navidrome.automation.ui.AppUiAutomationHostBridge] always observe fresh state.
 */
@Singleton
class CoordinatorLegacyMigrationUiBridge internal constructor(
    private val coordinator: LegacySubsonicMigrationCoordinator,
    externalScope: CoroutineScope? = null,
) : LegacyMigrationUiBridge {

    @Inject
    constructor(
        coordinator: LegacySubsonicMigrationCoordinator,
    ) : this(
        coordinator = coordinator,
        externalScope = null,
    )

    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _pendingLegacyCount = MutableStateFlow(0)
    private val _isNavidromePluginInstalled = MutableStateFlow(false)

    override val pendingLegacyCount: StateFlow<Int> = _pendingLegacyCount.asStateFlow()
    override val isNavidromePluginInstalled: StateFlow<Boolean> = _isNavidromePluginInstalled.asStateFlow()

    init {
        scope.launch {
            coordinator.uiState.collect { state ->
                _pendingLegacyCount.value = state.candidates.size
                _isNavidromePluginInstalled.value = state.isNavidromePluginInstalled
            }
        }
    }

    override suspend fun migrateAll(): Result<Int> = runSuspendCatching {
        val outcomes = coordinator.migrateAllPending()
        val firstFailure = outcomes.firstNotNullOfOrNull { it as? LegacyMigrationOutcome.Failed }
        if (firstFailure != null) {
            throw IllegalStateException(firstFailure.reason)
        }
        val missingPlugin = outcomes.firstNotNullOfOrNull { it as? LegacyMigrationOutcome.PluginNotInstalled }
        if (missingPlugin != null) {
            throw IllegalStateException("Required plugin ${missingPlugin.requiredPackageId} is not installed")
        }
        outcomes.count { it is LegacyMigrationOutcome.Migrated }
    }

    override suspend fun clearLegacyServers(): Result<Int> = coordinator.clearLegacyServers()
}
