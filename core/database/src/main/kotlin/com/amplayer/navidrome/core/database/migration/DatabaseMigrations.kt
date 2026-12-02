package com.amplayer.navidrome.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Formal Room schema migrations for [com.amplayer.navidrome.core.database.AmPlayerDatabase].
 */
object DatabaseMigrations {

    /**
     * Adds M2 playback queue snapshot and listening history tables while preserving all v1
     * library, FTS4, and lyrics cache data.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `playback_queue_state` (
                    `serverId` TEXT NOT NULL,
                    `currentIndex` INTEGER NOT NULL,
                    `positionMs` INTEGER NOT NULL,
                    `repeatMode` TEXT NOT NULL,
                    `isShuffleEnabled` INTEGER NOT NULL,
                    `isAutoplayEnabled` INTEGER NOT NULL,
                    `sourceTitle` TEXT,
                    `sourceType` TEXT,
                    `sourceId` TEXT,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`)
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `playback_queue_items` (
                    `serverId` TEXT NOT NULL,
                    `orderIndex` INTEGER NOT NULL,
                    `queueItemId` TEXT NOT NULL,
                    `originalIndex` INTEGER NOT NULL,
                    `section` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `addedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `orderIndex`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_playback_queue_items_serverId_orderIndex`
                ON `playback_queue_items` (`serverId`, `orderIndex`)
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_playback_queue_items_serverId_songId`
                ON `playback_queue_items` (`serverId`, `songId`)
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `listening_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `playedAtEpochMs` INTEGER NOT NULL,
                    `durationPlayedMs` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_listening_history_serverId_playedAtEpochMs`
                ON `listening_history` (`serverId`, `playedAtEpochMs`)
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_listening_history_serverId_songId`
                ON `listening_history` (`serverId`, `songId`)
                """.trimIndent(),
            )
        }
    }

    /**
     * Extends `song_lyrics_cache` with per-song user timeline offset (`userOffsetMs`) and
     * serialized payload schema versioning (`formatVersion`) while preserving all v2 rows.
     */
    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `song_lyrics_cache` ADD COLUMN `userOffsetMs` INTEGER NOT NULL DEFAULT 0",
            )
            db.execSQL(
                "ALTER TABLE `song_lyrics_cache` ADD COLUMN `formatVersion` INTEGER NOT NULL DEFAULT 1",
            )
        }
    }

    /**
     * Adds M6 offline download tracking and offline scrobble/star sync mutation queues while
     * preserving all v3 library, playback, and lyrics cache data.
     */
    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `offline_downloads` (
                    `serverId` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `localFilePath` TEXT NOT NULL,
                    `format` TEXT NOT NULL,
                    `maxBitRateKbps` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `bytesDownloaded` INTEGER NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `albumId` TEXT,
                    `playlistId` TEXT,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `completedAtEpochMs` INTEGER,
                    `errorMessage` TEXT,
                    PRIMARY KEY(`serverId`, `songId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_offline_downloads_serverId_status`
                ON `offline_downloads` (`serverId`, `status`)
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_offline_downloads_serverId_createdAtEpochMs`
                ON `offline_downloads` (`serverId`, `createdAtEpochMs`)
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `pending_scrobbles` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `playedAtEpochMs` INTEGER NOT NULL,
                    `retryCount` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_pending_scrobbles_serverId_playedAtEpochMs`
                ON `pending_scrobbles` (`serverId`, `playedAtEpochMs`)
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `pending_star_mutations` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `targetType` TEXT NOT NULL,
                    `targetId` TEXT NOT NULL,
                    `isStarred` INTEGER NOT NULL,
                    `createdAtEpochMs` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_pending_star_mutations_serverId_createdAtEpochMs`
                ON `pending_star_mutations` (`serverId`, `createdAtEpochMs`)
                """.trimIndent(),
            )
        }
    }

    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE songs ADD COLUMN composers TEXT NOT NULL DEFAULT '[]'")
        }
    }

    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE playlists ADD COLUMN isSmart INTEGER NOT NULL DEFAULT 0")
            // Existing remote metadata predates permission flags and must be refreshed before editing.
            db.execSQL("ALTER TABLE playlists ADD COLUMN isReadOnly INTEGER NOT NULL DEFAULT 1")
        }
    }

    /**
     * Adds nullable album-level `copyright` metadata column while preserving all existing v6
     * albums, songs, playlists, lyrics cache, and offline data.
     */
    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `copyright` TEXT")
        }
    }

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
    )
}
