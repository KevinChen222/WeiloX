package com.amplayer.navidrome.core.database.repository

import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.AlbumCopyrightRow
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
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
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
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFirstLibraryFullSyncTest {

    private val srv = ServerId("srv-sync")
    private val localSrv = ServerId("local:music")

    @Test
    fun `refreshAllSongs paginates past short pages, throttles 75ms, marks done on empty, and skips when done`() = runTest {
        val db = FakeAmPlayerDatabase()
        val api = RecordingSubsonicApiClient(
            onSearch3Bg = { _, query, artistCount, albumCount, songCount, songOffset, _ ->
                assertEquals("", query)
                assertEquals(0, artistCount)
                assertEquals(0, albumCount)
                assertEquals(500, songCount)
                when (songOffset) {
                    0 -> SearchResults(songs = makeSongs(srv, 0, 500))
                    500 -> SearchResults(songs = makeSongs(srv, 500, 180)) // short page (< 500) must continue!
                    680 -> SearchResults(songs = makeSongs(srv, 680, 40))
                    720 -> SearchResults() // empty page marks completion
                    else -> error("Unexpected songOffset=$songOffset")
                }
            },
        )
        val repo = createRepo(db, api)

        val result = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertTrue(result.isSuccess)
        assertEquals(720, result.getOrThrow())
        assertEquals(listOf(0, 500, 680, 720), api.search3BgOffsets)
        // 3 non-empty pages -> 3 * 350ms throttle delays
        assertEquals(1_050L, testScheduler.currentTime)

        val key = db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "")
        assertEquals(720, key?.nextOffset)
        assertEquals(true, key?.endOfPaginationReached)

        // Second call sees endOfPaginationReached=true and makes 0 network calls.
        val second = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertEquals(720, second.getOrThrow())
        assertEquals(4, api.search3BgOffsets.size)

        // resetProgress=true deletes cursor and restarts from offset 0.
        val reset = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE, resetProgress = true)
        assertEquals(720, reset.getOrThrow())
        assertEquals(listOf(0, 500, 680, 720, 0, 500, 680, 720), api.search3BgOffsets)
    }

    @Test
    fun `refreshAllSongs resumes from persisted cursor and marks done even if resumed page is immediately empty`() = runTest {
        val db = FakeAmPlayerDatabase()
        var failAtOffset300 = true
        val api = RecordingSubsonicApiClient(
            onSearch3Bg = { _, _, _, _, _, songOffset, _ ->
                when (songOffset) {
                    0 -> SearchResults(songs = makeSongs(srv, 0, 300))
                    300 -> if (failAtOffset300) throw IOException("transient drop") else SearchResults()
                    else -> error("Unexpected songOffset=$songOffset")
                }
            },
        )
        val repo = createRepo(db, api)

        // First run fails on page 2 after persisting page 1 (cursor at 300, endOfPaginationReached=false).
        val first = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertTrue(first.isFailure)
        assertEquals(300, db.songs.countByServer(srv.value))
        val keyAfterFirst = db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "")
        assertEquals(300, keyAfterFirst?.nextOffset)
        assertEquals(false, keyAfterFirst?.endOfPaginationReached)

        // Resume: server returns empty immediately at offset=300 -> MUST mark endOfPaginationReached=true!
        failAtOffset300 = false
        val resumed = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertTrue(resumed.isSuccess)
        assertEquals(300, resumed.getOrThrow())
        assertEquals(listOf(0, 300, 300), api.search3BgOffsets)
        assertEquals(0, api.randomSongsCalls)

        val keyAfterResume = db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "")
        assertEquals(300, keyAfterResume?.nextOffset)
        assertEquals(true, keyAfterResume?.endOfPaginationReached)
    }

    @Test
    fun `refreshAllSongs falls back to getRandomSongs when search3 fails or returns empty on page 0`() = runTest {
        // Case 1: search3 throws on page 0 (e.g. legacy Subsonic rejects empty query)
        val db1 = FakeAmPlayerDatabase()
        val api1 = RecordingSubsonicApiClient(
            onSearch3Bg = { _, _, _, _, _, _, _ -> throw IOException("unsupported empty query") },
            onRandomSongs = { _, size, folder ->
                assertEquals(500, size)
                assertEquals("f1", folder)
                makeSongs(srv, 0, 12, musicFolderId = null)
            },
        )
        val repo1 = createRepo(db1, api1)
        val res1 = repo1.refreshAllSongs(serverId = srv, musicFolderId = "f1", maxSongs = Int.MAX_VALUE)
        assertEquals(12, res1.getOrThrow())
        assertEquals(1, api1.randomSongsCalls)
        // Folder normalized on persisted fallback songs
        assertTrue(db1.songs.allFor(srv.value).all { it.musicFolderId == "f1" })
        assertTrue(db1.trustedFolders.isEmpty()) // synthesized catalog field is not ownership proof
        // Fallback marks full sync completed so legacy servers do not repeat getRandomSongs on every launch
        assertEquals(true, db1.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "f1")?.endOfPaginationReached)

        // Case 2: search3 returns empty on page 0
        val db2 = FakeAmPlayerDatabase()
        val api2 = RecordingSubsonicApiClient(
            onSearch3Bg = { _, _, _, _, _, _, _ -> SearchResults() },
            onRandomSongs = { _, _, _ ->
                makeSongs(srv, 0, 7).mapIndexed { index, song ->
                    if (index == 0) song.copy(musicFolderId = "actual") else song
                }.toImmutableList()
            },
        )
        val repo2 = createRepo(db2, api2)
        val res2 = repo2.refreshAllSongs(serverId = srv, musicFolderId = "requested", maxSongs = Int.MAX_VALUE)
        assertEquals(7, res2.getOrThrow())
        assertEquals(1, api2.randomSongsCalls)
        assertEquals(listOf(DailyRecommendationFolderMembershipEntity(srv.value, "song-0", "actual")), db2.trustedFolders)
    }

    @Test
    fun `refreshAllAlbums paginates 500 items, normalizes musicFolderId, hides partial count, and exposes realAlbumCount on completion`() = runTest {
        val db = FakeAmPlayerDatabase()
        var failAfterPage1 = true
        val api = RecordingSubsonicApiClient(
            onAlbumList2Bg = { _, type, size, offset, folder ->
                assertEquals(AlbumListType.ALPHABETICAL_BY_NAME, type)
                assertEquals(500, size)
                assertEquals("folder-2", folder)
                when (offset) {
                    // Server omits musicFolderId on returned items; repository must normalize to "folder-2".
                    0 -> makeAlbums(srv, 0, 500, musicFolderId = null)
                    500 -> if (failAfterPage1) throw IOException("network blip") else makeAlbums(srv, 500, 125, musicFolderId = null)
                    625 -> persistentListOf()
                    else -> error("Unexpected album offset=$offset")
                }
            },
        )
        val repo = createRepo(db, api)

        // Before sync completes, observeAlbumCount emits 0.
        assertEquals(0, repo.observeAlbumCount(srv, "folder-2").first())

        // Partial sync (page 1 saved, page 2 fails): cursor is at 500, endOfPaginationReached=false -> still emits 0!
        val partial = repo.refreshAllAlbums(serverId = srv, musicFolderId = "folder-2", maxAlbums = Int.MAX_VALUE)
        assertTrue(partial.isFailure)
        assertEquals(500, db.albums.countByServer(srv.value))
        assertEquals(0, repo.observeAlbumCount(srv, "folder-2").first())

        // Resume sync: fetches page 2 (125) and empty page at 625 -> marks FULL_LIBRARY_ALBUMS complete!
        failAfterPage1 = false
        val completed = repo.refreshAllAlbums(serverId = srv, musicFolderId = "folder-2", maxAlbums = Int.MAX_VALUE)
        assertTrue(completed.isSuccess)
        assertEquals(625, completed.getOrThrow())
        assertEquals(listOf(0, 500, 500, 625), api.albumList2BgOffsets)
        assertEquals(625, repo.observeAlbumCount(srv, "folder-2").first())
        // Different folder sees 0
        assertEquals(0, repo.observeAlbumCount(srv, "folder-99").first())
    }

    @Test
    fun `refreshAllAlbums resuming directly onto empty final page marks complete and exposes realAlbumCount`() = runTest {
        val db = FakeAmPlayerDatabase()
        // Pre-seed 500 albums and an incomplete cursor at offset=500 (e.g. interrupted before empty page check)
        db.albums.upsertAlbums(makeAlbums(srv, 0, 500).map { it.toEntityForTest() })
        db.remoteKeys.upsert(
            RemoteKeyEntity(
                serverId = srv.value,
                listType = "FULL_LIBRARY_ALBUMS",
                filterKey = "",
                nextOffset = 500,
                lastUpdatedEpochMs = 1L,
                endOfPaginationReached = false,
            ),
        )
        val api = RecordingSubsonicApiClient(
            onAlbumList2Bg = { _, _, _, offset, _ ->
                assertEquals(500, offset)
                persistentListOf()
            },
        )
        val repo = createRepo(db, api)
        assertEquals(0, repo.observeAlbumCount(srv, null).first())

        val res = repo.refreshAllAlbums(serverId = srv, maxAlbums = Int.MAX_VALUE)
        assertEquals(500, res.getOrThrow())
        assertEquals(500, repo.observeAlbumCount(srv, null).first())
    }

    @Test
    fun `local library observeAlbumCount reports Room count directly without remote_keys and skips network`() = runTest {
        val db = FakeAmPlayerDatabase()
        db.albums.upsertAlbums(makeAlbums(localSrv, 0, 42).map { it.toEntityForTest() })
        val api = RecordingSubsonicApiClient()
        val repo = createRepo(db, api)

        assertEquals(42, repo.observeAlbumCount(localSrv, musicFolderId = "ignored").first())
        assertEquals(42, repo.refreshAllAlbums(localSrv, maxAlbums = Int.MAX_VALUE).getOrThrow())
        assertEquals(0, repo.refreshAllSongs(localSrv, maxSongs = Int.MAX_VALUE).getOrThrow())
        assertTrue(api.albumList2BgOffsets.isEmpty())
        assertTrue(api.search3BgOffsets.isEmpty())
    }

    @Test
    fun `routine Other Cache clear does not abort sync while rebuildServerCatalogIndex and clearServerData halt sync and wipe cursors`() = runTest {
        val db = FakeAmPlayerDatabase()
        val otherCache = FakeOtherCacheRepository()
        lateinit var repo: OfflineFirstLibraryRepository
        val api = RecordingSubsonicApiClient(
            onAlbumList2Bg = { _, _, _, offset, _ ->
                when (offset) {
                    0 -> {
                        // Routine "Clear Other Cache" bumps clearGeneration mid-sync: catalog sync MUST continue!
                        otherCache.bumpGeneration()
                        makeAlbums(srv, 0, 500)
                    }
                    500 -> {
                        // Explicit rebuildServerCatalogIndex bumps catalog generation: sync MUST halt cleanly!
                        repo.rebuildServerCatalogIndex(srv)
                        makeAlbums(srv, 500, 500)
                    }
                    else -> makeAlbums(srv, offset, 500)
                }
            },
        )
        repo = createRepo(db, api, otherCache)

        repo.refreshAllAlbums(serverId = srv, maxAlbums = Int.MAX_VALUE)
        // Page 0 survived Other Cache clear and committed; page 1 saw rebuildServerCatalogIndex and halted immediately.
        assertEquals(listOf(0, 500), api.albumList2BgOffsets)
        assertTrue(db.ledgerDeletes.contains("remoteKeys:${srv.value}"))
        assertTrue(db.ledgerDeletes.contains("unprotectedSongs:${srv.value}"))
        assertTrue(db.ledgerDeletes.contains("unprotectedAlbums:${srv.value}"))
        assertTrue(db.ledgerDeletes.contains("unprotectedArtists:${srv.value}"))

        // clearServerData wipes both full-sync cursors cleanly
        db.remoteKeys.upsert(
            RemoteKeyEntity(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "", 500, 1L, true),
        )
        repo.clearServerData(srv)
        assertNull(db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_ALBUMS", ""))
        assertNull(db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", ""))
        assertEquals(0, db.albums.countByServer(srv.value))
    }

    @Test
    fun `refreshAlbumDetail normalizes blank or mismatched song albumId and album id, and isAlbumDetailFresh rejects 0-song remote albums`() = runTest {
        val db = FakeAmPlayerDatabase()
        val otherCache = FakeOtherCacheRepository(alwaysFresh = true)
        val requestedAlbumId = "al-requested"
        val api = RecordingSubsonicApiClient(
            onGetAlbum = { serverId, _ ->
                AlbumWithSongs(
                    album = Album(
                        id = " al-alias ", // alias/whitespace mismatch from server
                        serverId = serverId,
                        title = "Normalized Album",
                        displayArtist = "Artist",
                        songCount = 0, // server omitted songCount
                    ),
                    songs = persistentListOf(
                        Song(
                            id = "s-null-album",
                            serverId = serverId,
                            title = "Track 1",
                            displayArtist = "Artist",
                            albumId = null, // missing albumId
                            albumTitle = null,
                        ),
                        Song(
                            id = "s-wrong-album",
                            serverId = serverId,
                            title = "Track 2",
                            displayArtist = "Artist",
                            albumId = "different-id", // mismatched alias albumId
                            albumTitle = "Normalized Album",
                        ),
                    ),
                )
            },
        )
        val repo = createRepo(db, api, otherCache)

        // Before songs exist in Room, isAlbumDetailFresh MUST return false even when ledger says fresh!
        assertFalse(repo.isAlbumDetailFresh(srv, requestedAlbumId))

        // refreshAlbumDetail must NOT crash on mismatched album.id and must normalize all songs to requestedAlbumId.
        val refreshed = repo.refreshAlbumDetail(srv, requestedAlbumId).getOrThrow()
        assertEquals(requestedAlbumId, refreshed.album.id)
        assertEquals(2, refreshed.album.songCount)
        assertEquals(listOf(requestedAlbumId, requestedAlbumId), refreshed.songs.map { it.albumId })
        assertEquals(listOf("Normalized Album", "Normalized Album"), refreshed.songs.map { it.albumTitle })

        // Room songs are now queryable by requestedAlbumId, so isAlbumDetailFresh becomes true!
        assertEquals(2, db.songs.getSongsByAlbum(srv.value, requestedAlbumId).size)
        assertTrue(repo.isAlbumDetailFresh(srv, requestedAlbumId))
    }

    @Test
    fun `refreshAllSongs and refreshAllAlbums stop cleanly when server ignores or wraps offset`() = runTest {
        val db = FakeAmPlayerDatabase()
        val repeatedSongs = makeSongs(srv, 0, 500)
        val repeatedAlbums = makeAlbums(srv, 0, 500)
        val api = RecordingSubsonicApiClient(
            // Server ignores offset and always returns the exact same 500 items!
            onSearch3Bg = { _, _, _, _, _, _, _ -> SearchResults(songs = repeatedSongs) },
            onAlbumList2Bg = { _, _, _, _, _ -> repeatedAlbums },
        )
        val repo = createRepo(db, api)

        val songResult = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertTrue(songResult.isSuccess)
        assertEquals(500, songResult.getOrThrow())
        // Must detect repeated page on offset=500 and stop immediately instead of looping infinitely!
        assertEquals(listOf(0, 500), api.search3BgOffsets)
        assertEquals(true, db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "")?.endOfPaginationReached)

        val albumResult = repo.refreshAllAlbums(serverId = srv, maxAlbums = Int.MAX_VALUE)
        assertTrue(albumResult.isSuccess)
        assertEquals(500, albumResult.getOrThrow())
        assertEquals(listOf(0, 500), api.albumList2BgOffsets)
        assertEquals(true, db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_ALBUMS", "")?.endOfPaginationReached)
        assertEquals(500, repo.observeAlbumCount(srv, null).first())
    }

    @Test
    fun `refreshAlbumDetail preserves cached tracks on transiently empty response when songCount is positive`() = runTest {
        val db = FakeAmPlayerDatabase()
        val albumId = "alb-transient-empty"
        db.songs.upsertSongs(
            listOf(
                SongEntity(
                    serverId = srv.value,
                    id = "cached-track-1",
                    title = "Cached Track",
                    albumId = albumId,
                    displayArtist = "Artist",
                ),
            ),
        )
        val deletedByIds = mutableListOf<List<String>>()
        val api = RecordingSubsonicApiClient(
            onGetAlbum = { _, id ->
                AlbumWithSongs(
                    album = Album(
                        id = id,
                        serverId = srv,
                        title = "Transient Empty",
                        displayArtist = "Artist",
                        songCount = 10,
                    ),
                    songs = persistentListOf(),
                )
            },
        )
        val repo = createRepo(db, api)

        repo.refreshAlbumDetail(srv, albumId).getOrThrow()
        assertTrue(
            "Transiently empty remote response with songCount>0 must not prune cached songs",
            db.ledgerDeletes.none { it.startsWith("unprotectedSongsByIds:") },
        )
        assertEquals(0, deletedByIds.size)
    }

    @Test
    fun `refreshAllSongs marks getRandomSongs fallback done and retries HTTP 429 retryAfterMs`() = runTest {
        val db = FakeAmPlayerDatabase()
        var attempts = 0
        val api = RecordingSubsonicApiClient(
            onSearch3Bg = { _, _, _, _, _, offset, _ ->
                attempts++
                if (attempts == 1) {
                    throw com.amplayer.navidrome.core.subsonic.SubsonicApiException(
                        code = 0,
                        message = "Too Many Requests",
                        httpStatusCode = 429,
                        retryAfterMs = 500L,
                    )
                }
                if (offset == 0) SearchResults() else SearchResults()
            },
            onRandomSongs = { serverId, _, _ -> makeSongs(serverId, 0, 12) },
        )
        val repo = createRepo(db, api)

        val first = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertTrue(first.isSuccess)
        assertEquals(12, first.getOrThrow())
        assertEquals(2, attempts) // 1st hit 429, 2nd retried and returned empty -> getRandomSongs fallback
        assertEquals(1, api.randomSongsCalls)
        assertEquals(true, db.remoteKeys.getKey(srv.value, "FULL_LIBRARY_SEARCH3_SONGS", "")?.endOfPaginationReached)

        // Second call must short-circuit cleanly instead of repeating getRandomSongs on every launch.
        val second = repo.refreshAllSongs(serverId = srv, maxSongs = Int.MAX_VALUE)
        assertTrue(second.isSuccess)
        assertEquals(1, api.randomSongsCalls)
    }

    @Test
    fun `upsertAlbumsWithRefs preserves richer detail metadata and starred state when summary DTO omits them`() = runTest {
        val dao = ReactiveInMemoryAlbumDao()
        dao.upsertAlbum(
            AlbumEntity(
                serverId = srv.value,
                id = "alb-rich",
                title = "Rich Album",
                displayArtist = "Artist",
                copyright = "(P) 2026 Label",
                discTitles = mapOf(1 to "Side A"),
                recordLabel = "Blue Note",
                catalogNumber = "BN-001",
                releaseVersion = "Deluxe",
                originalReleaseDate = "1964-01-01",
                musicBrainzId = "mbid-123",
                musicFolderId = "folder-jazz",
                isStarred = true,
                starredAtEpochMs = 123456L,
            ),
        )

        // Summary DTO from getAlbumList2/search3 omits detail fields and starred flag.
        dao.upsertAlbumsWithRefs(
            serverId = srv.value,
            albums = listOf(
                AlbumEntity(
                    serverId = srv.value,
                    id = "alb-rich",
                    title = "Rich Album",
                    displayArtist = "Artist",
                    isStarred = false,
                ),
            ),
            artistRefs = emptyList(),
            preserveMissingCopyright = true,
        )

        val stored = dao.getAllByServer(srv.value).single()
        assertEquals("(P) 2026 Label", stored.copyright)
        assertEquals(mapOf(1 to "Side A"), stored.discTitles)
        assertEquals("Blue Note", stored.recordLabel)
        assertEquals("BN-001", stored.catalogNumber)
        assertEquals("Deluxe", stored.releaseVersion)
        assertEquals("1964-01-01", stored.originalReleaseDate)
        assertEquals("mbid-123", stored.musicBrainzId)
        assertEquals("folder-jazz", stored.musicFolderId)
        assertTrue(stored.isStarred)
        assertEquals(123456L, stored.starredAtEpochMs)
    }

    @Test
    fun `refreshRecommendationServerSignals deduplicates RECENT and FREQUENT capped at 16, overwrites server values, and enforces 6h cooldown`() = runTest {
        val db = FakeAmPlayerDatabase()
        // Pre-seed song-0 with a HIGHER local optimistic playCount/playedAtEpochMs to confirm server overwrite (no max).
        db.songs.upsertSongs(
            listOf(
                SongEntity(
                    serverId = srv.value,
                    id = "song-0",
                    title = "Song 0",
                    displayArtist = "Artist",
                    playCount = 99L,
                    playedAtEpochMs = 9_999_999L,
                    userRating = 5,
                    bpm = 128,
                ),
            ),
        )
        var nowMs = 1_000_000_000L
        val recentAlbums = makeAlbums(srv, 0, 12) // alb-0..alb-11
        val frequentAlbums = makeAlbums(srv, 6, 15) // alb-6..alb-20 (6 overlap, 21 unique -> capped at 16: alb-0..alb-15)
        val api = RecordingSubsonicApiClient(
            onAlbumList2 = { _, type, size, _, _ ->
                assertEquals(20, size)
                when (type) {
                    AlbumListType.RECENT -> recentAlbums
                    AlbumListType.FREQUENT -> frequentAlbums
                    else -> persistentListOf()
                }
            },
            onGetAlbum = { serverId, albumId ->
                val idx = albumId.removePrefix("alb-").toInt()
                AlbumWithSongs(
                    album = Album(id = albumId, serverId = serverId, title = "Album $idx", displayArtist = "Artist"),
                    songs = persistentListOf(
                        Song(
                            id = "song-$idx",
                            serverId = serverId,
                            title = "Song $idx",
                            albumId = albumId,
                            displayArtist = "Artist",
                            playCount = (idx + 1).toLong(),
                            playedAtEpochMs = 500_000L + idx,
                            userRating = 4,
                        ),
                    ),
                )
            },
        )
        val repo = createRepo(db, api, nowMsProvider = { nowMs })

        // Local server is always a no-op
        assertEquals(0, repo.refreshRecommendationServerSignals(localSrv, force = true))

        val updated = repo.refreshRecommendationServerSignals(srv)
        assertEquals(16, updated)
        assertEquals(listOf(AlbumListType.RECENT, AlbumListType.FREQUENT), api.albumList2Types)
        assertEquals((0..15).map { "alb-$it" }, api.getAlbumIds)

        // Verify song-0 was overwritten by server values (no max) while preserving bpm metadata.
        val song0 = db.songs.getSongEntitiesByIds(srv.value, listOf("song-0")).single()
        assertEquals(1L, song0.playCount)
        assertEquals(500_000L, song0.playedAtEpochMs)
        assertEquals(4, song0.userRating)
        assertEquals(128, song0.bpm)

        // Within 6h cooldown without force -> 0 network calls.
        nowMs += 5L * 60L * 60L * 1_000L
        assertEquals(0, repo.refreshRecommendationServerSignals(srv, force = false))
        assertEquals(16, api.getAlbumIds.size)

        // With force = true -> bypasses cooldown.
        assertEquals(16, repo.refreshRecommendationServerSignals(srv, force = true))
        assertEquals(32, api.getAlbumIds.size)

        // After 6h elapsed -> runs again without force.
        nowMs += 6L * 60L * 60L * 1_000L + 1L
        assertEquals(16, repo.refreshRecommendationServerSignals(srv, force = false))
        assertEquals(48, api.getAlbumIds.size)
    }

    private fun createRepo(
        db: FakeAmPlayerDatabase,
        api: SubsonicApiClient,
        otherCache: OtherCacheRepository = FakeOtherCacheRepository(),
        nowMsProvider: () -> Long = System::currentTimeMillis,
    ): OfflineFirstLibraryRepository = OfflineFirstLibraryRepository(
        database = db,
        apiClient = api,
        servers = flowOf(persistentListOf()),
        otherCacheRepository = otherCache,
        runInTransaction = { block -> block() },
        nowMsProvider = nowMsProvider,
    )

    private fun makeSongs(serverId: ServerId, start: Int, count: Int, musicFolderId: String? = null): ImmutableList<Song> =
        (start until start + count).map { i ->
            Song(
                id = "song-$i",
                serverId = serverId,
                title = "Song $i",
                displayArtist = "Artist",
                musicFolderId = musicFolderId,
            )
        }.toImmutableList()

    private fun makeAlbums(serverId: ServerId, start: Int, count: Int, musicFolderId: String? = null): ImmutableList<Album> =
        (start until start + count).map { i ->
            Album(
                id = "alb-$i",
                serverId = serverId,
                title = "Album $i",
                displayArtist = "Artist",
                musicFolderId = musicFolderId,
            )
        }.toImmutableList()

    private fun Album.toEntityForTest() = AlbumEntity(
        serverId = serverId.value,
        id = id,
        title = title,
        displayArtist = displayArtist,
        musicFolderId = musicFolderId,
    )

    private class FakeOtherCacheRepository(
        private val alwaysFresh: Boolean = false,
    ) : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        override fun currentGeneration(): Long = _clearGeneration.value
        fun bumpGeneration() { _clearGeneration.value += 1L }
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = alwaysFresh
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?) = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation) = 0L
    }

    private class RecordingSubsonicApiClient(
        private val onSearch3Bg: (suspend (ServerId, String, Int, Int, Int, Int, String?) -> SearchResults)? = null,
        private val onAlbumList2Bg: (suspend (ServerId, AlbumListType, Int, Int, String?) -> ImmutableList<Album>)? = null,
        private val onAlbumList2: (suspend (ServerId, AlbumListType, Int, Int, String?) -> ImmutableList<Album>)? = null,
        private val onRandomSongs: (suspend (ServerId, Int, String?) -> ImmutableList<Song>)? = null,
        private val onGetAlbum: (suspend (ServerId, String) -> AlbumWithSongs)? = null,
    ) : SubsonicApiClient {
        val search3BgOffsets = mutableListOf<Int>()
        val albumList2BgOffsets = mutableListOf<Int>()
        val albumList2Types = mutableListOf<AlbumListType>()
        val getAlbumIds = mutableListOf<String>()
        var randomSongsCalls = 0

        override suspend fun search3Background(
            serverId: ServerId,
            query: String,
            artistCount: Int,
            artistOffset: Int,
            albumCount: Int,
            albumOffset: Int,
            songCount: Int,
            songOffset: Int,
            musicFolderId: String?,
        ): SearchResults {
            search3BgOffsets += songOffset
            return onSearch3Bg?.invoke(serverId, query, artistCount, albumCount, songCount, songOffset, musicFolderId)
                ?: SearchResults()
        }

        override suspend fun getAlbumList2Background(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> {
            albumList2BgOffsets += offset
            return onAlbumList2Bg?.invoke(serverId, type, size, offset, musicFolderId) ?: persistentListOf()
        }

        override suspend fun getRandomSongs(
            serverId: ServerId,
            size: Int,
            genre: String?,
            musicFolderId: String?,
        ): ImmutableList<Song> {
            randomSongsCalls++
            return onRandomSongs?.invoke(serverId, size, musicFolderId) ?: persistentListOf()
        }

        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult()
        override suspend fun ping(serverId: ServerId) = PingResult()
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> {
            albumList2Types += type
            return onAlbumList2?.invoke(serverId, type, size, offset, musicFolderId) ?: persistentListOf()
        }
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs {
            getAlbumIds += albumId
            return onGetAlbum?.invoke(serverId, albumId) ?: error("unused")
        }
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?) = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class FakeAmPlayerDatabase : AmPlayerDatabase() {
        val albums = ReactiveInMemoryAlbumDao()
        val songs = ReactiveInMemorySongDao()
        val remoteKeys = ReactiveInMemoryRemoteKeyDao()
        val ledgerDeletes = mutableListOf<String>()

        private val trackingLedgerDao: CacheFreshnessLedgerDao = Proxy.newProxyInstance(
            CacheFreshnessLedgerDao::class.java.classLoader,
            arrayOf(CacheFreshnessLedgerDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "deleteRemoteKeys" -> {
                    val srv = args?.getOrNull(0) as? String
                    ledgerDeletes += "remoteKeys:$srv"
                    Unit
                }
                "deleteUnprotectedSongsByIds" -> {
                    val srv = args?.getOrNull(0) as? String
                    ledgerDeletes += "unprotectedSongsByIds:$srv"
                    Unit
                }
                "deleteUnprotectedRemoteSongs" -> {
                    val srv = args?.getOrNull(0) as? String
                    ledgerDeletes += "unprotectedSongs:$srv"
                    Unit
                }
                "deleteUnprotectedRemoteAlbums" -> {
                    val srv = args?.getOrNull(0) as? String
                    ledgerDeletes += "unprotectedAlbums:$srv"
                    Unit
                }
                "deleteUnprotectedRemoteArtists" -> {
                    val srv = args?.getOrNull(0) as? String
                    ledgerDeletes += "unprotectedArtists:$srv"
                    Unit
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    List::class.java -> emptyList<Any>()
                    else -> Unit
                }
            }
        } as CacheFreshnessLedgerDao

        private inline fun <reified T : Any> noOpDao(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    List::class.java -> emptyList<Any>()
                    else -> Unit
                }
            } as T

        override fun albumDao(): AlbumDao = albums
        override fun songDao(): SongDao = songs
        override fun remoteKeyDao(): RemoteKeyDao = remoteKeys
        override fun artistDao(): ArtistDao = noOpDao()
        override fun playlistDao(): PlaylistDao = noOpDao()
        override fun genreDao(): GenreDao = noOpDao()
        override fun musicFolderDao(): MusicFolderDao = noOpDao()
        override fun lyricsCacheDao(): LyricsCacheDao = noOpDao()
        override fun searchDao(): SearchDao = noOpDao()
        override fun playbackPersistenceDao(): PlaybackPersistenceDao = noOpDao()
        override fun offlineDownloadDao(): OfflineDownloadDao = noOpDao()
        override fun syncMutationDao(): SyncMutationDao = noOpDao()
        override fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao = trackingLedgerDao
        override fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao = noOpDao()
        override fun remoteTrackProbeDao(): RemoteTrackProbeDao = noOpDao()
        override fun localRootDao(): LocalRootDao = noOpDao()
        override fun localFolderBrowseDao(): LocalFolderBrowseDao = noOpDao()
        val trustedFolders = mutableListOf<DailyRecommendationFolderMembershipEntity>()
        private val dailyDao = Proxy.newProxyInstance(
            DailyRecommendationDao::class.java.classLoader,
            arrayOf(DailyRecommendationDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertFolderMembership" -> {
                    trustedFolders += (args[0] as List<*>).filterIsInstance<DailyRecommendationFolderMembershipEntity>()
                    Unit
                }
                "invalidateCatalog", "revokeSource" -> 0
                else -> Unit
            }
        } as DailyRecommendationDao

        override fun dailyRecommendationDao(): DailyRecommendationDao = dailyDao

        override fun clearAllTables() = Unit
        override fun createInvalidationTracker(): InvalidationTracker = error("unused")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun createOpenHelper(config: androidx.room.DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")
    }

    private class ReactiveInMemoryRemoteKeyDao : RemoteKeyDao {
        private data class Key(val serverId: String, val listType: String, val filterKey: String)
        private val state = MutableStateFlow<Map<Key, RemoteKeyEntity>>(emptyMap())

        override suspend fun upsert(key: RemoteKeyEntity) {
            state.value = state.value + (Key(key.serverId, key.listType, key.filterKey) to key)
        }

        override suspend fun getKey(serverId: String, listType: String, filterKey: String): RemoteKeyEntity? =
            state.value[Key(serverId, listType, filterKey)]

        override fun observeKey(serverId: String, listType: String, filterKey: String): Flow<RemoteKeyEntity?> =
            state.map { it[Key(serverId, listType, filterKey)] }

        override suspend fun deleteKey(serverId: String, listType: String, filterKey: String) {
            state.value = state.value - Key(serverId, listType, filterKey)
        }

        override suspend fun deleteByServer(serverId: String) {
            state.value = state.value.filterKeys { it.serverId != serverId }
        }
    }

    private class ReactiveInMemoryAlbumDao : AlbumDao {
        private val state = MutableStateFlow<Map<Pair<String, String>, AlbumEntity>>(emptyMap())

        override suspend fun upsertAlbums(albums: List<AlbumEntity>) {
            val next = state.value.toMutableMap()
            albums.forEach { next[it.serverId to it.id] = it }
            state.value = next
        }

        override suspend fun upsertAlbum(album: AlbumEntity) {
            state.value = state.value + ((album.serverId to album.id) to album)
        }

        override suspend fun getCopyrightByIds(serverId: String, albumIds: List<String>): List<AlbumCopyrightRow> = emptyList()
        override suspend fun getAlbumEntitiesByIds(serverId: String, albumIds: List<String>): List<AlbumEntity> {
            val idSet = albumIds.toSet()
            return state.value.values.filter { it.serverId == serverId && it.id in idSet }
        }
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
        override fun pagingSourceForList(serverId: String, listType: String, filterKey: String) = error("unused")
        override fun pagingSourceByReleaseYearDesc(serverId: String, musicFolderId: String?) = error("unused")
        override fun pagingSourceByReleaseYearAsc(serverId: String, musicFolderId: String?) = error("unused")
        override suspend fun getAlbumsForList(serverId: String, listType: String, filterKey: String, limit: Int) = emptyList<AlbumWithRelations>()
        override fun observeAlbum(serverId: String, albumId: String) = flowOf<AlbumWithRelations?>(null)
        override suspend fun getAlbum(serverId: String, albumId: String): AlbumWithRelations? = null
        override fun observeAlbumsByArtist(serverId: String, artistId: String) = flowOf(emptyList<AlbumWithRelations>())
        override suspend fun getAlbumsByArtist(serverId: String, artistId: String) = emptyList<AlbumWithRelations>()
        override fun observeAppearsOnAlbumsByArtist(serverId: String, artistId: String) = flowOf(emptyList<AlbumWithRelations>())
        override suspend fun getAllByServer(serverId: String) = state.value.values.filter { it.serverId == serverId }
        override fun observeStarredAlbums(serverId: String) = flowOf(emptyList<AlbumWithRelations>())
        override suspend fun setAlbumStarred(serverId: String, albumId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = Unit
        override fun observeStarredCountByServer(serverId: String): Flow<Int> =
            state.map { map -> map.values.count { it.serverId == serverId && it.isStarred } }

        override fun observeCountByServer(serverId: String, musicFolderId: String?): Flow<Int> =
            state.map { map ->
                map.values.count {
                    it.serverId == serverId && (musicFolderId == null || it.musicFolderId == musicFolderId)
                }
            }

        override suspend fun countByServer(serverId: String): Int =
            state.value.values.count { it.serverId == serverId }

        override suspend fun getAlbumGenreCoverSamples(
            serverId: String,
            musicFolderId: String?,
            limit: Int,
        ): List<com.amplayer.navidrome.core.database.dao.AlbumGenreCoverRow> = emptyList()

        override suspend fun getByGenreListCoverSamples(
            serverId: String,
            listType: String,
        ): List<com.amplayer.navidrome.core.database.dao.ByGenreListCoverRow> = emptyList()

        override suspend fun deleteByServer(serverId: String) {
            state.value = state.value.filterKeys { it.first != serverId }
        }
    }

    private class ReactiveInMemorySongDao : SongDao by noOpSongDao() {
        private val state = MutableStateFlow<Map<Pair<String, String>, SongEntity>>(emptyMap())

        fun allFor(serverId: String): List<SongEntity> = state.value.values.filter { it.serverId == serverId }

        override suspend fun upsertSongsWithRefs(
            serverId: String,
            songs: List<SongEntity>,
            artistRefs: List<SongArtistCrossRef>,
            genreRefs: List<SongGenreCrossRef>,
            preserveExistingMetadata: Boolean,
        ) {
            super.upsertSongsWithRefs(serverId, songs, artistRefs, genreRefs, preserveExistingMetadata)
        }

        override suspend fun getSongEntitiesByIds(serverId: String, songIds: List<String>): List<SongEntity> {
            val idSet = songIds.toSet()
            return state.value.values.filter { it.serverId == serverId && it.id in idSet }
        }

        override suspend fun upsertSongs(songs: List<SongEntity>) {
            val next = state.value.toMutableMap()
            songs.forEach { next[it.serverId to it.id] = it }
            state.value = next
        }

        override suspend fun deleteArtistCrossRefsForSongs(serverId: String, songIds: List<String>) = Unit
        override suspend fun upsertArtistCrossRefs(refs: List<SongArtistCrossRef>) = Unit
        override suspend fun deleteGenreCrossRefsForSongs(serverId: String, songIds: List<String>) = Unit
        override suspend fun upsertGenreCrossRefs(refs: List<SongGenreCrossRef>) = Unit

        override suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations> =
            state.value.values
                .filter { it.serverId == serverId && it.albumId == albumId }
                .map { SongWithRelations(song = it, artistRefs = emptyList(), genreRefs = emptyList()) }

        override suspend fun countByServer(serverId: String): Int =
            state.value.values.count { it.serverId == serverId }

        override suspend fun deleteByServer(serverId: String) {
            state.value = state.value.filterKeys { it.first != serverId }
        }
    }

    private companion object {
        fun noOpSongDao(): SongDao = Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                List::class.java -> emptyList<Any>()
                else -> Unit
            }
        } as SongDao
    }
}
