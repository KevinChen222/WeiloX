package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Per-route pagination state for plugin artist discography (`albums` and `songs`), decoupled from
 * Room so prolific artists (50–200+ albums) paginate cleanly through every page without duplicates.
 */
@Immutable
data class PluginArtistPaginationState(
    val albumsPage: Int = 0,
    val albumsIsEnd: Boolean = true,
    val albumsNextPage: Int? = null,
    val isLoadingMoreAlbums: Boolean = false,
    val albumsLoadMoreError: String? = null,
    val songs: ImmutableList<Song> = persistentListOf(),
    val songsPage: Int = 0,
    val songsIsEnd: Boolean = true,
    val songsNextPage: Int? = null,
    val isLoadingMoreSongs: Boolean = false,
    val songsLoadMoreError: String? = null,
) {
    val hasMoreAlbums: Boolean
        get() = !albumsIsEnd && (albumsNextPage != null || albumsPage >= 1)

    val nextAlbumsPageToLoad: Int?
        get() = if (albumsIsEnd) null else (albumsNextPage ?: (albumsPage + 1).coerceAtLeast(2))

    val hasMoreSongs: Boolean
        get() = !songsIsEnd && (songsNextPage != null || songsPage >= 1)

    val nextSongsPageToLoad: Int?
        get() = if (songsIsEnd) null else (songsNextPage ?: (songsPage + 1).coerceAtLeast(2))

    fun mergeAlbumsPageResult(
        existingAlbums: List<Album>,
        pageResult: PluginCatalogPage<Album>,
    ): Pair<ImmutableList<Album>, PluginArtistPaginationState> {
        val mergedAlbums = if (pageResult.page <= 1) {
            pageResult.items.distinctBy { it.id }.toImmutableList()
        } else {
            (existingAlbums + pageResult.items).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = mergedAlbums.size - existingAlbums.distinctBy { it.id }.size
        val reachedEnd = pageResult.isEnd ||
            pageResult.items.isEmpty() ||
            (pageResult.page > 1 && addedCount <= 0)
        val nextState = copy(
            albumsPage = maxOf(albumsPage, pageResult.page),
            albumsIsEnd = reachedEnd,
            albumsNextPage = if (reachedEnd) null else pageResult.page + 1,
            isLoadingMoreAlbums = false,
            albumsLoadMoreError = null,
        )
        return mergedAlbums to nextState
    }

    fun mergeSongsPageResult(
        pageResult: PluginCatalogPage<Song>,
    ): PluginArtistPaginationState {
        val mergedSongs = if (pageResult.page <= 1) {
            pageResult.items.distinctBy { it.id }.toImmutableList()
        } else {
            (songs + pageResult.items).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = mergedSongs.size - songs.size
        val reachedEnd = pageResult.isEnd ||
            pageResult.items.isEmpty() ||
            (pageResult.page > 1 && addedCount <= 0)
        return copy(
            songs = mergedSongs,
            songsPage = maxOf(songsPage, pageResult.page),
            songsIsEnd = reachedEnd,
            songsNextPage = if (reachedEnd) null else pageResult.page + 1,
            isLoadingMoreSongs = false,
            songsLoadMoreError = null,
        )
    }

    companion object {
        fun fromInitialDetail(detail: PluginArtistDetail): PluginArtistPaginationState {
            val albumsEnd = detail.albumsIsEnd || detail.albums.items.isEmpty()
            val songsEnd = detail.songsIsEnd || detail.songs.items.isEmpty()
            val resolvedAlbumsNext = if (albumsEnd) {
                null
            } else {
                detail.albumsNextPage?.takeIf { it > detail.albums.page } ?: (detail.albums.page + 1)
            }
            val resolvedSongsNext = if (songsEnd) {
                null
            } else {
                detail.songsNextPage?.takeIf { it > detail.songs.page } ?: (detail.songs.page + 1)
            }
            return PluginArtistPaginationState(
                albumsPage = detail.albums.page,
                albumsIsEnd = albumsEnd,
                albumsNextPage = resolvedAlbumsNext,
                isLoadingMoreAlbums = false,
                albumsLoadMoreError = null,
                songs = detail.songs.items.distinctBy { it.id }.toImmutableList(),
                songsPage = detail.songs.page,
                songsIsEnd = songsEnd,
                songsNextPage = resolvedSongsNext,
                isLoadingMoreSongs = false,
                songsLoadMoreError = null,
            )
        }
    }
}
