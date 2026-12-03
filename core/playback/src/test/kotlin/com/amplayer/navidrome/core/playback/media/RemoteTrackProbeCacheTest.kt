package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTrackProbeCacheTest {
    private val key = ProbeSourceVersion("server", "track", "track.m4a", 100, 200, "m4a", null, null, null, null)
    private val tracks = listOf(AudioTrackInfo(AudioCodec.ALAC))

    @Test fun sharesRangesUntilLastObserverLeavesAndKeysOnSourceVersion() = runTest {
        val cache = RemoteTrackProbeCache(backgroundScope)
        val ready = CompletableDeferred<Unit>()
        var loads = 0
        suspend fun load() = cache.get(key) { loads++; ready.await(); tracks }
        val first = async(start = CoroutineStart.UNDISPATCHED) { load() }
        val other = async(start = CoroutineStart.UNDISPATCHED) { load() }
        first.cancelAndJoin()
        ready.complete(Unit)
        assertEquals(tracks, other.await())
        assertEquals(tracks, load())
        assertEquals(1, loads)
        assertTrue(cache.get(key.copy(size = 101)) { emptyList() }.isEmpty())
    }

    @Test fun cancelsAbandonedRequestAndExpiresNegativeResult() = runTest {
        var now = 0L
        val cache = RemoteTrackProbeCache(backgroundScope, clockMs = { now })
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val request = async {
            cache.get(key) {
                try { started.complete(Unit); awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        started.await()
        request.cancelAndJoin()
        stopped.await()
        assertTrue(cache.get(key) { emptyList() }.isEmpty())
        assertTrue(cache.get(key) { error("negative cache miss") }.isEmpty())
        now = 30_000
        assertEquals(tracks, cache.get(key) { tracks })
    }
}
