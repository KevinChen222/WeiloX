package com.amplayer.navidrome.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Drops the deprecated host daily recommendation tables in child-before-parent foreign-key order
 * while preserving all catalog, playback history, offline downloads, and migration ledger rows.
 */
internal val dropDailyRecommendationTablesMigration: Migration = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_affinity`")
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_listen_events`")
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_items`")
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_folder_membership`")
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_snapshots`")
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_scope_state`")
        db.execSQL("DROP TABLE IF EXISTS `daily_reco_sources`")
    }
}
