package com.amplayer.navidrome.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Extends `pending_scrobbles` with nullable compact song snapshots, playback metrics, source
 * context, offline playback flag, session dedup key, and crash-recoverable draft state while
 * preserving all legacy v17 queued rows with null/default values.
 */
internal val extendPendingScrobblesMigration: Migration = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `songSnapshotJson` TEXT")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `startedAtEpochMs` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `endedAtEpochMs` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `playedDurationMs` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `durationMs` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `startPositionMs` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `endPositionMs` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `playbackSpeed` REAL")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `endReason` TEXT")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `eventType` TEXT")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `mediaType` TEXT")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `sourceContextJson` TEXT")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `isOfflinePlayback` INTEGER")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `sessionKey` TEXT")
        db.execSQL("ALTER TABLE `pending_scrobbles` ADD COLUMN `isDraft` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS `index_pending_scrobbles_serverId_sessionKey`
            ON `pending_scrobbles` (`serverId`, `sessionKey`)
            """.trimIndent(),
        )
    }
}
