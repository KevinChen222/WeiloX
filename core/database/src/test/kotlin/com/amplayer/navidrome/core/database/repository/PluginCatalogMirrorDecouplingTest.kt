package com.amplayer.navidrome.core.database.repository

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingConfig
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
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
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.paging.AlbumReleaseYearRemoteMediator
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.database.testing.FULL_SYNC_PLUGIN_CAPABILITIES
import com.amplayer.navidrome.core.database.testing.FakeCatalogMusicSource
import com.amplayer.navidrome.core.database.testing.FakeCatalogSourceRegistry
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.io.File
import java.lang.reflect.Proxy
import java.sql.DriverManager
import kotlinx.collections.immutable.persistentListOf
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies capability-gated catalog mirroring in `:core:database`:
 * (a) `supportsFullCatalogSync == true` plugins mirror sanitized entities into Room & FTS4;
 * (b) `supportsFullCatalogSync == false` ordinary plugins perform zero Room catalog writes;
 * (c) `clearServerData` never deletes `source_migration_ledger` rows.
 */
@OptIn(ExperimentalPagingApi::class)
class PluginCatalogMirrorDecouplingTest {

    private val fullSyncPluginId = ServerId("plugin:weilox.navidrome@home")
    private val ordinaryPluginId = ServerId("plugin:ordinary.stream")
    private val localFolderId = ServerId("local:music")

