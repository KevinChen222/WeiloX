package com.amplayer.navidrome.core.database.dao

import androidx.paging.PagingSource
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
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
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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

class AlbumDaoAppearsOnTest {

    @Test
    fun `SELECT_APPEARS_ON_ALBUMS_BY_ARTIST_SQL finds featured albums via songs and cross-ref, excludes owned, isolates servers, and uses indexes`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.installV15Schema()

            // Seed albums on server-a:
            // - al-owned-direct: owned directly by ar-target via albums.artistId -> MUST BE EXCLUDED
            // - al-owned-xref: owned by ar-target via album_artist_cross_ref -> MUST BE EXCLUDED
            // - al-feat-direct: compilation album where ar-target is songs.artistId -> INCLUDED (year 2023)
            // - al-feat-xref: another artist's album where ar-target is in song_artist_cross_ref (2 songs -> deduped!) -> INCLUDED (year 2025)
            // - al-no-target: unrelated album -> EXCLUDED
            // - al-other-server: on server-b where ar-target is featured -> EXCLUDED for server-a
            conn.insertAlbum("server-a", "al-owned-direct", "Own Direct", "ar-target", 2024)
            conn.insertAlbum("server-a", "al-owned-xref", "Own CrossRef", "ar-other", 2024)
            conn.insertAlbum("server-a", "al-feat-direct", "Various Hits", "ar-va", 2023)
            conn.insertAlbum("server-a", "al-feat-xref", "Guest Album", "ar-main", 2025)
            conn.insertAlbum("server-a", "al-no-target", "Unrelated", "ar-other", 2022)
            conn.insertAlbum("server-b", "al-other-server", "Other Server", "ar-main", 2026)

            conn.execute(
                """
                INSERT INTO album_artist_cross_ref (serverId, albumId, artistId, artistName, role, position)
                VALUES ('server-a', 'al-owned-xref', 'ar-target', 'Target Artist', 'ALBUM_ARTIST', 0)
                """.trimIndent(),
            )

            // Songs on server-a:
            conn.insertSong("server-a", "s-owned-1", "al-owned-direct", "ar-target")
            conn.insertSong("server-a", "s-owned-2", "al-owned-xref", "ar-target")
            conn.insertSong("server-a", "s-feat-direct", "al-feat-direct", "ar-target")
            conn.insertSong("server-a", "s-feat-xref-1", "al-feat-xref", "ar-main")
            conn.insertSong("server-a", "s-feat-xref-2", "al-feat-xref", "ar-main")
            conn.insertSong("server-a", "s-null-album", null, "ar-target")
            conn.insertSong("server-a", "s-blank-album", "", "ar-target")
            conn.insertSong("server-a", "s-unrelated", "al-no-target", "ar-other")
            // Song on server-b:
            conn.insertSong("server-b", "s-other-srv", "al-other-server", "ar-target")

            conn.execute(
                """
                INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position) VALUES
                    ('server-a', 's-feat-xref-1', 'ar-target', 'Target Artist', 'ARTIST', 1),
                    ('server-a', 's-feat-xref-2', 'ar-target', 'Target Artist', 'ARTIST', 1)
                """.trimIndent(),
            )

            val resultIds = conn.queryAppearsOnIds(serverId = "server-a", artistId = "ar-target")
            assertEquals(listOf("al-feat-xref", "al-feat-direct"), resultIds)

            val otherServerIds = conn.queryAppearsOnIds(serverId = "server-b", artistId = "ar-target")
            assertEquals(listOf("al-other-server"), otherServerIds)

