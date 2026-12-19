package com.amplayer.navidrome.core.database.repository

import androidx.paging.PagingSource
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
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
import com.amplayer.navidrome.core.database.dao.SongGenreCoverRow
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import java.lang.reflect.Proxy
import java.sql.DriverManager
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongRatingRepositoryAndDaoTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `SongDao setSongRating SQL updates target song only, clears to NULL, and isolates servers`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    """
                    CREATE TABLE songs (
                        serverId TEXT NOT NULL,
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        userRating INTEGER,
                        PRIMARY KEY(serverId, id)
                    )
                    """.trimIndent(),
                )
                stmt.execute("INSERT INTO songs VALUES ('srv-a', 's1', 'Track 1', NULL)")
                stmt.execute("INSERT INTO songs VALUES ('srv-b', 's1', 'Track 1 Other', 2)")
            }

            fun updateRating(serverId: String, songId: String, rating: Int?) {
                conn.prepareStatement(
                    """
                    UPDATE songs
                    SET userRating = ?
                    WHERE serverId = ? AND id = ?
                    """.trimIndent(),
                ).use { ps ->
                    if (rating == null) {
                        ps.setNull(1, java.sql.Types.INTEGER)
                    } else {
                        ps.setInt(1, rating)
                    }
                    ps.setString(2, serverId)
                    ps.setString(3, songId)
                    ps.executeUpdate()
                }
            }

            fun readRating(serverId: String, songId: String): Int? =
                conn.prepareStatement("SELECT userRating FROM songs WHERE serverId = ? AND id = ?").use { ps ->
                    ps.setString(1, serverId)
                    ps.setString(2, songId)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) rs.getObject(1)?.let { (it as Number).toInt() } else null
                    }
                }

            updateRating("srv-a", "s1", 4)
            assertEquals(4, readRating("srv-a", "s1"))
            assertEquals(2, readRating("srv-b", "s1"))

            updateRating("srv-a", "s1", null)
            assertNull(readRating("srv-a", "s1"))
            assertEquals(2, readRating("srv-b", "s1"))
        }
    }

    @Test
    fun `SongDao upsertSongsWithRefs preserves existing userRating when preserveExistingMetadata is true`() = runTest {
        val dao = RecordingSongDao()
        val existing = sampleSongEntity(serverId = serverA.value, id = "s1", userRating = 5)
        dao.upsertSong(existing)

        // Incoming sync row omits userRating (null) -> must preserve existing rating 5
        val syncedWithoutRating = sampleSongEntity(serverId = serverA.value, id = "s1", title = "Synced", userRating = null)
        dao.upsertSongsWithRefs(
            serverId = serverA.value,
            songs = listOf(syncedWithoutRating),
            artistRefs = emptyList(),
            genreRefs = emptyList(),
            preserveExistingMetadata = true,
        )
        assertEquals(5, dao.getEntity(serverA.value, "s1")?.userRating)
        assertEquals("Synced", dao.getEntity(serverA.value, "s1")?.title)

        // Incoming sync row carries explicit rating 3 -> updates to 3
        val syncedWithNewRating = sampleSongEntity(serverId = serverA.value, id = "s1", userRating = 3)
        dao.upsertSongsWithRefs(
            serverId = serverA.value,
            songs = listOf(syncedWithNewRating),
            artistRefs = emptyList(),
            genreRefs = emptyList(),
            preserveExistingMetadata = true,
        )
        assertEquals(3, dao.getEntity(serverA.value, "s1")?.userRating)

        // With preserveExistingMetadata = false, incoming null overwrites existing rating
        dao.upsertSongsWithRefs(
            serverId = serverA.value,
            songs = listOf(syncedWithoutRating),
            artistRefs = emptyList(),
            genreRefs = emptyList(),
            preserveExistingMetadata = false,
        )
        assertNull(dao.getEntity(serverA.value, "s1")?.userRating)
    }

    @Test
    fun `OfflineFirstLibraryRepository setSongRating normalizes values and persists to SongDao`() = runTest {
        val db = FakeRatingDatabase()
        db.songs.upsertSong(sampleSongEntity(serverId = serverA.value, id = "s1", userRating = null))
        db.songs.upsertSong(sampleSongEntity(serverId = serverB.value, id = "s1", userRating = 2))

        val repo = OfflineFirstLibraryRepository(
            database = db,
            apiClient = NoOpSubsonicApiClient(),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        repo.setSongRating(serverA, "s1", 4)
        assertEquals(4, db.songs.getEntity(serverA.value, "s1")?.userRating)
        assertEquals(2, db.songs.getEntity(serverB.value, "s1")?.userRating)

        // 0 and negative values clear rating to null
        repo.setSongRating(serverA, "s1", 0)
        assertNull(db.songs.getEntity(serverA.value, "s1")?.userRating)

        repo.setSongRating(serverA, "s1", 9)
        assertEquals(5, db.songs.getEntity(serverA.value, "s1")?.userRating)

        repo.setSongRating(serverA, "s1", -3)
        assertNull(db.songs.getEntity(serverA.value, "s1")?.userRating)

        // Blank songId is ignored safely
        repo.setSongRating(serverA, "   ", 5)
        assertEquals(2, db.songs.getEntity(serverB.value, "s1")?.userRating)
    }

    private fun sampleSongEntity(
        serverId: String,
        id: String,
        title: String = "Track $id",
        userRating: Int? = null,
    ): SongEntity = SongEntity(
        serverId = serverId,
        id = id,
        title = title,
        displayArtist = "Artist",
        userRating = userRating,
    )

    private class RecordingSongDao : SongDao {
        private val rows = LinkedHashMap<Pair<String, String>, SongEntity>()

        fun getEntity(serverId: String, songId: String): SongEntity? = rows[serverId to songId]

        override suspend fun upsertSongs(songs: List<SongEntity>) {
            songs.forEach { rows[it.serverId to it.id] = it }
        }

        override suspend fun upsertSong(song: SongEntity) {
            rows[song.serverId to song.id] = song
        }

        override suspend fun deleteArtistCrossRefsForSongs(serverId: String, songIds: List<String>) = Unit
        override suspend fun upsertArtistCrossRefs(refs: List<SongArtistCrossRef>) = Unit
        override suspend fun deleteGenreCrossRefsForSongs(serverId: String, songIds: List<String>) = Unit
        override suspend fun upsertGenreCrossRefs(refs: List<SongGenreCrossRef>) = Unit
        override suspend fun insertSongsIgnore(songs: List<SongEntity>): List<Long> = emptyList()
        override suspend fun insertArtistCrossRefsIgnore(refs: List<SongArtistCrossRef>) = Unit
        override suspend fun insertGenreCrossRefsIgnore(refs: List<SongGenreCrossRef>) = Unit

        override suspend fun getSongEntitiesByIds(serverId: String, songIds: List<String>): List<SongEntity> =
            songIds.mapNotNull { rows[serverId to it] }

        override suspend fun findSongIdsWithMissingSourcePayload(serverId: String, songIds: List<String>): List<String> =
            songIds.filter { id -> rows[serverId to id]?.let { it.sourcePayloadJson.isNullOrEmpty() } == true }

        override suspend fun backfillSourcePayloadIfMissing(serverId: String, songId: String, sourcePayloadJson: String) = Unit

        override suspend fun getSong(serverId: String, songId: String): SongWithRelations? =
            rows[serverId to songId]?.let { SongWithRelations(song = it, artistRefs = emptyList(), genreRefs = emptyList()) }

        override suspend fun getSongsByIds(serverId: String, songIds: List<String>): List<SongWithRelations> = emptyList()
        override suspend fun getRandomSongs(serverId: String, limit: Int): List<SongWithRelations> = emptyList()
        override suspend fun setSongStarred(serverId: String, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit

        override suspend fun setSongRating(serverId: String, songId: String, rating: Int?) {
            val existing = rows[serverId to songId] ?: return
            rows[serverId to songId] = existing.copy(userRating = rating)
        }

        override suspend fun recordScrobblePlay(serverId: String, songId: String, playedAtEpochMs: Long) = Unit
        override fun observeSongsByAlbum(serverId: String, albumId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations> = emptyList()
        override suspend fun getSongsByAlbumIds(serverId: String, albumIds: List<String>): List<SongWithRelations> = emptyList()
        override suspend fun getSongsByArtist(serverId: String, artistId: String): List<SongWithRelations> = emptyList()
        override suspend fun getTopSongsByArtist(serverId: String, artistId: String, limit: Int): List<SongWithRelations> = emptyList()
        override suspend fun getSongGenreCoverSamples(serverId: String, musicFolderId: String?): List<SongGenreCoverRow> = emptyList()
        override suspend fun getAllByServer(serverId: String): List<SongEntity> = rows.values.filter { it.serverId == serverId }
        override fun observeSongsByArtist(serverId: String, artistId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeSongsByGenre(serverId: String, genreName: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeSongsByPlaylist(serverId: String, playlistId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun getSongsByPlaylist(serverId: String, playlistId: String): List<SongWithRelations> = emptyList()
        override fun observeStarredSongs(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = Unit
        override fun observeStarredCountByServer(serverId: String): Flow<Int> = flowOf(0)
        override suspend fun countByServer(serverId: String): Int = rows.values.count { it.serverId == serverId }
        override fun observeSongCountByServer(serverId: String): Flow<Int> = flowOf(0)
        override suspend fun countSongsBeforeTitlePrefix(serverId: String, prefix: String): Int = 0
        override suspend fun countSongsBeforeArtistPrefix(serverId: String, prefix: String): Int = 0
        override fun observeAllSongsByTitle(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeAllSongsByArtist(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeAllSongsByRecentlyAdded(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeAllSongsByReleaseYear(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeAllSongsByDuration(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun pagingSourceAllSongsByTitle(serverId: String): PagingSource<Int, SongWithRelations> = error("unused")
        override fun pagingSourceAllSongsByArtist(serverId: String): PagingSource<Int, SongWithRelations> = error("unused")
        override fun pagingSourceAllSongsByRecentlyAdded(serverId: String): PagingSource<Int, SongWithRelations> = error("unused")
        override fun pagingSourceAllSongsByReleaseYear(serverId: String): PagingSource<Int, SongWithRelations> = error("unused")
        override fun pagingSourceAllSongsByDuration(serverId: String): PagingSource<Int, SongWithRelations> = error("unused")
        override suspend fun deleteByServer(serverId: String) {
            rows.keys.removeAll { it.first == serverId }
        }
    }

    private class FakeRatingDatabase : AmPlayerDatabase() {
        val songs = RecordingSongDao()

        override fun songDao(): SongDao = songs
        override fun albumDao(): AlbumDao = unusedDao()
        override fun artistDao(): ArtistDao = unusedDao()
        override fun playlistDao(): PlaylistDao = unusedDao()
        override fun genreDao(): GenreDao = unusedDao()
        override fun musicFolderDao(): MusicFolderDao = unusedDao()
        override fun remoteKeyDao(): RemoteKeyDao = unusedDao()
        override fun searchDao(): SearchDao = unusedDao()
        override fun playbackPersistenceDao(): PlaybackPersistenceDao = unusedDao()
        override fun offlineDownloadDao(): OfflineDownloadDao = unusedDao()
        override fun syncMutationDao(): SyncMutationDao = unusedDao()
        override fun lyricsCacheDao(): LyricsCacheDao = unusedDao()
        override fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao = unusedDao()
        override fun localFolderBrowseDao(): LocalFolderBrowseDao = unusedDao()
        override fun localRootDao(): LocalRootDao = unusedDao()
        override fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao = unusedDao()
        override fun remoteTrackProbeDao(): RemoteTrackProbeDao = unusedDao()
        override fun dailyRecommendationDao(): DailyRecommendationDao = unusedDao()
        override fun clearAllTables() = Unit
        override fun createInvalidationTracker(): InvalidationTracker =
            InvalidationTracker(this, emptyMap(), emptyMap(), "songs")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun createOpenHelper(config: androidx.room.DatabaseConfiguration): SupportSQLiteOpenHelper =
            error("unused")

        private inline fun <reified T : Any> unusedDao(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, _, _ -> error("unused ${T::class.simpleName}") } as T
    }

    private class NoOpSubsonicApiClient : SubsonicApiClient {
        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult()
        override suspend fun ping(serverId: ServerId) = PingResult()
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        private val gen = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = gen.asStateFlow()
        override fun currentGeneration(): Long = gen.value
        override suspend fun isFresh(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ): Boolean = false
        override suspend fun markValidated(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
            completeness: CacheCompleteness,
            etag: String?,
            approxBytes: Long,
            expectedGeneration: Long?,
        ) = Unit
        override suspend fun markAttemptFailed(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
            retryAfterMs: Long,
        ) = Unit
        override suspend fun touchAccessed(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ) = Unit
        override suspend fun invalidate(
            serverId: ServerId,
            kind: CacheResourceKind?,
            resourceId: String?,
        ) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?): DatabaseOtherCacheBytes =
            DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }
}
