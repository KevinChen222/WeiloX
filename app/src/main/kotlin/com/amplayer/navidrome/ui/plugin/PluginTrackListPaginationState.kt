package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import kotlin.coroutines.coroutineContext
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal const val PLUGIN_PLAYBACK_MAX_PAGES: Int = 10
internal const val PLUGIN_PLAYBACK_MAX_TRACKS: Int = 1_000

/**
 * Per-route pagination state for plugin track lists (playlists and multi-page albums), decoupled
 * from Room so >100-track playlists and box-set albums paginate smoothly across every page.
 */
@Immutable
data class PluginTrackListPaginationState(
    val songsPage: Int = 0,
    val songsIsEnd: Boolean = true,
    val songsNextPage: Int? = null,
    val isLoadingMoreSongs: Boolean = false,
    val songsLoadMoreError: String? = null,
) {
    val hasMoreSongs: Boolean
        get() = !songsIsEnd && (songsNextPage != null || songsPage >= 1)

    val nextSongsPageToLoad: Int?
        get() = if (songsIsEnd) null else (songsNextPage ?: (songsPage + 1).coerceAtLeast(2))

    /**
     * Merges a fetched track page into [existingSongs].
     *
     * - Page 1 preserves the list as returned (allowing intentional duplicate song IDs inside a
     *   playlist while relying on index-qualified Compose keys for crash safety).
     * - Pages `> 1` drop items whose ID already appeared in [existingSongs] to eliminate boundary
     *   overlaps and stop immediately if a misbehaving plugin repeats an earlier page with
     *   `isEnd = false`.
     */
    fun mergeSongsPageResult(
        existingSongs: List<Song>,
        pageResult: PluginCatalogPage<Song>,
    ): Pair<ImmutableList<Song>, PluginTrackListPaginationState> {
        val mergedSongs: ImmutableList<Song>
        val addedCount: Int
        if (pageResult.page <= 1) {
            mergedSongs = pageResult.items.toImmutableList()
            addedCount = mergedSongs.size
        } else {
            val existingIds = existingSongs.mapTo(HashSet(existingSongs.size)) { it.id }
            val freshItems = pageResult.items.filter { it.id !in existingIds }
            addedCount = freshItems.size
            mergedSongs = if (freshItems.isEmpty()) {
                existingSongs.toImmutableList()
            } else {
                (existingSongs + freshItems).toImmutableList()
            }
        }
        val reachedEnd = pageResult.isEnd ||
            pageResult.items.isEmpty() ||
            (pageResult.page > 1 && addedCount <= 0)
        val nextState = copy(
            songsPage = maxOf(songsPage, pageResult.page),
            songsIsEnd = reachedEnd,
            songsNextPage = if (reachedEnd) null else pageResult.page + 1,
            isLoadingMoreSongs = false,
            songsLoadMoreError = null,
        )
        return mergedSongs to nextState
    }

    companion object {
        fun fromInitialPlaylistDetail(detail: PluginPlaylistDetail): PluginTrackListPaginationState =
            fromInitialPage(
                pageNumber = detail.page.page,
                itemCount = detail.songs.size,
                songsIsEnd = detail.songsIsEnd,
                songsNextPage = detail.songsNextPage,
            )

        fun fromInitialAlbumDetail(detail: PluginAlbumDetail): PluginTrackListPaginationState =
            fromInitialPage(
                pageNumber = detail.page.page,
                itemCount = detail.songs.size,
                songsIsEnd = detail.songsIsEnd,
                songsNextPage = detail.songsNextPage,
            )

        fun fromInitialPodcastDetail(detail: PluginPodcastDetail): PluginTrackListPaginationState =
            fromInitialPage(
                pageNumber = detail.page,
                itemCount = detail.episodes.size,
                songsIsEnd = detail.isEnd,
                songsNextPage = detail.nextPage,
            )

        private fun fromInitialPage(
            pageNumber: Int,
            itemCount: Int,
            songsIsEnd: Boolean,
            songsNextPage: Int?,
        ): PluginTrackListPaginationState {
            val resolvedEnd = songsIsEnd || itemCount == 0
            val resolvedNext = if (resolvedEnd) {
                null
            } else {
                songsNextPage?.takeIf { it > pageNumber } ?: (pageNumber + 1)
            }
            return PluginTrackListPaginationState(
                songsPage = pageNumber.coerceAtLeast(1),
                songsIsEnd = resolvedEnd,
                songsNextPage = resolvedNext,
                isLoadingMoreSongs = false,
                songsLoadMoreError = null,
            )
        }
    }
}

internal data class BoundedPluginSongsResult(
    val songs: ImmutableList<Song>,
    val pagination: PluginTrackListPaginationState,
)

/**
 * Sequentially paginates remaining pages of a plugin track list up to [maxPages] total pages and
 * [maxTracks] total tracks. Stops gracefully on session change, end-of-list, or transient page
 * fetch failure while returning all tracks accumulated so far; rethrows [CancellationException].
 */
internal suspend fun collectBoundedPluginSongs(
    initialSongs: List<Song>,
    initialPagination: PluginTrackListPaginationState,
    maxPages: Int = PLUGIN_PLAYBACK_MAX_PAGES,
    maxTracks: Int = PLUGIN_PLAYBACK_MAX_TRACKS,
    isStillCurrent: () -> Boolean = { true },
    fetchPage: suspend (page: Int) -> Result<PluginCatalogPage<Song>>,
    onPageMerged: (ImmutableList<Song>, PluginTrackListPaginationState) -> Unit = { _, _ -> },
): BoundedPluginSongsResult {
    var accumulated: ImmutableList<Song> = initialSongs.toImmutableList()
    var state = initialPagination
    val pageCap = maxPages.coerceAtLeast(1)
    val trackCap = maxTracks.coerceAtLeast(1)
    val effectiveTrackCap = maxOf(trackCap, initialSongs.size)

    while (
        state.hasMoreSongs &&
        state.songsPage < pageCap &&
        accumulated.size < trackCap &&
        isStillCurrent()
    ) {
        coroutineContext.ensureActive()
        val nextPage = state.nextSongsPageToLoad ?: break
        val pageResult = try {
            fetchPage(nextPage)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            break
        }
        coroutineContext.ensureActive()
        if (!isStillCurrent()) break
        val page = pageResult.getOrNull() ?: break
        val (merged, nextState) = state.mergeSongsPageResult(accumulated, page)
        accumulated = merged
        state = nextState
        onPageMerged(accumulated, state)
    }

    val boundedSongs = if (accumulated.size > effectiveTrackCap) {
        accumulated.subList(0, effectiveTrackCap).toImmutableList()
    } else {
        accumulated
    }
    return BoundedPluginSongsResult(
        songs = boundedSongs,
        pagination = state,
    )
}

/**
 * Produces unique Compose LazyColumn keys for album tracks: the first occurrence of each song ID
 * keeps `song.id` (preserving existing UI test keys), while any duplicate ID gets an index suffix
 * so Compose never throws on duplicate track IDs across discs or paginated responses.
 */
internal fun resolveDuplicateSafeTrackKeys(songs: List<Song>): List<String> {
    if (songs.isEmpty()) return emptyList()
    val seenIds = HashSet<String>(songs.size)
    return songs.mapIndexed { index, song ->
        if (seenIds.add(song.id)) song.id else "${song.id}_$index"
    }
}
