package com.amplayer.navidrome.migration

import com.amplayer.navidrome.core.model.ServerId

/**
 * Crash-recovery record for a database migration whose Room rows were remapped to [newServerId]
 * (`DB_REMAPPED`) before permanent offline files finished relocating on disk.
 */
data class PendingOfflineRelocation(
    val oldServerId: ServerId,
    val newServerId: ServerId,
    val startedAtEpochMs: Long = 0L,
)

/**
 * Narrow database remapping SPI bridging [LegacySubsonicMigrationCoordinator] to the atomic Room
 * `serverId` remapper without coupling `:app` migration logic directly to Room SQL internals.
 */
interface LegacyDatabaseRemapper {

    /**
     * Atomically remaps all Room library, history, lyrics, queue, recommendation, and offline
     * download rows from [oldServerId] to [newServerId], rewriting `offline_downloads.localFilePath`
     * prefixes from [oldOfflineDirPrefix] to [newOfflineDirPrefix] and recording `DB_REMAPPED` in
     * `source_migration_ledger`.
     */
    suspend fun remapServerId(
        oldServerId: ServerId,
        newServerId: ServerId,
        oldOfflineDirPrefix: String,
        newOfflineDirPrefix: String,
    ): Result<Unit>

    /**
     * Marks offline file relocation complete (`COMPLETED`, `offlineFilesRelocated = 1`) for
     * [oldServerId] in `source_migration_ledger`.
     */
    suspend fun markOfflineFilesRelocated(
        oldServerId: ServerId,
        completedAtEpochMs: Long,
    )

    /**
     * Returns all ledger entries currently in `DB_REMAPPED` state with `offlineFilesRelocated = 0`
     * so startup recovery can finish interrupted directory moves idempotently.
     */
    suspend fun listPendingOfflineRelocations(): List<PendingOfflineRelocation>

    companion object {
        val NoOp: LegacyDatabaseRemapper = object : LegacyDatabaseRemapper {
            override suspend fun remapServerId(
                oldServerId: ServerId,
                newServerId: ServerId,
                oldOfflineDirPrefix: String,
                newOfflineDirPrefix: String,
            ): Result<Unit> = Result.success(Unit)

            override suspend fun markOfflineFilesRelocated(
                oldServerId: ServerId,
                completedAtEpochMs: Long,
            ) = Unit

            override suspend fun listPendingOfflineRelocations(): List<PendingOfflineRelocation> =
                emptyList()
        }
    }
}
