package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.database.dao.ServerCacheBytesRow
import com.amplayer.navidrome.core.database.entity.RemoteTrackProbeEntity
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteTrackProbePersistentCacheTest {

    private val key = ProbeSourceVersion(
        server = "srv-a",
        id = "song-m4a-1",
        path = "/music/track.m4a",
        size = 42_000_000L,
        duration = 240_000L,
        format = "m4a",
        mime = "audio/mp4",
        sampleRate = 48_000,
        bits = 24,
        channels = 6,
    )

    private val richTracks = listOf(
        AudioTrackInfo(
            codec = AudioCodec.EAC3,
            profile = AudioTrackProfile.EAC3_JOC,
            dolbyAtmos = true,
            averageBitrateBps = 768_000L,
            sampleRateHz = 48_000,
            channelCount = 6,
            bitDepth = 24,
            trackId = 1L,
            trackIndex = 0,
            sampleEntry = "ec-3",
            sampleMimeType = "audio/eac3-joc",
            channelLayout = "L/R/C/LFE/Ls/Rs \"Atmos\"",
        ),
        AudioTrackInfo(
            codec = AudioCodec.ALAC,
            averageBitrateBps = 1_650_000L,
            sampleRateHz = 96_000,
            channelCount = 2,
            bitDepth = 24,
            trackId = 2L,
            sampleEntry = "alac",
        ),
    )

    @Test
    fun `supported probe persists for 30d across restarts, touches LRU without extending TTL, and invalidates on fingerprint change`() = runTest {
        var nowWall = 10_000_000L
        var nowMono = 0L
        val dao = InMemoryRemoteTrackProbeDao()
        val otherCache = FakeOtherCacheRepository()

        var probes = 0
        val cache1 = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { nowWall },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )

        val first = cache1.getOutcome(key) {
            probes++
            RemoteProbeOutcome.Supported(richTracks)
        }
        assertEquals(richTracks, first)
        assertEquals(1, probes)
        val stored = dao.getBySongId("srv-a", "song-m4a-1")
        assertNotNull(stored)
        assertTrue(stored!!.isSupported)
        assertEquals(10_000_000L, stored.validatedAtEpochMs)

        // Simulate cold restart 20 days later (< 30d TTL) -> served from persistent Room cache with 0 network probes.
        nowWall += 20L * 24 * 60 * 60_000L
        val cache2 = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { nowWall },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )
        val persistedHit = cache2.getOutcome(key) {
            probes++
            error("Should not re-probe within 30d TTL")
        }
        assertEquals(richTracks, persistedHit)
        assertEquals(1, probes)

        // Touching access must update lastAccessedAtEpochMs without moving validatedAtEpochMs.
        val touched = dao.getBySongId("srv-a", "song-m4a-1")!!
        assertEquals(10_000_000L, touched.validatedAtEpochMs)
        assertEquals(nowWall, touched.lastAccessedAtEpochMs)

        // Fingerprint change (e.g. file re-encoded with different size) must invalidate and re-probe immediately.
        val modifiedKey = key.copy(size = key.size + 512L)
        val reProbed = cache2.getOutcome(modifiedKey) {
            probes++
            RemoteProbeOutcome.Supported(listOf(AudioTrackInfo(AudioCodec.AAC)))
        }
        assertEquals(listOf(AudioTrackInfo(AudioCodec.AAC)), reProbed)
        assertEquals(2, probes)

        // Clock rollback below validatedAt must also invalidate persisted entry.
        val rolledBackCache = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { 5_000L },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )
        rolledBackCache.getOutcome(modifiedKey) {
            probes++
            RemoteProbeOutcome.Supported(richTracks)
        }
        assertEquals(3, probes)

        // Past 30d TTL on fresh cache instance -> expires and re-probes.
        nowWall = 5_000L + 30L * 24 * 60 * 60_000L
        val expiredCache = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { nowWall },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )
        expiredCache.getOutcome(modifiedKey) {
            probes++
            RemoteProbeOutcome.Supported(richTracks)
        }
        assertEquals(4, probes)
    }

    @Test
    fun `confirmed unsupported persists 24h while transient network errors only use 60s memory cooldown`() = runTest {
        var nowWall = 20_000_000L
        var nowMono = 0L
        val dao = InMemoryRemoteTrackProbeDao()
        val otherCache = FakeOtherCacheRepository()

        var probes = 0
        val cache1 = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { nowWall },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )

        // 1. Transient failure -> NOT persisted to Room, 60s in-memory cooldown only.
        assertTrue(cache1.getOutcome(key) { probes++; RemoteProbeOutcome.TransientFailure }.isEmpty())
        assertEquals(1, probes)
        assertNull("Transient network failure must never persist to Room", dao.getBySongId(key.server, key.id))

        nowMono = 59_999L
        assertTrue(cache1.getOutcome(key) { probes++; RemoteProbeOutcome.TransientFailure }.isEmpty())
        assertEquals(1, probes)

        // After 60s -> retries and receives confirmed Unsupported -> persisted for 24h.
        nowMono = 60_000L
        assertTrue(cache1.getOutcome(key) { probes++; RemoteProbeOutcome.Unsupported }.isEmpty())
        assertEquals(2, probes)
        val unsupportedRow = dao.getBySongId(key.server, key.id)
        assertNotNull(unsupportedRow)
        assertFalse(unsupportedRow!!.isSupported)

        // Cold restart 12h later (< 24h) -> 0 network probes.
        nowWall += 12L * 60 * 60_000L
        val cache2 = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { nowWall },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )
        assertTrue(cache2.getOutcome(key) { probes++; error("Unsupported cache should still be fresh") }.isEmpty())
        assertEquals(2, probes)

        // Past 24h -> expires and re-probes.
        nowWall += 12L * 60 * 60_000L
        val cache3 = RemoteTrackProbeCache(
            scope = backgroundScope,
            clockMs = { nowMono },
            wallClockMs = { nowWall },
            probeDao = dao,
            otherCacheRepository = otherCache,
        )
        val recovered = cache3.getOutcome(key) {
            probes++
            RemoteProbeOutcome.Supported(richTracks)
        }
        assertEquals(richTracks, recovered)
        assertEquals(3, probes)
    }

    @Test
    fun `clearGeneration blocks stale in-flight probe from writing back after cache clear`() = runTest {
        val dao = InMemoryRemoteTrackProbeDao()
        val otherCache = FakeOtherCacheRepository()
        val release = CompletableDeferred<Unit>()
        val cache = RemoteTrackProbeCache(
            scope = backgroundScope,
            probeDao = dao,
            otherCacheRepository = otherCache,
        )

        val job = async {
            cache.getOutcome(key) {
                release.await()
                RemoteProbeOutcome.Supported(richTracks)
            }
        }
        runCurrent()
        otherCache.clearRemoteOtherCache(null)
        release.complete(Unit)

        assertEquals(richTracks, job.await())
        assertNull("Stale in-flight probe must not persist after clear", dao.getBySongId(key.server, key.id))
    }

    private class InMemoryRemoteTrackProbeDao : RemoteTrackProbeDao {
        private val store = LinkedHashMap<Pair<String, String>, RemoteTrackProbeEntity>()

        override suspend fun upsert(entry: RemoteTrackProbeEntity) {
            store[entry.serverId to entry.songId] = entry
        }

        override suspend fun getBySongId(serverId: String, songId: String): RemoteTrackProbeEntity? =
            store[serverId to songId]

        override suspend fun touchAccessed(serverId: String, songId: String, accessedAtEpochMs: Long) {
            val key = serverId to songId
            store[key]?.let { store[key] = it.copy(lastAccessedAtEpochMs = accessedAtEpochMs) }
        }

        override suspend fun deleteBySongId(serverId: String, songId: String) {
            store.remove(serverId to songId)
        }

        override suspend fun deleteByServer(serverId: String) {
            store.keys.removeAll { it.first == serverId }
        }

        override suspend fun deleteRemote(serverId: String?) {
            store.keys.removeAll { !it.first.startsWith("local:") && (serverId == null || it.first == serverId) }
        }

        override suspend fun getOldestRemoteProbes(limit: Int): List<RemoteTrackProbeEntity> =
            store.values.sortedBy { it.lastAccessedAtEpochMs }.take(limit)

        override suspend fun estimateRemoteBytes(serverId: String?): Long =
            store.values.filter { !it.serverId.startsWith("local:") && (serverId == null || it.serverId == serverId) }
                .sumOf { it.approxBytes }

        override suspend fun estimateRemoteBytesByServer(): List<ServerCacheBytesRow> =
            store.values
                .filter { !it.serverId.startsWith("local:") }
                .groupBy { it.serverId }
                .map { (serverId, rows) -> ServerCacheBytesRow(serverId, rows.sumOf { it.approxBytes }) }
    }

    private class FakeOtherCacheRepository : OtherCacheRepository {
        private val _gen = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _gen.asStateFlow()
        override fun currentGeneration(): Long = _gen.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long {
            _gen.value++
            return 0L
        }
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }
}