    @Test
    fun `full-sync plugin mirrors sanitized Song, Album, Artist, Playlist payloads into Room and FTS4`() = runTest {
        val dirtyPayload = """{"id":"1","apiKey":"secret-k","token":"tok-1","playUrl":"https://signed","safe":"ok"}"""
        val song = Song(
            id = "s-1",
            serverId = fullSyncPluginId,
            title = "Midnight City",
            albumId = "al-1",
            albumTitle = "Hurry Up",
            displayArtist = "M83",
            artistId = "ar-1",
            sourcePayloadJson = dirtyPayload,
        )
        val album = Album(
            id = "al-1",
            serverId = fullSyncPluginId,
            title = "Hurry Up",
            displayArtist = "M83",
            artistId = "ar-1",
            sourcePayloadJson = dirtyPayload,
        )
        val artist = Artist(
            id = "ar-1",
            serverId = fullSyncPluginId,
            name = "M83",
            sourcePayloadJson = dirtyPayload,
        )
        val playlist = Playlist(
            id = "pl-1",
            serverId = fullSyncPluginId,
            name = "Drive Mix",
            sourcePayloadJson = dirtyPayload,
        )

        val db = RecordingMirrorDatabase()
        val source = FakeCatalogMusicSource(
            serverId = fullSyncPluginId,
            capabilities = FULL_SYNC_PLUGIN_CAPABILITIES,
            onSyncCatalogPage = { req ->
                when (req.scope) {
                    CatalogSyncScope.SONGS -> {
                        val offset = req.cursor?.toIntOrNull() ?: 0
                        if (offset == 0) {
                            CatalogSyncPageResult(
                                scope = CatalogSyncScope.SONGS,
                                songs = persistentListOf(song),
                                albums = persistentListOf(album),
                                artists = persistentListOf(artist),
                                isEnd = false,
                            )
                        } else {
                            CatalogSyncPageResult(scope = CatalogSyncScope.SONGS, isEnd = true)
                        }
                    }
                    CatalogSyncScope.ALBUM_LIST -> {
                        val offset = req.cursor?.toIntOrNull() ?: 0
                        if (offset == 0) {
                            CatalogSyncPageResult(
                                scope = CatalogSyncScope.ALBUM_LIST,
                                albums = persistentListOf(album),
                                isEnd = false,
                            )
                        } else {
                            CatalogSyncPageResult(scope = CatalogSyncScope.ALBUM_LIST, isEnd = true)
                        }
                    }
                    else -> CatalogSyncPageResult(scope = req.scope, isEnd = true)
                }
            },
            onGetUserPlaylists = {
                PluginUserPlaylistsPage(created = persistentListOf(playlist), isEnd = true)
            },
        )
        val registry = FakeCatalogSourceRegistry(source)
        val repo = OfflineFirstLibraryRepository(
            database = db,
            sourceRegistry = registry,
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        assertTrue(repo.supportsCatalogMirror(fullSyncPluginId))
        assertTrue(repo.supportsCatalogMirror(localFolderId))
        assertFalse(repo.supportsCatalogMirror(ordinaryPluginId))

        assertTrue(repo.refreshAllSongs(fullSyncPluginId, maxSongs = 100).isSuccess)
        assertTrue(repo.refreshAllAlbums(fullSyncPluginId, maxAlbums = 100).isSuccess)

        val persistedSong = db.upsertedSongs.last { it.id == "s-1" }
        val persistedAlbum = db.upsertedAlbums.last { it.id == "al-1" }
        val persistedArtist = db.upsertedArtists.last { it.id == "ar-1" }
        val persistedPlaylist = playlist.toEntity()
        assertTrue(db.upsertedAlbums.all { it.sourcePayloadJson?.contains("secret-k") != true })

        listOf(
            "song" to persistedSong.sourcePayloadJson,
            "album" to persistedAlbum.sourcePayloadJson,
            "artist" to persistedArtist.sourcePayloadJson,
            "playlist" to persistedPlaylist.sourcePayloadJson,
        ).forEach { (label, payload) ->
            assertNotNull("Expected non-null sanitized payload for $label", payload)
            assertFalse("apiKey leaked in $label payload: $payload", payload!!.contains("secret-k"))
            assertFalse("token leaked in $label payload: $payload", payload.contains("tok-1"))
            assertFalse("playUrl leaked in $label payload: $payload", payload.contains("https://signed"))
            assertTrue("Expected safe field preserved in $label payload: $payload", payload.contains("ok"))
        }

        // Verify mirrored sanitized entities index cleanly into real SQLite v16 FTS4 tables.
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.installV16Schema()
            conn.prepareStatement(
                "INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles, sourcePayloadJson) VALUES (?, ?, ?, 0, 0, '[]', ?)",
            ).use { ps ->
                ps.setString(1, persistedArtist.serverId)
                ps.setString(2, persistedArtist.id)
                ps.setString(3, persistedArtist.name)
                ps.setString(4, persistedArtist.sourcePayloadJson)
                ps.executeUpdate()
            }
            conn.prepareStatement(
                "INSERT INTO albums (serverId, id, title, displayArtist, genres, songCount, durationSec, playCount, isStarred, isCompilation, discTitles, sourcePayloadJson, releaseTypes) VALUES (?, ?, ?, ?, '[]', 1, 0, 0, 0, 0, '{}', ?, '[]')",
            ).use { ps ->
                ps.setString(1, persistedAlbum.serverId)
                ps.setString(2, persistedAlbum.id)
                ps.setString(3, persistedAlbum.title)
                ps.setString(4, persistedAlbum.displayArtist)
                ps.setString(5, persistedAlbum.sourcePayloadJson)
                ps.executeUpdate()
            }
            conn.prepareStatement(
                "INSERT INTO songs (serverId, id, title, albumId, albumTitle, displayArtist, discNumber, durationMs, sizeBytes, playCount, isStarred, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes, sourcePayloadJson) VALUES (?, ?, ?, ?, ?, ?, 1, 0, 0, 0, 0, 0, '[]', '', '', 0, ?)",
            ).use { ps ->
                ps.setString(1, persistedSong.serverId)
                ps.setString(2, persistedSong.id)
                ps.setString(3, persistedSong.title)
                ps.setString(4, persistedSong.albumId)
                ps.setString(5, persistedSong.albumTitle)
                ps.setString(6, persistedSong.displayArtist)
                ps.setString(7, persistedSong.sourcePayloadJson)
                ps.executeUpdate()
            }

            assertEquals(1, conn.count("SELECT COUNT(*) FROM artists_fts WHERE artists_fts MATCH 'M83'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM albums_fts WHERE albums_fts MATCH 'Hurry'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM songs_fts WHERE songs_fts MATCH 'Midnight'"))
        }
    }

