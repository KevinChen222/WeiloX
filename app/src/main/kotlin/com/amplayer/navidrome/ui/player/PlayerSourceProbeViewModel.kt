package com.amplayer.navidrome.ui.player

import androidx.lifecycle.ViewModel
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.SourceAudioTrackProbe
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

internal data class SongProbeCacheKey(
    val serverId: ServerId,
    val songId: String,
    val path: String?,
    val sizeBytes: Long?,
    val offlineMode: Boolean,
) {
    companion object {
        fun from(song: Song, offlineMode: Boolean): SongProbeCacheKey = SongProbeCacheKey(
            serverId = song.serverId,
            songId = song.id,
            path = song.path,
            sizeBytes = song.sizeBytes,
            offlineMode = offlineMode,
        )
    }
}

/**
 * Bounded per-song LRU cache for on-demand source audio track probing, preventing repeated HTTP
 * Range probes when reopening the audio quality details dialog or revisiting the same track.
 */
internal class SourceProbeResultCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val entries = object : LinkedHashMap<SongProbeCacheKey, List<AudioTrackInfo>>(
        maxEntries,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<SongProbeCacheKey, List<AudioTrackInfo>>?,
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: SongProbeCacheKey): List<AudioTrackInfo>? = entries[key]

    @Synchronized
    fun put(key: SongProbeCacheKey, tracks: List<AudioTrackInfo>) {
        entries[key] = tracks
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64
    }
}

/**
 * Pure gate + cache coordinator for on-demand source probing:
 * returns cached tracks if already probed, never invokes [fetch] when [shouldProbe] is `false`,
 * and caches fetched results by song identity when [shouldProbe] is `true`.
 */
internal suspend fun resolveOnDemandProbedTracks(
    song: Song?,
    offlineMode: Boolean,
    shouldProbe: Boolean,
    cache: SourceProbeResultCache,
    fetch: suspend (Song, Boolean) -> List<AudioTrackInfo>,
): List<AudioTrackInfo> {
    if (song == null) return emptyList()
    val key = SongProbeCacheKey.from(song, offlineMode)
    cache.get(key)?.let { return it }
    if (!shouldProbe) return emptyList()
    val probed = fetch(song, offlineMode)
    cache.put(key, probed)
    return probed
}

@HiltViewModel
class PlayerSourceProbeViewModel @Inject constructor(
    private val sourceProbe: SourceAudioTrackProbe,
) : ViewModel() {
    private val cache = SourceProbeResultCache()

    internal fun cachedTracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo>? =
        cache.get(SongProbeCacheKey.from(song, offlineMode))

    internal suspend fun tracksIfRequested(
        song: Song?,
        offlineMode: Boolean,
        shouldProbe: Boolean,
    ): List<AudioTrackInfo> = resolveOnDemandProbedTracks(
        song = song,
        offlineMode = offlineMode,
        shouldProbe = shouldProbe,
        cache = cache,
        fetch = sourceProbe::tracks,
    )

    suspend fun tracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo> =
        tracksIfRequested(song = song, offlineMode = offlineMode, shouldProbe = true)
}
