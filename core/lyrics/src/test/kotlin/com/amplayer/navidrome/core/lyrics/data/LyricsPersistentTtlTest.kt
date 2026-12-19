package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import java.io.IOException
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsPersistentTtlTest {

    private val serverId = ServerId("srv-a")
    private val localServerId = ServerId("local:music")

    private val remoteSong = Song(
        id = "song-1",
        serverId = serverId,
        title = "Digital Love",
        displayArtist = "Daft Punk",
        albumTitle = "Discovery",
        durationMs = 298_000L,
    )

    private val localSong = remoteSong.copy(serverId = localServerId, id = "local-song-1")

    private fun makeTrack(song: Song, text: String, source: LyricsSource = LyricsSource.OPEN_SUBSONIC_STRUCTURED) =
        LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = text)),
            source = source,
            isSynced = true,
        )

    @Test
    fun `fresh remote lyrics cache serves with zero network calls and expired cache uses SWR background refresh`() = runTest {
        var nowWall = 1_000_000L
        var nowMono = 0L
        val cache = InMemoryLyricsCache()
        val prefs = InMemoryPrefs(LyricsPreferences(enableLrcLib = false, enableAmllTtmlDb = false))
        val ledger = InMemoryOtherCacheRepo(clockMs = { nowWall })

        var fetchCount = 0
        var nextText = "Version 1"
        val releaseSecondFetch = CompletableDeferred<Unit>()
        val provider = FakeLyricsProvider { song ->
            fetchCount++
            if (fetchCount == 2) releaseSecondFetch.await()
            makeTrack(song, nextText)
        }

        val repo1 = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(provider),
            clockMs = { nowWall },
            elapsedMs = { nowMono },
            otherCacheRepository = ledger,
        )

        // 1. Cold fetch populates Room cache and persistent REMOTE_LYRICS ledger.
        val loaded = repo1.observeLyrics(remoteSong).first { !it.isLoading && it.track != null }
        assertEquals("Version 1", loaded.track?.lines?.single()?.text)
        assertEquals(1, fetchCount)
        assertTrue(
            ledger.isFresh(
                serverId = serverId,
                kind = CacheResourceKind.REMOTE_LYRICS,
                resourceId = remoteSong.id,
                variant = "v=2|lrc=false|amll=false",
            ),
        )

        // Apply user offset to confirm SWR preserves it.
        repo1.updateUserOffsetMs(serverId, remoteSong.id, 350L)

        // 2. Cold restart within TTL (15 days < 30 days standard) -> 0 network calls.
        nowWall += 15L * 24 * 60 * 60_000L
        val repoAfterRestart = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(provider),
            clockMs = { nowWall },
            elapsedMs = { nowMono },
            otherCacheRepository = ledger,
        )
        val cachedRestart = repoAfterRestart.observeLyrics(remoteSong).first()
        assertEquals("Version 1", cachedRestart.track?.lines?.single()?.text)
        assertEquals(350L, cachedRestart.userOffsetMs)
        assertEquals(1, fetchCount)

        // 3. Past 30-day TTL -> SWR immediately emits old Version 1 while silently refreshing Version 2 in background.
        nowWall += 20L * 24 * 60 * 60_000L
        nextText = "Version 2"
        val emissions = mutableListOf<LyricsLoadResult>()
        val collectJob = launch {
            repoAfterRestart.observeLyrics(remoteSong).take(2).toList(emissions)
        }
        runCurrent()
        assertEquals(1, emissions.size)
        assertEquals("Version 1", emissions[0].track?.lines?.single()?.text)
        assertEquals(false, emissions[0].isLoading)
        assertEquals(2, fetchCount)

        releaseSecondFetch.complete(Unit)
        collectJob.join()
        assertEquals(2, emissions.size)
        assertEquals("Version 2", emissions[1].track?.lines?.single()?.text)
        assertEquals(350L, emissions[1].userOffsetMs)
        assertEquals(350L, emissions[1].track?.offsetMs)
    }

    @Test
    fun `confirmed missing lyrics persist negative cache across restarts and invalidate on provider toggle change`() = runTest {
        var nowWall = 2_000_000L
        var nowMono = 0L
        val cache = InMemoryLyricsCache()
        val prefs = InMemoryPrefs(LyricsPreferences(enableLrcLib = false, enableAmllTtmlDb = false))
        val ledger = InMemoryOtherCacheRepo(clockMs = { nowWall })

        var calls = 0
        val provider = FakeLyricsProvider {
            calls++
            null
        }

        val repoBeforeRestart = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(provider),
            clockMs = { nowWall },
            elapsedMs = { nowMono },
            otherCacheRepository = ledger,
        )

        assertNull(repoBeforeRestart.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals(1, calls)
        assertTrue(
            ledger.isFresh(
                serverId = serverId,
                kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                resourceId = remoteSong.id,
                variant = "v=2|lrc=false|amll=false",
            ),
        )

        // Simulate app restart (new DefaultLyricsRepository with empty in-memory cooldowns) 6h later (< 12h standard TTL):
        nowWall += 6L * 60 * 60_000L
        val repoAfterRestart = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(provider),
            clockMs = { nowWall },
            elapsedMs = { nowMono },
            otherCacheRepository = ledger,
        )
        assertNull(repoAfterRestart.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals("Persistent negative cache must suppress network across restarts", 1, calls)

        // Enabling LRCLIB changes variant key -> bypasses old negative cache immediately.
        prefs.setEnableLrcLib(true)
        assertNull(repoAfterRestart.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals(2, calls)
        assertTrue(
            ledger.isFresh(
                serverId = serverId,
                kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                resourceId = remoteSong.id,
                variant = "v=2|lrc=true|amll=false",
            ),
        )

        // Past 12h TTL for the new variant -> retries again.
        nowWall += 13L * 60 * 60_000L
        nowMono += 13L * 60 * 60_000L
        assertNull(repoAfterRestart.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals(3, calls)
    }

    @Test
    fun `transient network failure uses 30s backoff without writing persistent negative cache`() = runTest {
        var nowWall = 3_000_000L
        var nowMono = 0L
        val cache = InMemoryLyricsCache()
        val prefs = InMemoryPrefs()
        val ledger = InMemoryOtherCacheRepo(clockMs = { nowWall })

        var calls = 0
        val provider = FakeLyricsProvider {
            calls++
            throw IOException("offline")
        }

        val repo = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(provider),
            clockMs = { nowWall },
            elapsedMs = { nowMono },
            otherCacheRepository = ledger,
        )

        assertNull(repo.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals(1, calls)
        // Must NOT persist REMOTE_LYRICS_MISSING on network errors.
        assertEquals(
            false,
            ledger.isFresh(
                serverId = serverId,
                kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                resourceId = remoteSong.id,
                variant = "v=2|lrc=false|amll=false",
            ),
        )

        // Within 30s in-memory backoff -> skipped.
        nowMono += 29_999L
        assertNull(repo.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals(1, calls)

        // At 30s -> retried.
        nowMono += 1L
        assertNull(repo.observeLyrics(remoteSong).first { !it.isLoading }.track)
        assertEquals(2, calls)
    }

    @Test
    fun `local library tracks never trigger network refresh on TTL expiry and clearGeneration blocks stale writes`() = runTest {
        var nowWall = 5_000_000L
        val cache = InMemoryLyricsCache()
        val prefs = InMemoryPrefs(LyricsPreferences(enableLrcLib = true, enableAmllTtmlDb = true))
        val ledger = InMemoryOtherCacheRepo(clockMs = { nowWall })

        // Seed a 1-year-old local library lyrics cache row.
        val localTrack = makeTrack(localSong, "Local scanned lyric", source = LyricsSource.LOCAL_CACHE)
        cache.saveCachedLyrics(
            CachedLyricsRecord(
                serverId = localServerId,
                songId = localSong.id,
                source = LyricsSource.LOCAL_CACHE,
                isSynced = true,
                payloadJson = LyricsTrackSerializer.encode(localTrack),
                cachedAtEpochMs = 1_000L,
            ),
        )

        val releaseRemote = CompletableDeferred<Unit>()
        var providerCalls = 0
        val provider = FakeLyricsProvider { song ->
            providerCalls++
            if (song.id == remoteSong.id) releaseRemote.await()
            makeTrack(song, "Remote fresh")
        }

        val repo = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(provider),
            clockMs = { nowWall + 365L * 24 * 60 * 60_000L },
            otherCacheRepository = ledger,
        )

        val localResult = repo.observeLyrics(localSong, LyricsLookupMode.ONLINE).first()
        runCurrent()
        assertEquals("Local scanned lyric", localResult.track?.lines?.single()?.text)
        assertEquals("Local library tracks must never trigger network refresh via TTL", 0, providerCalls)

        // Start a remote lyrics fetch and clear Other Cache while it is in flight -> must NOT write back to Room.
        val inFlight = async { repo.refreshLyrics(remoteSong) }
        runCurrent()
        assertEquals(1, providerCalls)
        ledger.clearRemoteOtherCache(null)
        releaseRemote.complete(Unit)
        assertNotNull(inFlight.await())
        assertNull(cache.getCachedLyrics(serverId, remoteSong.id))
    }

    private class FakeLyricsProvider(
        private val block: suspend (Song) -> LyricsTrack?,
    ) : LyricsProvider {
        override val priority: Int = 10
        override val source: LyricsSource = LyricsSource.OPEN_SUBSONIC_STRUCTURED
        override suspend fun fetch(song: Song, options: LyricsFetchOptions): LyricsTrack? = block(song)
    }

    private class InMemoryPrefs(
        initial: LyricsPreferences = LyricsPreferences(),
    ) : LyricsPreferencesRepository {
        private val state = MutableStateFlow(initial)
        override val preferences: Flow<LyricsPreferences> = state
        override suspend fun currentPreferences(): LyricsPreferences = state.value
        override suspend fun setEnableLrcLib(enabled: Boolean) { state.value = state.value.copy(enableLrcLib = enabled) }
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) { state.value = state.value.copy(enableAmllTtmlDb = enabled) }
        override suspend fun setShowTranslation(show: Boolean) { state.value = state.value.copy(showTranslation = show) }
        override suspend fun setShowRomanization(show: Boolean) { state.value = state.value.copy(showRomanization = show) }
        override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) { state.value = state.value.copy(inactiveLineBlurEnabled = enabled) }
        override suspend fun setKeepScreenOn(enabled: Boolean) { state.value = state.value.copy(keepScreenOn = enabled) }
    }

    private class InMemoryLyricsCache : LyricsCacheRepository {
        private val payloads = MutableStateFlow<Map<Pair<ServerId, String>, CachedLyricsRecord>>(emptyMap())
        private val offsets = MutableStateFlow<Map<Pair<ServerId, String>, Long>>(emptyMap())

        override fun observeCachedLyrics(serverId: ServerId, songId: String): Flow<CachedLyricsRecord?> =
            payloads.map { map ->
                val offset = offsets.value[serverId to songId] ?: 0L
                map[serverId to songId]?.copy(userOffsetMs = offset)
            }

        override suspend fun getCachedLyrics(serverId: ServerId, songId: String): CachedLyricsRecord? {
            val offset = offsets.value[serverId to songId] ?: 0L
            return payloads.value[serverId to songId]?.copy(userOffsetMs = offset)
                ?: if (offset != 0L) {
                    CachedLyricsRecord(
                        serverId = serverId,
                        songId = songId,
                        source = LyricsSource.LOCAL_CACHE,
                        userOffsetMs = offset,
                        formatVersion = 0,
                        payloadJson = "",
                        cachedAtEpochMs = 0L,
                    )
                } else {
                    null
                }
        }

        override suspend fun saveCachedLyrics(record: CachedLyricsRecord) {
            val existingOffset = offsets.value[record.serverId to record.songId]
            val effOffset = existingOffset ?: CachedLyricsRecord.clampUserOffsetMs(record.userOffsetMs)
            if (existingOffset == null && effOffset != 0L) {
                offsets.value = offsets.value + ((record.serverId to record.songId) to effOffset)
            }
            payloads.value = payloads.value + ((record.serverId to record.songId) to record.copy(userOffsetMs = effOffset))
        }

        override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, userOffsetMs: Long) {
            val clamped = CachedLyricsRecord.clampUserOffsetMs(userOffsetMs)
            offsets.value = if (clamped == 0L) offsets.value - (serverId to songId) else offsets.value + ((serverId to songId) to clamped)
            payloads.value[serverId to songId]?.let { existing ->
                payloads.value = payloads.value + ((serverId to songId) to existing.copy(userOffsetMs = clamped))
            }
        }

        override suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long): Long {
            val current = offsets.value[serverId to songId] ?: 0L
            val clamped = CachedLyricsRecord.clampUserOffsetMs(current + deltaMs)
            updateUserOffsetMs(serverId, songId, clamped)
            return clamped
        }

        override suspend fun deleteCachedLyrics(serverId: ServerId, songId: String) {
            payloads.value = payloads.value - (serverId to songId)
        }
    }

    private class InMemoryOtherCacheRepo(
        private val clockMs: () -> Long,
    ) : OtherCacheRepository {
        private data class Key(
            val serverId: ServerId,
            val kind: CacheResourceKind,
            val resourceId: String,
            val folderScope: String,
            val variant: String,
        )

        private data class Entry(
            val validatedAt: Long,
            var accessedAt: Long,
            val completeness: CacheCompleteness,
        )

        private val _gen = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _gen.asStateFlow()
        private val entries = LinkedHashMap<Key, Entry>()

        override fun currentGeneration(): Long = _gen.value

        override suspend fun isFresh(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ): Boolean {
            val e = entries[Key(serverId, kind, resourceId, folderScope, variant)] ?: return false
            if (!e.completeness.isAuthoritative) return false
            return isCacheTimestampFresh(e.validatedAt, clockMs(), CacheRuntimePolicy.ttlMs(kind))
        }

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
        ) {
            if (expectedGeneration != null && expectedGeneration != _gen.value) return
            val now = clockMs()
            entries[Key(serverId, kind, resourceId, folderScope, variant)] = Entry(now, now, completeness)
        }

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
        ) {
            entries[Key(serverId, kind, resourceId, folderScope, variant)]?.accessedAt = clockMs()
        }

        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) {
            entries.keys.removeAll { key ->
                key.serverId == serverId &&
                    (kind == null || key.kind == kind) &&
                    (resourceId == null || key.resourceId == resourceId)
            }
        }

        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()

        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long {
            _gen.value++
            entries.keys.removeAll { !it.serverId.isLocalFolderId && (serverId == null || it.serverId == serverId) }
            return 0L
        }

        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }
}
