package com.amplayer.navidrome.ui

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs

/**
 * Classifies how complete a cached [AlbumWithSongs] snapshot is relative to its summary metadata.
 */
@Immutable
internal sealed interface AlbumCacheCompleteness {
    /** Local library album with tracks, or remote album whose cached tracks meet/exceed the expected count. */
    @Immutable
    data class Complete(val songs: List<Song>) : AlbumCacheCompleteness

    /** Remote album with cached tracks whose expected total track count is unknown (`songCount == 0`). */
    @Immutable
    data class UnknownCompleteness(val songs: List<Song>) : AlbumCacheCompleteness

    /** Remote album known to have fewer cached tracks than its expected track count. */
    @Immutable
    data class Partial(val songs: List<Song>, val expectedCount: Int) : AlbumCacheCompleteness

    /** No cached album detail or zero cached tracks. */
    data object Empty : AlbumCacheCompleteness
}

/**
 * User-visible transient feedback emitted by album quick-play when online refresh fails.
 */
@Immutable
sealed interface AlbumPlaybackNotice {
    @Immutable
    data class PartialCacheFallback(
        val cachedCount: Int,
        val expectedCount: Int,
    ) : AlbumPlaybackNotice

    data object LoadFailed : AlbumPlaybackNotice
}

@Immutable
internal data class AlbumQuickPlayResolution(
    val songs: List<Song>,
    val notice: AlbumPlaybackNotice? = null,
)

/**
 * Classifies cached album tracks against [summaryAlbum] and [cached] metadata.
 *
 * For remote albums, [cached]'s own positive `songCount` takes precedence over [summaryAlbum]'s
 * `songCount` so a fresher complete Room snapshot is not treated as incomplete against a stale
 * browse summary. When both report `0`, the result is [AlbumCacheCompleteness.UnknownCompleteness]
 * rather than [AlbumCacheCompleteness.Partial].
 */
internal fun classifyAlbumCacheCompleteness(
    summaryAlbum: Album,
    cached: AlbumWithSongs?,
): AlbumCacheCompleteness {
    if (cached == null || cached.songs.isEmpty()) {
        return AlbumCacheCompleteness.Empty
    }
    if (summaryAlbum.serverId.isLocalFolderId) {
        return AlbumCacheCompleteness.Complete(cached.songs)
    }
    val expectedTrackCount = cached.album.songCount.takeIf { it > 0 } ?: summaryAlbum.songCount
    return when {
        expectedTrackCount <= 0 -> AlbumCacheCompleteness.UnknownCompleteness(cached.songs)
        cached.songs.size >= expectedTrackCount -> AlbumCacheCompleteness.Complete(cached.songs)
        else -> AlbumCacheCompleteness.Partial(
            songs = cached.songs,
            expectedCount = expectedTrackCount,
        )
    }
}

/**
 * Resolves quick-play tracks and optional user feedback for an album fetch.
 *
 * When [refreshed] provides non-empty tracks, plays them with no notice. Otherwise falls back to
 * [cached] classified by [classifyAlbumCacheCompleteness]: plays complete or unknown-completeness
 * caches silently, plays known-incomplete caches with [AlbumPlaybackNotice.PartialCacheFallback],
 * and emits [AlbumPlaybackNotice.LoadFailed] when no tracks are available.
 */
internal fun resolveAlbumQuickPlay(
    summaryAlbum: Album,
    refreshed: AlbumWithSongs?,
    cached: AlbumWithSongs?,
): AlbumQuickPlayResolution {
    val refreshedSongs = refreshed?.songs.orEmpty()
    if (refreshedSongs.isNotEmpty()) {
        return AlbumQuickPlayResolution(songs = refreshedSongs, notice = null)
    }
    return when (val completeness = classifyAlbumCacheCompleteness(summaryAlbum, cached)) {
        is AlbumCacheCompleteness.Complete -> AlbumQuickPlayResolution(
            songs = completeness.songs,
            notice = null,
        )
        is AlbumCacheCompleteness.UnknownCompleteness -> AlbumQuickPlayResolution(
            songs = completeness.songs,
            notice = null,
        )
        is AlbumCacheCompleteness.Partial -> AlbumQuickPlayResolution(
            songs = completeness.songs,
            notice = AlbumPlaybackNotice.PartialCacheFallback(
                cachedCount = completeness.songs.size,
                expectedCount = completeness.expectedCount,
            ),
        )
        AlbumCacheCompleteness.Empty -> AlbumQuickPlayResolution(
            songs = emptyList(),
            notice = AlbumPlaybackNotice.LoadFailed,
        )
    }
}