            // Verify EXPLAIN QUERY PLAN uses indexes instead of full table scans on songs or albums
            val planLines = conn.explainAppearsOnPlan(serverId = "server-a", artistId = "ar-target")
            assertTrue("Expected query plan output", planLines.isNotEmpty())
            assertFalse(
                "Appears-on query must not full-scan songs or albums: $planLines",
                planLines.any { line ->
                    line.contains("SCAN songs", ignoreCase = true) ||
                        line.contains("SCAN albums", ignoreCase = true) ||
                        line.contains("SCAN s", ignoreCase = true)
                },
            )
        }
    }

    @Test
    fun `upsertAlbumsWithRefs with preserveMissingCopyright preserves existing non-empty releaseTypes`() = runTest {
        val dao = InMemoryPreservingAlbumDao()
        val existing = AlbumEntity(
            serverId = "srv-a",
            id = "al-1",
            title = "Alive 2007",
            displayArtist = "Daft Punk",
            releaseTypes = listOf("album", "live"),
        )
        dao.upsertAlbumsWithRefs("srv-a", listOf(existing), emptyList(), preserveMissingCopyright = true)

        // Incoming update without releaseTypes preserves existing releaseTypes
        val incomingEmpty = existing.copy(title = "Alive 2007 (Remaster)", releaseTypes = emptyList())
        dao.upsertAlbumsWithRefs("srv-a", listOf(incomingEmpty), emptyList(), preserveMissingCopyright = true)
        val afterEmpty = dao.getAlbumEntitiesByIds("srv-a", listOf("al-1")).single()
        assertEquals("Alive 2007 (Remaster)", afterEmpty.title)
        assertEquals(listOf("album", "live"), afterEmpty.releaseTypes)

        // Incoming update with non-empty releaseTypes updates releaseTypes
        val incomingUpdated = existing.copy(releaseTypes = listOf("ep"))
        dao.upsertAlbumsWithRefs("srv-a", listOf(incomingUpdated), emptyList(), preserveMissingCopyright = true)
        assertEquals(listOf("ep"), dao.getAlbumEntitiesByIds("srv-a", listOf("al-1")).single().releaseTypes)
    }

    @Test
    fun `OfflineFirstLibraryRepository observeAppearsOnAlbumsByArtist delegates and guards blank artistId`() = runTest {
        val serverA = ServerId("srv-a")
        val albumDao = InMemoryPreservingAlbumDao().apply {
            appearsOnByArtist["srv-a" to "ar-1"] = listOf(
                AlbumWithRelations(
                    album = AlbumEntity(
                        serverId = "srv-a",
                        id = "al-guest",
                        title = "Collab LP",
                        displayArtist = "Various Artists",
                        releaseTypes = listOf("compilation"),
                    ),
                    artistRefs = emptyList(),
                ),
            )
        }
        val repo = OfflineFirstLibraryRepository(
            database = FakeAppearsOnDatabase(albumDao),
            apiClient = NoOpSubsonicApiClient(),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        val albums = repo.observeAppearsOnAlbumsByArtist(serverA, "ar-1").first()
        assertEquals(listOf("al-guest"), albums.map(Album::id))
        assertEquals(listOf("compilation"), albums.single().releaseTypes)

        assertTrue(repo.observeAppearsOnAlbumsByArtist(serverA, "  ").first().isEmpty())
    }

    private fun Connection.queryAppearsOnIds(serverId: String, artistId: String): List<String> {
        val (jdbcSql, params) = bindNamedParams(
            SELECT_APPEARS_ON_ALBUMS_BY_ARTIST_SQL,
            mapOf("serverId" to serverId, "artistId" to artistId),
        )
        return buildList {
            prepareStatement(jdbcSql).use { ps ->
                params.forEachIndexed { index, value -> ps.setString(index + 1, value) }
                ps.executeQuery().use { rs ->
                    while (rs.next()) add(rs.getString("id"))
                }
            }
        }
    }

    private fun Connection.explainAppearsOnPlan(serverId: String, artistId: String): List<String> {
        val (jdbcSql, params) = bindNamedParams(
            "EXPLAIN QUERY PLAN $SELECT_APPEARS_ON_ALBUMS_BY_ARTIST_SQL",
            mapOf("serverId" to serverId, "artistId" to artistId),
        )
        return buildList {
            prepareStatement(jdbcSql).use { ps ->
                params.forEachIndexed { index, value -> ps.setString(index + 1, value) }
                ps.executeQuery().use { rs ->
                    while (rs.next()) add(rs.getString("detail"))
                }
            }
        }
    }

    private fun bindNamedParams(sql: String, values: Map<String, String>): Pair<String, List<String>> {
        val bound = ArrayList<String>()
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

    private fun Connection.insertAlbum(
        serverId: String,
        id: String,
        title: String,
        artistId: String?,
        year: Int?,
    ) {
        prepareStatement(
            """
            INSERT INTO albums (
                serverId, id, title, displayArtist, artistId, year, genres, songCount,
                durationSec, playCount, isStarred, isCompilation, discTitles, releaseTypes
            ) VALUES (?, ?, ?, 'Artist', ?, ?, '[]', 1, 180, 0, 0, 0, '{}', '[]')
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serverId)
            ps.setString(2, id)
            ps.setString(3, title)
            ps.setString(4, artistId)
            if (year == null) ps.setNull(5, java.sql.Types.INTEGER) else ps.setInt(5, year)
            ps.executeUpdate()
        }
    }

    private fun Connection.insertSong(
        serverId: String,
        id: String,
        albumId: String?,
        artistId: String?,
    ) {
        prepareStatement(
            """
            INSERT INTO songs (
                serverId, id, title, albumId, displayArtist, artistId, discNumber, durationMs,
                sizeBytes, playCount, isStarred, isExplicit, composers, relativeDirectoryPath,
                fileName, isHiRes
            ) VALUES (?, ?, ?, ?, 'Artist', ?, 1, 180000, 1024, 0, 0, 0, '[]', '', 'track.flac', 0)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, serverId)
            ps.setString(2, id)
            ps.setString(3, "Track $id")
            if (albumId == null) ps.setNull(4, java.sql.Types.VARCHAR) else ps.setString(4, albumId)
            if (artistId == null) ps.setNull(5, java.sql.Types.VARCHAR) else ps.setString(5, artistId)
            ps.executeUpdate()
        }
    }

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private class InMemoryPreservingAlbumDao : AlbumDao {
        private val albums = LinkedHashMap<Pair<String, String>, AlbumEntity>()
        val appearsOnByArtist = LinkedHashMap<Pair<String, String>, List<AlbumWithRelations>>()

        override suspend fun upsertAlbums(albums: List<AlbumEntity>) {
            albums.forEach { this.albums[it.serverId to it.id] = it }
        }

        override suspend fun upsertAlbum(album: AlbumEntity) {
            albums[album.serverId to album.id] = album
        }

        override suspend fun getCopyrightByIds(serverId: String, albumIds: List<String>): List<AlbumCopyrightRow> = emptyList()

        override suspend fun getAlbumEntitiesByIds(serverId: String, albumIds: List<String>): List<AlbumEntity> =
            albumIds.mapNotNull { albums[serverId to it] }

        override suspend fun getExistingListEntryAlbumIds(
            serverId: String,
            listType: String,
            filterKey: String,
            albumIds: List<String>,
        ): List<String> = emptyList()

        override suspend fun deleteArtistCrossRefsForAlbums(serverId: String, albumIds: List<String>) = Unit
        override suspend fun upsertArtistCrossRefs(refs: List<AlbumArtistCrossRef>) = Unit
        override suspend fun upsertListEntries(entries: List<AlbumListEntryEntity>) = Unit
        override suspend fun clearListEntries(serverId: String, listType: String, filterKey: String) = Unit
        override suspend fun deleteAllListEntriesByServer(serverId: String) = Unit
        override fun pagingSourceForList(serverId: String, listType: String, filterKey: String): PagingSource<Int, AlbumWithRelations> = error("unused")
        override fun pagingSourceByReleaseYearDesc(serverId: String, musicFolderId: String?): PagingSource<Int, AlbumWithRelations> = error("unused")
        override fun pagingSourceByReleaseYearAsc(serverId: String, musicFolderId: String?): PagingSource<Int, AlbumWithRelations> = error("unused")
        override suspend fun getAlbumsForList(serverId: String, listType: String, filterKey: String, limit: Int): List<AlbumWithRelations> = emptyList()
        override fun observeAlbum(serverId: String, albumId: String): Flow<AlbumWithRelations?> = flowOf(null)
        override suspend fun getAlbum(serverId: String, albumId: String): AlbumWithRelations? = null
        override fun observeAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>> = flowOf(emptyList())
        override suspend fun getAlbumsByArtist(serverId: String, artistId: String): List<AlbumWithRelations> = emptyList()
        override fun observeAppearsOnAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>> =
            flowOf(appearsOnByArtist[serverId to artistId].orEmpty())

        override suspend fun getAllByServer(serverId: String): List<AlbumEntity> = albums.values.filter { it.serverId == serverId }
        override fun observeStarredAlbums(serverId: String): Flow<List<AlbumWithRelations>> = flowOf(emptyList())
        override suspend fun setAlbumStarred(serverId: String, albumId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = Unit
        override fun observeStarredCountByServer(serverId: String): Flow<Int> = flowOf(0)
        override fun observeCountByServer(serverId: String, musicFolderId: String?): Flow<Int> = flowOf(0)
        override suspend fun countByServer(serverId: String): Int = 0
        override suspend fun getAlbumGenreCoverSamples(serverId: String, musicFolderId: String?, limit: Int): List<AlbumGenreCoverRow> = emptyList()
        override suspend fun getByGenreListCoverSamples(serverId: String, listType: String): List<ByGenreListCoverRow> = emptyList()
        override suspend fun deleteByServer(serverId: String) = Unit
    }

    private class FakeAppearsOnDatabase(private val albums: AlbumDao) : AmPlayerDatabase() {
        override fun albumDao(): AlbumDao = albums
        override fun songDao(): SongDao = unusedDao()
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
            InvalidationTracker(this, emptyMap(), emptyMap(), "albums")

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
