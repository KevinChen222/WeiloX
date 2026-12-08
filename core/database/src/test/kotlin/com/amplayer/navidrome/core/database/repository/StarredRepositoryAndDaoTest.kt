package com.amplayer.navidrome.core.database.repository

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
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.PendingStarMutationEntity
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StarredRepositoryAndDaoTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `DAO starred SQL queries order by starredAtEpochMs DESC then title or name ASC and isolate servers`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    """
                    CREATE TABLE songs (
                        serverId TEXT NOT NULL,
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        isStarred INTEGER NOT NULL DEFAULT 0,
                        starredAtEpochMs INTEGER,
                        PRIMARY KEY(serverId, id)
                    )
                    """.trimIndent(),
                )
                stmt.execute(
                    """
                    CREATE TABLE albums (
                        serverId TEXT NOT NULL,
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        isStarred INTEGER NOT NULL DEFAULT 0,
                        starredAtEpochMs INTEGER,
                        PRIMARY KEY(serverId, id)
                    )
                    """.trimIndent(),
                )
                stmt.execute(
                    """
                    CREATE TABLE artists (
                        serverId TEXT NOT NULL,
                        id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        isStarred INTEGER NOT NULL DEFAULT 0,
                        starredAtEpochMs INTEGER,
                        PRIMARY KEY(serverId, id)
                    )
                    """.trimIndent(),
                )
                stmt.execute("INSERT INTO songs VALUES ('srv-a', 's1', 'Beta', 1, 100)")
                stmt.execute("INSERT INTO songs VALUES ('srv-a', 's2', 'Alpha', 1, 300)")
                stmt.execute("INSERT INTO songs VALUES ('srv-a', 's3', 'Gamma', 0, 500)")
                stmt.execute("INSERT INTO songs VALUES ('srv-a', 's4', 'alpha-null', 1, NULL)")
                stmt.execute("INSERT INTO songs VALUES ('srv-b', 's5', 'OtherServer', 1, 900)")

                stmt.execute("INSERT INTO albums VALUES ('srv-a', 'al1', 'Zebra', 1, NULL)")
                stmt.execute("INSERT INTO albums VALUES ('srv-a', 'al2', 'Abbey', 1, NULL)")
                stmt.execute("INSERT INTO albums VALUES ('srv-a', 'al3', 'Recent', 1, 200)")
                stmt.execute("INSERT INTO albums VALUES ('srv-a', 'al4', 'Unstarred', 0, 999)")
                stmt.execute("INSERT INTO albums VALUES ('srv-b', 'al5', 'Foreign', 1, 999)")

                stmt.execute("INSERT INTO artists VALUES ('srv-a', 'ar1', 'Miles', 1, 150)")
                stmt.execute("INSERT INTO artists VALUES ('srv-a', 'ar2', 'Coltrane', 1, 400)")
                stmt.execute("INSERT INTO artists VALUES ('srv-a', 'ar3', 'Bill', 1, NULL)")
                stmt.execute("INSERT INTO artists VALUES ('srv-a', 'ar4', 'Hidden', 0, 900)")
                stmt.execute("INSERT INTO artists VALUES ('srv-b', 'ar5', 'Foreign', 1, 900)")
            }

            fun queryIds(sql: String): List<String> = buildList {
                conn.prepareStatement(sql).use { ps ->
                    ps.setString(1, "srv-a")
                    ps.executeQuery().use { rs ->
                        while (rs.next()) add(rs.getString(1))
                    }
                }
            }

            assertEquals(
                listOf("s2", "s1", "s4"),
                queryIds(
                    "SELECT id FROM songs WHERE serverId = ? AND isStarred = 1 ORDER BY COALESCE(starredAtEpochMs, 0) DESC, title COLLATE NOCASE ASC",
                ),
            )
            assertEquals(
                listOf("al3", "al2", "al1"),
                queryIds(
                    "SELECT id FROM albums WHERE serverId = ? AND isStarred = 1 ORDER BY COALESCE(starredAtEpochMs, 0) DESC, title COLLATE NOCASE ASC",
                ),
            )
            assertEquals(
                listOf("ar2", "ar1", "ar3"),
                queryIds(
                    "SELECT id FROM artists WHERE serverId = ? AND isStarred = 1 ORDER BY COALESCE(starredAtEpochMs, 0) DESC, name COLLATE NOCASE ASC",
                ),
            )
        }
    }

    @Test
    fun `OfflineFirstLibraryRepository observes starred songs albums artists and preserves artist metadata on getStarred2 sync`() = runTest {
        val db = FakeStarredDatabase()
        // Pre-seed artist with rich avatar & albumCount that getStarred2 omits.
        db.artists.upsertArtists(
            listOf(
                ArtistEntity(
                    serverId = serverA.value,
                    id = "ar-1",
                    name = "Tanya Chua",
                    sortName = "Chua, Tanya",
                    coverArtId = "cov-ar-1",
                    artistImageUrl = "https://img.example.com/tanya.jpg",
                    albumCount = 12,
                    isStarred = true,
                    starredAtEpochMs = 500L,
                ),
                ArtistEntity(
                    serverId = serverB.value,
                    id = "ar-b",
                    name = "Other Server Artist",
                    isStarred = true,
                    starredAtEpochMs = 999L,
                ),
            ),
        )

        val api = FakeStarredApiClient(
            starredItems = StarredItems(
                artists = persistentListOf(
                    Artist(
                        id = "ar-1",
                        serverId = serverA,
                        name = "Tanya Chua",
                        coverArtId = null,
                        artistImageUrl = null,
                        albumCount = 0,
                        isStarred = true,
                        starredAtEpochMs = null,
                    ),
                ),
                albums = persistentListOf(
                    Album(
                        id = "al-1",
                        serverId = serverA,
                        title = "Breathe",
                        displayArtist = "Tanya Chua",
                        isStarred = true,
                        starredAtEpochMs = 800L,
                    ),
                ),
                songs = persistentListOf(
                    Song(
                        id = "s-1",
                        serverId = serverA,
                        title = "Darwin",
                        displayArtist = "Tanya Chua",
                        isStarred = true,
                        starredAtEpochMs = 900L,
                    ),
                ),
            ),
        )

        val repo = OfflineFirstLibraryRepository(
            database = db,
            apiClient = api,
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { block -> block() },
        )

        val result = repo.refreshStarred(serverA)
        assertTrue("refreshStarred failed: ${result.exceptionOrNull()?.stackTraceToString()}", result.isSuccess)

        val songs = repo.observeStarredSongs(serverA).first()
        val albums = repo.observeStarredAlbums(serverA).first()
        val artists = repo.observeStarredArtists(serverA).first()
        val combined = repo.observeStarred(serverA).first()
        val count = repo.observeStarredCount(serverA).first()

        assertEquals(listOf("s-1"), songs.map { it.id })
        assertEquals(listOf("al-1"), albums.map { it.id })
        assertEquals(listOf("ar-1"), artists.map { it.id })
        assertEquals(songs, combined.songs)
        assertEquals(albums, combined.albums)
        assertEquals(artists, combined.artists)
        assertEquals(3, count)

        val preservedArtist = artists.single()
        assertEquals("Chua, Tanya", preservedArtist.sortName)
        assertEquals("cov-ar-1", preservedArtist.coverArtId)
        assertEquals("https://img.example.com/tanya.jpg", preservedArtist.artistImageUrl)
        assertEquals(12, preservedArtist.albumCount)
        assertEquals(500L, preservedArtist.starredAtEpochMs)
        assertTrue(preservedArtist.isStarred)
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        override fun currentGeneration(): Long = _clearGeneration.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?) = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation) = 0L
    }

    private class FakeStarredApiClient(
        private val starredItems: StarredItems,
    ) : SubsonicApiClient {
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = starredItems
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
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class FakeStarredDatabase : AmPlayerDatabase() {
        val artists = InMemoryArtistDao()
        val albums = InMemoryAlbumDao()
        val songs = InMemorySongDao()

        private val emptySyncMutationDao: SyncMutationDao = Proxy.newProxyInstance(
            SyncMutationDao::class.java.classLoader,
            arrayOf(SyncMutationDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPendingStarMutations" -> emptyList<PendingStarMutationEntity>()
                else -> Unit
            }
        } as SyncMutationDao

        private val noOpDailyDao: DailyRecommendationDao = Proxy.newProxyInstance(
            DailyRecommendationDao::class.java.classLoader,
            arrayOf(DailyRecommendationDao::class.java),
        ) { _, _, _ -> Unit } as DailyRecommendationDao

        override fun songDao(): SongDao = songs.proxy
        override fun albumDao(): AlbumDao = albums.proxy
        override fun artistDao(): ArtistDao = artists.proxy
        override fun syncMutationDao(): SyncMutationDao = emptySyncMutationDao
        override fun dailyRecommendationDao(): DailyRecommendationDao = noOpDailyDao
        override fun playlistDao(): PlaylistDao = unusedDao()
        override fun genreDao(): GenreDao = unusedDao()
        override fun musicFolderDao(): MusicFolderDao = unusedDao()
        override fun remoteKeyDao(): RemoteKeyDao = unusedDao()
        override fun searchDao(): SearchDao = unusedDao()
        override fun playbackPersistenceDao(): PlaybackPersistenceDao = unusedDao()
        override fun offlineDownloadDao(): OfflineDownloadDao = unusedDao()
        override fun lyricsCacheDao(): LyricsCacheDao = unusedDao()
        override fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao = unusedDao()
        override fun localFolderBrowseDao(): LocalFolderBrowseDao = unusedDao()
        override fun localRootDao(): LocalRootDao = unusedDao()
        override fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao = unusedDao()
        override fun remoteTrackProbeDao(): RemoteTrackProbeDao = unusedDao()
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

    private class InMemoryArtistDao {
        private val rows = MutableStateFlow<Map<Pair<String, String>, ArtistEntity>>(emptyMap())

        fun upsertArtists(list: List<ArtistEntity>) {
            rows.value = rows.value.toMutableMap().apply {
                list.forEach { put(it.serverId to it.id, it) }
            }
        }

        val proxy: ArtistDao = Proxy.newProxyInstance(
            ArtistDao::class.java.classLoader,
            arrayOf(ArtistDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertArtists" -> {
                    @Suppress("UNCHECKED_CAST")
                    upsertArtists(args[0] as List<ArtistEntity>)
                    Unit
                }
                "getArtistsByIds" -> {
                    val serverId = args[0] as String
                    @Suppress("UNCHECKED_CAST")
                    val ids = (args[1] as List<String>).toSet()
                    rows.value.values.filter { it.serverId == serverId && it.id in ids }
                }
                "clearStarredFlags" -> {
                    val serverId = args[0] as String
                    rows.value = rows.value.mapValues { (_, entity) ->
                        if (entity.serverId == serverId && entity.isStarred) {
                            entity.copy(isStarred = false, starredAtEpochMs = null)
                        } else {
                            entity
                        }
                    }
                    Unit
                }
                "observeStarredArtists" -> {
                    val serverId = args[0] as String
                    rows.map { map ->
                        map.values
                            .filter { it.serverId == serverId && it.isStarred }
                            .sortedWith(
                                compareByDescending<ArtistEntity> { it.starredAtEpochMs ?: 0L }
                                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                            )
                    }
                }
                "observeStarredCountByServer" -> {
                    val serverId = args[0] as String
                    rows.map { map -> map.values.count { it.serverId == serverId && it.isStarred } }
                }
                else -> error("Unhandled ArtistDao.${method.name}")
            }
        } as ArtistDao
    }

    private class InMemoryAlbumDao {
        private val rows = MutableStateFlow<Map<Pair<String, String>, AlbumEntity>>(emptyMap())

        val proxy: AlbumDao = Proxy.newProxyInstance(
            AlbumDao::class.java.classLoader,
            arrayOf(AlbumDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "clearStarredFlags" -> {
                    val serverId = args[0] as String
                    rows.value = rows.value.mapValues { (_, entity) ->
                        if (entity.serverId == serverId && entity.isStarred) {
                            entity.copy(isStarred = false, starredAtEpochMs = null)
                        } else {
                            entity
                        }
                    }
                    Unit
                }
                "upsertAlbumsWithRefs", "upsertAlbums" -> {
                    val albumsArg = args.firstOrNull { it is List<*> } as? List<*>
                    @Suppress("UNCHECKED_CAST")
                    val albums = (albumsArg as? List<AlbumEntity>).orEmpty()
                    rows.value = rows.value.toMutableMap().apply {
                        albums.forEach { put(it.serverId to it.id, it) }
                    }
                    Unit
                }
                "getAlbumEntitiesByIds" -> {
                    val serverId = args[0] as String
                    @Suppress("UNCHECKED_CAST")
                    val ids = (args[1] as List<String>).toSet()
                    rows.value.values.filter { it.serverId == serverId && it.id in ids }
                }
                "deleteArtistCrossRefsForAlbums", "upsertArtistCrossRefs" -> Unit
                "observeStarredAlbums" -> {
                    val serverId = args[0] as String
                    rows.map { map ->
                        map.values
                            .filter { it.serverId == serverId && it.isStarred }
                            .sortedWith(
                                compareByDescending<AlbumEntity> { it.starredAtEpochMs ?: 0L }
                                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
                            )
                            .map { AlbumWithRelations(album = it, artistRefs = emptyList<AlbumArtistCrossRef>()) }
                    }
                }
                "observeStarredCountByServer" -> {
                    val serverId = args[0] as String
                    rows.map { map -> map.values.count { it.serverId == serverId && it.isStarred } }
                }
                else -> error("Unhandled AlbumDao.${method.name}")
            }
        } as AlbumDao
    }

    private class InMemorySongDao {
        private val rows = MutableStateFlow<Map<Pair<String, String>, SongEntity>>(emptyMap())

        val proxy: SongDao = Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "clearStarredFlags" -> {
                    val serverId = args[0] as String
                    rows.value = rows.value.mapValues { (_, entity) ->
                        if (entity.serverId == serverId && entity.isStarred) {
                            entity.copy(isStarred = false, starredAtEpochMs = null)
                        } else {
                            entity
                        }
                    }
                    Unit
                }
                "upsertSongsWithRefs", "upsertSongs" -> {
                    val songsArg = args.firstOrNull { it is List<*> } as? List<*>
                    @Suppress("UNCHECKED_CAST")
                    val songs = (songsArg as? List<SongEntity>).orEmpty()
                    rows.value = rows.value.toMutableMap().apply {
                        songs.forEach { put(it.serverId to it.id, it) }
                    }
                    Unit
                }
                "getSongEntitiesByIds" -> {
                    val serverId = args[0] as String
                    @Suppress("UNCHECKED_CAST")
                    val ids = (args[1] as List<String>).toSet()
                    rows.value.values.filter { it.serverId == serverId && it.id in ids }
                }
                "deleteArtistCrossRefsForSongs",
                "deleteGenreCrossRefsForSongs",
                "upsertArtistCrossRefs",
                "upsertGenreCrossRefs",
                -> Unit
                "observeStarredSongs" -> {
                    val serverId = args[0] as String
                    rows.map { map ->
                        map.values
                            .filter { it.serverId == serverId && it.isStarred }
                            .sortedWith(
                                compareByDescending<SongEntity> { it.starredAtEpochMs ?: 0L }
                                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
                            )
                            .map {
                                SongWithRelations(
                                    song = it,
                                    artistRefs = emptyList<SongArtistCrossRef>(),
                                    genreRefs = emptyList<SongGenreCrossRef>(),
                                )
                            }
                    }
                }
                "observeStarredCountByServer" -> {
                    val serverId = args[0] as String
                    rows.map { map -> map.values.count { it.serverId == serverId && it.isStarred } }
                }
                else -> error("Unhandled SongDao.${method.name}")
            }
        } as SongDao
    }
}
