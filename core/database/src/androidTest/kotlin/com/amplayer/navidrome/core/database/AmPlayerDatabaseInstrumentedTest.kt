package com.amplayer.navidrome.core.database

import android.content.Context
import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingConfig
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.paging.testing.asSnapshot
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.core.database.di.DatabaseModule
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.database.migration.DatabaseMigrations
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.database.repository.OfflineFirstLibraryRepository
import com.amplayer.navidrome.core.database.repository.RoomLyricsCacheRepository
import com.amplayer.navidrome.core.database.repository.RoomOfflineDownloadStore
import com.amplayer.navidrome.core.database.repository.RoomPlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.repository.RoomSyncMutationRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.system.measureTimeMillis

@RunWith(AndroidJUnit4::class)
class AmPlayerDatabaseInstrumentedTest {

    @get:Rule
    val migrationHelper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AmPlayerDatabase::class.java,
    )

    private lateinit var database: AmPlayerDatabase
    private lateinit var fakeApi: FakeSubsonicApiClient
    private lateinit var repository: OfflineFirstLibraryRepository
    private lateinit var playbackPersistence: RoomPlaybackPersistenceRepository
    private lateinit var lyricsCacheRepository: RoomLyricsCacheRepository
    private lateinit var offlineDownloadStore: RoomOfflineDownloadStore
    private lateinit var syncMutationRepository: RoomSyncMutationRepository

    private val serverA = ServerId("server-a")
    private val serverB = ServerId("server-b")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AmPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fakeApi = FakeSubsonicApiClient()
        repository = OfflineFirstLibraryRepository(database = database, sourceRegistry = fakeApi, servers = flowOf(persistentListOf()))
        playbackPersistence = RoomPlaybackPersistenceRepository(database = database)
        lyricsCacheRepository = RoomLyricsCacheRepository(
            lyricsCacheDao = database.lyricsCacheDao(),
            userOffsetDao = database.songLyricsUserOffsetDao(),
        )
        offlineDownloadStore = RoomOfflineDownloadStore(offlineDownloadDao = database.offlineDownloadDao())
        syncMutationRepository = RoomSyncMutationRepository(
            syncMutationDao = database.syncMutationDao(),
            albumDao = database.albumDao(),
            artistDao = database.artistDao(),
            userOffsetDao = database.songLyricsUserOffsetDao(),
            songDao = database.songDao(),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun migration1To2PreservesV1DataAndValidatesV2Schema() {
        val testDbName = "migration-1-to-2-test.db"

        migrationHelper.createDatabase(testDbName, 1).apply {
            execSQL(
                """
                INSERT INTO songs (
                    serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, isExplicit
                ) VALUES (
                    'server-a', 'v1-song-1', 'Preserved Track', 'Pink Floyd', 1, 240000, 1024,
                    5, 1, 0
                )
                """.trimIndent(),
            )
            close()
        }

        val migratedDb = migrationHelper.runMigrationsAndValidate(
            testDbName,
            2,
            true,
            DatabaseMigrations.MIGRATION_1_2,
        )

        migratedDb.query("SELECT title, isStarred FROM songs WHERE serverId = 'server-a' AND id = 'v1-song-1'")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Preserved Track", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
            }

        migratedDb.execSQL(
            """
            INSERT INTO playback_queue_state (
                serverId, currentIndex, positionMs, repeatMode, isShuffleEnabled,
                isAutoplayEnabled, sourceTitle, sourceType, sourceId, updatedAtEpochMs
            ) VALUES (
                'server-a', 0, 12345, 'ALL', 0, 1, 'DSOTM', 'ALBUM', 'alb-1', 1700000000000
            )
            """.trimIndent(),
        )
        migratedDb.execSQL(
            """
            INSERT INTO playback_queue_items (
                serverId, orderIndex, queueItemId, originalIndex, section, songId, addedAtEpochMs
            ) VALUES (
                'server-a', 0, 'q-0', 0, 'CURRENT', 'v1-song-1', 1700000000000
            )
            """.trimIndent(),
        )
        migratedDb.execSQL(
            """
            INSERT INTO listening_history (
                serverId, songId, playedAtEpochMs, durationPlayedMs
            ) VALUES (
                'server-a', 'v1-song-1', 1700000000000, 120000
            )
            """.trimIndent(),
        )
        migratedDb.close()
    }

    @Test
    fun migration2To3PreservesV2LyricsCacheAndValidatesV3Schema() {
        val testDbName = "migration-2-to-3-test.db"

        migrationHelper.createDatabase(testDbName, 2).apply {
            execSQL(
                """
                INSERT INTO song_lyrics_cache (
                    serverId, songId, source, language, displayTitle, displayArtist,
                    offsetMs, isSynced, rawPayload, cachedAtEpochMs
                ) VALUES (
                    'server-a', 'v2-song-1', 'OPEN_SUBSONIC_STRUCTURED', 'en', 'Time', 'Pink Floyd',
                    -120, 1, '{"lines":[{"startTimeMs":1000,"text":"Ticking away"}]}', 1700000000000
                )
                """.trimIndent(),
            )
            close()
        }

        val migratedDb = migrationHelper.runMigrationsAndValidate(
            testDbName,
            3,
            true,
            DatabaseMigrations.MIGRATION_2_3,
        )

        migratedDb.query(
            """
            SELECT source, language, offsetMs, userOffsetMs, formatVersion, rawPayload
            FROM song_lyrics_cache
            WHERE serverId = 'server-a' AND songId = 'v2-song-1'
            """.trimIndent(),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("OPEN_SUBSONIC_STRUCTURED", cursor.getString(0))
            assertEquals("en", cursor.getString(1))
            assertEquals(-120L, cursor.getLong(2))
            assertEquals(0L, cursor.getLong(3))
            assertEquals(1, cursor.getInt(4))
            assertEquals("""{"lines":[{"startTimeMs":1000,"text":"Ticking away"}]}""", cursor.getString(5))
        }

        migratedDb.execSQL(
            """
            UPDATE song_lyrics_cache
            SET userOffsetMs = 300
            WHERE serverId = 'server-a' AND songId = 'v2-song-1'
            """.trimIndent(),
        )
        migratedDb.query(
            "SELECT userOffsetMs FROM song_lyrics_cache WHERE serverId = 'server-a' AND songId = 'v2-song-1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(300L, cursor.getLong(0))
        }
        migratedDb.close()
    }

    @Test
    fun migration3To4PreservesV3DataAndValidatesV4Schema() {
        val testDbName = "migration-3-to-4-test.db"

        migrationHelper.createDatabase(testDbName, 3).apply {
            execSQL(
                """
                INSERT INTO song_lyrics_cache (
                    serverId, songId, source, language, displayTitle, displayArtist,
                    offsetMs, isSynced, rawPayload, cachedAtEpochMs, userOffsetMs, formatVersion
                ) VALUES (
                    'server-a', 'v3-song-1', 'OPEN_SUBSONIC_STRUCTURED', 'en', 'Money', 'Pink Floyd',
                    0, 1, '{"lines":[]}', 1700000000000, -250, 1
                )
                """.trimIndent(),
            )
            close()
        }

        val migratedDb = migrationHelper.runMigrationsAndValidate(
            testDbName,
            4,
            true,
            DatabaseMigrations.MIGRATION_3_4,
        )

        migratedDb.query(
            "SELECT userOffsetMs, formatVersion FROM song_lyrics_cache WHERE serverId = 'server-a' AND songId = 'v3-song-1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(-250L, cursor.getLong(0))
            assertEquals(1, cursor.getInt(1))
        }

        migratedDb.execSQL(
            """
            INSERT INTO offline_downloads (
                serverId, songId, localFilePath, format, maxBitRateKbps, status,
                bytesDownloaded, totalBytes, albumId, playlistId,
                createdAtEpochMs, completedAtEpochMs, errorMessage
            ) VALUES (
                'server-a', 'v3-song-1', '/files/offline_downloads/server-a/v3-song-1.flac',
                'raw', 0, 'COMPLETED', 1024000, 1024000, 'alb-1', NULL,
                1700000001000, 1700000002000, NULL
            )
            """.trimIndent(),
        )
        migratedDb.execSQL(
            """
            INSERT INTO pending_scrobbles (
                serverId, songId, playedAtEpochMs, retryCount
            ) VALUES (
                'server-a', 'v3-song-1', 1700000003000, 0
            )
            """.trimIndent(),
        )
        migratedDb.execSQL(
            """
            INSERT INTO pending_star_mutations (
                serverId, targetType, targetId, isStarred, createdAtEpochMs
            ) VALUES (
                'server-a', 'ALBUM', 'alb-1', 1, 1700000004000
            )
            """.trimIndent(),
        )

        migratedDb.query(
            "SELECT status, bytesDownloaded FROM offline_downloads WHERE serverId = 'server-a' AND songId = 'v3-song-1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("COMPLETED", cursor.getString(0))
            assertEquals(1_024_000L, cursor.getLong(1))
        }
        migratedDb.close()
    }

    @Test
    fun offlineDownloadStoreRoundTripAndServerIsolation() = runBlocking {
        val downloadA = OfflineDownloadRecord(
            serverId = serverA,
            songId = "dl-1",
            localFilePath = "/files/offline_downloads/server-a/dl-1.flac",
            format = "raw",
            maxBitRateKbps = 0,
            status = DownloadStatus.QUEUED,
            bytesDownloaded = 0L,
            totalBytes = 10_000L,
            albumId = "alb-1",
            createdAtEpochMs = 1_000L,
        )
        val downloadB = downloadA.copy(
            serverId = serverB,
            localFilePath = "/files/offline_downloads/server-b/dl-1.flac",
            status = DownloadStatus.COMPLETED,
            bytesDownloaded = 10_000L,
            completedAtEpochMs = 1_500L,
        )

        offlineDownloadStore.upsert(downloadA)
        offlineDownloadStore.upsert(downloadB)

        offlineDownloadStore.updateProgress(serverA, "dl-1", bytesDownloaded = 4_000L, totalBytes = 10_000L)
        assertEquals(DownloadStatus.DOWNLOADING, offlineDownloadStore.getDownload(serverA, "dl-1")?.status)
        assertTrue(offlineDownloadStore.observeCompletedSongIds(serverA).first().isEmpty())
        assertEquals(setOf("dl-1"), offlineDownloadStore.observeCompletedSongIds(serverB).first())

        offlineDownloadStore.markCompleted(
            serverId = serverA,
            songId = "dl-1",
            localFilePath = "/files/offline_downloads/server-a/dl-1.flac",
            totalBytes = 10_240L,
            completedAtEpochMs = 2_000L,
        )
        assertEquals(setOf("dl-1"), offlineDownloadStore.observeCompletedSongIds(serverA).first())
        assertEquals(10_240L, offlineDownloadStore.getDownload(serverA, "dl-1")?.totalBytes)

        // Transitional PUBLISHING / DELETING statuses round-trip cleanly and stay excluded from completed IDs.
        offlineDownloadStore.upsert(
            downloadA.copy(
                songId = "dl-pub",
                localFilePath = "/files/offline_downloads/server-a/dl-pub.flac",
                status = DownloadStatus.PUBLISHING,
                bytesDownloaded = 10_000L,
            ),
        )
        assertEquals(DownloadStatus.PUBLISHING, offlineDownloadStore.getDownload(serverA, "dl-pub")?.status)
        assertEquals(setOf("dl-1"), offlineDownloadStore.observeCompletedSongIds(serverA).first())

        offlineDownloadStore.markStatus(serverA, "dl-1", DownloadStatus.DELETING, errorMessage = "Delete pending")
        val deleting = offlineDownloadStore.getDownload(serverA, "dl-1")
        assertEquals(DownloadStatus.DELETING, deleting?.status)
        assertEquals("Delete pending", deleting?.errorMessage)
        assertTrue(offlineDownloadStore.observeCompletedSongIds(serverA).first().isEmpty())

        repository.clearServerData(serverA)
        assertTrue(offlineDownloadStore.observeAll(serverA).first().isEmpty())
        assertEquals(setOf("dl-1"), offlineDownloadStore.observeCompletedSongIds(serverB).first())
    }

    @Test
    fun syncMutationRepositoryRoundTripAndLyricsOffsetBackupRestore() = runBlocking {
        val id2 = syncMutationRepository.enqueueScrobble(serverA, "song-2", playedAtEpochMs = 20_000L)
        val id1 = syncMutationRepository.enqueueScrobble(serverA, "song-1", playedAtEpochMs = 10_000L)
        syncMutationRepository.enqueueScrobble(serverB, "song-b", playedAtEpochMs = 5_000L)

        val pendingScrobbles = syncMutationRepository.getPendingScrobbles(serverA)
        assertEquals(listOf(id1, id2), pendingScrobbles.map { it.id })
        syncMutationRepository.incrementScrobbleRetry(listOf(id1))
        assertEquals(1, syncMutationRepository.getPendingScrobbles(serverA).first { it.id == id1 }.retryCount)
        syncMutationRepository.deleteScrobbles(listOf(id1))
        assertEquals(listOf(id2), syncMutationRepository.getPendingScrobbles(serverA).map { it.id })

        val starId1 = syncMutationRepository.enqueueStarMutation(
            serverId = serverA,
            targetType = StarTargetType.ALBUM,
            targetId = "alb-star",
            isStarred = true,
            createdAtEpochMs = 1_000L,
        )
        val starId2 = syncMutationRepository.enqueueStarMutation(
            serverId = serverA,
            targetType = StarTargetType.ARTIST,
            targetId = "art-star",
            isStarred = true,
            createdAtEpochMs = 2_000L,
        )
        val pendingStars = syncMutationRepository.getPendingStarMutations(serverA)
        assertEquals(listOf(starId1, starId2), pendingStars.map { it.id })
        syncMutationRepository.deleteStarMutations(listOf(starId1))
        assertEquals(listOf(starId2), syncMutationRepository.getPendingStarMutations(serverA).map { it.id })

        database.albumDao().upsertAlbum(
            Album(id = "alb-star", serverId = serverA, title = "Animals", displayArtist = "Pink Floyd").toEntity(),
        )
        database.artistDao().upsertArtist(
            Artist(id = "art-star", serverId = serverA, name = "Pink Floyd").toEntity(),
        )
        syncMutationRepository.setAlbumStarredLocal(serverA, "alb-star", isStarred = true, starredAtEpochMs = 9_000L)
        syncMutationRepository.setArtistStarredLocal(serverA, "art-star", isStarred = true, starredAtEpochMs = 9_500L)
        val starred = repository.observeStarred(serverA).first()
        assertEquals(listOf("alb-star"), starred.albums.map { it.id })
        assertEquals(listOf("art-star"), starred.artists.map { it.id })

        lyricsCacheRepository.saveCachedLyrics(
            CachedLyricsRecord(
                serverId = serverA,
                songId = "song-cached",
                source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
                payloadJson = """{"lines":[]}""",
                cachedAtEpochMs = 1_000L,
                userOffsetMs = 150L,
            ),
        )
        syncMutationRepository.restoreLyricsOffsets(
            serverId = serverA,
            offsetsBySongId = mapOf(
                "song-cached" to 300L,
                "song-restored-cold" to -400L,
            ),
        )
        val offsets = syncMutationRepository.observeAllLyricsOffsets(serverA).first()
        assertEquals(mapOf("song-cached" to 300L, "song-restored-cold" to -400L), offsets)
        assertEquals("""{"lines":[]}""", lyricsCacheRepository.getCachedLyrics(serverA, "song-cached")?.payloadJson)
        assertEquals(0, lyricsCacheRepository.getCachedLyrics(serverA, "song-restored-cold")?.formatVersion)
    }

    @Test
    fun lyricsCacheRepositoryRoundTripAndUserOffsetPersistence() = runBlocking {
        val recordA = CachedLyricsRecord(
            serverId = serverA,
            songId = "song-lyrics-1",
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            language = "ja",
            displayTitle = "First Love",
            displayArtist = "宇多田ヒカル",
            offsetMs = -50L,
            userOffsetMs = 200L,
            isSynced = true,
            formatVersion = CachedLyricsRecord.CURRENT_FORMAT_VERSION,
            payloadJson = """{"lines":[{"startTimeMs":18200,"text":"最後のキスは"}]}""",
            cachedAtEpochMs = 1_700_000_000_123L,
        )
        val recordB = recordA.copy(
            serverId = serverB,
            source = LyricsSource.LRCLIB,
            userOffsetMs = -300L,
            payloadJson = """{"lines":[{"startTimeMs":0,"text":"Server B lyrics"}]}""",
        )

        lyricsCacheRepository.saveCachedLyrics(recordA)
        lyricsCacheRepository.saveCachedLyrics(recordB)

        assertEquals(recordA, lyricsCacheRepository.getCachedLyrics(serverA, "song-lyrics-1"))
        assertEquals(recordB, lyricsCacheRepository.observeCachedLyrics(serverB, "song-lyrics-1").first())

        lyricsCacheRepository.updateUserOffsetMs(serverA, "song-lyrics-1", 5_000L)
        assertEquals(
            CachedLyricsRecord.MAX_USER_OFFSET_MS,
            lyricsCacheRepository.getCachedLyrics(serverA, "song-lyrics-1")?.userOffsetMs,
        )

        lyricsCacheRepository.updateUserOffsetMs(serverA, "song-lyrics-1", -400L)
        val updatedA = lyricsCacheRepository.observeCachedLyrics(serverA, "song-lyrics-1").first()
        assertEquals(-400L, updatedA?.userOffsetMs)
        assertEquals(recordA.payloadJson, updatedA?.payloadJson)
        assertEquals(-300L, lyricsCacheRepository.getCachedLyrics(serverB, "song-lyrics-1")?.userOffsetMs)

        lyricsCacheRepository.deleteCachedLyrics(serverA, "song-lyrics-1")
        val afterDeleteA = lyricsCacheRepository.getCachedLyrics(serverA, "song-lyrics-1")
        assertNotNull(afterDeleteA)
        assertEquals(-400L, afterDeleteA?.userOffsetMs)
        assertEquals(0, afterDeleteA?.formatVersion)
        assertEquals("", afterDeleteA?.payloadJson)
        assertNull(database.lyricsCacheDao().getBySongId(serverA.value, "song-lyrics-1"))
        assertNotNull(lyricsCacheRepository.getCachedLyrics(serverB, "song-lyrics-1"))
    }

    @Test
    fun playbackQueueSnapshotAndPositionUpdateRoundTrip() = runBlocking {
        val librarySong = Song(
            id = "track-1",
            serverId = serverA,
            title = "Time",
            albumId = "alb-1",
            albumTitle = "The Dark Side of the Moon",
            displayArtist = "Pink Floyd",
            artists = persistentListOf(ArtistRef("art-pf", "Pink Floyd")),
            genres = persistentListOf("Progressive Rock"),
            durationMs = 413_000L,
            replayGain = ReplayGainInfo(trackGainDb = -5.4, albumGainDb = -4.9, trackPeak = 0.97),
        )
        // Uncached track returned from getSimilarSongs2 (not yet in songs table)
        val radioSong = Song(
            id = "radio-99",
            serverId = serverA,
            title = "Starless",
            albumId = "alb-red",
            albumTitle = "Red",
            displayArtist = "King Crimson",
            artists = persistentListOf(
                ArtistRef("art-kc", "King Crimson"),
                ArtistRef("art-rf", "Robert Fripp"),
            ),
            genres = persistentListOf("Progressive Rock", "Art Rock"),
            durationMs = 736_000L,
            replayGain = ReplayGainInfo(trackGainDb = -6.1, trackPeak = 0.95),
        )
        val serverBSong = Song(
            id = "track-1",
            serverId = serverB,
            title = "Other Server Track",
            displayArtist = "Server B Artist",
        )

        val snapshotA = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q-0", librarySong, QueueSection.HISTORY, originalIndex = 0, addedAtEpochMs = 100L),
                PlaybackQueueItem("q-1", librarySong, QueueSection.CURRENT, originalIndex = 1, addedAtEpochMs = 200L),
                PlaybackQueueItem("q-2", radioSong, QueueSection.AUTOPLAY, originalIndex = 2, addedAtEpochMs = 300L),
            ),
            currentIndex = 1,
            positionMs = 45_000L,
            repeatMode = RepeatMode.ALL,
            isShuffleEnabled = false,
            isAutoplayEnabled = true,
            sourceContext = QueueSourceContext(
                title = "The Dark Side of the Moon",
                type = QueueSourceType.ALBUM,
                sourceId = "alb-1",
            ),
        )
        val snapshotB = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("qb-0", serverBSong, QueueSection.CURRENT, originalIndex = 0, addedAtEpochMs = 500L),
            ),
            currentIndex = 0,
            positionMs = 9_000L,
        )

        playbackPersistence.saveQueueSnapshot(serverA, snapshotA)
        playbackPersistence.saveQueueSnapshot(serverB, snapshotB)

        val restoredA = playbackPersistence.loadQueueSnapshot(serverA)
        assertEquals(snapshotA, restoredA)
        // Verify getSimilarSongs2 radio song and its multi-value artist refs were persisted
        assertEquals(
            listOf("King Crimson", "Robert Fripp"),
            restoredA!!.items[2].song.artists.map { it.name },
        )

        playbackPersistence.updatePlaybackPosition(
            serverId = serverA,
            currentIndex = 2,
            positionMs = 138_250L,
        )
        val updatedA = playbackPersistence.loadQueueSnapshot(serverA)
        assertEquals(2, updatedA?.currentIndex)
        assertEquals(138_250L, updatedA?.positionMs)

        // Multi-server isolation check
        val restoredB = playbackPersistence.loadQueueSnapshot(serverB)
        assertEquals(snapshotB, restoredB)

        repository.clearServerData(serverA)
        assertNull(playbackPersistence.loadQueueSnapshot(serverA))
        assertEquals(snapshotB, playbackPersistence.loadQueueSnapshot(serverB))
    }

    @Test
    fun listeningHistoryAndOptimisticSongStarredLocal() = runBlocking {
        val song1 = Song(
            id = "h-1",
            serverId = serverA,
            title = "First Love",
            displayArtist = "宇多田ヒカル",
            artists = persistentListOf(ArtistRef("art-utada", "宇多田ヒカル")),
            genres = persistentListOf("J-Pop"),
            isStarred = false,
        )
        val song2 = Song(
            id = "h-2",
            serverId = serverA,
            title = "Automatic",
            displayArtist = "宇多田ヒカル",
            artists = persistentListOf(ArtistRef("art-utada", "宇多田ヒカル")),
            genres = persistentListOf("R&B"),
            isStarred = false,
        )
        val songOtherServer = Song(
            id = "h-1",
            serverId = serverB,
            title = "Foreign Track",
            displayArtist = "Other",
        )

        playbackPersistence.recordPlayHistory(song1, playedAtEpochMs = 1_000L, durationPlayedMs = 60_000L)
        playbackPersistence.recordPlayHistory(song2, playedAtEpochMs = 2_000L, durationPlayedMs = 90_000L)
        playbackPersistence.recordPlayHistory(song1, playedAtEpochMs = 3_000L, durationPlayedMs = 120_000L)
        playbackPersistence.recordPlayHistory(songOtherServer, playedAtEpochMs = 4_000L, durationPlayedMs = 30_000L)

        val historyA = playbackPersistence.observeRecentHistory(serverA, limit = 10).first()
        assertEquals(listOf("h-1", "h-2", "h-1"), historyA.map { it.id })
        assertEquals(listOf("宇多田ヒカル"), historyA.first().artists.map { it.name })

        // Limit enforcement
        val topTwo = playbackPersistence.observeRecentHistory(serverA, limit = 2).first()
        assertEquals(listOf("h-1", "h-2"), topTwo.map { it.id })

        // Optimistic local star / unstar
        playbackPersistence.setSongStarredLocal(
            serverId = serverA,
            songId = "h-2",
            isStarred = true,
            starredAtEpochMs = 5_000L,
        )
        val starredAfterStar = repository.observeStarred(serverA).first()
        assertEquals(listOf("h-2"), starredAfterStar.songs.map { it.id })
        assertEquals(5_000L, starredAfterStar.songs.single().starredAtEpochMs)
        assertTrue(repository.observeStarred(serverB).first().songs.isEmpty())

        playbackPersistence.setSongStarredLocal(
            serverId = serverA,
            songId = "h-2",
            isStarred = false,
        )
        assertTrue(repository.observeStarred(serverA).first().songs.isEmpty())
        val refreshedSong2 = database.songDao().getSong(serverA.value, "h-2")?.toDomain()
        assertEquals(false, refreshedSong2?.isStarred)
        assertNull(refreshedSong2?.starredAtEpochMs)
    }

    @Test
    fun migration4To5PreservesExistingSongAndSuppliesEmptyComposers() {
        val testDbName = "migration-4-to-5-test.db"
        migrationHelper.createDatabase(testDbName, 4).use { db ->
            db.execSQL(
                """
                INSERT INTO songs (
                    serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, isExplicit
                ) VALUES ('local:credits', 'track-1', 'Track', 'Artist', 1, 1000, 42, 9, 1, 0)
                """.trimIndent(),
            )
        }
        migrationHelper.runMigrationsAndValidate(testDbName, 5, true, DatabaseMigrations.MIGRATION_4_5).use { db ->
            db.query("SELECT title, playCount, isStarred, composers FROM songs WHERE id = 'track-1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Track", cursor.getString(0))
                assertEquals(9, cursor.getInt(1))
                assertEquals(1, cursor.getInt(2))
                assertEquals("[]", cursor.getString(3))
            }
        }
    }

    @Test
    fun migration5To6PreservesPlaylistsAndDefaultsToReadOnly() {
        val testDbName = "migration-5-to-6-playlists.db"
        migrationHelper.createDatabase(testDbName, 5).use { db ->
            db.execSQL(
                """
                INSERT INTO playlists (serverId, id, name, owner, isPublic, songCount, durationSec)
                VALUES ('server-a', 'playlist', 'Existing', 'listener', 0, 0, 0)
                """.trimIndent(),
            )
        }
        migrationHelper.runMigrationsAndValidate(testDbName, 6, true, DatabaseMigrations.MIGRATION_5_6).use { db ->
            db.query("SELECT name, owner, isSmart, isReadOnly FROM playlists WHERE id = 'playlist'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Existing", cursor.getString(0))
                assertEquals("listener", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals(1, cursor.getInt(3))
            }
        }
    }

    @Test
    fun migration6To7PreservesAlbumsAndAddsNullableCopyright() {
        val testDbName = "migration-6-to-7-albums-copyright.db"
        migrationHelper.createDatabase(testDbName, 6).use { db ->
            db.execSQL(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles
                ) VALUES (
                    'server-a', 'alb-v6', 'Discovery', 'Daft Punk', '["Electronic"]', 14, 3654,
                    7, 1, 0, '{}'
                )
                """.trimIndent(),
            )
        }
        migrationHelper.runMigrationsAndValidate(testDbName, 7, true, DatabaseMigrations.MIGRATION_6_7).use { db ->
            db.query("SELECT title, playCount, isStarred, copyright FROM albums WHERE id = 'alb-v6'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Discovery", cursor.getString(0))
                assertEquals(7, cursor.getInt(1))
                assertEquals(1, cursor.getInt(2))
                assertTrue(cursor.isNull(3))
            }
            db.execSQL(
                "UPDATE albums SET copyright = '℗ 2001 Daft Life Ltd.' WHERE serverId = 'server-a' AND id = 'alb-v6'",
            )
            db.query("SELECT copyright FROM albums WHERE id = 'alb-v6'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("℗ 2001 Daft Life Ltd.", cursor.getString(0))
            }
        }
    }

    @Test
    fun productionOpenPathMigratesV1DatabaseToV7AndPreservesSongs() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDbName = "production-open-v1-to-v7.db"
        context.deleteDatabase(testDbName)
        try {
            migrationHelper.createDatabase(testDbName, 1).use { db ->
                db.execSQL(
                    """
                    INSERT INTO songs (
                        serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                        playCount, isStarred, isExplicit
                    ) VALUES (
                        'server-a', 'v1-song-prod', 'Echoes', 'Pink Floyd', 1, 1411000, 88888,
                        15, 1, 0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position)
                    VALUES ('server-a', 'v1-song-prod', 'art-pf', 'Pink Floyd', 'ARTIST', 0)
                    """.trimIndent(),
                )
            }

            val migratedDb = DatabaseModule.createAmPlayerDatabaseBuilder(context, testDbName)
                .allowMainThreadQueries()
                .build()
            try {
                val restored = migratedDb.songDao().getSong("server-a", "v1-song-prod")?.toDomain()
                assertNotNull(restored)
                assertEquals("Echoes", restored!!.title)
                assertEquals("Pink Floyd", restored.displayArtist)
                assertEquals(15L, restored.playCount)
                assertTrue(restored.isStarred)
                assertEquals(listOf("Pink Floyd"), restored.artists.map { it.name })
                assertTrue(restored.composers.isEmpty())
            } finally {
                migratedDb.close()
            }
        } finally {
            context.deleteDatabase(testDbName)
        }
    }

    @Test
    fun productionOpenPathMigratesV6DatabaseToV7AndPreservesOrderedDevicePlaylist() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDbName = "production-open-v6-to-v7-playlist.db"
        context.deleteDatabase(testDbName)
        try {
            migrationHelper.createDatabase(testDbName, 6).use { db ->
                db.execSQL(
                    """
                    INSERT INTO albums (
                        serverId, id, title, displayArtist, genres, songCount, durationSec,
                        playCount, isStarred, isCompilation, discTitles
                    ) VALUES (
                        'server-a', 'alb-v6-prod', 'Homework', 'Daft Punk', '["House"]',
                        16, 4433, 4, 1, 0, '{}'
                    )
                    """.trimIndent(),
                )
                listOf("song-c" to "Track C", "song-a" to "Track A", "song-b" to "Track B").forEach { (id, title) ->
                    db.execSQL(
                        """
                        INSERT INTO songs (
                            serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                            playCount, isStarred, isExplicit, composers
                        ) VALUES ('server-a', '$id', '$title', 'Daft Punk', 1, 200000, 4096, 0, 0, 0, '[]')
                        """.trimIndent(),
                    )
                }
                db.execSQL(
                    """
                    INSERT INTO playlists (
                        serverId, id, name, owner, isPublic, songCount, durationSec, isSmart, isReadOnly
                    ) VALUES (
                        'server-a', 'device-playlist:ordered', 'Night Drive', NULL, 0, 3, 600, 0, 0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('server-a', 'device-playlist:ordered', 'song-c', 0)",
                )
                db.execSQL(
                    "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('server-a', 'device-playlist:ordered', 'song-a', 1)",
                )
                db.execSQL(
                    "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('server-a', 'device-playlist:ordered', 'song-b', 2)",
                )
            }

            val migratedDb = DatabaseModule.createAmPlayerDatabaseBuilder(context, testDbName)
                .allowMainThreadQueries()
                .build()
            try {
                val migratedRepo = OfflineFirstLibraryRepository(
                    database = migratedDb,
                    sourceRegistry = fakeApi,
                    servers = flowOf(persistentListOf()),
                )
                val album = migratedDb.albumDao().getAlbum("server-a", "alb-v6-prod")?.toDomain()
                assertNotNull(album)
                assertEquals("Homework", album!!.title)
                assertNull(album.copyright)

                val playlistDetail = migratedRepo.observePlaylistDetail(serverA, "device-playlist:ordered").first()
                assertNotNull(playlistDetail)
                assertEquals("Night Drive", playlistDetail!!.playlist.name)
                assertEquals(listOf("song-c", "song-a", "song-b"), playlistDetail.songs.map { it.id })
            } finally {
                migratedDb.close()
            }
        } finally {
            context.deleteDatabase(testDbName)
        }
    }

    @Test
    fun productionOpenPathWithMissingMigrationFailsAndPreservesExistingV6Data() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDbName = "production-open-missing-migration.db"
        context.deleteDatabase(testDbName)
        try {
            migrationHelper.createDatabase(testDbName, 6).use { db ->
                db.execSQL(
                    """
                    INSERT INTO albums (
                        serverId, id, title, displayArtist, genres, songCount, durationSec,
                        playCount, isStarred, isCompilation, discTitles
                    ) VALUES (
                        'server-a', 'alb-must-survive', 'Alive 2007', 'Daft Punk', '["Electronic"]',
                        13, 5040, 11, 1, 0, '{}'
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO playlists (
                        serverId, id, name, owner, isPublic, songCount, durationSec, isSmart, isReadOnly
                    ) VALUES (
                        'server-a', 'device-playlist:survives', 'Keep Me', NULL, 0, 0, 0, 0, 0
                    )
                    """.trimIndent(),
                )
            }

            val incompleteMigrations = DatabaseMigrations.ALL
                .filterNot { it.startVersion == 6 && it.endVersion == 7 }
                .toTypedArray()
            val brokenDb = DatabaseModule.createAmPlayerDatabaseBuilder(
                context = context,
                name = testDbName,
                migrations = incompleteMigrations,
            )
                .allowMainThreadQueries()
                .build()
            try {
                brokenDb.openHelper.writableDatabase
                fail("Expected IllegalStateException when MIGRATION_6_7 is omitted without destructive fallback")
            } catch (_: IllegalStateException) {
                // Expected: Room refuses to drop user data on a missing migration path.
            } finally {
                brokenDb.close()
            }

            // Re-opening through the complete production path proves the v6 data was preserved intact.
            val recoveredDb = DatabaseModule.createAmPlayerDatabaseBuilder(context, testDbName)
                .allowMainThreadQueries()
                .build()
            try {
                val album = recoveredDb.albumDao().getAlbum("server-a", "alb-must-survive")?.toDomain()
                assertNotNull(album)
                assertEquals("Alive 2007", album!!.title)
                assertEquals(11L, album.playCount)
                assertTrue(album.isStarred)
                assertNotNull(recoveredDb.playlistDao().getPlaylist("server-a", "device-playlist:survives"))
            } finally {
                recoveredDb.close()
            }
        } finally {
            context.deleteDatabase(testDbName)
        }
    }

    @Test
    fun localRootsPublishIndependentlyAndKeepUserReferencesAcrossReconnect() = runBlocking {
        val server = ServerId("local:root-test")
        val a = LocalCatalogRoot("root-a", "file:///music/a", true)
        val b = LocalCatalogRoot("root-b", "content://test.documents/tree/b", true)
        val roots = listOf(a, b)
        val lead = ArtistRef("lead", "Lead")
        val album = Album("album", server, "Shared album", displayArtist = lead.name, artistId = lead.id)
        fun track(id: String, path: String, genre: String) = Song(
            id = id, serverId = server, title = id, displayArtist = lead.name, albumId = album.id,
            albumTitle = album.title, artistId = lead.id, artists = persistentListOf(lead),
            albumArtists = persistentListOf(lead), genres = persistentListOf(genre), path = path, durationMs = 4_500,
        )
        val aTrack = track("scoped-a", "file:///music/a/song.flac", "Pop")
        val bTrack = track("scoped-b", "content://test.documents/tree/b/document/b%2Fsong.flac", "Jazz")
        val bPlaylist = Playlist("local-m3u:b", server, "Imported B", songCount = 2, durationSec = 9)
        val imported = LocalRootPlaylist(PlaylistWithSongs(bPlaylist, persistentListOf(bTrack, bTrack)), "local-m3u:legacy-b")
        repository.publishLocalRoot(server, a, roots, LocalRootCatalog(listOf(aTrack), listOf(album), emptyList()))
        repository.publishLocalRoot(server, b, roots, LocalRootCatalog(listOf(bTrack), listOf(album), listOf(imported)))
        database.songDao().setSongStarred(server.value, bTrack.id, true, 123L)
        database.albumDao().setAlbumStarred(server.value, album.id, true, 124L)
        database.artistDao().setArtistStarred(server.value, lead.id, true, 125L)
        val device = com.amplayer.navidrome.core.database.repository.RoomPlaylistStore(database)
            .createDevice(server, "On this device", listOf(bTrack, aTrack))
        playbackPersistence.saveQueueSnapshot(server, PlaybackQueueSnapshot(
            items = persistentListOf(PlaybackQueueItem("first", bTrack, QueueSection.CURRENT, originalIndex = 0, addedAtEpochMs = 1)),
            currentIndex = 0, positionMs = 300,
        ))
        val ready = repository.localRootStatuses(server, roots).single { it.rootId == b.id }
        repository.markLocalRootPendingReconnect(server, b)
        repository.publishLocalRoot(server, a, roots, LocalRootCatalog(emptyList(), emptyList(), emptyList()))
        val offline = repository.localRootStatuses(server, roots).single { it.rootId == b.id }
        assertEquals(ready.copy(pendingReconnect = true), offline)
        assertEquals(1, repository.localCatalogCounts(server).songs)
        val preserved = database.songDao().getSong(server.value, bTrack.id)!!.song
        assertTrue(preserved.isStarred)
        assertEquals(123L, preserved.starredAtEpochMs)
        assertTrue(database.albumDao().getAlbum(server.value, album.id)!!.toDomain().isStarred)
        assertTrue(database.artistDao().getArtist(server.value, lead.id)!!.isStarred)
        assertEquals(1, database.albumDao().getAlbum(server.value, album.id)!!.toDomain().songCount)
        assertEquals(listOf("Jazz"), database.genreDao().getAllByServer(server.value).map { it.name })
        assertEquals(listOf(bTrack.id, bTrack.id), database.songDao().getSongsByPlaylist(server.value, bPlaylist.id).map { it.song.id })
        assertEquals(listOf(bTrack.id), database.songDao().getSongsByPlaylist(server.value, device.playlist.id).map { it.song.id })
        assertEquals(bTrack.id, playbackPersistence.loadQueueSnapshot(server)?.items?.single()?.song?.id)

        val reconnected = b.copy(uri = "content://other.documents/tree/b")
        val newTrack = bTrack.copy(path = "content://other.documents/tree/b/document/b%2Fsong.flac")
        repository.publishLocalRoot(server, reconnected, listOf(reconnected, a), LocalRootCatalog(
            listOf(newTrack), listOf(album), listOf(imported.copy(catalog = imported.catalog.copy(songs = persistentListOf(newTrack)))),
        ))
        assertFalse(repository.localRootStatuses(server, listOf(reconnected)).single().pendingReconnect)
        assertEquals(newTrack.path, playbackPersistence.loadQueueSnapshot(server)?.items?.single()?.song?.path)
        assertTrue(database.songDao().getSong(server.value, bTrack.id)!!.song.isStarred)
        assertEquals(listOf(bTrack.id), database.songDao().getSongsByPlaylist(server.value, device.playlist.id).map { it.song.id })
    }

    @Test
    fun absoluteM3uMembersCanResolveAfterTheOtherRootPublishes() = runBlocking {
        val server = ServerId("local:absolute-m3u")
        val first = LocalCatalogRoot("first", "file:///music/first", true)
        val second = LocalCatalogRoot("second", "file:///music/second", true)
        val roots = listOf(first, second)
        val local = Song("local-track", server, "Local", displayArtist = "Artist", path = "file:///music/first/local.flac")
        val target = Song("target-track", server, "Target", displayArtist = "Artist", path = "file:///music/second/target%20track.flac")
        val playlist = Playlist("local-m3u:cross-root", server, "Cross-root")
        val imported = LocalRootPlaylist(
            PlaylistWithSongs(playlist, persistentListOf(local)), "local-m3u:legacy-cross-root",
            listOf(
                LocalPlaylistMember.Absolute("/music/second/target track.flac"),
                LocalPlaylistMember.Indexed(local.id),
                LocalPlaylistMember.Absolute("/music/second/target track.flac"),
            ),
        )
        repository.publishLocalRoot(server, first, roots, LocalRootCatalog(listOf(local), emptyList(), listOf(imported)))
        repository.publishLocalRoot(server, second, roots, LocalRootCatalog(listOf(target), emptyList(), emptyList()))
        repository.refreshLocalRootPlaylistLinks(server, first, listOf(imported))
        suspend fun orderedIds() = database.songDao().getSongsByPlaylist(server.value, playlist.id).map { it.song.id }
        assertEquals(listOf(target.id, local.id, target.id), orderedIds())
        repository.markLocalRootPendingReconnect(server, second)
        repository.refreshLocalRootPlaylistLinks(server, first, listOf(imported))
        assertEquals(listOf(target.id, local.id, target.id), orderedIds())
    }

    @Test
    fun migrationFromV8KeepsLegacySongIdsWhileAnUnclaimedRootIsOffline() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "local-root-v8.db"
        val server = ServerId("local:legacy-roots")
        val a = LocalCatalogRoot("a", "file:///storage/A", true)
        val b = LocalCatalogRoot("b", "content://test.documents/tree/b", true)
        val legacyAPath = "file:///storage/A/song.flac"
        val legacyBPath = "local-cue:v1:0:1000:content://test.documents/tree/b/document/audio"
        context.deleteDatabase(name)
        try {
            migrationHelper.createDatabase(name, 8).use { db ->
                for ((id, path) in listOf("legacy-a" to legacyAPath, "legacy-b" to legacyBPath)) {
                    db.execSQL(
                        "INSERT INTO songs (serverId,id,title,displayArtist,discNumber,durationMs,sizeBytes,playCount,isStarred,isExplicit,path) " +
                            "VALUES (?, ?, 'Old', 'Artist', 1, 1000, 0, 7, 1, 0, ?)",
                        arrayOf(server.value, id, path),
                    )
                }
                db.execSQL(
                    "INSERT INTO playlists (serverId,id,name,isPublic,songCount,durationSec) VALUES (?, 'device-playlist:legacy', 'Device', 0, 2, 2)",
                    arrayOf(server.value),
                )
                db.execSQL(
                    "INSERT INTO playlist_song_cross_ref (serverId,playlistId,songId,position) VALUES " +
                        "(?, 'device-playlist:legacy', 'legacy-b', 0), (?, 'device-playlist:legacy', 'legacy-a', 1)",
                    arrayOf(server.value, server.value),
                )
            }
            migrationHelper.runMigrationsAndValidate(name, 9, true, DatabaseMigrations.MIGRATION_8_9).close()
            val migrated = DatabaseModule.createAmPlayerDatabaseBuilder(context, name).build()
            try {
                val repo = OfflineFirstLibraryRepository(migrated, fakeApi, flowOf(persistentListOf()))
                val roots = listOf(a, b)
                val queue = RoomPlaybackPersistenceRepository(migrated)
                val legacyB = migrated.songDao().getSong(server.value, "legacy-b")!!.toDomain()
                queue.saveQueueSnapshot(server, PlaybackQueueSnapshot(
                    persistentListOf(PlaybackQueueItem("legacy-q", legacyB, QueueSection.CURRENT, originalIndex = 0, addedAtEpochMs = 1)),
                    currentIndex = 0,
                ))
                repo.markLocalRootPendingReconnect(server, b)
                val incoming = Song("scoped-a", server, "New metadata", displayArtist = "Artist", path = legacyAPath)
                assertEquals(mapOf("scoped-a" to "legacy-a"), repo.publishLocalRoot(
                    server, a, roots, LocalRootCatalog(listOf(incoming), emptyList(), emptyList()),
                ))
                assertEquals(1, repo.localRootStatuses(server, roots).single { it.rootId == b.id }.songCount)
                assertEquals(legacyBPath, queue.loadQueueSnapshot(server)?.items?.single()?.song?.path)
                assertEquals(listOf("legacy-b", "legacy-a"), migrated.songDao()
                    .getSongsByPlaylist(server.value, "device-playlist:legacy").map { it.song.id })
                assertTrue(migrated.songDao().getSong(server.value, "legacy-a")!!.song.isStarred)
                assertEquals(7L, migrated.songDao().getSong(server.value, "legacy-a")!!.song.playCount)
                assertEquals(mapOf("scoped-b" to "legacy-b"), repo.publishLocalRoot(
                    server, b, roots, LocalRootCatalog(listOf(legacyB.copy(id = "scoped-b")), emptyList(), emptyList()),
                ))
                assertFalse(repo.localRootStatuses(server, roots).single { it.rootId == b.id }.pendingReconnect)
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun libraryRepositoryPagedAlbumsDistinguishesRecentlyAddedAndReleaseYearDirections() = runBlocking {
        val localServer = ServerId("local:sort-order-test")
        // Imported sequentially: A (2000), B (2020), C (1990) -> RECENTLY_ADDED is C, B, A
        val albumA = Album(
            id = "alb-a",
            serverId = localServer,
            title = "Album A",
            displayArtist = "Artist",
            year = 2000,
            createdAtEpochMs = 1_000L,
        )
        val albumB = Album(
            id = "alb-b",
            serverId = localServer,
            title = "Album B",
            displayArtist = "Artist",
            year = 2020,
            createdAtEpochMs = 2_000L,
        )
        val albumC = Album(
            id = "alb-c",
            serverId = localServer,
            title = "Album C",
            displayArtist = "Artist",
            year = 1990,
            createdAtEpochMs = 3_000L,
        )
        repository.replaceLocalFolderLibrary(
            serverId = localServer,
            songs = emptyList(),
            albums = listOf(albumA, albumB, albumC),
            artists = emptyList(),
            genres = emptyList(),
        )

        val recentlyAdded = repository.pagedAlbums(localServer, LibraryAlbumSortOrder.RECENTLY_ADDED)
            .asSnapshot()
            .map { it.id }
        val yearAsc = repository.pagedAlbums(localServer, LibraryAlbumSortOrder.RELEASE_YEAR_ASC)
            .asSnapshot()
            .map { it.id }
        val yearDesc = repository.pagedAlbums(localServer, LibraryAlbumSortOrder.RELEASE_YEAR_DESC)
            .asSnapshot()
            .map { it.id }

        assertEquals(listOf("alb-c", "alb-b", "alb-a"), recentlyAdded)
        assertEquals(listOf("alb-c", "alb-a", "alb-b"), yearAsc)
        assertEquals(listOf("alb-b", "alb-a", "alb-c"), yearDesc)
        assertNotEquals(recentlyAdded, yearAsc)
        assertNotEquals(recentlyAdded, yearDesc)
        assertNotEquals(yearAsc, yearDesc)
    }

    @Test
    fun localCollaboratorFindsAlbumAndSongAndCreditsRoundTrip() = runBlocking {
        val local = ServerId("local:credits")
        val lead = ArtistRef("lead", "Lead")
        val guest = ArtistRef("guest", "Guest")
        val album = Album(
            id = "album", serverId = local, title = "Album", displayArtist = lead.name,
            artistId = lead.id, artists = persistentListOf(lead, guest), albumArtists = persistentListOf(lead),
            genres = persistentListOf("Pop", "Jazz"),
        )
        val song = Song(
            id = "track", serverId = local, title = "Track", albumId = album.id,
            displayArtist = "Lead feat. Guest", artistId = lead.id, artists = persistentListOf(lead, guest),
            albumArtists = persistentListOf(lead), genres = persistentListOf("Pop", "Jazz"),
            composers = persistentListOf("Composer, Jr.", "Composer B"),
        )
        repository.replaceLocalFolderLibrary(
            serverId = local,
            songs = listOf(song),
            albums = listOf(album),
            artists = listOf(Artist(lead.id, local, lead.name), Artist(guest.id, local, guest.name)),
            genres = listOf(Genre("Pop", local), Genre("Jazz", local)),
        )
        assertEquals(listOf(album.id), repository.observeArtistDetail(local, guest.id).first()?.albums?.map { it.id })
        assertEquals(listOf(album.id), repository.refreshArtistDetail(local, guest.id).getOrThrow().albums.map { it.id })
        val tracks = database.songDao().observeSongsByArtist(local.value, guest.id).first().map { it.toDomain() }
        assertEquals(song.artists, tracks.single().artists)
        assertEquals(song.composers, tracks.single().composers)
        assertEquals(song.genres, tracks.single().genres)
        assertTrue(database.songDao().observeSongsByArtist(serverA.value, guest.id).first().isEmpty())
    }

    @Test
    fun multiServerIsolationAndMultiValueCrossRefsRoundTrip() = runBlocking {
        val collabSongA = Song(
            id = "track-1",
            serverId = serverA,
            title = "Get Lucky",
            albumId = "alb-1",
            albumTitle = "Random Access Memories",
            displayArtist = "Daft Punk, Pharrell Williams",
            artistId = "art-1",
            artists = persistentListOf(
                ArtistRef("art-1", "Daft Punk"),
                ArtistRef("art-2", "Pharrell Williams"),
            ),
            albumArtists = persistentListOf(ArtistRef("art-1", "Daft Punk")),
            genres = persistentListOf("Electronic", "Disco"),
            trackNumber = 8,
            discNumber = 1,
            durationMs = 369_000L,
            replayGain = ReplayGainInfo(trackGainDb = -7.1, albumGainDb = -6.5, trackPeak = 0.99),
        )
        val sameIdSongB = Song(
            id = "track-1",
            serverId = serverB,
            title = "Different Server Track",
            albumId = "alb-1",
            albumTitle = "Server B Album",
            displayArtist = "Other Artist",
            artistId = "art-b",
            artists = persistentListOf(ArtistRef("art-b", "Other Artist")),
            genres = persistentListOf("Jazz"),
        )
        val albumA = Album(
            id = "alb-1",
            serverId = serverA,
            title = "Random Access Memories",
            displayArtist = "Daft Punk",
            artistId = "art-1",
            artists = persistentListOf(
                ArtistRef("art-1", "Daft Punk"),
                ArtistRef("art-2", "Pharrell Williams"),
            ),
            albumArtists = persistentListOf(ArtistRef("art-1", "Daft Punk")),
            genres = persistentListOf("Electronic", "Disco"),
            year = 2013,
            songCount = 1,
        )
        val albumB = Album(
            id = "alb-1",
            serverId = serverB,
            title = "Server B Album",
            displayArtist = "Other Artist",
            artistId = "art-b",
            albumArtists = persistentListOf(ArtistRef("art-b", "Other Artist")),
            genres = persistentListOf("Jazz"),
        )

        database.albumDao().upsertAlbumsWithRefs(
            serverId = serverA.value,
            albums = listOf(albumA.toEntity()),
            artistRefs = albumA.toArtistCrossRefs(),
        )
        database.albumDao().upsertAlbumsWithRefs(
            serverId = serverB.value,
            albums = listOf(albumB.toEntity()),
            artistRefs = albumB.toArtistCrossRefs(),
        )
        database.songDao().upsertSongsWithRefs(
            serverId = serverA.value,
            songs = listOf(collabSongA.toEntity()),
            artistRefs = collabSongA.toArtistCrossRefs(),
            genreRefs = collabSongA.toGenreCrossRefs(),
        )
        database.songDao().upsertSongsWithRefs(
            serverId = serverB.value,
            songs = listOf(sameIdSongB.toEntity()),
            artistRefs = sameIdSongB.toArtistCrossRefs(),
            genreRefs = sameIdSongB.toGenreCrossRefs(),
        )

        val detailA = repository.observeAlbumDetail(serverA, "alb-1").first()
        assertNotNull(detailA)
        assertEquals(2, detailA!!.album.artists.size)
        assertEquals(listOf("Daft Punk", "Pharrell Williams"), detailA.album.artists.map { it.name })
        assertEquals(1, detailA.songs.size)
        assertEquals(listOf("Daft Punk", "Pharrell Williams"), detailA.songs.single().artists.map { it.name })
        assertEquals(listOf("Electronic", "Disco"), detailA.songs.single().genres)
        assertEquals(-7.1, detailA.songs.single().replayGain?.trackGainDb ?: 0.0, 0.001)

        val pharrellSongs = database.songDao().observeSongsByArtist(serverA.value, "art-2").first()
        assertEquals(listOf("track-1"), pharrellSongs.map { it.song.id })
        val discoSongs = database.songDao().observeSongsByGenre(serverA.value, "Disco").first()
        assertEquals(listOf("track-1"), discoSongs.map { it.song.id })

        database.lyricsCacheDao().upsert(
            SongLyricsCacheEntity(
                serverId = serverA.value,
                songId = "track-1",
                source = "OPEN_SUBSONIC_STRUCTURED",
                language = "en",
                isSynced = true,
                rawPayload = "[00:01.00]Like the legend of the phoenix",
                cachedAtEpochMs = 1_700_000_000_000L,
            ),
        )
        assertEquals(
            "[00:01.00]Like the legend of the phoenix",
            database.lyricsCacheDao().getBySongId(serverA.value, "track-1")?.rawPayload,
        )
        assertNull(database.lyricsCacheDao().getBySongId(serverB.value, "track-1"))

        repository.clearServerData(serverA)
        assertNull(repository.observeAlbumDetail(serverA, "alb-1").first())
        assertNull(database.lyricsCacheDao().getBySongId(serverA.value, "track-1"))
        val detailB = repository.observeAlbumDetail(serverB, "alb-1").first()
        assertNotNull(detailB)
        assertEquals("Server B Album", detailB!!.album.title)
        assertEquals("Different Server Track", detailB.songs.single().title)
    }

    @Test
    fun playlistPreservesDuplicateTrackPositions() = runBlocking {
        val song1 = Song(id = "s-1", serverId = serverA, title = "Intro", displayArtist = "Artist")
        val song2 = Song(id = "s-2", serverId = serverA, title = "Chorus", displayArtist = "Artist")
        fakeApi.playlistDetail = PlaylistWithSongs(
            playlist = Playlist(id = "pl-1", serverId = serverA, name = "Loop Mix", songCount = 3),
            songs = persistentListOf(song1, song2, song1),
        )

        val result = repository.refreshPlaylistDetail(serverA, "pl-1")
        assertTrue(result.isSuccess)

        val observed = repository.observePlaylistDetail(serverA, "pl-1").first()
        assertNotNull(observed)
        assertEquals(listOf("s-1", "s-2", "s-1"), observed!!.songs.map { it.id })
    }

    @Test
    fun devicePlaylistsKeepOrderAndSurviveRemoteListRefreshes() = runBlocking {
        val one = Song(id = "one", serverId = serverA, title = "One", displayArtist = "Artist")
        val two = one.copy(id = "two", title = "Two")
        val own = repository.createDevicePlaylist(serverA, "On device", listOf(one, one)).getOrThrow()
        val other = repository.createDevicePlaylist(serverB, "Other device", listOf(one.copy(serverId = serverB))).getOrThrow()
        assertTrue(own.playlist.isDevicePlaylist)
        assertEquals(PlaylistAddResult(1, 2),
            repository.addSongsToDevicePlaylist(serverA, own.playlist.id, listOf(one, two, two)).getOrThrow())

        fakeApi.playlists = persistentListOf(
            Playlist(id = "remote-p", serverId = serverA, name = "Remote", isSmart = true),
            own.playlist.copy(name = "Reserved ID collision"),
        )
        repository.refreshPlaylists(serverA).getOrThrow()
        val list = repository.observePlaylists(serverA).first()
        assertEquals(setOf("On device", "Remote"), list.map { it.name }.toSet())
        assertTrue(list.single { it.id == "remote-p" }.isSmart)
        assertEquals(listOf(own.playlist.id), repository.observeWritablePlaylists(serverA).first().map { it.id })
        assertEquals(listOf("one", "two"), repository.refreshPlaylistDetail(serverA, own.playlist.id).getOrThrow().songs.map { it.id })
        assertTrue(repository.refreshPlaylistDetail(serverB, own.playlist.id).isFailure)
        assertEquals(0, fakeApi.playlistDetailRequests)

        fakeApi.playlists = persistentListOf()
        repository.refreshPlaylists(serverA).getOrThrow()
        assertEquals(listOf(own.playlist.id), repository.observePlaylists(serverA).first().map { it.id })
        assertEquals(listOf(other.playlist.id), repository.observePlaylists(serverB).first().map { it.id })
        assertEquals(2, repository.observePlaylistDetail(serverA, own.playlist.id).first()?.songs?.size)
    }

    @Test
    fun fts4AndCjkFallbackSearchIsFastAndCrashProof() = runBlocking {
        val bulkSongs = (1..1_000).map { i ->
            Song(
                id = "bulk-$i",
                serverId = serverA,
                title = "Ambient Track Number $i",
                albumId = "alb-bulk",
                albumTitle = "Big Library Compilation",
                displayArtist = "Studio Ensemble $i",
                playCount = i.toLong(),
            )
        } + listOf(
            Song(
                id = "en-1",
                serverId = serverA,
                title = "Time",
                albumId = "alb-dsotm",
                albumTitle = "The Dark Side of the Moon",
                displayArtist = "Pink Floyd",
                playCount = 500,
            ),
            Song(
                id = "zh-1",
                serverId = serverA,
                title = "七里香",
                albumId = "alb-jay",
                albumTitle = "七里香",
                displayArtist = "周杰伦",
                playCount = 450,
            ),
            Song(
                id = "jp-1",
                serverId = serverA,
                title = "First Love",
                albumId = "alb-utada",
                albumTitle = "First Love",
                displayArtist = "宇多田ヒカル",
                playCount = 400,
            ),
            Song(
                id = "special-1",
                serverId = serverA,
                title = "Back In Black (Live 100%)",
                albumId = "alb-acdc",
                albumTitle = "Live at River Plate",
                displayArtist = "AC/DC",
                playCount = 350,
            ),
        )

        database.songDao().upsertSongs(bulkSongs.map { it.toEntity() })
        database.artistDao().upsertArtists(
            listOf(
                Artist(id = "art-pf", serverId = serverA, name = "Pink Floyd", albumCount = 15).toEntity(),
                Artist(id = "art-jay", serverId = serverA, name = "周杰伦", albumCount = 14).toEntity(),
                Artist(id = "art-utada", serverId = serverA, name = "宇多田ヒカル", albumCount = 8).toEntity(),
            ),
        )

        lateinit var enResults: SearchResults
        val elapsedMs = measureTimeMillis {
            enResults = repository.searchOfflineLocal(serverA, "pink dark")
        }
        assertTrue("Expected fast FTS4 search, got ${elapsedMs}ms", elapsedMs < 200)
        assertEquals(listOf("en-1"), enResults.songs.map { it.id })

        val zhResults = repository.searchOfflineLocal(serverA, "杰伦")
        assertEquals(listOf("zh-1"), zhResults.songs.map { it.id })
        assertEquals(listOf("art-jay"), zhResults.artists.map { it.id })

        val jpResults = repository.searchOfflineLocal(serverA, "ヒカル")
        assertEquals(listOf("jp-1"), jpResults.songs.map { it.id })
        assertEquals(listOf("art-utada"), jpResults.artists.map { it.id })

        val specialResults = repository.searchOfflineLocal(serverA, "AC/DC: \"Live\" (100%)")
        assertEquals(listOf("special-1"), specialResults.songs.map { it.id })

        val operatorOnlyResults = repository.searchOfflineLocal(serverA, "\"*^():-+ OR NOT AND")
        assertNotNull(operatorOnlyResults)

        fakeApi.shouldFailSearch = true
        val fallbackUiResult = repository.search(
            serverId = serverA,
            queryFlow = MutableStateFlow("Pink Floyd"),
            offlineOnly = false,
        ).first { !it.isLoading }

        assertEquals(SearchSource.OFFLINE_FTS, fallbackUiResult.source)
        assertEquals(listOf("en-1"), fallbackUiResult.results.songs.map { it.id })
        assertEquals(listOf("art-pf"), fallbackUiResult.results.artists.map { it.id })
    }

    @OptIn(ExperimentalPagingApi::class)
    @Test
    fun albumRemoteMediatorPaginatesTransactionallyAndPreservesOrder() = runBlocking {
        fakeApi.albumCatalog = (1..75).map { idx ->
            Album(
                id = "alb-$idx",
                serverId = serverA,
                title = "Album #$idx",
                displayArtist = "Artist #$idx",
                artistId = "art-$idx",
                albumArtists = persistentListOf(ArtistRef("art-$idx", "Artist #$idx")),
                year = 2000 + (idx % 25),
                songCount = 10,
            )
        }

        val mediator = AlbumRemoteMediator(
            serverId = serverA,
            listType = AlbumListType.NEWEST,
            genre = null,
            musicFolderId = null,
            database = database,
            sourceRegistry = fakeApi,
            pageSize = 50,
        )

        val emptyState = PagingState<Int, AlbumWithRelations>(
            pages = emptyList(),
            anchorPosition = null,
            config = PagingConfig(pageSize = 50),
            leadingPlaceholderCount = 0,
        )

        val refreshResult = mediator.load(LoadType.REFRESH, emptyState)
        assertTrue(refreshResult is RemoteMediator.MediatorResult.Success)
        assertFalse((refreshResult as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
        assertEquals(50, database.albumDao().countByServer(serverA.value))

        val keyAfterRefresh = database.remoteKeyDao().getKey(
            serverId = serverA.value,
            listType = AlbumListType.NEWEST.name,
            filterKey = AlbumRemoteMediator.buildFilterKey(null, null),
        )
        assertEquals(50, keyAfterRefresh?.nextOffset)
        assertEquals(false, keyAfterRefresh?.endOfPaginationReached)

        val appendResult = mediator.load(LoadType.APPEND, emptyState)
        assertTrue(appendResult is RemoteMediator.MediatorResult.Success)
        assertTrue((appendResult as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
        assertEquals(75, database.albumDao().countByServer(serverA.value))

        val pagingSource = database.albumDao().pagingSourceForList(
            serverId = serverA.value,
            listType = AlbumListType.NEWEST.name,
            filterKey = AlbumRemoteMediator.buildFilterKey(null, null),
        )
        val loadResult = pagingSource.load(
            androidx.paging.PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 100,
                placeholdersEnabled = false,
            ),
        )
        assertTrue(loadResult is androidx.paging.PagingSource.LoadResult.Page)
        val loadedAlbums = (loadResult as androidx.paging.PagingSource.LoadResult.Page).data.map { it.toDomain() }
        assertEquals(75, loadedAlbums.size)
        assertEquals("alb-1", loadedAlbums.first().id)
        assertEquals("alb-75", loadedAlbums.last().id)
        assertEquals("Artist #75", loadedAlbums.last().albumArtists.single().name)
    }

    private class FakeSubsonicApiClient : SourceRegistry {
        var albumCatalog: List<Album> = emptyList()
        var playlists: ImmutableList<Playlist> = persistentListOf()
        var playlistDetail: PlaylistWithSongs? = null
        var playlistDetailRequests = 0
        var shouldFailSearch: Boolean = false

        private val caps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsFullCatalogSync = true,
            supportsSearch = true,
            supportsUserPlaylists = true,
            supportsMusicFolders = true,
            supportsGenres = true,
        )

        private fun sourceFor(targetId: ServerId): MusicSource = object : MusicSource {
            override val serverId: ServerId = targetId
            override val displayName: String = targetId.value
            override val capabilities: SourceCapabilities = caps

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null

            override suspend fun syncCatalogPage(request: CatalogSyncPageRequest): Result<CatalogSyncPageResult> =
                runCatching {
                    val offset = request.cursor?.toIntOrNull() ?: 0
                    val size = request.limit
                    when (request.scope) {
                        CatalogSyncScope.ALBUM_LIST, CatalogSyncScope.ALBUMS -> {
                            val page = if (offset >= albumCatalog.size) {
                                persistentListOf()
                            } else {
                                albumCatalog.subList(offset, minOf(offset + size, albumCatalog.size)).toImmutableList()
                            }
                            CatalogSyncPageResult(scope = request.scope, albums = page, isEnd = page.size < size)
                        }
                        CatalogSyncScope.PLAYLISTS -> {
                            CatalogSyncPageResult(scope = request.scope, playlists = playlists, isEnd = true)
                        }
                        CatalogSyncScope.STARRED -> {
                            CatalogSyncPageResult(scope = request.scope, starred = StarredItems(), isEnd = true)
                        }
                        else -> CatalogSyncPageResult(scope = request.scope, isEnd = true)
                    }
                }

            override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> = runCatching {
                val found = albumCatalog.first { it.id == album.id }
                PluginAlbumDetail(album = found, page = PluginCatalogPage(items = persistentListOf(), isEnd = true))
            }

            override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> =
                Result.success(
                    PluginArtistDetail(
                        artist = Artist(id = artist.id, serverId = targetId, name = "Artist"),
                        albums = PluginCatalogPage(items = persistentListOf(), isEnd = true),
                    ),
                )

            override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                Result.success(PluginUserPlaylistsPage(created = playlists, isEnd = true))

            override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
                runCatching {
                    playlistDetailRequests++
                    val detail = requireNotNull(playlistDetail) { "No fake playlist configured" }
                    PluginPlaylistDetail(
                        playlist = detail.playlist,
                        page = PluginCatalogPage(items = detail.songs, isEnd = true),
                    )
                }

            override suspend fun search(
                query: String,
                type: PluginSearchType,
                page: Int,
            ): Result<PluginSearchResult> = runCatching {
                if (shouldFailSearch) throw IOException("Simulated network offline")
                PluginSearchResult(query = query, type = type, page = page, isEnd = true)
            }
        }

        private val _sources = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf())
        override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

        override fun getSource(serverId: ServerId): MusicSource? =
            if (serverId.isLocalFolderId) null else sourceFor(serverId)

        override fun capabilitiesFor(serverId: ServerId): SourceCapabilities? =
            if (serverId.isLocalFolderId) SourceCapabilities.LOCAL_FOLDER_DEFAULT else caps

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}
