package com.amplayer.navidrome.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Combined v18 -> v19 schema migration:
 * 1. Pre-provisions nullable `albums.description` and tri-state `albums.isExplicit` columns.
 * 2. Extends `local_root_snapshots` with `configHash` and `revisionHash` for persistent incremental
 *    local scanning.
 * 3. Creates `local_scan_audio_cache`, `local_scan_sidecar_cache`, and `local_scan_lyrics_cache`
 *    tables strictly isolated by `(serverId, rootId)`.
 */
internal val localScanIndexAndAlbumMetadataMigration: Migration = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `albums` ADD COLUMN `description` TEXT")
        db.execSQL("ALTER TABLE `albums` ADD COLUMN `isExplicit` INTEGER")

        db.execSQL("ALTER TABLE `local_root_snapshots` ADD COLUMN `configHash` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `local_root_snapshots` ADD COLUMN `revisionHash` TEXT NOT NULL DEFAULT ''")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `local_scan_audio_cache` (
                `serverId` TEXT NOT NULL,
                `rootId` TEXT NOT NULL,
                `uriString` TEXT NOT NULL,
                `sizeBytes` INTEGER NOT NULL,
                `lastModifiedMs` INTEGER NOT NULL,
                `encodingMarker` TEXT NOT NULL,
                `parserVersion` INTEGER NOT NULL,
                `metadataJson` TEXT NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`serverId`, `rootId`, `uriString`)
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `local_scan_sidecar_cache` (
                `serverId` TEXT NOT NULL,
                `rootId` TEXT NOT NULL,
                `uriString` TEXT NOT NULL,
                `sizeBytes` INTEGER NOT NULL,
                `lastModifiedMs` INTEGER NOT NULL,
                `kind` TEXT NOT NULL,
                `parserVersion` INTEGER NOT NULL,
                `payloadJson` TEXT NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`serverId`, `rootId`, `uriString`)
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `local_scan_lyrics_cache` (
                `serverId` TEXT NOT NULL,
                `rootId` TEXT NOT NULL,
                `songId` TEXT NOT NULL,
                `sourceKind` TEXT NOT NULL,
                `stampKey` TEXT NOT NULL,
                `sidecarUri` TEXT,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`serverId`, `rootId`, `songId`)
            )
            """.trimIndent(),
        )
    }
}
