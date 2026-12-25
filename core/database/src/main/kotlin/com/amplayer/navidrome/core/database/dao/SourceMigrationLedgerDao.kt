package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.amplayer.navidrome.core.database.entity.SourceMigrationLedgerEntity

@Dao
interface SourceMigrationLedgerDao {

    @Query("SELECT * FROM source_migration_ledger WHERE oldServerId = :oldServerId LIMIT 1")
    suspend fun getByOldServerId(oldServerId: String): SourceMigrationLedgerEntity?

    @Query("SELECT * FROM source_migration_ledger WHERE newServerId = :newServerId LIMIT 1")
    suspend fun getByNewServerId(newServerId: String): SourceMigrationLedgerEntity?

    @Query("SELECT * FROM source_migration_ledger ORDER BY startedAtEpochMs ASC")
    suspend fun listAll(): List<SourceMigrationLedgerEntity>

    @Query("SELECT * FROM source_migration_ledger WHERE status = :status ORDER BY startedAtEpochMs ASC")
    suspend fun listByStatus(status: String): List<SourceMigrationLedgerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SourceMigrationLedgerEntity)

    @Query(
        """
        UPDATE source_migration_ledger
        SET status = 'DB_REMAPPED', errorMessage = NULL
        WHERE oldServerId = :oldServerId
        """,
    )
    suspend fun markDbRemapped(oldServerId: String)

    @Query(
        """
        UPDATE source_migration_ledger
        SET status = 'COMPLETED',
            offlineFilesRelocated = 1,
            completedAtEpochMs = :completedAtEpochMs,
            errorMessage = NULL
        WHERE oldServerId = :oldServerId
        """,
    )
    suspend fun markCompleted(oldServerId: String, completedAtEpochMs: Long)

    @Query(
        """
        UPDATE source_migration_ledger
        SET status = 'FAILED', errorMessage = :errorMessage
        WHERE oldServerId = :oldServerId
        """,
    )
    suspend fun markFailed(oldServerId: String, errorMessage: String)
}
