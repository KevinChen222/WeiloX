package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSourceProbeViewModelTest {

    private val srv = ServerId("srv-probe")
    private val sampleSong = Song(
        id = "song-m4a",
        serverId = srv,
        title = "Hi-Res Track",
        displayArtist = "Artist",
        suffix = "m4a",
        contentType = "audio/mp4",
        path = "/music/hi-res.m4a",
        sizeBytes = 48_000_000L,
    )
    private val alacTracks = listOf(
        AudioTrackInfo(codec = AudioCodec.ALAC, bitDepth = 24, sampleRateHz = 96_000),
    )

    @Test
    fun `empty transient failure is not cached so subsequent retry succeeds and caches valid result`() = runBlocking {
        val otherCache = FakeOtherCacheRepository()
        val fetchCount = AtomicInteger(0)
        var networkHealthy = false

        val vm = PlayerSourceProbeViewModel(
            fetchTracks = { _, _ ->
                fetchCount.incrementAndGet()
                if (networkHealthy) alacTracks else emptyList()
            },
            otherCacheRepository = otherCache,
        )

        // First probe fails transiently and returns emptyList()
        val first = vm.tracks(sampleSong, offlineMode = false)
        assertTrue(first.isEmpty())
        assertNull("Empty probe must not populate in-memory cache", vm.cachedTracks(sampleSong, offlineMode = false))
        assertEquals(1, fetchCount.get())

        // Network recovers: next probe is NOT shadowed and returns valid tracks
        networkHealthy = true
        val second = vm.tracks(sampleSong, offlineMode = false)
        assertEquals(alacTracks, second)
        assertEquals(alacTracks, vm.cachedTracks(sampleSong, offlineMode = false))
        assertEquals(2, fetchCount.get())

        // Subsequent open reuses cached non-empty result with 0 extra fetches
        val third = vm.tracks(sampleSong, offlineMode = false)
        assertEquals(alacTracks, third)
        assertEquals(2, fetchCount.get())
    }

    @Test
    fun `offline mode probe before download completion does not shadow local probe after download finishes`() = runBlocking {
        val otherCache = FakeOtherCacheRepository()
        val fetchCount = AtomicInteger(0)
        var offlineFileCompleted = false

        val vm = PlayerSourceProbeViewModel(
            fetchTracks = { _, offlineMode ->
                fetchCount.incrementAndGet()
                if (offlineMode && !offlineFileCompleted) emptyList() else alacTracks
            },
            otherCacheRepository = otherCache,
        )

        // Before download completes: offline probe returns empty and must not stick
        assertTrue(vm.tracks(sampleSong, offlineMode = true).isEmpty())
        assertNull(vm.cachedTracks(sampleSong, offlineMode = true))
        assertEquals(1, fetchCount.get())

        // Offline original file finishes downloading: reopening in offline mode probes locally and succeeds
        offlineFileCompleted = true
        val afterDownload = vm.tracks(sampleSong, offlineMode = true)
        assertEquals(alacTracks, afterDownload)
        assertEquals(alacTracks, vm.cachedTracks(sampleSong, offlineMode = true))
        assertEquals(2, fetchCount.get())
    }

    @Test
    fun `clearing other cache invalidates remembered tracks and rejects stale in-flight write-back`() = runBlocking {
        val otherCache = FakeOtherCacheRepository()
        val fetchCount = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var blockNext = false

        val vm = PlayerSourceProbeViewModel(
            fetchTracks = { _, _ ->
                fetchCount.incrementAndGet()
                if (blockNext) {
                    started.complete(Unit)
                    release.await()
                }
                alacTracks
            },
            otherCacheRepository = otherCache,
        )

        // Populate cache in generation 0
        assertEquals(alacTracks, vm.tracks(sampleSong, offlineMode = false))
        assertEquals(alacTracks, vm.cachedTracks(sampleSong, offlineMode = false))
        assertEquals(1, fetchCount.get())

        // Clear other cache -> generation advances -> cachedTracks immediately invalidated
        otherCache.clearRemoteOtherCache(null)
        assertNull(vm.cachedTracks(sampleSong, offlineMode = false))

        // Start a probe in generation 1, then clear again while probe is in flight
        blockNext = true
        val inFlight = async { vm.tracks(sampleSong, offlineMode = false) }
        withTimeout(3_000L) { started.await() }
        otherCache.clearRemoteOtherCache(null)
        release.complete(Unit)
        assertEquals(alacTracks, withTimeout(3_000L) { inFlight.await() })

        // Stale in-flight result from generation 1 must NOT be stored into generation 2
        assertNull(vm.cachedTracks(sampleSong, offlineMode = false))

        // Next call probes cleanly in generation 2 and caches
        blockNext = false
        assertEquals(alacTracks, vm.tracks(sampleSong, offlineMode = false))
        assertEquals(alacTracks, vm.cachedTracks(sampleSong, offlineMode = false))
        assertEquals(3, fetchCount.get())
    }

    private class FakeOtherCacheRepository : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        override fun currentGeneration(): Long = _clearGeneration.value
        override suspend fun isFresh(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ): Boolean = false

        override suspend fun markValidated(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
            completeness: CacheCompleteness,
            etag: String?,
            approxBytes: Long,
            expectedGeneration: Long?,
        ) = Unit

        override suspend fun markAttemptFailed(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
            retryAfterMs: Long,
        ) = Unit

        override suspend fun touchAccessed(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ) = Unit

        override suspend fun invalidate(
            serverId: ServerId,
            kind: CacheResourceKind?,
            resourceId: String?,
        ) = Unit

        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?): DatabaseOtherCacheBytes =
            DatabaseOtherCacheBytes()

        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long {
            _clearGeneration.value += 1L
            return 0L
        }

        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }
}