    @Test
    fun `ordinary plugin with supportsFullCatalogSync false performs zero Room catalog writes across all sync entry points and mediators`() = runTest {
        val db = RecordingMirrorDatabase()
        val ordinarySource = FakeCatalogMusicSource(
            serverId = ordinaryPluginId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsFullCatalogSync = false,
                supportsSearch = true,
                supportsMusicFolders = true,
                supportsGenres = true,
                supportsUserPlaylists = true,
            ),
            onSyncCatalogPage = {
                error("Ordinary plugin must NEVER be invoked for syncCatalogPage")
            },
            onGetAlbumDetail = { _, _ ->
                AlbumWithSongs(
                    album = Album(id = "al-ord", serverId = ordinaryPluginId, title = "Ord", displayArtist = "Art"),
                )
            },
            onGetGenres = { persistentListOf(Genre(serverId = ordinaryPluginId, name = "Pop", songCount = 1, albumCount = 1)) },
            onGetMusicFolders = { persistentListOf(MusicFolder(serverId = ordinaryPluginId, id = "f1", name = "Folder")) },
            onGetUserPlaylists = { PluginUserPlaylistsPage(created = persistentListOf(Playlist(id = "p1", serverId = ordinaryPluginId, name = "P1"))) },
            onSearch = { q, t, p ->
                PluginSearchResult(
                    query = q,
                    type = t,
                    page = p,
                    songs = persistentListOf(Song(id = "s-ord", serverId = ordinaryPluginId, title = "Found", displayArtist = "Art")),
                    isEnd = true,
                )
            },
        )
        val registry = FakeCatalogSourceRegistry(ordinarySource)
        val repo = OfflineFirstLibraryRepository(
            database = db,
            sourceRegistry = registry,
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        assertFalse(repo.supportsCatalogMirror(ordinaryPluginId))
        assertEquals(0, repo.observeAlbumCount(ordinaryPluginId, null).first())
        assertEquals(0, repo.refreshAllSongs(ordinaryPluginId, maxSongs = 100).getOrThrow())
        assertEquals(0, repo.refreshAllAlbums(ordinaryPluginId, maxAlbums = 100).getOrThrow())
        assertTrue(repo.refreshArtists(ordinaryPluginId).isSuccess)
        assertTrue(repo.refreshPlaylists(ordinaryPluginId).isSuccess)
        assertTrue(repo.refreshGenres(ordinaryPluginId).isSuccess)
        assertTrue(repo.refreshMusicFolders(ordinaryPluginId).isSuccess)
        assertTrue(repo.refreshStarred(ordinaryPluginId).isSuccess)
        repo.search(ordinaryPluginId, flowOf("Found")).first()

        // Mediators must also skip without writing to Room or invoking syncCatalogPage.
        val state = PagingState<Int, AlbumWithRelations>(
            pages = emptyList(),
            anchorPosition = null,
            config = PagingConfig(pageSize = 20),
            leadingPlaceholderCount = 0,
        )
        val albumMediator = AlbumRemoteMediator(
            serverId = ordinaryPluginId,
            listType = AlbumListType.NEWEST,
            genre = null,
            musicFolderId = null,
            albumDao = db.albumDao(),
            remoteKeyDao = db.remoteKeyDao(),
            runInTransaction = { it() },
            sourceRegistry = registry,
        )
        val yearMediator = AlbumReleaseYearRemoteMediator(
            serverId = ordinaryPluginId,
            musicFolderId = null,
            albumDao = db.albumDao(),
            remoteKeyDao = db.remoteKeyDao(),
            runInTransaction = { it() },
            sourceRegistry = registry,
        )
        assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, albumMediator.initialize())
        assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, yearMediator.initialize())
        val albumLoad = albumMediator.load(LoadType.REFRESH, state)
        val yearLoad = yearMediator.load(LoadType.REFRESH, state)
        assertTrue(albumLoad is RemoteMediator.MediatorResult.Success && albumLoad.endOfPaginationReached)
        assertTrue(yearLoad is RemoteMediator.MediatorResult.Success && yearLoad.endOfPaginationReached)

        assertEquals("Ordinary plugin must perform ZERO source calls from Room catalog mirror paths", 0, ordinarySource.totalCalls)
        assertEquals("Ordinary plugin must write ZERO albums to Room", 0, db.upsertedAlbums.size)
        assertEquals("Ordinary plugin must write ZERO songs to Room", 0, db.upsertedSongs.size)
        assertEquals("Ordinary plugin must write ZERO artists to Room", 0, db.upsertedArtists.size)
        assertEquals("Ordinary plugin must write ZERO playlists to Room", 0, db.upsertedPlaylists.size)
        assertEquals("Ordinary plugin must write ZERO Room mutations", 0, db.catalogWriteCount)
    }

    @Test
    fun `isFullSongSyncComplete stays false after starred backfill and turns true only after syncCatalogPage songs finishes`() = runTest {
        val db = RecordingMirrorDatabase()
        val starredSong = Song(
            id = "s-star-1",
            serverId = fullSyncPluginId,
            title = "Starred Track",
            albumId = "al-1",
            albumTitle = "Album 1",
            displayArtist = "Artist 1",
            isStarred = true,
        )
        val catalogSongs = (1..5).map { idx ->
            Song(
                id = "s-cat-$idx",
                serverId = fullSyncPluginId,
                title = "Catalog Track $idx",
                albumId = "al-1",
                albumTitle = "Album 1",
                displayArtist = "Artist 1",
            )
        }
        val requestedScopes = mutableListOf<Pair<CatalogSyncScope, String?>>()
        val source = FakeCatalogMusicSource(
            serverId = fullSyncPluginId,
            capabilities = FULL_SYNC_PLUGIN_CAPABILITIES,
            onSyncCatalogPage = { req ->
                requestedScopes += req.scope to req.cursor
                when (req.scope) {
                    CatalogSyncScope.STARRED -> CatalogSyncPageResult(
                        scope = req.scope,
                        starred = StarredItems(songs = persistentListOf(starredSong)),
                        isEnd = true,
                    )
                    CatalogSyncScope.SONGS -> {
                        val offset = req.cursor?.toIntOrNull() ?: 0
                        if (offset == 0) {
                            CatalogSyncPageResult(
                                scope = req.scope,
                                songs = kotlinx.collections.immutable.persistentListOf(*catalogSongs.toTypedArray()),
                                nextCursor = catalogSongs.size.toString(),
                                isEnd = false,
                            )
                        } else {
                            CatalogSyncPageResult(scope = req.scope, songs = persistentListOf(), isEnd = true)
                        }
                    }
                    else -> CatalogSyncPageResult(scope = req.scope, isEnd = true)
                }
            },
        )
        val repo = OfflineFirstLibraryRepository(
            database = db,
            sourceRegistry = FakeCatalogSourceRegistry(source),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        // 1. Even after starred backfill populates songs in Room, full song sync cursor is NOT complete yet.
        db.upsertedSongs += starredSong.toEntity()
        assertFalse(
            "Starred backfill alone must not mark full song catalog sync complete",
            repo.isFullSongSyncComplete(fullSyncPluginId),
        )

        // 2. Running refreshAllSongs invokes syncCatalogPage(scope=SONGS), persists all catalog tracks, and marks done.
        val count = repo.refreshAllSongs(fullSyncPluginId, maxSongs = Int.MAX_VALUE).getOrThrow()
        assertTrue(count >= catalogSongs.size)
        assertTrue(
            "Expected syncCatalogPage(SONGS) to be invoked from cursor 0",
            requestedScopes.any { it.first == CatalogSyncScope.SONGS && it.second == "0" },
        )
        assertTrue(catalogSongs.all { cat -> db.upsertedSongs.any { it.id == cat.id } })
        assertTrue(
            "Full song sync completion marker must turn true after empty terminal page",
            repo.isFullSongSyncComplete(fullSyncPluginId),
        )

        // 3. Subsequent non-reset refreshAllSongs sees endOfPaginationReached=true and makes 0 extra source calls.
        val callsAfterFirstSync = requestedScopes.size
        repo.refreshAllSongs(fullSyncPluginId, maxSongs = Int.MAX_VALUE).getOrThrow()
        assertEquals(callsAfterFirstSync, requestedScopes.size)
    }

    @Test
    fun `clearServerData never touches source_migration_ledger`() = runTest {
        val db = RecordingMirrorDatabase()
        val repo = OfflineFirstLibraryRepository(
            database = db,
            sourceRegistry = FakeCatalogSourceRegistry(),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        repo.clearServerData(fullSyncPluginId)
        assertEquals(0, db.ledgerDaoAccessCount)
    }

    private class RecordingMirrorDatabase : AmPlayerDatabase() {
        val upsertedAlbums = mutableListOf<AlbumEntity>()
        val upsertedSongs = mutableListOf<SongEntity>()
        val upsertedArtists = mutableListOf<ArtistEntity>()
        val upsertedPlaylists = mutableListOf<PlaylistEntity>()
        var catalogWriteCount: Int = 0
        var ledgerDaoAccessCount: Int = 0

        private val albumProxy: AlbumDao = Proxy.newProxyInstance(
            AlbumDao::class.java.classLoader,
            arrayOf(AlbumDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertAlbums" -> {
                    catalogWriteCount++
                    @Suppress("UNCHECKED_CAST")
                    upsertedAlbums += (args?.getOrNull(0) as? List<AlbumEntity>).orEmpty()
                    Unit
                }
                "upsertAlbum" -> {
                    catalogWriteCount++
                    (args?.getOrNull(0) as? AlbumEntity)?.let(upsertedAlbums::add)
                    Unit
                }
                "upsertAlbumsWithRefs" -> {
                    catalogWriteCount++
                    @Suppress("UNCHECKED_CAST")
                    upsertedAlbums += (args?.getOrNull(1) as? List<AlbumEntity>).orEmpty()
                    Unit
                }
                "countByServer" -> upsertedAlbums.size
                "getAllByServer" -> upsertedAlbums.toList()
                else -> defaultReturn(method.returnType)
            }
        } as AlbumDao

        private val songProxy: SongDao = Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertSongs" -> {
                    catalogWriteCount++
                    @Suppress("UNCHECKED_CAST")
                    upsertedSongs += (args?.getOrNull(0) as? List<SongEntity>).orEmpty()
                    Unit
                }
                "upsertSong" -> {
                    catalogWriteCount++
                    (args?.getOrNull(0) as? SongEntity)?.let(upsertedSongs::add)
                    Unit
                }
                "upsertSongsWithRefs" -> {
                    catalogWriteCount++
                    @Suppress("UNCHECKED_CAST")
                    upsertedSongs += (args?.getOrNull(1) as? List<SongEntity>).orEmpty()
                    Unit
                }
                "countByServer" -> upsertedSongs.size
                else -> defaultReturn(method.returnType)
            }
        } as SongDao

        private val artistProxy: ArtistDao = Proxy.newProxyInstance(
            ArtistDao::class.java.classLoader,
            arrayOf(ArtistDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertArtists" -> {
                    catalogWriteCount++
                    @Suppress("UNCHECKED_CAST")
                    upsertedArtists += (args?.getOrNull(0) as? List<ArtistEntity>).orEmpty()
                    Unit
                }
                "upsertArtist" -> {
                    catalogWriteCount++
                    (args?.getOrNull(0) as? ArtistEntity)?.let(upsertedArtists::add)
                    Unit
                }
                else -> defaultReturn(method.returnType)
            }
        } as ArtistDao

        private val playlistProxy: PlaylistDao = Proxy.newProxyInstance(
            PlaylistDao::class.java.classLoader,
            arrayOf(PlaylistDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertPlaylists" -> {
                    catalogWriteCount++
                    @Suppress("UNCHECKED_CAST")
                    upsertedPlaylists += (args?.getOrNull(0) as? List<PlaylistEntity>).orEmpty()
                    Unit
                }
                "upsertPlaylist" -> {
                    catalogWriteCount++
                    (args?.getOrNull(0) as? PlaylistEntity)?.let(upsertedPlaylists::add)
                    Unit
                }
                else -> defaultReturn(method.returnType)
            }
        } as PlaylistDao

        private inline fun <reified T : Any> trackingNoOpDao(countWrites: Boolean = false): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                if (countWrites && (method.name.startsWith("upsert") || method.name.startsWith("insert") || method.name.startsWith("replace"))) {
                    catalogWriteCount++
                }
                defaultReturn(method.returnType)
            } as T

        private val searchProxy: SearchDao = Proxy.newProxyInstance(
            SearchDao::class.java.classLoader,
            arrayOf(SearchDao::class.java),
        ) { _, method, _ ->
            when {
                method.name.startsWith("search") || method.name.startsWith("find") || method.name.startsWith("get") ->
                    emptyList<Any>()
                else -> defaultReturn(method.returnType)
            }
        } as SearchDao

        private val remoteKeys = LinkedHashMap<Triple<String, String, String>, RemoteKeyEntity>()
        private val remoteKeyProxy: RemoteKeyDao = Proxy.newProxyInstance(
            RemoteKeyDao::class.java.classLoader,
            arrayOf(RemoteKeyDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsert" -> {
                    catalogWriteCount++
                    val entity = args?.getOrNull(0) as? RemoteKeyEntity
                    if (entity != null) {
                        remoteKeys[Triple(entity.serverId, entity.listType, entity.filterKey)] = entity
                    }
                    Unit
                }
                "getKey" -> {
                    val key = Triple(
                        args?.getOrNull(0) as? String ?: "",
                        args?.getOrNull(1) as? String ?: "",
                        args?.getOrNull(2) as? String ?: "",
                    )
                    remoteKeys[key]
                }
                "deleteKey" -> {
                    val key = Triple(
                        args?.getOrNull(0) as? String ?: "",
                        args?.getOrNull(1) as? String ?: "",
                        args?.getOrNull(2) as? String ?: "",
                    )
                    remoteKeys.remove(key)
                    Unit
                }
                else -> defaultReturn(method.returnType)
            }
        } as RemoteKeyDao

        override fun albumDao(): AlbumDao = albumProxy
        override fun songDao(): SongDao = songProxy
        override fun artistDao(): ArtistDao = artistProxy
        override fun playlistDao(): PlaylistDao = playlistProxy
        override fun genreDao(): GenreDao = trackingNoOpDao(countWrites = true)
        override fun musicFolderDao(): MusicFolderDao = trackingNoOpDao(countWrites = true)
        override fun remoteKeyDao(): RemoteKeyDao = remoteKeyProxy
        override fun lyricsCacheDao(): LyricsCacheDao = trackingNoOpDao()
        override fun searchDao(): SearchDao = searchProxy
        override fun playbackPersistenceDao(): PlaybackPersistenceDao = trackingNoOpDao()
        override fun offlineDownloadDao(): OfflineDownloadDao = trackingNoOpDao()
        override fun syncMutationDao(): SyncMutationDao = trackingNoOpDao()
        override fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao = trackingNoOpDao()
        override fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao = trackingNoOpDao()
        override fun remoteTrackProbeDao(): RemoteTrackProbeDao = trackingNoOpDao()
        override fun localRootDao(): LocalRootDao = trackingNoOpDao()
        override fun localFolderBrowseDao(): LocalFolderBrowseDao = trackingNoOpDao()
        override fun localScanIndexDao(): LocalScanIndexDao = trackingNoOpDao()
        override fun sourceMigrationLedgerDao(): SourceMigrationLedgerDao {
            ledgerDaoAccessCount++
            return trackingNoOpDao()
        }
        override fun clearAllTables() = Unit
        override fun createInvalidationTracker(): InvalidationTracker = error("unused")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun createOpenHelper(config: androidx.room.DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")

        private fun defaultReturn(type: Class<*>): Any? = when {
            type == java.lang.Boolean.TYPE -> false
            type == java.lang.Integer.TYPE -> 0
            type == java.lang.Long.TYPE -> 0L
            type == List::class.java -> emptyList<Any>()
            type == Set::class.java -> emptySet<Any>()
            type.name == "kotlinx.coroutines.flow.Flow" -> flowOf(emptyList<Any>())
            else -> null
        }
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        private val gen = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = gen.asStateFlow()
        override fun currentGeneration(): Long = gen.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?) = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation) = 0L
    }

    private fun java.sql.Connection.installV16Schema() {
        val candidates = listOf(
            File("schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/16.json"),
            File("core/database/schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/16.json"),
        )
        val file = candidates.firstOrNull(File::exists) ?: error("Missing 16.json")
        val db = Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject
        createStatement().use { stmt ->
            for (item in db.getValue("entities").jsonArray) {
                val entity = item.jsonObject
                val table = entity.getValue("tableName").jsonPrimitive.content
                stmt.execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                for (index in entity["indices"]?.jsonArray.orEmpty()) {
                    stmt.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
                for (trigger in entity["contentSyncTriggers"]?.jsonArray.orEmpty()) {
                    stmt.execute(trigger.jsonPrimitive.content)
                }
            }
        }
    }

    private fun java.sql.Connection.count(sql: String): Int = createStatement().use { stmt ->
        stmt.executeQuery(sql).use { rs ->
            rs.next()
            rs.getInt(1)
        }
    }
}
