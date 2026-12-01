package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ScrobbleReporterTest {
    private val serverId = ServerId("remote")

    @Test
    fun concurrentSubmissionsPersistBeforeWakeupEvenWhenWorkerAcknowledgesImmediately() = runTest {
        val outbox = InMemorySyncMutationRepository()
        val started = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        var writes = 0
        val repository = object : SyncMutationRepository by outbox {
            override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long {
                writes++
                started.complete(Unit)
                unblock.await()
                return outbox.enqueueScrobble(serverId, songId, playedAtEpochMs)
            }
        }
        var wakeups = 0
        val logs = mutableListOf<String>()
        val reporter = ScrobbleReporter(repository, {
            wakeups++
            // Simulate the worker winning the race after the commit, before the next submit runs.
            assertEquals(listOf(42L), outbox.scrobbles.map { it.playedAtEpochMs })
            outbox.scrobbles.clear()
        }, ScrobbleDiagnostics { logs += it })

        val first = async { reporter.submit(serverId, "qualified", 42L) }
        started.await()
        val duplicates = List(5) { async { reporter.submit(serverId, "qualified", 42L) } }
        assertEquals(0, wakeups)
        unblock.complete(Unit)
        (duplicates + first).awaitAll()
        assertEquals(1, writes)
        assertEquals(1, wakeups)
        assertEquals(listOf("outbox_queued items=1"), logs)
    }

    @Test
    fun failingRoomWriteRetriesAndCommitSurvivesMissingWakeup() = runTest {
        val outbox = InMemorySyncMutationRepository()
        var writes = 0
        val repository = object : SyncMutationRepository by outbox {
            override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long {
                if (++writes == 1) throw IOException("temporary store failure")
                return outbox.enqueueScrobble(serverId, songId, playedAtEpochMs)
            }
        }
        var wakeups = 0
        val reporter = ScrobbleReporter(repository, {
            wakeups++
            throw IllegalStateException("temporary scheduler failure")
        })

        reporter.submit(serverId, "qualified", 42L)
        reporter.submit(ServerId("${ServerId.LOCAL_PREFIX}local"), "local", 60L)
        assertEquals(2, writes)
        assertEquals(1, wakeups)
        assertEquals(1_000L, testScheduler.currentTime)
        assertEquals(serverId, outbox.scrobbles.single().serverId)
        assertTrue(outbox.scrobbles.all { it.songId == "qualified" })
    }
}
