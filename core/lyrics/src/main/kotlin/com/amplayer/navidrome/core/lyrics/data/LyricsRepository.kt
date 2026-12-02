package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Snapshot emitted by [LyricsRepository.observeLyrics] for a single [Song]. */
data class LyricsLoadResult(
    val track: LyricsTrack? = null,
    val userOffsetMs: Long = 0L,
    val isLoading: Boolean = false,
)

enum class LyricsLookupMode {
    CACHE_ONLY,
    LOCAL_ONLY,
    ONLINE,
}

interface LyricsRepository {
    /** Observes the Room cache and fills misses using the configured provider chain. */
    fun observeLyrics(song: Song): Flow<LyricsLoadResult> = observeLyrics(song, LyricsLookupMode.ONLINE)

    fun observeLyrics(song: Song, mode: LyricsLookupMode): Flow<LyricsLoadResult>

    /** Forces a fresh lookup, bypassing cooldowns but joining a compatible in-flight lookup. */
    suspend fun refreshLyrics(song: Song): LyricsTrack? = refreshLyrics(song, LyricsLookupMode.ONLINE)

    suspend fun refreshLyrics(song: Song, mode: LyricsLookupMode): LyricsTrack?

    suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, offsetMs: Long)

    suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long)
}

internal class DefaultLyricsRepository(
    private val cacheRepository: LyricsCacheRepository,
    private val preferencesRepository: LyricsPreferencesRepository,
    providers: Set<@JvmSuppressWildcards LyricsProvider>,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : LyricsRepository {

    private val orderedProviders = providers.sortedBy { it.priority }
    private val lock = Any()
    private val cacheWrites = Mutex()
    private val flights = mutableMapOf<LookupKey, Flight>()
    private val cooldowns = LinkedHashMap<LookupKey, Cooldown>(16, 0.75f, true)

    override fun observeLyrics(song: Song, mode: LyricsLookupMode): Flow<LyricsLoadResult> = flow {
        val observed = cacheRepository.observeCachedLyrics(song.serverId, song.id).map { cached ->
            LyricsLoadResult(cached.decode(song), cached?.userOffsetMs ?: 0L)
        }
        if (mode != LyricsLookupMode.CACHE_ONLY) {
            val initial = observed.first()
            if (initial.track == null) {
                emit(initial.copy(isLoading = true))
                lookup(song, mode, force = false)
            }
        }
        emitAll(observed)
    }

    override suspend fun refreshLyrics(song: Song, mode: LyricsLookupMode): LyricsTrack? =
        if (mode == LyricsLookupMode.CACHE_ONLY) {
            cacheRepository.getCachedLyrics(song.serverId, song.id).decode(song)
        } else {
            lookup(song, mode, force = true)
        }

    override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, offsetMs: Long) {
        cacheWrites.withLock {
            cacheRepository.updateUserOffsetMs(serverId, songId, CachedLyricsRecord.clampUserOffsetMs(offsetMs))
        }
    }

    override suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long) {
        cacheWrites.withLock {
            cacheRepository.adjustUserOffsetMs(serverId, songId, deltaMs)
        }
    }

    private suspend fun lookup(song: Song, mode: LyricsLookupMode, force: Boolean): LyricsTrack? {
        val options = if (mode == LyricsLookupMode.ONLINE) {
            val prefs = preferencesRepository.currentPreferences()
            LyricsFetchOptions(enableLrcLib = prefs.enableLrcLib, enableAmllTtmlDb = prefs.enableAmllTtmlDb)
        } else {
            LyricsFetchOptions()
        }
        val key = LookupKey(song.serverId, song.id, mode, options)
        val context = currentCoroutineContext()
        val flight = synchronized(lock) {
            context.ensureActive()
            val existing = flights[key]?.takeUnless { it.result.isCompleted }
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                if (!force && cooldowns[key]?.let { elapsedMs() < it.untilMs } == true) return null
                // Waiters own the request together. The last departing waiter cancels it.
                val result = CoroutineScope(context.minusKey(Job)).async(start = CoroutineStart.LAZY) {
                    fetchAndCache(song, key, force)
                }
                Flight(result).also { flights[key] = it }
            }
        }
        try {
            return flight.result.await()
        } finally {
            synchronized(lock) {
                if (--flight.waiters == 0 && flights[key] === flight) {
                    flights.remove(key)
                    flight.result.cancel()
                }
            }
        }
    }

    private suspend fun fetchAndCache(song: Song, key: LookupKey, force: Boolean): LyricsTrack? {
        val context = currentCoroutineContext()
        if (!force) cacheRepository.getCachedLyrics(song.serverId, song.id).decode(song)?.let { return it }

        var failed = false
        for (provider in orderedProviders) {
            if (key.mode == LyricsLookupMode.LOCAL_ONLY && provider.requiresNetwork) continue
            context.ensureActive()
            val track = try {
                provider.fetch(song, key.options)?.takeUnless { it.isEmpty }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
                null
            } ?: continue

            val adjustedTrack = saveTrack(song, track)
            synchronized(lock) { cooldowns.remove(key) }
            return adjustedTrack
        }

        if (key.mode == LyricsLookupMode.ONLINE) {
            synchronized(lock) {
                context.ensureActive()
                val outcome = if (failed) LookupOutcome.ERROR else LookupOutcome.MISSING
                cooldowns[key] = Cooldown(elapsedMs() + outcome.ttlMs)
                if (cooldowns.size > MAX_COOLDOWNS) cooldowns.remove(cooldowns.keys.first())
            }
        }
        return null
    }

    private suspend fun saveTrack(song: Song, track: LyricsTrack): LyricsTrack {
        val context = currentCoroutineContext()
        context.ensureActive()
        val payload = LyricsTrackSerializer.encode(track)
        return cacheWrites.withLock {
            val userOffset = cacheRepository.getCachedLyrics(song.serverId, song.id)?.userOffsetMs ?: 0L
            val clampedOffset = CachedLyricsRecord.clampUserOffsetMs(userOffset)
            context.ensureActive()
            cacheRepository.saveCachedLyrics(
                CachedLyricsRecord(
                    serverId = song.serverId,
                    songId = song.id,
                    source = track.source,
                    language = track.language,
                    displayTitle = track.displayTitle,
                    displayArtist = track.displayArtist,
                    offsetMs = track.offsetMs,
                    userOffsetMs = clampedOffset,
                    isSynced = track.isSynced,
                    formatVersion = CachedLyricsRecord.CURRENT_FORMAT_VERSION,
                    payloadJson = payload,
                    cachedAtEpochMs = clockMs(),
                ),
            )
            track.copy(offsetMs = track.offsetMs + clampedOffset)
        }
    }

    private fun CachedLyricsRecord?.decode(song: Song): LyricsTrack? =
        this?.takeIf { it.formatVersion == CachedLyricsRecord.CURRENT_FORMAT_VERSION }?.let { record ->
            LyricsTrackSerializer.decode(record.payloadJson, song.id, song.serverId, record.userOffsetMs, record.source)
        }

    private data class LookupKey(
        val serverId: ServerId,
        val songId: String,
        val mode: LyricsLookupMode,
        val options: LyricsFetchOptions,
    )

    private class Flight(val result: Deferred<LyricsTrack?>, var waiters: Int = 1)
    private data class Cooldown(val untilMs: Long)

    private enum class LookupOutcome(val ttlMs: Long) {
        MISSING(5 * 60_000L),
        ERROR(30_000L),
    }

    private companion object {
        const val MAX_COOLDOWNS = 512
    }
}
