package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "source_migration_ledger",
    indices = [Index(value = ["newServerId"], unique = true)],
)
data class SourceMigrationLedgerEntity(
    @PrimaryKey
    val oldServerId: String,
    val newServerId: String,
    val status: String,
    val startedAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
    val offlineFilesRelocated: Boolean = false,
    val errorMessage: String? = null,
) {
    companion object {
        const val STATUS_PENDING: String = "PENDING"
        const val STATUS_DB_REMAPPED: String = "DB_REMAPPED"
        const val STATUS_COMPLETED: String = "COMPLETED"
        const val STATUS_FAILED: String = "FAILED"
    }
}
