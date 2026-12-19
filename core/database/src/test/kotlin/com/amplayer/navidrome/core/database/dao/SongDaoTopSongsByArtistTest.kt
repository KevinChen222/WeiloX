package com.amplayer.navidrome.core.database.dao

import androidx.paging.PagingSource
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.database.repository.OfflineFirstLibraryRepository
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
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongDaoTopSongsByArtistTest {

    @Test
    fun `SELECT_TOP_SONGS_BY_ARTIST_SQL ranks by playCount, starred, rating, year, title with cross-ref inclusion, limit, server isolation, and index plan`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.installV15Schema()

            // Expected ranking for (server-a, ar-1):
            // 1. s-plays-high  : playCount=50, starred=0, rating=null, year=2010, title="Zebra"
            // 2. s-starred     : playCount=10, starred=1, rating=3,    year=2020, title="Middle" (also via cross-ref -> no duplicate)
            // 3. s-rating-5    : playCount=10, starred=0, rating=5,    year=2019, title="Beta" (linked ONLY via song_artist_cross_ref)
            // 4. s-year-2024   : playCount=10, starred=0, rating=null, year=2024, title="Charlie"
            // 5. s-title-a     : playCount=10, starred=0, rating=null, year=2020, title="alpha"
            // 6. s-title-b     : playCount=10, starred=0, rating=null, year=2020, title="Bravo"
            // 7. s-year-null   : playCount=10, starred=0, rating=null, year=null, title="Aardvark"
            conn.insertSong("server-a", "s-plays-high", "Zebra", "ar-1", playCount = 50, isStarred = false, userRating = null, year = 2010)
            conn.insertSong("server-a", "s-starred", "Middle", "ar-1", playCount = 10, isStarred = true, userRating = 3, year = 2020)
            conn.insertSong("server-a", "s-rating-5", "Beta", "ar-other", playCount = 10, isStarred = false, userRating = 5, year = 2019)
            conn.insertSong("server-a", "s-year-2024", "Charlie", "ar-1", playCount = 10, isStarred = false, userRating = null, year = 2024)
            conn.insertSong("server-a", "s-title-b", "Bravo", "ar-1", playCount = 10, isStarred = false, userRating = null, year = 2020)
            conn.insertSong("server-a", "s-title-a", "alpha", "ar-1", playCount = 10, isStarred = false, userRating = null, year = 2020)
            conn.insertSong("server-a", "s-year-null", "Aardvark", "ar-1", playCount = 10, isStarred = false, userRating = null, year = null)
            conn.insertSong("server-a", "s-unrelated", "Huge Hit", "ar-other", playCount = 999, isStarred = true, userRating = 5, year = 2025)
            conn.insertSong("server-b", "s-other-srv", "Other Server Hit", "ar-1", playCount = 999, isStarred = true, userRating = 5, year = 2025)

            conn.execute(
                """
                INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position) VALUES
                    ('server-a', 's-starred', 'ar-1', 'Artist 1', 'ARTIST', 0),
                    ('server-a', 's-rating-5', 'ar-1', 'Artist 1', 'ARTIST', 1)
                """.trimIndent(),
            )

            val allRanked = conn.queryTopSongIds(serverId = "server-a", artistId = "ar-1", limit = 20)
            assertEquals(
                listOf(
                    "s-plays-high",
                    "s-starred",
                    "s-rating-5",
                    "s-year-2024",
                    "s-title-a",
                    "s-title-b",
                    "s-year-null",
                ),
                allRanked,
            )

            val top3 = conn.queryTopSongIds(serverId = "server-a", artistId = "ar-1", limit = 3)
            assertEquals(listOf("s-plays-high", "s-starred", "s-rating-5"), top3)

            val otherServer = conn.queryTopSongIds(serverId = "server-b", artistId = "ar-1", limit = 10)
            assertEquals(listOf("s-other-srv"), otherServer)

            val planLines = conn.explainTopSongsPlan(serverId = "server-a", artistId = "ar-1", limit = 10)
            assertTrue("Expected query plan output", planLines.isNotEmpty())
            assertFalse(
                "Top songs query must not full-scan songs: $planLines",
                planLines.any { it.contains("SCAN songs", ignoreCase = true) },
            )
        }
    }

    @Test
    fun `OfflineFirstLibraryRepository getTopSongsByArtist enforces limit and artistId guards`() = runTest {
        val serverA = ServerId("srv-a")
        val songDao = InMemoryTopSongsDao().apply {
            topSongsByArtist["srv-a" to "ar-1"] = listOf(
                SongWithRelations(
                    song = SongEntity(serverId = "srv-a", id = "s1", title = "One", displayArtist = "Ar", playCount = 20),
                    artistRefs = emptyList(),
                    genreRefs = emptyList(),
                ),
                SongWithRelations(
                    song = SongEntity(serverId = "srv-a", id = "s2", title = "Two", displayArtist = "Ar", playCount = 10),
                    artistRefs = emptyList(),
                    genreRefs = emptyList(),
                ),
            )
        }
        val repo = OfflineFirstLibraryRepository(
            database = FakeTopSongsDatabase(songDao),
            apiClient = NoOpSubsonicApiClient(),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        assertEquals(listOf("s1"), repo.getTopSongsByArtist(serverA, "ar-1", limit = 1).map(Song::id))
        assertEquals(listOf("s1", "s2"), repo.getTopSongsByArtist(serverA, "ar-1", limit = 10).map(Song::id))
        assertTrue(repo.getTopSongsByArtist(serverA, "ar-1", limit = 0).isEmpty())
        assertTrue(repo.getTopSongsByArtist(serverA, "ar-1", limit = -2).isEmpty())
        assertTrue(repo.getTopSongsByArtist(serverA, "  ", limit = 10).isEmpty())
    }

    private fun Connection.queryTopSongIds(serverId: String, artistId: String, limit: Int): List<String> {
        val (jdbcSql, params) = bindNamedParams(
            SELECT_TOP_SONGS_BY_ARTIST_SQL,
            mapOf("serverId" to serverId, "artistId" to artistId, "limit" to limit),
        )
        return buildList {
            prepareStatement(jdbcSql).use { ps ->
                params.forEachIndexed { idx, value ->
                    when (value) {
                        is Int -> ps.setInt(idx + 1, value)
                        is String -> ps.setString(idx + 1, value)
                    }
                }
                ps.executeQuery().use { rs ->
                    while (rs.next()) add(rs.getString("id"))
                }
            }
        }
    }

    private fun Connection.explainTopSongsPlan(serverId: String, artistId: String, limit: Int): List<String> {
        val (jdbcSql, params) = bindNamedParams(
            "EXPLAIN QUERY PLAN $SELECT_TOP_SONGS_BY_ARTIST_SQL",
            mapOf("serverId" to serverId, "artistId" to artistId, "limit" to limit),
        )
        return buildList {
            prepareStatement(jdbcSql).use { ps ->
                params.forEachIndexed { idx, value ->
                    when (value) {
                        is Int -> ps.setInt(idx + 1, value)
                        is String -> ps.setString(idx + 1, value)
                    }
                }
                ps.executeQuery().use { rs ->
                    while (rs.next()) add(rs.getString("detail"))
                }
            }
        }
    }

    private fun bindNamedParams(sql: String, values: Map<String, Any>): Pair<String, List<Any>> {
        val bound = ArrayList<Any>()
        val regex = Regex(":([a-zA-Z_][a-zA-Z0-9_]*)")
        val rewritten = regex.replace(sql) { match ->
            val name = match.groupValues[1]
            bound += values.getValue(name)
            "?"
        }
        return rewritten to bound
    }

    private fun Connection.installV15Schema() {
        val candidates = listOf(
            File("schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/15.json"),
            File("core/database/schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/15.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate Room schema 15.json from cwd=${File(".").absolutePath}")
        val schema: JsonObject = Json.parseToJsonElement(file.readText()).jsonObject
        val db = schema.getValue("database").jsonObject
        for (item in db.getValue("entities").jsonArray) {
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
    }

    private fun Connection.insertSong(
        serverId: String,
        id: String,
        title: String,
        artistId: String?,
        playCount: Long,
        isStarred: Boolean,
        userRating: Int?,
        year: Int?,
    ) {
        prepareStatement(
            """
            INSERT INTO songs (
                serverId, id, title, displayArtist, artistId, discNumber, year, durationMs,
                sizeBytes, playCount, isStarred, userRating, isExplicit, composers,
                relativeDirectoryPath, fileName, isHiRes
            ) VALUES (?, ?, ?, 'Artist', ?, 1, ?, 180000, 1024, ?, ?, ?, 0, '[]', '', 'track.flac', 0)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serverId)
            ps.setString(2, id)
            ps.setString(3, title)
            if (artistId == null) ps.setNull(4, Types.VARCHAR) else ps.setString(4, artistId)
            if (year == null) ps.setNull(5, Types.INTEGER) else ps.setInt(5, year)
            ps.setLong(6, playCount)
            ps.setInt(7, if (isStarred) 1 else 0)
            if (userRating == null) ps.setNull(8, Types.INTEGER) else ps.setInt(8, userRating)
            ps.executeUpdate()
        }
    }

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private class InMemoryTopSongsDao : SongDao {
        val topSongsByArtist = LinkedHashMap<Pair<String, String>, List<SongWithRelations>>()

        override suspend fun getTopSongsByArtist(serverId: String, artistId: String, limit: Int): List<SongWithRelations> =
            topSongsByArtist[serverId to artistId].orEmpty().take(limit)

        override suspend fun upsertSongs(songs: List<SongEntity>) = Unit
        override suspend fun upsertSong(song: SongEntity) = Unit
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
        override suspend fun getRandomSongs(serverId: String, limit: Int): List<SongWithRelations> = emptyList()
        override suspend fun setSongStarred(serverId: String, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun setSongRating(serverId: String, songId: String, rating: Int?) = Unit
        override suspend fun recordScrobblePlay(serverId: String, songId: String, playedAtEpochMs: Long) = Unit
        override fun observeSongsByAlbum(serverId: String, albumId: String): Flow<List<SongWithRelations>> = flowOf(emptyList())
        override suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations> = emptyList()
        override suspend fun getSongsByAlbumIds(serverId: String, albumIds: List<String>): List<SongWithRelations> = emptyList()
        override suspend fun getSongsByArtist(serverId: String, artistId: String): List<SongWithRelations> = emptyList()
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

    private class FakeTopSongsDatabase(private val songs: SongDao) : AmPlayerDatabase() {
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
