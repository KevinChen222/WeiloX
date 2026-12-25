package com.amplayer.navidrome.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.amplayer.navidrome.core.database.converter.DatabaseConverters
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.CacheFreshnessLedgerDao
import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.GenreDao
import com.amplayer.navidrome.core.database.dao.LocalFolderBrowseDao
import com.amplayer.navidrome.core.database.dao.LocalRootDao
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.MusicFolderDao
import com.amplayer.navidrome.core.database.dao.OfflineDownloadDao
import com.amplayer.navidrome.core.database.dao.PlaybackPersistenceDao
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.database.dao.SearchDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.dao.SourceMigrationLedgerDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumFtsEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.ArtistFtsEntity
import com.amplayer.navidrome.core.database.entity.CacheFreshnessLedgerEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationAffinityEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationItemEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationScopeStateEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.database.entity.GenreEntity
import com.amplayer.navidrome.core.database.entity.ListeningHistoryEntity
import com.amplayer.navidrome.core.database.entity.LocalFolderNodeEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.entity.MusicFolderEntity
import com.amplayer.navidrome.core.database.entity.OfflineDownloadEntity
import com.amplayer.navidrome.core.database.entity.PendingScrobbleEntity
import com.amplayer.navidrome.core.database.entity.PendingStarMutationEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueItemEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueStateEntity
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.database.entity.RemoteTrackProbeEntity
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongFtsEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.database.entity.SongLyricsUserOffsetEntity
import com.amplayer.navidrome.core.database.entity.SourceMigrationLedgerEntity

/**
 * Offline-first Room SSOT database for multi-server Navidrome / OpenSubsonic metadata,
 * Paging 3 remote keys, FTS4 full-text indexes, lazy-loaded lyrics cache, playback
 * queue/history persistence, offline downloads, offline sync queues, and persistent
 * cache freshness/probe tables.
 */
@Database(
    entities = [
        AlbumEntity::class,
        AlbumFtsEntity::class,
        AlbumArtistCrossRef::class,
        AlbumListEntryEntity::class,
        SongEntity::class,
        SongFtsEntity::class,
        SongArtistCrossRef::class,
        SongGenreCrossRef::class,
        ArtistEntity::class,
        ArtistFtsEntity::class,
        PlaylistEntity::class,
        PlaylistSongCrossRef::class,
        GenreEntity::class,
        MusicFolderEntity::class,
        RemoteKeyEntity::class,
        SongLyricsCacheEntity::class,
        PlaybackQueueStateEntity::class,
        PlaybackQueueItemEntity::class,
        ListeningHistoryEntity::class,
        OfflineDownloadEntity::class,
        PendingScrobbleEntity::class,
        PendingStarMutationEntity::class,
        CacheFreshnessLedgerEntity::class,
        SongLyricsUserOffsetEntity::class,
        RemoteTrackProbeEntity::class,
        LocalRootSnapshotEntity::class,
        LocalRootEntryEntity::class,
        LocalFolderNodeEntity::class,
        DailyRecommendationAffinityEntity::class,
        DailyRecommendationFolderMembershipEntity::class,
        DailyRecommendationItemEntity::class,
        DailyRecommendationListenEventEntity::class,
        DailyRecommendationScopeStateEntity::class,
        DailyRecommendationSnapshotEntity::class,
        DailyRecommendationSourceEntity::class,
        SourceMigrationLedgerEntity::class,
    ],
    version = 16,
    exportSchema = true,
)
@TypeConverters(DatabaseConverters::class)
abstract class AmPlayerDatabase : RoomDatabase() {
    abstract fun albumDao(): AlbumDao
    abstract fun songDao(): SongDao
    abstract fun artistDao(): ArtistDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun genreDao(): GenreDao
    abstract fun musicFolderDao(): MusicFolderDao
    abstract fun remoteKeyDao(): RemoteKeyDao
    abstract fun lyricsCacheDao(): LyricsCacheDao
    abstract fun searchDao(): SearchDao
    abstract fun playbackPersistenceDao(): PlaybackPersistenceDao
    abstract fun offlineDownloadDao(): OfflineDownloadDao
    abstract fun syncMutationDao(): SyncMutationDao
    abstract fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao
    abstract fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao
    abstract fun remoteTrackProbeDao(): RemoteTrackProbeDao
    abstract fun localRootDao(): LocalRootDao
    abstract fun localFolderBrowseDao(): LocalFolderBrowseDao
    abstract fun dailyRecommendationDao(): DailyRecommendationDao
    abstract fun sourceMigrationLedgerDao(): SourceMigrationLedgerDao
}
