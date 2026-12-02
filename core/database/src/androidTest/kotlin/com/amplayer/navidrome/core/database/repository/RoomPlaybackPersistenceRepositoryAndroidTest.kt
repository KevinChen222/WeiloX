package com.amplayer.navidrome.core.database.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.database.AmPlayerDatabase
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
