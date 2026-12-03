package com.amplayer.navidrome.core.database.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomPlaybackPersistenceRepositoryAndroidTest {

    private lateinit var database: AmPlayerDatabase
    private lateinit var repository: RoomPlaybackPersistenceRepository

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AmPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = RoomPlaybackPersistenceRepository(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun overwriteSnapshotAWithB_coldRestoreReturnsExactBSongsIndexPositionAndSections() = runBlocking {
        val snapshotA = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("qa-0", song(serverA, "a1", "Alpha 1"), QueueSection.HISTORY, 0),
                queueItem("qa-1", song(serverA, "a2", "Alpha 2"), QueueSection.CURRENT, 1),
                queueItem("qa-2", song(serverA, "a3", "Alpha 3"), QueueSection.CONTINUATION, 2),
            ).toImmutableList(),
            currentIndex = 1,
            positionMs = 45_000L,
            repeatMode = RepeatMode.ALL,
            isShuffleEnabled = true,
            isAutoplayEnabled = true,
            sourceContext = QueueSourceContext("Album A", QueueSourceType.ALBUM, "alb-a"),
        )
        val snapshotB = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("qb-0", song(serverA, "b1", "Beta 1"), QueueSection.CURRENT, 0),
                queueItem("qb-1", song(serverA, "b2", "Beta 2"), QueueSection.UP_NEXT_PRIORITY, 1),
            ).toImmutableList(),
            currentIndex = 0,
            positionMs = 1_250L,
            repeatMode = RepeatMode.ONE,
            isShuffleEnabled = false,
            isAutoplayEnabled = false,
            sourceContext = QueueSourceContext("Playlist B", QueueSourceType.PLAYLIST, "pl-b"),
        )

        repository.saveQueueSnapshot(serverA, snapshotA)
        repository.saveQueueSnapshot(serverA, snapshotB)

        val restored = repository.loadQueueSnapshot(serverA)
        assertNotNull(restored)
        assertEquals(listOf("b1", "b2"), restored!!.items.map { it.song.id })
        assertEquals(listOf("qb-0", "qb-1"), restored.items.map { it.queueItemId })
        assertEquals(listOf(QueueSection.CURRENT, QueueSection.UP_NEXT_PRIORITY), restored.items.map { it.section })
        assertEquals(0, restored.currentIndex)
        assertEquals(1_250L, restored.positionMs)
        assertEquals(RepeatMode.ONE, restored.repeatMode)
        assertFalse(restored.isShuffleEnabled)
        assertFalse(restored.isAutoplayEnabled)
        assertEquals(QueueSourceContext("Playlist B", QueueSourceType.PLAYLIST, "pl-b"), restored.sourceContext)
    }

    @Test
    fun updatePlaybackPosition_updatesIndexAndPositionWithoutLosingQueueItems() = runBlocking {
        val snapshot = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("q-0", song(serverA, "s1", "Track 1"), QueueSection.CURRENT, 0),
                queueItem("q-1", song(serverA, "s2", "Track 2"), QueueSection.UP_NEXT_PRIORITY, 1),
                queueItem("q-2", song(serverA, "s3", "Track 3"), QueueSection.CONTINUATION, 2),
            ).toImmutableList(),
            currentIndex = 0,
            positionMs = 0L,
            repeatMode = RepeatMode.OFF,
        )
        repository.saveQueueSnapshot(serverA, snapshot)
        repository.updatePlaybackPosition(serverA, currentIndex = 2, positionMs = 123_456L)

        val restored = repository.loadQueueSnapshot(serverA)
        assertNotNull(restored)
        assertEquals(listOf("s1", "s2", "s3"), restored!!.items.map { it.song.id })
        assertEquals(listOf("q-0", "q-1", "q-2"), restored.items.map { it.queueItemId })
        assertEquals(2, restored.currentIndex)
        assertEquals(123_456L, restored.positionMs)

        repository.updatePlaybackPosition(serverA, currentIndex = -5, positionMs = -200L)
        val clamped = repository.loadQueueSnapshot(serverA)
        assertNotNull(clamped)
        assertEquals(-1, clamped!!.currentIndex)
        assertEquals(0L, clamped.positionMs)
    }

    @Test
    fun multiServerIsolation_savingAndUpdatingServerBDoesNotAlterServerA() = runBlocking {
        val snapshotA = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("a-0", song(serverA, "shared-id", "Server A Song"), QueueSection.CURRENT, 0),
                queueItem("a-1", song(serverA, "a-only", "Server A Second"), QueueSection.CONTINUATION, 1),
            ).toImmutableList(),
            currentIndex = 0,
            positionMs = 31_000L,
            sourceContext = QueueSourceContext("Server A", QueueSourceType.ALBUM, "alb-a"),
        )
        val snapshotB = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("b-0", song(serverB, "shared-id", "Server B Song"), QueueSection.CURRENT, 0),
            ).toImmutableList(),
            currentIndex = 0,
            positionMs = 4_000L,
            sourceContext = QueueSourceContext("Server B", QueueSourceType.PLAYLIST, "pl-b"),
        )

        repository.saveQueueSnapshot(serverA, snapshotA)
        repository.saveQueueSnapshot(serverB, snapshotB)
        repository.updatePlaybackPosition(serverB, currentIndex = 0, positionMs = 88_000L)

        val restoredA = repository.loadQueueSnapshot(serverA)
        val restoredB = repository.loadQueueSnapshot(serverB)

        assertNotNull(restoredA)
        assertEquals(listOf("Server A Song", "Server A Second"), restoredA!!.items.map { it.song.title })
        assertEquals(0, restoredA.currentIndex)
        assertEquals(31_000L, restoredA.positionMs)
        assertEquals("Server A", restoredA.sourceContext?.title)

        assertNotNull(restoredB)
        assertEquals(listOf("Server B Song"), restoredB!!.items.map { it.song.title })
        assertEquals(0, restoredB.currentIndex)
        assertEquals(88_000L, restoredB.positionMs)
        assertEquals("Server B", restoredB.sourceContext?.title)
    }

    @Test
    fun sequentialWritesAndAtomicLoad_preserveAutoAdvanceSectionsAndEmptyClear() = runBlocking {
        assertNull(repository.loadQueueSnapshot(serverA))

        val initial = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("q-0", song(serverA, "s1", "One"), QueueSection.CURRENT, 0),
                queueItem("q-1", song(serverA, "s2", "Two"), QueueSection.CONTINUATION, 1),
            ).toImmutableList(),
            currentIndex = 0,
            positionMs = 0L,
        )
        val advanced = PlaybackQueueSnapshot(
            items = listOf(
                queueItem("q-0", song(serverA, "s1", "One"), QueueSection.HISTORY, 0),
                queueItem("q-1", song(serverA, "s2", "Two"), QueueSection.CURRENT, 1),
            ).toImmutableList(),
            currentIndex = 1,
            positionMs = 0L,
        )

        repository.saveQueueSnapshot(serverA, initial)
        repository.updatePlaybackPosition(serverA, currentIndex = 0, positionMs = 179_000L)
        repository.saveQueueSnapshot(serverA, advanced)
        repository.updatePlaybackPosition(serverA, currentIndex = 1, positionMs = 22_500L)

        val restored = repository.loadQueueSnapshot(serverA)
        assertNotNull(restored)
        assertEquals(1, restored!!.currentIndex)
        assertEquals(22_500L, restored.positionMs)
        assertEquals(listOf(QueueSection.HISTORY, QueueSection.CURRENT), restored.items.map { it.section })

        repository.saveQueueSnapshot(
            serverA,
            PlaybackQueueSnapshot(items = persistentListOf(), currentIndex = -1, positionMs = 0L),
        )
        val cleared = repository.loadQueueSnapshot(serverA)
        assertNotNull(cleared)
        assertTrue(cleared!!.items.isEmpty())
        assertEquals(-1, cleared.currentIndex)
        assertEquals(0L, cleared.positionMs)
    }

    @Test
    fun staleQueueSnapshotDoesNotOverwriteRefreshedSongMetadataStarOrCrossRefs() = runBlocking {
        val staleSong = Song(
            id = "s-owned",
            serverId = serverA,
            title = "Original Title",
            albumId = "alb-1",
            albumTitle = "Original Album",
            displayArtist = "Old Artist",
            artists = persistentListOf(ArtistRef("art-old", "Old Artist")),
            albumArtists = persistentListOf(ArtistRef("art-old", "Old Artist")),
            genres = persistentListOf("Old Genre"),
            durationMs = 180_000L,
            playCount = 1L,
            isStarred = false,
            starredAtEpochMs = null,
            composers = persistentListOf("Old Composer"),
        )
        val refreshedSong = staleSong.copy(
            title = "Refreshed Title",
            albumTitle = "Refreshed Album",
            displayArtist = "New Artist",
            artists = persistentListOf(ArtistRef("art-1", "New Artist"), ArtistRef("art-2", "Guest Artist")),
            albumArtists = persistentListOf(ArtistRef("art-1", "New Artist")),
            genres = persistentListOf("Jazz", "Fusion"),
            playCount = 42L,
            isStarred = true,
            starredAtEpochMs = 9_999L,
            composers = persistentListOf("New Composer"),
        )
        upsertCatalogSong(refreshedSong)

        val staleSnapshot = PlaybackQueueSnapshot(
            items = persistentListOf(queueItem("q-stale", staleSong, QueueSection.CURRENT, 0)),
            currentIndex = 0,
            positionMs = 15_000L,
            repeatMode = RepeatMode.ALL,
        )
        repository.saveQueueSnapshot(serverA, staleSnapshot)

        val stored = checkNotNull(database.songDao().getSong(serverA.value, "s-owned")).toDomain()
        assertEquals("Refreshed Title", stored.title)
        assertEquals("Refreshed Album", stored.albumTitle)
        assertTrue(stored.isStarred)
        assertEquals(9_999L, stored.starredAtEpochMs)
        assertEquals(42L, stored.playCount)
        assertEquals(listOf("New Artist", "Guest Artist"), stored.artists.map { it.name })
        assertEquals(listOf("New Artist"), stored.albumArtists.map { it.name })
        assertEquals(listOf("Jazz", "Fusion"), stored.genres)
        assertEquals(listOf("New Composer"), stored.composers)

        val restored = checkNotNull(repository.loadQueueSnapshot(serverA))
        assertEquals(listOf("q-stale"), restored.items.map { it.queueItemId })
        assertEquals(15_000L, restored.positionMs)
        assertEquals(stored, restored.items.single().song)
    }

    @Test
    fun stalePlayHistoryDoesNotOverwriteRefreshedSongAndRemainsQueryable() = runBlocking {
        val staleSong = Song(
            id = "h-owned",
            serverId = serverA,
            title = "Stale History Title",
            displayArtist = "Old Artist",
            artists = persistentListOf(ArtistRef("art-old", "Old Artist")),
            genres = persistentListOf("Pop"),
            isStarred = false,
            starredAtEpochMs = null,
        )
        val refreshedSong = staleSong.copy(
            title = "Refreshed Catalog Title",
            displayArtist = "Fresh Artist",
            artists = persistentListOf(ArtistRef("art-fresh", "Fresh Artist")),
            genres = persistentListOf("Electronic"),
            isStarred = true,
            starredAtEpochMs = 8_888L,
            composers = persistentListOf("Composer X"),
        )
        upsertCatalogSong(refreshedSong)

        repository.recordPlayHistory(staleSong, playedAtEpochMs = 5_000L, durationPlayedMs = 90_000L)

        val stored = checkNotNull(database.songDao().getSong(serverA.value, "h-owned")).toDomain()
        assertEquals("Refreshed Catalog Title", stored.title)
        assertTrue(stored.isStarred)
        assertEquals(8_888L, stored.starredAtEpochMs)
        assertEquals(listOf("Fresh Artist"), stored.artists.map { it.name })
        assertEquals(listOf("Electronic"), stored.genres)
        assertEquals(listOf("Composer X"), stored.composers)

        val recent = repository.observeRecentHistory(serverA, limit = 10).first()
        assertEquals(listOf(stored), recent)
    }

    @Test
    fun missingSongInsertedAtomicallyWithRefsForQueueAndHistory() = runBlocking {
        val existingSong = Song(
            id = "existing-1",
            serverId = serverA,
            title = "Existing Fresh",
            displayArtist = "Catalog Artist",
            artists = persistentListOf(ArtistRef("cat-1", "Catalog Artist")),
            genres = persistentListOf("Indie"),
            isStarred = true,
            starredAtEpochMs = 3_333L,
        )
        upsertCatalogSong(existingSong)

        val missingRadioQueueSong = Song(
            id = "radio-q",
            serverId = serverA,
            title = "Starless",
            displayArtist = "King Crimson",
            artists = persistentListOf(ArtistRef("kc", "King Crimson"), ArtistRef("rf", "Robert Fripp")),
            genres = persistentListOf("Progressive Rock", "Art Rock"),
        )
        val missingRadioHistorySong = Song(
            id = "radio-h",
            serverId = serverA,
            title = "Epitaph",
            displayArtist = "King Crimson",
            artists = persistentListOf(ArtistRef("kc", "King Crimson")),
            genres = persistentListOf("Progressive Rock"),
        )

        repository.saveQueueSnapshot(
            serverA,
            PlaybackQueueSnapshot(
                items = persistentListOf(
                    queueItem("q-0", existingSong.copy(title = "Stale Existing", isStarred = false), QueueSection.CURRENT, 0),
                    queueItem("q-1", missingRadioQueueSong, QueueSection.AUTOPLAY, 1),
                ),
                currentIndex = 0,
                positionMs = 10_000L,
            ),
        )
        repository.recordPlayHistory(missingRadioHistorySong, playedAtEpochMs = 7_000L, durationPlayedMs = 60_000L)

        val restored = checkNotNull(repository.loadQueueSnapshot(serverA))
        assertEquals("Existing Fresh", restored.items[0].song.title)
        assertTrue(restored.items[0].song.isStarred)
        assertEquals("Starless", restored.items[1].song.title)
        assertEquals(listOf("King Crimson", "Robert Fripp"), restored.items[1].song.artists.map { it.name })
        assertEquals(listOf("Progressive Rock", "Art Rock"), restored.items[1].song.genres)

        val history = repository.observeRecentHistory(serverA, limit = 10).first()
        assertEquals(listOf("Epitaph"), history.map { it.title })
        assertEquals(listOf("King Crimson"), history.single().artists.map { it.name })
        assertEquals(listOf("Progressive Rock"), history.single().genres)
    }

    @Test
    fun sameSongIdAcrossTwoServersIsStrictlyIsolated() = runBlocking {
        val serverASong = Song(
            id = "shared-track",
            serverId = serverA,
            title = "Server A Fresh",
            displayArtist = "Artist A",
            artists = persistentListOf(ArtistRef("art-a", "Artist A")),
            genres = persistentListOf("Rock"),
            isStarred = true,
            starredAtEpochMs = 1_234L,
        )
        upsertCatalogSong(serverASong)

        val serverBSong = Song(
            id = "shared-track",
            serverId = serverB,
            title = "Server B Track",
            displayArtist = "Artist B",
            artists = persistentListOf(ArtistRef("art-b", "Artist B")),
            genres = persistentListOf("Ambient"),
            isStarred = false,
        )

        repository.saveQueueSnapshot(
            serverB,
            PlaybackQueueSnapshot(
                items = persistentListOf(queueItem("qb-0", serverBSong, QueueSection.CURRENT, 0)),
                currentIndex = 0,
                positionMs = 4_000L,
            ),
        )
        repository.recordPlayHistory(serverBSong.copy(title = "Server B Stale", isStarred = true), playedAtEpochMs = 2_000L, durationPlayedMs = 30_000L)

        val storedA = checkNotNull(database.songDao().getSong(serverA.value, "shared-track")).toDomain()
        assertEquals("Server A Fresh", storedA.title)
        assertTrue(storedA.isStarred)
        assertEquals(listOf("Artist A"), storedA.artists.map { it.name })
        assertEquals(listOf("Rock"), storedA.genres)

        val restoredB = checkNotNull(repository.loadQueueSnapshot(serverB))
        assertEquals("Server B Track", restoredB.items.single().song.title)
        assertFalse(restoredB.items.single().song.isStarred)
        assertEquals(listOf("Artist B"), restoredB.items.single().song.artists.map { it.name })
        assertEquals(listOf("Ambient"), restoredB.items.single().song.genres)
        assertEquals(listOf("Server B Track"), repository.observeRecentHistory(serverB, 5).first().map { it.title })
    }

    @Test
    fun localCueTracksPreservedAgainstStaleWritesAndColdRestored() = runBlocking {
        val localServer = ServerId("local:cue-room")
        val uri = "content://music/document/primary%3AMusic%2Fimage.flac"
        val refreshedSpan1 = LocalCuePlaybackPath(uri, 0L, 125_500L)
        val staleSpan1 = LocalCuePlaybackPath(uri, 0L, 120_000L)
        val span2 = LocalCuePlaybackPath(uri, 125_500L, null)

        val refreshedCue1 = Song(
            id = "cue-track-1",
            serverId = localServer,
            title = "Movement I (Remastered)",
            displayArtist = "Soloist",
            artists = persistentListOf(ArtistRef("solo", "Soloist"), ArtistRef("orch", "Orchestra")),
            genres = persistentListOf("Classical"),
            isStarred = true,
            starredAtEpochMs = 6_666L,
            path = refreshedSpan1.encode(),
        )
        upsertCatalogSong(refreshedCue1)

        val staleCue1 = refreshedCue1.copy(
            title = "Movement I",
            artists = persistentListOf(),
            genres = persistentListOf(),
            isStarred = false,
            starredAtEpochMs = null,
            path = staleSpan1.encode(),
        )
        val uncachedCue2 = Song(
            id = "cue-track-2",
            serverId = localServer,
            title = "Movement II",
            displayArtist = "Soloist",
            artists = persistentListOf(ArtistRef("solo", "Soloist")),
            genres = persistentListOf("Classical"),
            path = span2.encode(),
        )

        repository.saveQueueSnapshot(
            localServer,
            PlaybackQueueSnapshot(
                items = persistentListOf(
                    queueItem("qc-0", staleCue1, QueueSection.CURRENT, 0),
                    queueItem("qc-1", uncachedCue2, QueueSection.CONTINUATION, 1),
                ),
                currentIndex = 0,
                positionMs = 43_210L,
            ),
        )
        repository.recordPlayHistory(staleCue1, playedAtEpochMs = 9_000L, durationPlayedMs = 43_210L)

        val restored = checkNotNull(repository.loadQueueSnapshot(localServer))
        assertEquals(43_210L, restored.positionMs)
        assertEquals("Movement I (Remastered)", restored.items[0].song.title)
        assertTrue(restored.items[0].song.isStarred)
        assertEquals(listOf("Soloist", "Orchestra"), restored.items[0].song.artists.map { it.name })
        assertEquals(refreshedSpan1, LocalCuePlaybackPath.decode(restored.items[0].song.path))
        assertEquals("Movement II", restored.items[1].song.title)
        assertEquals(span2, LocalCuePlaybackPath.decode(restored.items[1].song.path))
        assertEquals(listOf("Movement I (Remastered)"), repository.observeRecentHistory(localServer, 5).first().map { it.title })
    }

    private suspend fun upsertCatalogSong(song: Song) {
        database.songDao().upsertSongsWithRefs(
            serverId = song.serverId.value,
            songs = listOf(song.toEntity()),
            artistRefs = song.toArtistCrossRefs(),
            genreRefs = song.toGenreCrossRefs(),
        )
    }

    private fun song(serverId: ServerId, id: String, title: String): Song = Song(
        id = id,
        serverId = serverId,
        title = title,
        albumId = "alb-$id",
        albumTitle = "Album",
        displayArtist = "Artist",
        durationMs = 180_000L,
    )

    private fun queueItem(
        queueItemId: String,
        song: Song,
        section: QueueSection,
        originalIndex: Int,
    ): PlaybackQueueItem = PlaybackQueueItem(
        queueItemId = queueItemId,
        song = song,
        section = section,
        originalIndex = originalIndex,
        addedAtEpochMs = 1_700_000_000_000L + originalIndex,
    )
}
