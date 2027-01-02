package com.amplayer.navidrome.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Formal Room schema migrations for [com.amplayer.navidrome.core.database.AmPlayerDatabase].
 */
object DatabaseMigrations {

    /**
     * Adds playback queue snapshot and listening history tables while preserving all v1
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
     * Adds offline download tracking and offline scrobble/star sync mutation queues while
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

    /**
     * Adds persistent cache freshness ledger (`cache_freshness_ledger`), user-owned lyrics offset
     * table (`song_lyrics_user_offsets`), and remote track probe cache (`remote_track_probe_cache`).
     * Migrates non-zero user lyrics offsets out of `song_lyrics_cache` and removes legacy
     * `formatVersion = 0` empty placeholder rows.
     */
    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `cache_freshness_ledger` (
                    `serverId` TEXT NOT NULL,
                    `folderScope` TEXT NOT NULL,
                    `resourceKind` TEXT NOT NULL,
                    `resourceId` TEXT NOT NULL,
                    `variant` TEXT NOT NULL,
                    `lastValidatedAtEpochMs` INTEGER NOT NULL,
                    `lastAccessedAtEpochMs` INTEGER NOT NULL,
                    `lastAttemptAtEpochMs` INTEGER NOT NULL,
                    `retryNotBeforeEpochMs` INTEGER NOT NULL,
                    `completeness` TEXT NOT NULL,
                    `etag` TEXT,
                    `approxBytes` INTEGER NOT NULL,
                    `generation` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `folderScope`, `resourceKind`, `resourceId`, `variant`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_cache_freshness_ledger_serverId_resourceKind`
                ON `cache_freshness_ledger` (`serverId`, `resourceKind`)
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_cache_freshness_ledger_serverId_lastAccessedAtEpochMs`
                ON `cache_freshness_ledger` (`serverId`, `lastAccessedAtEpochMs`)
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `song_lyrics_user_offsets` (
                    `serverId` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `userOffsetMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `songId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT OR REPLACE INTO `song_lyrics_user_offsets` (
                    `serverId`, `songId`, `userOffsetMs`, `updatedAtEpochMs`
                )
                SELECT `serverId`, `songId`, `userOffsetMs`, `cachedAtEpochMs`
                FROM `song_lyrics_cache`
                WHERE `userOffsetMs` != 0
                """.trimIndent(),
            )
            db.execSQL(
                """
                DELETE FROM `song_lyrics_cache`
                WHERE `formatVersion` = 0 AND `rawPayload` = ''
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `remote_track_probe_cache` (
                    `serverId` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `sourceFingerprint` TEXT NOT NULL,
                    `payloadJson` TEXT NOT NULL,
                    `isSupported` INTEGER NOT NULL,
                    `validatedAtEpochMs` INTEGER NOT NULL,
                    `lastAccessedAtEpochMs` INTEGER NOT NULL,
                    `approxBytes` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `songId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_remote_track_probe_cache_serverId_lastAccessedAtEpochMs`
                ON `remote_track_probe_cache` (`serverId`, `lastAccessedAtEpochMs`)
                """.trimIndent(),
            )
        }
    }

    // v8 did not store root provenance. The first complete scans adopt rows using the manifest
    // and playback paths. Keep existing catalog rows and references intact during migration.
    val MIGRATION_8_9: Migration = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `local_root_snapshots` (`serverId` TEXT NOT NULL, " +
                    "`rootId` TEXT NOT NULL, `uri` TEXT NOT NULL, `pendingReconnect` INTEGER NOT NULL, " +
                    "`lastScannedAtEpochMs` INTEGER, PRIMARY KEY(`serverId`, `rootId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `local_root_entries` (`serverId` TEXT NOT NULL, " +
                    "`rootId` TEXT NOT NULL, `kind` TEXT NOT NULL, `scanId` TEXT NOT NULL, `itemId` TEXT NOT NULL, " +
                    "`copyright` TEXT, PRIMARY KEY(`serverId`, `rootId`, `kind`, `scanId`))",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_local_root_entries_serverId_kind_itemId` ON " +
                    "`local_root_entries` (`serverId`, `kind`, `itemId`)",
            )
        }
    }

    /**
     * Adds Hi-Fi audiophile metadata columns (`songs`, `albums`), technical filter indices on
     * `songs`, 75fps CUE frame bounds, and the precomputed `local_folder_nodes` directory tree
     * table while preserving all v9 data.
     */
    val MIGRATION_9_10: Migration = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `relativeDirectoryPath` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `fileName` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `isHiRes` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `recordLabel` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `catalogNumber` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `releaseVersion` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `originalReleaseDate` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `musicBrainzId` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `dynamicRangeDr` INTEGER")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `dynamicRangeSource` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `cueFrameRate75Start` INTEGER")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `cueFrameRate75End` INTEGER")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `cuePregapFrames75` INTEGER")

            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_serverId_relativeDirectoryPath` " +
                    "ON `songs` (`serverId`, `relativeDirectoryPath`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_serverId_isHiRes` " +
                    "ON `songs` (`serverId`, `isHiRes`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_serverId_suffix` " +
                    "ON `songs` (`serverId`, `suffix`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_serverId_samplingRateHz` " +
                    "ON `songs` (`serverId`, `samplingRateHz`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_serverId_bitDepth` " +
                    "ON `songs` (`serverId`, `bitDepth`)",
            )

            db.execSQL("ALTER TABLE `albums` ADD COLUMN `recordLabel` TEXT")
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `catalogNumber` TEXT")
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `releaseVersion` TEXT")
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `originalReleaseDate` TEXT")
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `musicBrainzId` TEXT")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `local_folder_nodes` (
                    `serverId` TEXT NOT NULL,
                    `rootId` TEXT NOT NULL,
                    `relativePath` TEXT NOT NULL,
                    `parentPath` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `songCount` INTEGER NOT NULL,
                    `subfolderCount` INTEGER NOT NULL,
                    `coverSongId` TEXT,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `rootId`, `relativePath`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_local_folder_nodes_serverId_rootId_parentPath` " +
                    "ON `local_folder_nodes` (`serverId`, `rootId`, `parentPath`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_local_folder_nodes_serverId_parentPath` " +
                    "ON `local_folder_nodes` (`serverId`, `parentPath`)",
            )
        }
    }

    val MIGRATION_10_11: Migration = dailyRecommendationMigration

    /**
     * Adds nullable track tempo (`bpm`) column to `songs` while preserving all v11 catalog,
     * playback, lyrics, and daily recommendation data.
     */
    val MIGRATION_11_12: Migration = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `bpm` INTEGER")
        }
    }

    /**
     * Adds nullable server last-played timestamp (`playedAtEpochMs`) column to `songs` while
     * preserving all v12 catalog, playback, lyrics, and daily recommendation data.
     */
    val MIGRATION_12_13: Migration = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `playedAtEpochMs` INTEGER")
        }
    }

    /**
     * Adds nullable `sourcePayloadJson` columns to `songs`, `albums`, `artists`, and `playlists`
     * for lossless plugin metadata round-trips while preserving all v13 data.
     */
    val MIGRATION_13_14: Migration = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `sourcePayloadJson` TEXT")
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `sourcePayloadJson` TEXT")
            db.execSQL("ALTER TABLE `artists` ADD COLUMN `sourcePayloadJson` TEXT")
            db.execSQL("ALTER TABLE `playlists` ADD COLUMN `sourcePayloadJson` TEXT")
        }
    }

    /**
     * Adds non-null `releaseTypes` JSON string-list column to `albums` (default `'[]'`, matching
     * [com.amplayer.navidrome.core.database.converter.DatabaseConverters.fromStringList]) while
     * preserving all existing v14 catalog, playback, lyrics, offline, and recommendation data.
     */
    val MIGRATION_14_15: Migration = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `albums` ADD COLUMN `releaseTypes` TEXT NOT NULL DEFAULT '[]'")
        }
    }

    /**
     * Adds `source_migration_ledger` with a unique index on `newServerId` to track lossless
     * `serverId` remapping and crash-recoverable offline file relocation.
     */
    val MIGRATION_15_16: Migration = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `source_migration_ledger` (
                    `oldServerId` TEXT NOT NULL,
                    `newServerId` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `startedAtEpochMs` INTEGER NOT NULL,
                    `completedAtEpochMs` INTEGER,
                    `offlineFilesRelocated` INTEGER NOT NULL,
                    `errorMessage` TEXT,
                    PRIMARY KEY(`oldServerId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE UNIQUE INDEX IF NOT EXISTS `index_source_migration_ledger_newServerId`
                ON `source_migration_ledger` (`newServerId`)
                """.trimIndent(),
            )
        }
    }

    val MIGRATION_16_17: Migration = dropDailyRecommendationTablesMigration

    val MIGRATION_17_18: Migration = extendPendingScrobblesMigration

    val MIGRATION_18_19: Migration = localScanIndexAndAlbumMetadataMigration

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
        MIGRATION_10_11,
        MIGRATION_11_12,
        MIGRATION_12_13,
        MIGRATION_13_14,
        MIGRATION_14_15,
        MIGRATION_15_16,
        MIGRATION_16_17,
        MIGRATION_17_18,
        MIGRATION_18_19,
    )
}
