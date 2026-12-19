package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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

internal fun lyricsCacheVariant(
    options: LyricsFetchOptions,
    formatVersion: Int = CachedLyricsRecord.CURRENT_FORMAT_VERSION,
): String = "v=$formatVersion|lrc=${options.enableLrcLib}|amll=${options.enableAmllTtmlDb}"

internal class DefaultLyricsRepository(
    private val cacheRepository: LyricsCacheRepository,
    private val preferencesRepository: LyricsPreferencesRepository,
    providers: Set<@JvmSuppressWildcards LyricsProvider>,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val otherCacheRepository: OtherCacheRepository? = null,
) : LyricsRepository {

    private val orderedProviders = providers.sortedBy { it.priority }
    private val lock = Any()
    private val cacheWrites = Mutex()
    private val flights = mutableMapOf<LookupKey, Flight>()
    private val cooldowns = LinkedHashMap<LookupKey, Cooldown>(16, 0.75f, true)

    override fun observeLyrics(song: Song, mode: LyricsLookupMode): Flow<LyricsLoadResult> = channelFlow {
        if (mode == LyricsLookupMode.CACHE_ONLY) {
            cacheRepository.observeCachedLyrics(song.serverId, song.id)
                .map { cached -> LyricsLoadResult(cached.decode(song), cached?.userOffsetMs ?: 0L) }
                .collect { send(it) }
            return@channelFlow
        }

        val initialRecord = cacheRepository.getCachedLyrics(song.serverId, song.id)
        val initialTrack = initialRecord.decode(song)
        val initialOffset = initialRecord?.userOffsetMs ?: 0L
        var reusableRecord: CachedLyricsRecord? = if (initialTrack != null) initialRecord else null
        var reusableTrack: LyricsTrack? = initialTrack
        val observed = cacheRepository.observeCachedLyrics(song.serverId, song.id).map { cached ->
            val prevRecord = reusableRecord
            val prevTrack = reusableTrack
            val track = if (
                cached != null &&
                prevRecord != null &&
                prevTrack != null &&
                cached.formatVersion == prevRecord.formatVersion &&
                cached.source == prevRecord.source &&
                cached.userOffsetMs == prevRecord.userOffsetMs &&
                cached.payloadJson == prevRecord.payloadJson
            ) {
                prevTrack
            } else {
                cached.decode(song)?.also { decoded ->
                    reusableRecord = cached
                    reusableTrack = decoded
                } ?: run {
                    reusableRecord = null
                    reusableTrack = null
                    null
                }
            }
            LyricsLoadResult(track, cached?.userOffsetMs ?: 0L)
        }

        if (initialTrack == null) {
            val options = resolveOptions(mode)
            val variant = lyricsCacheVariant(options)
            val skipDueToPersistentMissing = !song.serverId.isLocalFolderId &&
                mode == LyricsLookupMode.ONLINE &&
                otherCacheRepository?.isFresh(
                    serverId = song.serverId,
                    kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                    resourceId = song.id,
                    variant = variant,
                ) == true

            if (skipDueToPersistentMissing) {
                otherCacheRepository?.touchAccessed(
                    serverId = song.serverId,
                    kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                    resourceId = song.id,
                    variant = variant,
                )
            } else {
                send(LyricsLoadResult(track = null, userOffsetMs = initialOffset, isLoading = true))
                lookup(song, mode, force = false)
            }
            observed.collect { send(it) }
        } else {
            val shouldSwrRefresh = shouldBackgroundRevalidate(song, mode, initialRecord!!)
            val refreshJob = if (shouldSwrRefresh) {
                launch(start = CoroutineStart.LAZY) {
                    try {
                        lookup(song, mode, force = true, isBackgroundSwr = true)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Preserve stale cached lyrics when silent background revalidation fails.
                    }
                }
            } else {
                null
            }
            var startedRefresh = false
            observed.collect { snapshot ->
                send(snapshot)
                if (!startedRefresh && refreshJob != null) {
                    startedRefresh = true
                    refreshJob.start()
                }
            }
            refreshJob?.cancel()
        }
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

    private suspend fun resolveOptions(mode: LyricsLookupMode): LyricsFetchOptions =
        if (mode == LyricsLookupMode.ONLINE) {
            val prefs = preferencesRepository.currentPreferences()
            LyricsFetchOptions(enableLrcLib = prefs.enableLrcLib, enableAmllTtmlDb = prefs.enableAmllTtmlDb)
        } else {
            LyricsFetchOptions()
        }

    private suspend fun shouldBackgroundRevalidate(
        song: Song,
        mode: LyricsLookupMode,
        cachedRecord: CachedLyricsRecord,
    ): Boolean {
        if (mode != LyricsLookupMode.ONLINE) return false
        if (song.serverId.isLocalFolderId) return false
        if (cachedRecord.source == LyricsSource.EMBEDDED_TAG) return false
        val options = resolveOptions(mode)
        val variant = lyricsCacheVariant(options, cachedRecord.formatVersion)
        val ledger = otherCacheRepository
        val isFresh = if (ledger != null) {
            ledger.isFresh(
                serverId = song.serverId,
                kind = CacheResourceKind.REMOTE_LYRICS,
                resourceId = song.id,
                variant = variant,
            )
        } else {
            isCacheTimestampFresh(
                validatedAtEpochMs = cachedRecord.cachedAtEpochMs,
                nowEpochMs = clockMs(),
                ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.REMOTE_LYRICS),
            )
        }
        if (isFresh) {
            ledger?.touchAccessed(
                serverId = song.serverId,
                kind = CacheResourceKind.REMOTE_LYRICS,
                resourceId = song.id,
                variant = variant,
            )
            return false
        }
        val key = LookupKey(song.serverId, song.id, mode, options)
        val activeGen = currentClearGeneration()
        val inCooldown = synchronized(lock) {
            cooldowns[key]?.let { it.generation == activeGen && elapsedMs() < it.untilMs } == true
        }
        return !inCooldown
    }

    private fun currentClearGeneration(): Long = otherCacheRepository?.currentGeneration() ?: 0L

    private suspend fun lookup(
        song: Song,
        mode: LyricsLookupMode,
        force: Boolean,
        isBackgroundSwr: Boolean = false,
    ): LyricsTrack? {
        val options = resolveOptions(mode)
        val variant = lyricsCacheVariant(options)
        val key = LookupKey(song.serverId, song.id, mode, options)
        val context = currentCoroutineContext()
        val activeGen = currentClearGeneration()

        if (!force && !song.serverId.isLocalFolderId && mode == LyricsLookupMode.ONLINE) {
            if (otherCacheRepository?.isFresh(
                    serverId = song.serverId,
                    kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                    resourceId = song.id,
                    variant = variant,
                ) == true
            ) {
                otherCacheRepository.touchAccessed(
                    serverId = song.serverId,
                    kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                    resourceId = song.id,
                    variant = variant,
                )
                return null
            }
        }

        val flight = synchronized(lock) {
            context.ensureActive()
            val existing = flights[key]?.takeUnless { it.result.isCompleted }
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                if (!force && cooldowns[key]?.let { it.generation == activeGen && elapsedMs() < it.untilMs } == true) {
                    return null
                }
                // Waiters own the request together. The last departing waiter cancels it.
                val result = CoroutineScope(context.minusKey(Job)).async(start = CoroutineStart.LAZY) {
                    fetchAndCache(song, key, variant, force, isBackgroundSwr)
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

    private suspend fun fetchAndCache(
        song: Song,
        key: LookupKey,
        variant: String,
        force: Boolean,
        isBackgroundSwr: Boolean,
    ): LyricsTrack? {
        val context = currentCoroutineContext()
        if (!force) cacheRepository.getCachedLyrics(song.serverId, song.id).decode(song)?.let { return it }

        val startGen = currentClearGeneration()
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

            val adjustedTrack = saveTrack(song, track, key.mode, variant, startGen)
            synchronized(lock) { cooldowns.remove(key) }
            return adjustedTrack
        }

        if (key.mode == LyricsLookupMode.ONLINE) {
            context.ensureActive()
            val outcome = if (failed) LookupOutcome.ERROR else LookupOutcome.MISSING
            val postGen = currentClearGeneration()
            synchronized(lock) {
                cooldowns[key] = Cooldown(untilMs = elapsedMs() + outcome.ttlMs, generation = postGen)
                if (cooldowns.size > MAX_COOLDOWNS) cooldowns.remove(cooldowns.keys.first())
            }
            if (!song.serverId.isLocalFolderId && otherCacheRepository != null) {
                if (failed) {
                    otherCacheRepository.markAttemptFailed(
                        serverId = song.serverId,
                        kind = if (isBackgroundSwr) CacheResourceKind.REMOTE_LYRICS else CacheResourceKind.REMOTE_LYRICS_MISSING,
                        resourceId = song.id,
                        variant = variant,
                        retryAfterMs = LookupOutcome.ERROR.ttlMs,
                    )
                } else if (!isBackgroundSwr) {
                    // Confirmed missing lyrics: persist negative cache entry across restarts.
                    otherCacheRepository.markValidated(
                        serverId = song.serverId,
                        kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                        resourceId = song.id,
                        variant = variant,
                        completeness = CacheCompleteness.EMPTY_CONFIRMED,
                        expectedGeneration = startGen,
                    )
                }
            }
        }
        return null
    }

    private suspend fun saveTrack(
        song: Song,
        track: LyricsTrack,
        mode: LyricsLookupMode,
        variant: String,
        startGen: Long,
    ): LyricsTrack {
        val context = currentCoroutineContext()
        context.ensureActive()
        val payload = LyricsTrackSerializer.encode(track)
        return cacheWrites.withLock {
            val userOffset = cacheRepository.getCachedLyrics(song.serverId, song.id)?.userOffsetMs ?: 0L
            val clampedOffset = CachedLyricsRecord.clampUserOffsetMs(userOffset)
            context.ensureActive()
            val adjusted = track.copy(offsetMs = track.offsetMs + clampedOffset)
            val isRemoteOnline = !song.serverId.isLocalFolderId && mode == LyricsLookupMode.ONLINE
            if (isRemoteOnline && otherCacheRepository != null && otherCacheRepository.currentGeneration() != startGen) {
                // Other Cache was cleared while this remote lookup was in flight; skip writing stale data.
                return@withLock adjusted
            }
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
            if (isRemoteOnline && otherCacheRepository != null) {
                otherCacheRepository.invalidate(
                    serverId = song.serverId,
                    kind = CacheResourceKind.REMOTE_LYRICS_MISSING,
                    resourceId = song.id,
                )
                otherCacheRepository.markValidated(
                    serverId = song.serverId,
                    kind = CacheResourceKind.REMOTE_LYRICS,
                    resourceId = song.id,
                    variant = variant,
                    completeness = CacheCompleteness.FULL,
                    approxBytes = (utf8ByteLength(payload) + 160).toLong(),
                    expectedGeneration = startGen,
                )
            }
            adjusted
        }
    }

    private fun CachedLyricsRecord?.decode(song: Song): LyricsTrack? =
        this?.takeIf { it.formatVersion == CachedLyricsRecord.CURRENT_FORMAT_VERSION }?.let { record ->
            LyricsTrackSerializer.decode(record.payloadJson, song.id, song.serverId, record.userOffsetMs, record.source)
        }

    private fun utf8ByteLength(text: String): Int {
        var bytes = 0
        var i = 0
        val length = text.length
        while (i < length) {
            val ch = text[i]
            val code = ch.code
            when {
                code < 0x80 -> bytes += 1
                code < 0x800 -> bytes += 2
                ch.isHighSurrogate() && i + 1 < length && text[i + 1].isLowSurrogate() -> {
                    bytes += 4
                    i += 1
                }
                ch.isSurrogate() -> bytes += 1
                else -> bytes += 3
            }
            i += 1
        }
        return bytes
    }

    private data class LookupKey(
        val serverId: ServerId,
        val songId: String,
        val mode: LyricsLookupMode,
        val options: LyricsFetchOptions,
    )

    private class Flight(val result: Deferred<LyricsTrack?>, var waiters: Int = 1)
    private data class Cooldown(val untilMs: Long, val generation: Long)

    private enum class LookupOutcome(val ttlMs: Long) {
        MISSING(5 * 60_000L),
        ERROR(30_000L),
    }

    private companion object {
        const val MAX_COOLDOWNS = 512
    }
}
