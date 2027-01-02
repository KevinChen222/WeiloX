package com.amplayer.navidrome.core.database.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseModuleContract
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.LocalScanIndexStore
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.CacheFreshnessLedgerDao
import com.amplayer.navidrome.core.database.dao.GenreDao
import com.amplayer.navidrome.core.database.dao.LocalFolderBrowseDao
import com.amplayer.navidrome.core.database.dao.LocalRootDao
import com.amplayer.navidrome.core.database.dao.LocalScanIndexDao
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
import com.amplayer.navidrome.core.database.migration.DatabaseMigrations
import com.amplayer.navidrome.core.database.repository.OfflineFirstLibraryRepository
import com.amplayer.navidrome.core.database.repository.RoomLocalScanIndexStore
import com.amplayer.navidrome.core.database.repository.RoomLyricsCacheRepository
import com.amplayer.navidrome.core.database.repository.RoomOfflineDownloadStore
import com.amplayer.navidrome.core.database.repository.RoomOtherCacheRepository
import com.amplayer.navidrome.core.database.repository.RoomPlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.repository.RoomSyncMutationRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    internal fun createAmPlayerDatabaseBuilder(
        context: Context,
        name: String = DatabaseModuleContract.DATABASE_NAME,
        migrations: Array<Migration> = DatabaseMigrations.ALL,
    ): RoomDatabase.Builder<AmPlayerDatabase> = Room.databaseBuilder(
        context,
        AmPlayerDatabase::class.java,
        name,
    )
        .addMigrations(*migrations)
        .addCallback(
            object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    db.query("PRAGMA busy_timeout = 10000").use { it.moveToFirst() }
                }
            },
        )

    @Provides
    @Singleton
    fun provideAmPlayerDatabase(
        @ApplicationContext context: Context,
    ): AmPlayerDatabase = createAmPlayerDatabaseBuilder(context).build()

    @Provides
    fun provideAlbumDao(database: AmPlayerDatabase): AlbumDao = database.albumDao()

    @Provides
    fun provideSongDao(database: AmPlayerDatabase): SongDao = database.songDao()

    @Provides
    fun provideArtistDao(database: AmPlayerDatabase): ArtistDao = database.artistDao()

    @Provides
    fun providePlaylistDao(database: AmPlayerDatabase): PlaylistDao = database.playlistDao()

    @Provides
    fun provideGenreDao(database: AmPlayerDatabase): GenreDao = database.genreDao()

    @Provides
    fun provideMusicFolderDao(database: AmPlayerDatabase): MusicFolderDao = database.musicFolderDao()

    @Provides
    fun provideRemoteKeyDao(database: AmPlayerDatabase): RemoteKeyDao = database.remoteKeyDao()

    @Provides
    fun provideLyricsCacheDao(database: AmPlayerDatabase): LyricsCacheDao = database.lyricsCacheDao()

    @Provides
    fun provideSearchDao(database: AmPlayerDatabase): SearchDao = database.searchDao()

    @Provides
    fun providePlaybackPersistenceDao(database: AmPlayerDatabase): PlaybackPersistenceDao =
        database.playbackPersistenceDao()

    @Provides
    fun provideOfflineDownloadDao(database: AmPlayerDatabase): OfflineDownloadDao =
        database.offlineDownloadDao()

    @Provides
    fun provideSyncMutationDao(database: AmPlayerDatabase): SyncMutationDao =
        database.syncMutationDao()

    @Provides
    fun provideCacheFreshnessLedgerDao(database: AmPlayerDatabase): CacheFreshnessLedgerDao =
        database.cacheFreshnessLedgerDao()

    @Provides
    fun provideSongLyricsUserOffsetDao(database: AmPlayerDatabase): SongLyricsUserOffsetDao =
        database.songLyricsUserOffsetDao()

    @Provides
    fun provideRemoteTrackProbeDao(database: AmPlayerDatabase): RemoteTrackProbeDao =
        database.remoteTrackProbeDao()

    @Provides
    fun provideLocalRootDao(database: AmPlayerDatabase): LocalRootDao =
        database.localRootDao()

    @Provides
    fun provideLocalFolderBrowseDao(database: AmPlayerDatabase): LocalFolderBrowseDao =
        database.localFolderBrowseDao()

    @Provides
    fun provideLocalScanIndexDao(database: AmPlayerDatabase): LocalScanIndexDao =
        database.localScanIndexDao()

    @Provides
    fun provideSourceMigrationLedgerDao(database: AmPlayerDatabase): SourceMigrationLedgerDao =
        database.sourceMigrationLedgerDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LibraryRepositoryModule {

    @Binds
    @Singleton
    abstract fun bindLibraryRepository(
        impl: OfflineFirstLibraryRepository,
    ): LibraryRepository

    @Binds
    @Singleton
    abstract fun bindPlaybackPersistenceRepository(
        impl: RoomPlaybackPersistenceRepository,
    ): PlaybackPersistenceRepository

    @Binds
    @Singleton
    abstract fun bindLyricsCacheRepository(
        impl: RoomLyricsCacheRepository,
    ): LyricsCacheRepository

    @Binds
    @Singleton
    abstract fun bindOfflineDownloadStore(
        impl: RoomOfflineDownloadStore,
    ): OfflineDownloadStore

    @Binds
    @Singleton
    abstract fun bindSyncMutationRepository(
        impl: RoomSyncMutationRepository,
    ): SyncMutationRepository

    @Binds
    @Singleton
    abstract fun bindOtherCacheRepository(
        impl: RoomOtherCacheRepository,
    ): OtherCacheRepository

    @Binds
    @Singleton
    abstract fun bindLocalScanIndexStore(
        impl: RoomLocalScanIndexStore,
    ): LocalScanIndexStore
}
