package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import com.amplayer.navidrome.ui.player.SongProbeCacheKey
import com.amplayer.navidrome.ui.player.SourceProbeResultCache
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumQualityBadgeProbeTest {

    private val serverOne = ServerId("srv-probe-1")
    private val serverTwo = ServerId("srv-probe-2")

    @Test
    fun `enter during zoom transition defers remote probe until transition finishes`() = runBlocking {
        val fake = FakeAlbumQualityProbe()
        val coordinator = AlbumQualityProbeCoordinator(
            scope = this,
            cachedTracks = fake::cachedTracks,
            probeTracks = fake::probeTracks,
        )
        val song = m4aSong(serverId = serverOne, id = "track-zoom")
        val key = SongProbeCacheKey.from(song, offlineMode = false)
        val probeDeferred = fake.enqueueDeferred(key)

        // Enter during zoom transition: unprobed container badge shown, zero remote probes
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = true,
        )
        assertEquals(0, fake.probeCallCount)
        assertEquals("M4A 258kbps", AlbumMetadataFormatter.resolveQualityLabel(coordinator.currentBadge))

        // Flip isZoomTransitioning to false: exactly 1 probe starts
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(1, fake.probeCallCount)

        // Redundant update while in flight does not start a duplicate probe
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(1, fake.probeCallCount)

        // Complete probe with true AAC 256kbps audio track
        probeDeferred.complete(
            listOf(
                AudioTrackInfo(
                    codec = AudioCodec.AAC,
                    profile = AudioTrackProfile.AAC_LC,
                    averageBitrateBps = 256_000L,
                    sampleRateHz = 44_100,
                    channelCount = 2,
                ),
            ),
        )
        yield()

        assertEquals(
            AudioQualityBadge.Lossy(AudioFormat.AAC, bitRateKbps = 256),
            coordinator.currentBadge,
        )
        assertEquals("AAC 256kbps", AlbumMetadataFormatter.resolveQualityLabel(coordinator.currentBadge))
        assertEquals(1, fake.probeCallCount)
    }

    @Test
    fun `rapid album switch A to B cancels A probe and never lets stale A result overwrite B`() = runBlocking {
        val fake = FakeAlbumQualityProbe()
        val coordinator = AlbumQualityProbeCoordinator(
            scope = this,
            cachedTracks = fake::cachedTracks,
            probeTracks = fake::probeTracks,
        )
        val songA = m4aSong(serverId = serverOne, id = "album-a-track", path = "/music/a.m4a")
        val songB = m4aSong(serverId = serverOne, id = "album-b-track", path = "/music/b.m4a")
        val keyA = SongProbeCacheKey.from(songA, offlineMode = false)
        val keyB = SongProbeCacheKey.from(songB, offlineMode = false)

        val deferredA = fake.enqueueDeferred(keyA)
        val deferredB = fake.enqueueDeferred(keyB)

        // Enter Album A: probeA starts and suspends
        coordinator.update(
            songs = listOf(songA),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(1, fake.probeCallCount)

        // Switch rapidly to Album B while probeA is still in flight
        coordinator.update(
            songs = listOf(songB),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        yield()

        assertEquals(2, fake.probeCallCount)
        assertTrue("Expected Album A probe to be cancelled on switch to B", keyA in fake.cancelledKeys)

        // Complete Album B with ALAC 24/96 Hi-Res Lossless
        deferredB.complete(
            listOf(
                AudioTrackInfo(
                    codec = AudioCodec.ALAC,
                    bitDepth = 24,
                    sampleRateHz = 96_000,
                ),
            ),
        )
        // Even if deferredA resolves afterwards with Dolby Atmos, it must never overwrite Album B
        deferredA.complete(
            listOf(
                AudioTrackInfo(
                    codec = AudioCodec.EAC3,
                    profile = AudioTrackProfile.EAC3_JOC,
                    dolbyAtmos = true,
                ),
            ),
        )
        yield()

        assertEquals(AudioQualityBadge.HiResLossless, coordinator.currentBadge)
        assertEquals(2, fake.probeCallCount)
    }

    @Test
    fun `cross-server identical songId does not inherit cached badge across servers`() = runBlocking {
        val fake = FakeAlbumQualityProbe()
        val coordinator = AlbumQualityProbeCoordinator(
            scope = this,
            cachedTracks = fake::cachedTracks,
            probeTracks = fake::probeTracks,
        )
        val songServer1 = m4aSong(serverId = serverOne, id = "track-1", path = "/shared/track.m4a", sizeBytes = 42_000L)
        val songServer2 = m4aSong(serverId = serverTwo, id = "track-1", path = "/shared/track.m4a", sizeBytes = 42_000L)

        // Seed Server 1 cache with Dolby Atmos
        fake.seedCache(
            song = songServer1,
            offlineMode = false,
            tracks = listOf(
                AudioTrackInfo(
                    codec = AudioCodec.EAC3,
                    profile = AudioTrackProfile.EAC3_JOC,
                    dolbyAtmos = true,
                ),
            ),
        )
        val deferredServer2 = fake.enqueueDeferred(SongProbeCacheKey.from(songServer2, offlineMode = false))

        // Server 1 hits cache immediately with 0 probe calls
        coordinator.update(
            songs = listOf(songServer1),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(AudioQualityBadge.DolbyAtmos, coordinator.currentBadge)
        assertEquals(0, fake.probeCallCount)

        // Switch to Server 2 with identical songId/path/sizeBytes: must NOT inherit Dolby Atmos
        coordinator.update(
            songs = listOf(songServer2),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(1, fake.probeCallCount)
        assertEquals("M4A 258kbps", AlbumMetadataFormatter.resolveQualityLabel(coordinator.currentBadge))

        // Server 2 resolves independently to AAC 256kbps
        deferredServer2.complete(
            listOf(
                AudioTrackInfo(
                    codec = AudioCodec.AAC,
                    profile = AudioTrackProfile.AAC_LC,
                    averageBitrateBps = 256_000L,
                    sampleRateHz = 44_100,
                ),
            ),
        )
        yield()

        assertEquals(
            AudioQualityBadge.Lossy(AudioFormat.AAC, bitRateKbps = 256),
            coordinator.currentBadge,
        )
        assertEquals(1, fake.probeCallCount)
    }

    @Test
    fun `offline mode toggle changes identity key and isolates online vs offline cache`() = runBlocking {
        val fake = FakeAlbumQualityProbe()
        val coordinator = AlbumQualityProbeCoordinator(
            scope = this,
            cachedTracks = fake::cachedTracks,
            probeTracks = fake::probeTracks,
        )
        val song = m4aSong(serverId = serverOne, id = "track-offline-toggle")
        val onlineKey = SongProbeCacheKey.from(song, offlineMode = false)
        val offlineKey = SongProbeCacheKey.from(song, offlineMode = true)

        val onlineDeferred = fake.enqueueDeferred(onlineKey)
        val offlineDeferred = fake.enqueueDeferred(offlineKey)

        // Online probe resolves Dolby Atmos
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(1, fake.probeCallCount)
        onlineDeferred.complete(
            listOf(
                AudioTrackInfo(
                    codec = AudioCodec.EAC3,
                    profile = AudioTrackProfile.EAC3_JOC,
                    dolbyAtmos = true,
                ),
            ),
        )
        yield()
        assertEquals(AudioQualityBadge.DolbyAtmos, coordinator.currentBadge)

        // Toggle to offlineMode = true: distinct key, probes independently
        coordinator.update(
            songs = listOf(song),
            offlineMode = true,
            isZoomTransitioning = false,
        )
        assertEquals(2, fake.probeCallCount)
        assertEquals("M4A 258kbps", AlbumMetadataFormatter.resolveQualityLabel(coordinator.currentBadge))

        offlineDeferred.complete(
            listOf(
                AudioTrackInfo(
                    codec = AudioCodec.ALAC,
                    bitDepth = 16,
                    sampleRateHz = 44_100,
                ),
            ),
        )
        yield()
        assertEquals(AudioQualityBadge.Lossless, coordinator.currentBadge)

        // Toggle back to offlineMode = false: hits online cache with 0 extra probe calls
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(AudioQualityBadge.DolbyAtmos, coordinator.currentBadge)
        assertEquals(2, fake.probeCallCount)
    }

    @Test
    fun `cache hit renders cached badge immediately with zero extra probe calls`() = runBlocking {
        val fake = FakeAlbumQualityProbe()
        val coordinator = AlbumQualityProbeCoordinator(
            scope = this,
            cachedTracks = fake::cachedTracks,
            probeTracks = fake::probeTracks,
        )
        val song = m4aSong(serverId = serverOne, id = "track-cached")
        fake.seedCache(
            song = song,
            offlineMode = false,
            tracks = listOf(
                AudioTrackInfo(
                    codec = AudioCodec.ALAC,
                    bitDepth = 24,
                    sampleRateHz = 96_000,
                ),
            ),
        )

        // Even during zoom transition, cached badge is immediately available with 0 probe calls
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = true,
        )
        assertEquals(AudioQualityBadge.HiResLossless, coordinator.currentBadge)
        assertEquals(0, fake.probeCallCount)

        // After zoom transition ends, still 0 probe calls
        coordinator.update(
            songs = listOf(song),
            offlineMode = false,
            isZoomTransitioning = false,
        )
        assertEquals(AudioQualityBadge.HiResLossless, coordinator.currentBadge)
        assertEquals(0, fake.probeCallCount)
    }

    @Test
    fun `multi-track opaque m4a album verifies all tracks before showing Dolby Atmos and rejects mixed albums`() = runBlocking {
        val fake = FakeAlbumQualityProbe()
        val coordinator = AlbumQualityProbeCoordinator(
            scope = this,
            cachedTracks = fake::cachedTracks,
            probeTracks = fake::probeTracks,
        )
        val track1 = m4aSong(serverId = serverOne, id = "m4a-1", path = "/music/1.m4a")
        val track2 = m4aSong(serverId = serverOne, id = "m4a-2", path = "/music/2.m4a")
        val d1 = fake.enqueueDeferred(SongProbeCacheKey.from(track1, offlineMode = false))
        val d2 = fake.enqueueDeferred(SongProbeCacheKey.from(track2, offlineMode = false))

        coordinator.update(songs = listOf(track1, track2), offlineMode = false, isZoomTransitioning = false)
        assertEquals(1, fake.probeCallCount)

        // Track 1 is Dolby Atmos -> coordinator verifies Track 2
        d1.complete(listOf(AudioTrackInfo(codec = AudioCodec.EAC3, profile = AudioTrackProfile.EAC3_JOC, dolbyAtmos = true)))
        yield()
        assertEquals(2, fake.probeCallCount)

        // Track 2 is AAC 256kbps -> mixed album must NOT show Dolby Atmos
        d2.complete(listOf(AudioTrackInfo(codec = AudioCodec.AAC, profile = AudioTrackProfile.AAC_LC, averageBitrateBps = 256_000L, sampleRateHz = 44_100)))
        yield()
        assertEquals(AudioQualityBadge.Lossy(AudioFormat.AAC, bitRateKbps = 256), coordinator.currentBadge)

        // All-Atmos 2-track opaque m4a album -> shows Dolby Atmos once both verify
        val track3 = m4aSong(serverId = serverTwo, id = "m4a-3", path = "/music/3.m4a")
        val track4 = m4aSong(serverId = serverTwo, id = "m4a-4", path = "/music/4.m4a")
        val d3 = fake.enqueueDeferred(SongProbeCacheKey.from(track3, offlineMode = false))
        val d4 = fake.enqueueDeferred(SongProbeCacheKey.from(track4, offlineMode = false))

        coordinator.update(songs = listOf(track3, track4), offlineMode = false, isZoomTransitioning = false)
        d3.complete(listOf(AudioTrackInfo(codec = AudioCodec.EAC3, profile = AudioTrackProfile.EAC3_JOC, dolbyAtmos = true)))
        yield()
        d4.complete(listOf(AudioTrackInfo(codec = AudioCodec.AC4, profile = AudioTrackProfile.AC4_IMS, dolbyAtmos = true)))
        yield()
        assertEquals(AudioQualityBadge.DolbyAtmos, coordinator.currentBadge)
    }

    private fun m4aSong(
        serverId: ServerId,
        id: String,
        path: String = "/music/$id.m4a",
        sizeBytes: Long = 10_000_000L,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Artist",
        genres = persistentListOf(),
        suffix = "m4a",
        contentType = "audio/mp4",
        bitRateKbps = 258,
        path = path,
        sizeBytes = sizeBytes,
    )

    private class FakeAlbumQualityProbe {
        private val cache = SourceProbeResultCache()
        private val pendingByKey = LinkedHashMap<SongProbeCacheKey, CompletableDeferred<List<AudioTrackInfo>>>()

        var probeCallCount: Int = 0
            private set

        val cancelledKeys = mutableListOf<SongProbeCacheKey>()

        fun seedCache(song: Song, offlineMode: Boolean, tracks: List<AudioTrackInfo>) {
            cache.put(SongProbeCacheKey.from(song, offlineMode), tracks)
        }

        fun enqueueDeferred(key: SongProbeCacheKey): CompletableDeferred<List<AudioTrackInfo>> {
            val deferred = CompletableDeferred<List<AudioTrackInfo>>()
            pendingByKey[key] = deferred
            return deferred
        }

        fun cachedTracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo>? =
            cache.get(SongProbeCacheKey.from(song, offlineMode))

        suspend fun probeTracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo> {
            val key = SongProbeCacheKey.from(song, offlineMode)
            probeCallCount += 1
            val deferred = pendingByKey[key] ?: CompletableDeferred(emptyList())
            return try {
                val result = deferred.await()
                cache.put(key, result)
                result
            } catch (cancelled: CancellationException) {
                cancelledKeys += key
                throw cancelled
            }
        }
    }
}
