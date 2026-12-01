package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Snapshot emitted by [LyricsRepository.observeLyrics] for a single [Song].
 */
data class LyricsLoadResult(
    val track: LyricsTrack? = null,
    val userOffsetMs: Long = 0L,
    val isLoading: Boolean = false,
)

/**
 * High-level cache-first lyrics repository orchestrating Room cache + Hilt `@IntoSet` provider chain.
 */
interface LyricsRepository {

    /**
     * Observes lyrics for [song]:
     * 1. Emits immediately from local Room cache (including persisted per-song `userOffsetMs`).
     * 2. On cache miss, executes registered [LyricsProvider]s in priority order and persists the
     *    normalized [LyricsTrack] to Room so subsequent plays load instantaneously.
     */
    fun observeLyrics(song: Song): Flow<LyricsLoadResult>

    /**
     * Forces a fresh lookup across the priority provider chain, preserving existing `userOffsetMs`.
     */
    suspend fun refreshLyrics(song: Song): LyricsTrack?

    /**
     * Updates and persists the per-song user timing offset (clamped to `-2000L..2000L` ms).
     */
    suspend fun updateUserOffsetMs(
        serverId: ServerId,
        songId: String,
        offsetMs: Long,
    )
}

internal class DefaultLyricsRepository(
    private val cacheRepository: LyricsCacheRepository,
    private val preferencesRepository: LyricsPreferencesRepository,
    providers: Set<@JvmSuppressWildcards LyricsProvider>,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : LyricsRepository {

    private val orderedProviders: List<LyricsProvider> = providers.sortedBy { it.priority }

    override fun observeLyrics(song: Song): Flow<LyricsLoadResult> = channelFlow {
        var fetchTriggered = false

        cacheRepository.observeCachedLyrics(song.serverId, song.id).collectLatest { cached ->
            val decoded = cached?.takeIf { it.formatVersion == CachedLyricsRecord.CURRENT_FORMAT_VERSION }?.let { rec ->
                LyricsTrackSerializer.decode(
                    payload = rec.payloadJson,
                    songId = song.id,
                    serverId = song.serverId,
                    userOffsetMs = rec.userOffsetMs,
                    overrideSource = rec.source,
                )
            }

            if (decoded != null) {
                send(
                    LyricsLoadResult(
                        track = decoded,
                        userOffsetMs = cached.userOffsetMs,
                        isLoading = false,
                    ),
                )
                return@collectLatest
            }

            if (!fetchTriggered) {
                fetchTriggered = true
                send(
                    LyricsLoadResult(
                        track = null,
                        userOffsetMs = cached?.userOffsetMs ?: 0L,
                        isLoading = true,
                    ),
                )
                launch {
                    val fetched = fetchAndCache(song, existingUserOffsetMs = cached?.userOffsetMs ?: 0L)
                    if (fetched == null) {
                        send(
                            LyricsLoadResult(
                                track = null,
                                userOffsetMs = cached?.userOffsetMs ?: 0L,
                                isLoading = false,
                            ),
                        )
                    }
                }
            }
        }
    }

    override suspend fun refreshLyrics(song: Song): LyricsTrack? {
        val existingOffset = cacheRepository.getCachedLyrics(song.serverId, song.id)?.userOffsetMs ?: 0L
        return fetchAndCache(song, existingUserOffsetMs = existingOffset)
    }

    override suspend fun updateUserOffsetMs(
        serverId: ServerId,
        songId: String,
        offsetMs: Long,
    ) {
        val clamped = CachedLyricsRecord.clampUserOffsetMs(offsetMs)
        cacheRepository.updateUserOffsetMs(
            serverId = serverId,
            songId = songId,
            userOffsetMs = clamped,
        )
    }

    private suspend fun fetchAndCache(
        song: Song,
        existingUserOffsetMs: Long,
    ): LyricsTrack? {
        val prefs = preferencesRepository.currentPreferences()
        val options = LyricsFetchOptions(
            enableLrcLib = prefs.enableLrcLib,
            enableAmllTtmlDb = prefs.enableAmllTtmlDb,
        )

        var resolved: LyricsTrack? = null
        for (provider in orderedProviders) {
            val candidate = runCatching { provider.fetch(song, options) }.getOrNull()
            if (candidate != null && !candidate.isEmpty) {
                resolved = candidate
                break
            }
        }
        val track = resolved ?: return null

        val clampedUserOffset = CachedLyricsRecord.clampUserOffsetMs(existingUserOffsetMs)
        val record = CachedLyricsRecord(
            serverId = song.serverId,
            songId = song.id,
            source = track.source,
            language = track.language,
            displayTitle = track.displayTitle,
            displayArtist = track.displayArtist,
            offsetMs = track.offsetMs,
            userOffsetMs = clampedUserOffset,
            isSynced = track.isSynced,
            formatVersion = CachedLyricsRecord.CURRENT_FORMAT_VERSION,
            payloadJson = LyricsTrackSerializer.encode(track),
            cachedAtEpochMs = clockMs(),
        )
        cacheRepository.saveCachedLyrics(record)

        return track.copy(offsetMs = track.offsetMs + clampedUserOffset)
    }
}
