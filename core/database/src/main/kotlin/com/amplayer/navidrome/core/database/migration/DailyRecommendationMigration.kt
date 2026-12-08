package com.amplayer.navidrome.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val dailyRecommendationMigration = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_sources (
                serverId TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, lifecycleToken TEXT NOT NULL,
                state TEXT NOT NULL, remoteNotBeforeMs INTEGER
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_scope_state (
                serverId TEXT NOT NULL, folderKey TEXT NOT NULL, samplingCursor TEXT, lastManualAtMs INTEGER,
                lastAccessAtMs INTEGER NOT NULL, algorithmVersion INTEGER NOT NULL, requestSeq INTEGER NOT NULL,
                catalogEpoch INTEGER NOT NULL, PRIMARY KEY(serverId, folderKey),
                FOREIGN KEY(serverId) REFERENCES daily_reco_sources(serverId) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_snapshots (
                serverId TEXT NOT NULL, folderKey TEXT NOT NULL, day INTEGER NOT NULL, revision INTEGER NOT NULL,
                state TEXT NOT NULL, algorithmVersion INTEGER NOT NULL, generatedAtMs INTEGER NOT NULL,
                zoneId TEXT NOT NULL, manualOrdinal INTEGER NOT NULL, itemCount INTEGER NOT NULL,
                coldUpgradeUsed INTEGER NOT NULL, repairUsed INTEGER NOT NULL, catalogEpoch INTEGER NOT NULL,
                PRIMARY KEY(serverId, folderKey, day),
                FOREIGN KEY(serverId, folderKey) REFERENCES daily_reco_scope_state(serverId, folderKey)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_folder_membership (
                serverId TEXT NOT NULL, songId TEXT NOT NULL, folderId TEXT NOT NULL, PRIMARY KEY(serverId, songId),
                FOREIGN KEY(serverId,songId) REFERENCES songs(serverId,id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_daily_reco_folder_membership_serverId_folderId_songId ON daily_reco_folder_membership (serverId, folderId, songId)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_items (
                serverId TEXT NOT NULL, folderKey TEXT NOT NULL, day INTEGER NOT NULL, position INTEGER NOT NULL,
                songId TEXT NOT NULL, lane TEXT NOT NULL, reasonCode TEXT, PRIMARY KEY(serverId, folderKey, day, position),
                FOREIGN KEY(serverId,folderKey,day) REFERENCES daily_reco_snapshots(serverId,folderKey,day)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_daily_reco_items_serverId_folderKey_day_songId ON daily_reco_items (serverId, folderKey, day, songId)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_listen_events (
                serverId TEXT NOT NULL, eventId TEXT NOT NULL, songId TEXT NOT NULL, occurredAtMs INTEGER NOT NULL,
                outcome TEXT NOT NULL, heardMs INTEGER NOT NULL, PRIMARY KEY(serverId, eventId),
                FOREIGN KEY(serverId) REFERENCES daily_reco_sources(serverId) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_daily_reco_listen_events_serverId_occurredAtMs_eventId ON daily_reco_listen_events (serverId, occurredAtMs, eventId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_daily_reco_listen_events_serverId_songId_occurredAtMs ON daily_reco_listen_events (serverId, songId, occurredAtMs)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_reco_affinity (
                serverId TEXT NOT NULL, folderKey TEXT NOT NULL, dimension TEXT NOT NULL, affinityKey TEXT NOT NULL,
                weight REAL NOT NULL, computedAtMs INTEGER NOT NULL, algorithmVersion INTEGER NOT NULL,
                PRIMARY KEY(serverId, folderKey, dimension, affinityKey),
                FOREIGN KEY(serverId,folderKey) REFERENCES daily_reco_scope_state(serverId,folderKey)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
    }
}
