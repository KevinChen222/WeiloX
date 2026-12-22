package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_PAGES
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

/**
 * Expands a remote `plugin:*` album across bounded track pages for playback while keeping
 * album detail-cache pagination state and session/auth-revision guards consistent across
 * source switches and same-server re-logins.
 */
internal class PluginAlbumPlaybackExpander(
    private val sessionCoordinator: ServerSessionCoordinator,
    private val detailCoordinator: DetailRouteCoordinator,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val sourceRegistry: SourceRegistry?,
) {
    suspend fun expandForPlayback(
        album: Album,
        initialSongs: List<Song>?,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
        expectedAuthRevision: Long? = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == album.serverId }
            ?.authRevision,
    ): AlbumWithSongs? {
        fun isAuthCurrent(): Boolean =
            expectedAuthRevision == null ||
                pluginCoordinator.pluginLibraryState.value.let {
                    it.serverId != album.serverId || it.authRevision == expectedAuthRevision
                }

        fun isCurrent(): Boolean = isSessionCurrent() && isAuthCurrent()

        val registry = sourceRegistry
            ?: return initialSongs?.let { AlbumWithSongs(album = album, songs = it.toImmutableList()) }
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        detailCoordinator.cancelAlbumSongsLoadMore(key)

        val cachedDetail = detailCoordinator.albumDetailCache.snapshot(key, AlbumWithSongs::album).detail
        val cachedPagination = detailCoordinator.albumPaginationSnapshot(key)

        var resolvedAlbum: Album
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (initialSongs != null) {
            resolvedAlbum = cachedDetail?.album ?: album
            startSongs = if (cachedDetail != null && cachedDetail.songs.size >= initialSongs.size) {
                cachedDetail.songs
            } else {
                initialSongs.toImmutableList()
            }
            startPagination = cachedPagination ?: PluginTrackListPaginationState(songsPage = 1, songsIsEnd = true)
        } else if (cachedDetail != null && cachedDetail.songs.isNotEmpty() && cachedPagination != null) {
            resolvedAlbum = cachedDetail.album
            startSongs = cachedDetail.songs
            startPagination = cachedPagination
        } else {
            val firstPage = runSuspendCatching {
                registry.getAlbumDetail(album.serverId, album, page = 1).getOrThrow()
            }.getOrNull() ?: return null
            if (!isCurrent()) return null
            resolvedAlbum = firstPage.album
            startSongs = firstPage.songs
            startPagination = PluginTrackListPaginationState.fromInitialAlbumDetail(firstPage)
            detailCoordinator.albumDetailCache.putDetail(
                key = key,
                detail = firstPage.toAlbumWithSongs(),
                extractSummary = AlbumWithSongs::album,
            )
            detailCoordinator.updateAlbumPaginationState(key) { startPagination }
        }

        if (!isCurrent()) return null

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return AlbumWithSongs(album = resolvedAlbum, songs = startSongs)
        }

        detailCoordinator.updateAlbumPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = ::isCurrent,
                fetchPage = { page ->
                    registry.getAlbumSongs(
                        serverId = album.serverId,
                        album = resolvedAlbum,
                        page = page,
                    )
                },
                onPageMerged = { merged, nextPagination ->
                    if (!isCurrent()) return@collectBoundedPluginSongs
                    val updatedCount = if (nextPagination.songsIsEnd) {
                        merged.size
                    } else {
                        maxOf(resolvedAlbum.songCount, merged.size)
                    }
                    resolvedAlbum = resolvedAlbum.copy(songCount = updatedCount)
                    detailCoordinator.albumDetailCache.putDetail(
                        key = key,
                        detail = AlbumWithSongs(album = resolvedAlbum, songs = merged),
                        extractSummary = AlbumWithSongs::album,
                    )
                    val keepSpinning = nextPagination.hasMoreSongs &&
                        nextPagination.songsPage < PLUGIN_PLAYBACK_MAX_PAGES &&
                        merged.size < PLUGIN_PLAYBACK_MAX_TRACKS
                    detailCoordinator.updateAlbumPaginationState(key) {
                        nextPagination.copy(isLoadingMoreSongs = keepSpinning)
                    }
                },
            )
            if (!isCurrent()) return null
            return AlbumWithSongs(album = resolvedAlbum, songs = expanded.songs)
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, album.serverId) && isAuthCurrent()) {
                detailCoordinator.updateAlbumPaginationState(key) {
                    if (it.isLoadingMoreSongs) it.copy(isLoadingMoreSongs = false) else it
                }
            }
        }
    }
}
