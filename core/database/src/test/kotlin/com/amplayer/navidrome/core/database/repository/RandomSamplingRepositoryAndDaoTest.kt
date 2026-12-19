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
import com.amplayer.navidrome.core.database.entity.ArtistEntity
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
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomSamplingRepositoryAndDaoTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `ArtistDao and SongDao ORDER BY RANDOM SQL strictly isolate servers and enforce limit`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    """
                    CREATE TABLE artists (
                        serverId TEXT NOT NULL,
                        id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        PRIMARY KEY(serverId, id)
                    )
                    """.trimIndent(),
                )
                stmt.execute(
                    """
                    CREATE TABLE songs (
                        serverId TEXT NOT NULL,
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        PRIMARY KEY(serverId, id)
                    )
                    """.trimIndent(),
                )
                for (i in 1..6) {
                    stmt.execute("INSERT INTO artists VALUES ('srv-a', 'ar-a-$i', 'Artist A $i')")
                    stmt.execute("INSERT INTO songs VALUES ('srv-a', 's-a-$i', 'Song A $i')")
                }
                for (i in 1..4) {
                    stmt.execute("INSERT INTO artists VALUES ('srv-b', 'ar-b-$i', 'Artist B $i')")
                    stmt.execute("INSERT INTO songs VALUES ('srv-b', 's-b-$i', 'Song B $i')")
                }
            }

            val sampledArtists = conn.prepareStatement(
                "SELECT serverId, id FROM artists WHERE serverId = ? ORDER BY RANDOM() LIMIT ?",
            ).use { ps ->
                ps.setString(1, "srv-a")
                ps.setInt(2, 3)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) add(rs.getString(1) to rs.getString(2))
                    }
                }
            }
            assertEquals(3, sampledArtists.size)
            assertTrue(sampledArtists.all { it.first == "srv-a" && it.second.startsWith("ar-a-") })
            assertEquals(3, sampledArtists.map { it.second }.distinct().size)

            val sampledSongs = conn.prepareStatement(
                "SELECT serverId, id FROM songs WHERE serverId = ? ORDER BY RANDOM() LIMIT ?",
            ).use { ps ->
                ps.setString(1, "srv-b")
                ps.setInt(2, 10)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) add(rs.getString(1) to rs.getString(2))
                    }
                }
            }
            assertEquals(4, sampledSongs.size)
            assertTrue(sampledSongs.all { it.first == "srv-b" && it.second.startsWith("s-b-") })
        }
    }

    @Test
    fun `OfflineFirstLibraryRepository getRandomArtists and getRandomSongs isolate servers and guard limit`() = runTest {
        val db = FakeSamplingDatabase()
        db.artists.upsertArtists(
            listOf(
                ArtistEntity(serverId = serverA.value, id = "a1", name = "Artist 1", coverArtId = "c1"),
                ArtistEntity(serverId = serverA.value, id = "a2", name = "Artist 2", coverArtId = "c2"),
                ArtistEntity(serverId = serverA.value, id = "a3", name = "Artist 3", coverArtId = null),
                ArtistEntity(serverId = serverB.value, id = "b1", name = "Other Artist", coverArtId = "cb1"),
            ),
        )
        db.songs.upsertSongs(
            listOf(
                SongEntity(serverId = serverA.value, id = "s1", title = "Track 1", displayArtist = "Artist 1"),
                SongEntity(serverId = serverA.value, id = "s2", title = "Track 2", displayArtist = "Artist 2"),
                SongEntity(serverId = serverB.value, id = "sb1", title = "Other Track", displayArtist = "Other"),
            ),
        )

        val repo = OfflineFirstLibraryRepository(
            database = db,
            apiClient = NoOpSubsonicApiClient(),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        val artistsA = repo.getRandomArtists(serverA, limit = 2)
        assertEquals(2, artistsA.size)
        assertTrue(artistsA.all { it.serverId == serverA })

        val artistsB = repo.getRandomArtists(serverB, limit = 10)
        assertEquals(listOf("b1"), artistsB.map { it.id })
        assertTrue(artistsB.all { it.serverId == serverB })

        val songsA = repo.getRandomSongs(serverA, limit = 1)
        assertEquals(1, songsA.size)
        assertTrue(songsA.all { it.serverId == serverA })

        val songsB = repo.getRandomSongs(serverB, limit = 5)
        assertEquals(listOf("sb1"), songsB.map { it.id })
        assertTrue(songsB.all { it.serverId == serverB })

        assertTrue(repo.getRandomArtists(serverA, limit = 0).isEmpty())
        assertTrue(repo.getRandomArtists(serverA, limit = -5).isEmpty())
        assertTrue(repo.getRandomSongs(serverA, limit = 0).isEmpty())
        assertTrue(repo.getRandomSongs(serverA, limit = -1).isEmpty())
    }

    private class SamplingArtistDao : ArtistDao {
        private val rows = LinkedHashMap<Pair<String, String>, ArtistEntity>()

        override suspend fun upsertArtists(artists: List<ArtistEntity>) {
            artists.forEach { rows[it.serverId to it.id] = it }
        }

        override suspend fun upsertArtist(artist: ArtistEntity) {
            rows[artist.serverId to artist.id] = artist
        }

        override fun observeArtists(serverId: String): Flow<List<ArtistEntity>> = flowOf(emptyList())
        override fun observeArtist(serverId: String, artistId: String): Flow<ArtistEntity?> = flowOf(null)
        override suspend fun getArtist(serverId: String, artistId: String): ArtistEntity? = rows[serverId to artistId]
        override suspend fun getAllByServer(serverId: String): List<ArtistEntity> = rows.values.filter { it.serverId == serverId }
        override suspend fun getArtistsByIds(serverId: String, artistIds: List<String>): List<ArtistEntity> =
            artistIds.mapNotNull { rows[serverId to it] }

        override suspend fun getRandomArtists(serverId: String, limit: Int): List<ArtistEntity> =
            rows.values.filter { it.serverId == serverId }.take(limit)

        override suspend fun getAllIdsByServer(serverId: String): List<String> = emptyList()
        override suspend fun deleteByIds(serverId: String, artistIds: List<String>) = Unit
        override fun observeCountByServer(serverId: String): Flow<Int> = flowOf(0)
        override fun observeStarredCountByServer(serverId: String): Flow<Int> = flowOf(0)
        override fun observeStarredArtists(serverId: String): Flow<List<ArtistEntity>> = flowOf(emptyList())
        override suspend fun setArtistStarred(serverId: String, artistId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun deleteByServer(serverId: String) = Unit
    }

    private class SamplingSongDao : SongDao {
        private val rows = LinkedHashMap<Pair<String, String>, SongEntity>()

        override suspend fun upsertSongs(songs: List<SongEntity>) {
            songs.forEach { rows[it.serverId to it.id] = it }
        }

        override suspend fun upsertSong(song: SongEntity) {
            rows[song.serverId to song.id] = song
        }

        override suspend fun getRandomSongs(serverId: String, limit: Int): List<SongWithRelations> =
            rows.values
                .filter { it.serverId == serverId }
                .take(limit)
                .map { SongWithRelations(song = it, artistRefs = emptyList(), genreRefs = emptyList()) }

        override suspend fun deleteArtistCrossRefsForSongs(serverId: String, songIds: List<String>) = Unit
        override suspend fun upsertArtistCrossRefs(refs: List<SongArtistCrossRef>) = Unit
        override suspend fun deleteGenreCrossRefsForSongs(serverId: String, songIds: List<String>) = Unit
        override suspend fun upsertGenreCrossRefs(refs: List<SongGenreCrossRef>) = Unit
        override suspend fun insertSongsIgnore(songs: List<SongEntity>): List<Long> = emptyList()
        override suspend fun insertArtistCrossRefsIgnore(refs: List<SongArtistCrossRef>) = Unit
        override suspend fun insertGenreCrossRefsIgnore(refs: List<SongGenreCrossRef>) = Unit
        override suspend fun getSongEntitiesByIds(serverId: String, songIds: List<String>): List<SongEntity> = emptyList()
        override suspend fun findSongIdsWithMissingSourcePayload(serverId: String, songIds: List<String>): List<String> = emptyList()
        override suspend fun backfillSourcePayloadIfMissing(serverId: String, songId: String, sourcePayloadJson: String) = Unit
        override suspend fun getSong(serverId: String, songId: String): SongWithRelations? = null
        override suspend fun getSongsByIds(serverId: String, songIds: List<String>): List<SongWithRelations> = emptyList()
        override suspend fun setSongStarred(serverId: String, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun setSongRating(serverId: String, songId: String, rating: Int?) = Unit
        override suspend fun recordScrobblePlay(serverId: String, songId: String, playedAtEpochMs: Long) = Unit
        override fun observeSongsByAlbum(serverId: String, albumId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations> = emptyList()
        override suspend fun getSongsByAlbumIds(serverId: String, albumIds: List<String>): List<SongWithRelations> = emptyList()
        override suspend fun getSongsByArtist(serverId: String, artistId: String): List<SongWithRelations> = emptyList()
        override suspend fun getTopSongsByArtist(serverId: String, artistId: String, limit: Int): List<SongWithRelations> = emptyList()
        override suspend fun getSongGenreCoverSamples(serverId: String, musicFolderId: String?): List<SongGenreCoverRow> = emptyList()
        override suspend fun getAllByServer(serverId: String): List<SongEntity> = emptyList()
        override fun observeSongsByArtist(serverId: String, artistId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeSongsByGenre(serverId: String, genreName: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override fun observeSongsByPlaylist(serverId: String, playlistId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun getSongsByPlaylist(serverId: String, playlistId: String): List<SongWithRelations> = emptyList()
        override fun observeStarredSongs(serverId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = Unit
        override fun observeStarredCountByServer(serverId: String): Flow<Int> = flowOf(0)
        override suspend fun countByServer(serverId: String): Int = 0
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
        override suspend fun deleteByServer(serverId: String) = Unit
    }

    private class FakeSamplingDatabase : AmPlayerDatabase() {
        val artists = SamplingArtistDao()
        val songs = SamplingSongDao()

        override fun songDao(): SongDao = songs
        override fun artistDao(): ArtistDao = artists
        override fun albumDao(): AlbumDao = unusedDao()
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
            InvalidationTracker(this, emptyMap(), emptyMap(), "artists", "songs")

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
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String): Boolean = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?): DatabaseOtherCacheBytes = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }
}
