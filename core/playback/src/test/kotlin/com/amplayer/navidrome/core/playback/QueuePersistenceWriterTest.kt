package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class QueuePersistenceWriterTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun snapshotAThenSnapshotB_whileASuspended_coldRestoreSeesB() = runTest {
        val saveAGate = CompletableDeferred<Unit>()
        val saveAEntered = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { callIndex, _, _ ->
                if (callIndex == 1) {
                    saveAEntered.complete(Unit)
                    saveAGate.await()
                }
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { _, error -> throw AssertionError("Unexpected persistence error", error) },
        )

        val snapshotA = snapshot(
            serverId = serverA,
            songIds = listOf("a1", "a2", "a3"),
            currentIndex = 1,
            positionMs = 15_000L,
            sourceTitle = "Album A",
        )
        val snapshotB = snapshot(
            serverId = serverA,
            songIds = listOf("b1", "b2"),
            currentIndex = 0,
            positionMs = 0L,
            sourceTitle = "Album B",
            repeatMode = RepeatMode.ALL,
        )

        writer.enqueueSnapshot(serverA, snapshotA)
        runCurrent()
        assertTrue(saveAEntered.isCompleted)
        assertEquals(1, repo.saveCalls)

        writer.enqueueSnapshot(serverA, snapshotB)
        runCurrent()
        assertEquals(1, repo.saveCalls)

        saveAGate.complete(Unit)
        val restored = writer.loadQueueSnapshot(serverA)

        assertEquals(listOf("save:srv-a:a1,a2,a3", "save:srv-a:b1,b2", "load:srv-a"), repo.events)
        assertEquals(snapshotB, restored)
    }

    @Test
    fun oldPositionOfAEnqueuedBeforeSnapshotB_cannotOverwriteBIndexOrPosition() = runTest {
        val saveAGate = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { callIndex, _, _ ->
                if (callIndex == 1) saveAGate.await()
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { _, error -> throw AssertionError("Unexpected persistence error", error) },
        )

        val snapshotA = snapshot(
            serverId = serverA,
            songIds = listOf("a0", "a1", "a2", "a3", "a4", "a5"),
            currentIndex = 5,
            positionMs = 10_000L,
            sourceTitle = "Long Album A",
        )
        val snapshotB = snapshot(
            serverId = serverA,
            songIds = listOf("b0", "b1"),
            currentIndex = 0,
            positionMs = 0L,
            sourceTitle = "Short Album B",
        )

        writer.enqueueSnapshot(serverA, snapshotA)
        runCurrent()
        writer.enqueuePosition(serverA, currentIndex = 5, positionMs = 90_000L)
        writer.enqueueSnapshot(serverA, snapshotB)
        runCurrent()

        saveAGate.complete(Unit)
        val restored = writer.loadQueueSnapshot(serverA)

        assertEquals(
            listOf(
                "save:srv-a:a0,a1,a2,a3,a4,a5",
                "pos:srv-a:5:90000",
                "save:srv-a:b0,b1",
                "load:srv-a",
            ),
            repo.events,
        )
        assertNotNull(restored)
        assertEquals(listOf("b0", "b1"), restored!!.items.map { it.song.id })
        assertEquals(0, restored.currentIndex)
        assertEquals(0L, restored.positionMs)
    }

    @Test
    fun rapidServerSwitchAtoBtoA_loadWaitsForQueuedWritesAndIsolatesServers() = runTest {
        val saveAGate = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { callIndex, _, _ ->
                if (callIndex == 1) saveAGate.await()
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { _, error -> throw AssertionError("Unexpected persistence error", error) },
        )

        val snapshotA = snapshot(
            serverId = serverA,
            songIds = listOf("s1", "s2"),
            currentIndex = 0,
            positionMs = 5_000L,
            sourceTitle = "Server A Queue",
        )
        val snapshotB = snapshot(
            serverId = serverB,
            songIds = listOf("s1"),
            currentIndex = 0,
            positionMs = 1_000L,
            sourceTitle = "Server B Queue",
        )

        writer.enqueueSnapshot(serverA, snapshotA)
        writer.enqueuePosition(serverA, currentIndex = 1, positionMs = 42_000L)
        writer.enqueueSnapshot(serverB, snapshotB)
        writer.enqueuePosition(serverB, currentIndex = 0, positionMs = 12_345L)
        runCurrent()

        val deferredRestoreA = async { writer.loadQueueSnapshot(serverA) }
        runCurrent()
        assertFalse("Load must wait behind queued writes", deferredRestoreA.isCompleted)

        saveAGate.complete(Unit)
        val restoredA = deferredRestoreA.await()
        val restoredB = writer.loadQueueSnapshot(serverB)

        assertNotNull(restoredA)
        assertEquals(listOf("s1", "s2"), restoredA!!.items.map { it.song.id })
        assertEquals(1, restoredA.currentIndex)
        assertEquals(42_000L, restoredA.positionMs)
        assertEquals("Server A Queue", restoredA.sourceContext?.title)

        assertNotNull(restoredB)
        assertEquals(listOf("s1"), restoredB!!.items.map { it.song.id })
        assertEquals(0, restoredB.currentIndex)
        assertEquals(12_345L, restoredB.positionMs)
        assertEquals("Server B Queue", restoredB.sourceContext?.title)
    }

    @Test
    fun detachFlushSequence_persistsFinalPositionAfterSnapshot() = runTest {
        val saveGate = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { callIndex, _, _ ->
                if (callIndex == 1) saveGate.await()
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { _, error -> throw AssertionError("Unexpected persistence error", error) },
        )

        val initial = snapshot(
            serverId = serverA,
            songIds = listOf("track-1", "track-2"),
            currentIndex = 0,
            positionMs = 0L,
            sourceTitle = "Detach Test",
        )
        writer.enqueueSnapshot(serverA, initial)
        runCurrent()
        writer.enqueuePosition(serverA, currentIndex = 0, positionMs = 77_777L)

        saveGate.complete(Unit)
        writer.awaitIdle()

        val restored = repo.loadQueueSnapshot(serverA)
        assertNotNull(restored)
        assertEquals(0, restored!!.currentIndex)
        assertEquals(77_777L, restored.positionMs)
        assertEquals(listOf("track-1", "track-2"), restored.items.map { it.song.id })
    }

    @Test
    fun singleWriteFailure_reportsDiagnosticErrorAndAllowsSubsequentWritesToSucceed() = runTest {
        val errors = mutableListOf<Pair<String, Throwable>>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { callIndex, _, _ ->
                if (callIndex == 1) throw IOException("SQLite disk full")
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { op, error -> errors += op to error },
        )

        val failedSnapshot = snapshot(serverA, listOf("bad-1"), currentIndex = 0, positionMs = 0L)
        val healthySnapshot = snapshot(serverA, listOf("ok-1", "ok-2"), currentIndex = 0, positionMs = 0L)

        writer.enqueueSnapshot(serverA, failedSnapshot)
        writer.enqueueSnapshot(serverA, healthySnapshot)
        writer.enqueuePosition(serverA, currentIndex = 1, positionMs = 33_000L)

        val restored = writer.loadQueueSnapshot(serverA)

        assertEquals(1, errors.size)
        assertEquals("saveQueueSnapshot(srv-a)", errors.single().first)
        assertTrue(errors.single().second is IOException)
        assertNotNull(restored)
        assertEquals(listOf("ok-1", "ok-2"), restored!!.items.map { it.song.id })
        assertEquals(1, restored.currentIndex)
        assertEquals(33_000L, restored.positionMs)
    }

    @Test
    fun cancellingWriterScope_terminatesConsumerAndCancelsPendingAndFutureLoads() = runTest {
        val saveGate = CompletableDeferred<Unit>()
        val saveEntered = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { _, _, _ ->
                saveEntered.complete(Unit)
                saveGate.await()
            },
        )
        val writerScope = CoroutineScope(coroutineContext + SupervisorJob())
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = writerScope,
            onError = { _, error -> throw AssertionError("Cancellation must not be reported as write error", error) },
        )

        writer.enqueueSnapshot(serverA, snapshot(serverA, listOf("s1"), currentIndex = 0, positionMs = 0L))
        runCurrent()
        assertTrue(saveEntered.isCompleted)

        val pendingLoad = async { runCatching { writer.loadQueueSnapshot(serverA) } }
        val pendingIdle = async { runCatching { writer.awaitIdle() } }
        runCurrent()
        assertFalse(pendingLoad.isCompleted)
        assertFalse(pendingIdle.isCompleted)

        writerScope.cancel()
        runCurrent()

        assertTrue(pendingLoad.await().exceptionOrNull() is CancellationException)
        assertTrue(pendingIdle.await().exceptionOrNull() is CancellationException)
        assertTrue(runCatching { writer.loadQueueSnapshot(serverA) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { writer.awaitIdle() }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun blockedWrite_coalescesSameServerPositionsWithinSegmentsWhilePreservingSnapshotsReadsAndBarriers() = runTest {
        val saveGate = CompletableDeferred<Unit>()
        val saveEntered = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { callIndex, _, _ ->
                if (callIndex == 1) {
                    saveEntered.complete(Unit)
                    saveGate.await()
                }
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { _, error -> throw AssertionError("Unexpected persistence error", error) },
        )

        val snapA1 = snapshot(serverA, listOf("a1", "a2"), currentIndex = 0, positionMs = 0L, sourceTitle = "A1")
        val snapB1 = snapshot(serverB, listOf("b1"), currentIndex = 0, positionMs = 0L, sourceTitle = "B1")
        val snapA2 = snapshot(serverA, listOf("a3", "a4"), currentIndex = 0, positionMs = 0L, sourceTitle = "A2")

        writer.enqueueSnapshot(serverA, snapA1)
        runCurrent()
        assertTrue(saveEntered.isCompleted)

        // Burst of position updates while the first write is blocked: A and B each coalesce within their segment.
        writer.enqueuePosition(serverA, currentIndex = 0, positionMs = 1_000L)
        writer.enqueuePosition(serverA, currentIndex = 0, positionMs = 2_000L)
        writer.enqueuePosition(serverA, currentIndex = 1, positionMs = 3_000L)
        writer.enqueueSnapshot(serverB, snapB1)
        writer.enqueuePosition(serverB, currentIndex = 0, positionMs = 500L)
        writer.enqueuePosition(serverB, currentIndex = 0, positionMs = 900L)
        writer.enqueuePosition(serverA, currentIndex = 1, positionMs = 4_500L)

        // LoadSnapshot splits A's coalescing segment so it observes 4_500L, not later updates.
        val midLoadA = async { writer.loadQueueSnapshot(serverA) }
        runCurrent()
        writer.enqueuePosition(serverA, currentIndex = 1, positionMs = 6_000L)
        writer.enqueuePosition(serverA, currentIndex = 1, positionMs = 7_500L)

        // SaveSnapshot starts a new queue version for A.
        writer.enqueueSnapshot(serverA, snapA2)
        writer.enqueuePosition(serverA, currentIndex = 0, positionMs = 100L)
        writer.enqueuePosition(serverA, currentIndex = 0, positionMs = 250L)

        // Barrier splits the segment again so subsequent updates happen strictly after awaitIdle().
        val barrier = async { writer.awaitIdle() }
        runCurrent()
        writer.enqueuePosition(serverA, currentIndex = 0, positionMs = 500L)
        runCurrent()

        saveGate.complete(Unit)
        val observedMidA = midLoadA.await()
        barrier.await()
        val finalA = writer.loadQueueSnapshot(serverA)
        val finalB = writer.loadQueueSnapshot(serverB)

        assertEquals(
            listOf(
                "save:srv-a:a1,a2",
                "pos:srv-a:1:4500",
                "save:srv-b:b1",
                "pos:srv-b:0:900",
                "load:srv-a",
                "pos:srv-a:1:7500",
                "save:srv-a:a3,a4",
                "pos:srv-a:0:250",
                "pos:srv-a:0:500",
                "load:srv-a",
                "load:srv-b",
            ),
            repo.events,
        )
        assertNotNull(observedMidA)
        assertEquals(listOf("a1", "a2"), observedMidA!!.items.map { it.song.id })
        assertEquals(1, observedMidA.currentIndex)
        assertEquals(4_500L, observedMidA.positionMs)

        assertNotNull(finalA)
        assertEquals(listOf("a3", "a4"), finalA!!.items.map { it.song.id })
        assertEquals(0, finalA.currentIndex)
        assertEquals(500L, finalA.positionMs)

        assertNotNull(finalB)
        assertEquals(900L, finalB!!.positionMs)
    }

    @Test
    fun cancelledPendingLoad_isSkippedBeforeHittingRepository() = runTest {
        val saveGate = CompletableDeferred<Unit>()
        val saveEntered = CompletableDeferred<Unit>()
        val repo = FakePlaybackPersistenceRepository(
            onSave = { _, _, _ ->
                saveEntered.complete(Unit)
                saveGate.await()
            },
        )
        val writer = QueuePersistenceWriter(
            repository = repo,
            scope = backgroundScope,
            onError = { _, error -> throw AssertionError("Unexpected persistence error", error) },
        )

        writer.enqueueSnapshot(serverA, snapshot(serverA, listOf("s1"), currentIndex = 0, positionMs = 0L))
        runCurrent()
        assertTrue(saveEntered.isCompleted)

        val cancelledLoad = launch { writer.loadQueueSnapshot(serverA) }
        runCurrent()
        cancelledLoad.cancel()
        runCurrent()

        saveGate.complete(Unit)
        writer.awaitIdle()

        assertEquals(listOf("save:srv-a:s1"), repo.events)
    }

    private fun snapshot(
        serverId: ServerId,
        songIds: List<String>,
        currentIndex: Int,
        positionMs: Long,
        sourceTitle: String = "Queue",
        repeatMode: RepeatMode = RepeatMode.OFF,
    ): PlaybackQueueSnapshot {
        val items = songIds.mapIndexed { idx, id ->
            val section = when {
                idx < currentIndex -> QueueSection.HISTORY
                idx == currentIndex -> QueueSection.CURRENT
                else -> QueueSection.CONTINUATION
            }
            PlaybackQueueItem(
                queueItemId = "${serverId.value}-$id-$idx",
                song = Song(
                    id = id,
                    serverId = serverId,
                    title = "Song $id",
                    albumId = "alb-$id",
                    albumTitle = sourceTitle,
                    displayArtist = "Artist",
                    durationMs = 180_000L,
                ),
                section = section,
                originalIndex = idx,
                addedAtEpochMs = 1_700_000_000_000L + idx,
            )
        }.toImmutableList()

        return PlaybackQueueSnapshot(
            items = items,
            currentIndex = currentIndex,
            positionMs = positionMs,
            repeatMode = repeatMode,
            sourceContext = QueueSourceContext(title = sourceTitle, type = QueueSourceType.ALBUM, sourceId = "src"),
        )
    }

    private class FakePlaybackPersistenceRepository(
        private val onSave: suspend (callIndex: Int, serverId: ServerId, snapshot: PlaybackQueueSnapshot) -> Unit = { _, _, _ -> },
        private val onUpdatePosition: suspend (serverId: ServerId, currentIndex: Int, positionMs: Long) -> Unit = { _, _, _ -> },
    ) : PlaybackPersistenceRepository {

        private data class StoredQueue(
            val snapshot: PlaybackQueueSnapshot,
            val currentIndex: Int,
            val positionMs: Long,
        )

        private val storage = LinkedHashMap<ServerId, StoredQueue>()
        val events = mutableListOf<String>()
        var saveCalls: Int = 0
            private set

        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) {
            val callIndex = ++saveCalls
            events += "save:${serverId.value}:${snapshot.items.joinToString(",") { it.song.id }}"
            onSave(callIndex, serverId, snapshot)
            storage[serverId] = StoredQueue(
                snapshot = snapshot,
                currentIndex = snapshot.currentIndex,
                positionMs = snapshot.positionMs,
            )
        }

        override suspend fun updatePlaybackPosition(
            serverId: ServerId,
            currentIndex: Int,
            positionMs: Long,
        ) {
            events += "pos:${serverId.value}:$currentIndex:$positionMs"
            onUpdatePosition(serverId, currentIndex, positionMs)
            val existing = storage[serverId] ?: return
            storage[serverId] = existing.copy(
                currentIndex = currentIndex.coerceAtLeast(-1),
                positionMs = positionMs.coerceAtLeast(0L),
            )
        }

        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? {
            events += "load:${serverId.value}"
            val stored = storage[serverId] ?: return null
            val safeIndex = if (stored.snapshot.items.isEmpty()) {
                -1
            } else {
                stored.currentIndex.coerceIn(-1, stored.snapshot.items.lastIndex)
            }
            return stored.snapshot.copy(
                currentIndex = safeIndex,
                positionMs = stored.positionMs.coerceAtLeast(0L),
            )
        }

        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit

        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = emptyFlow()

        override suspend fun setSongStarredLocal(
            serverId: ServerId,
            songId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) = Unit
    }
}
