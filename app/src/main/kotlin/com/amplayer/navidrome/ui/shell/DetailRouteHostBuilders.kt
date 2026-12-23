package com.amplayer.navidrome.ui.shell

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.PlaylistPluginMutationState
import com.amplayer.navidrome.ui.PlaylistTrackDownloadState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import kotlinx.collections.immutable.ImmutableSet

internal fun canDownloadPlaylistTracks(
    serverId: ServerId,
    offlineMode: Boolean,
    pluginSupportsDownload: Boolean,
): Boolean = when {
    offlineMode -> false
    serverId.isLocalFolderId -> false
    serverId.isPluginId -> pluginSupportsDownload
    else -> true
}

internal fun buildPlaylistTrackDownloadState(
    serverId: ServerId,
    offlineMode: Boolean,
    scopedPluginLibrary: PluginLibraryState?,
    downloadedSongIds: ImmutableSet<String>,
    onDownloadSong: (Song) -> Unit,
): PlaylistTrackDownloadState {
    val canDownload = canDownloadPlaylistTracks(
        serverId = serverId,
        offlineMode = offlineMode,
        pluginSupportsDownload = scopedPluginLibrary?.capabilities?.supportsDownload == true,
    )
    return PlaylistTrackDownloadState(
        downloadedSongIds = downloadedSongIds,
        onDownloadSong = if (canDownload) onDownloadSong else null,
    )
}

internal fun buildPlaylistPluginMutationState(
    playlistId: String,
    isRemotePluginPlaylist: Boolean,
    summary: Playlist?,
    detailPlaylist: Playlist?,
    scopedPluginLibrary: PluginLibraryState?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navigator: BrowseNavigator,
): PlaylistPluginMutationState {
    val isOwnedPluginPlaylist = isRemotePluginPlaylist && scopedPluginLibrary?.isPlaylistOwned(playlistId) == true
    val isLikedPluginPlaylist = isRemotePluginPlaylist && scopedPluginLibrary?.likedPlaylist?.id == playlistId
    val isWritablePluginPlaylist = isRemotePluginPlaylist && !isLikedPluginPlaylist && (
        isOwnedPluginPlaylist ||
            summary?.isReadOnly == false ||
            detailPlaylist?.isReadOnly == false
        )
    val isLoggedIn = scopedPluginLibrary?.isLoggedIn == true
    val capabilities = scopedPluginLibrary?.capabilities
    val canEditTracks = isRemotePluginPlaylist &&
        isLoggedIn &&
        capabilities?.supportsPlaylistEditTracks == true &&
        isWritablePluginPlaylist
    val showSubscribeAction = isRemotePluginPlaylist &&
        isLoggedIn &&
        capabilities?.supportsCollectionSaveMutation == true &&
        !isOwnedPluginPlaylist
    val isSubscribed = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isPlaylistSubscribed(playlistId) == true
    val canDelete = isRemotePluginPlaylist &&
        isLoggedIn &&
        capabilities?.supportsPlaylistDelete == true &&
        isOwnedPluginPlaylist &&
        !isLikedPluginPlaylist
    val canRename = isRemotePluginPlaylist &&
        isLoggedIn &&
        capabilities?.supportsPlaylistRename == true &&
        isOwnedPluginPlaylist &&
        !isLikedPluginPlaylist
    val canReorderTracks = isRemotePluginPlaylist &&
        isLoggedIn &&
        capabilities?.supportsPlaylistReorder == true &&
        isWritablePluginPlaylist
    return PlaylistPluginMutationState(
        canEditTracks = canEditTracks,
        showSubscribeAction = showSubscribeAction,
        isSubscribed = isSubscribed,
        onToggleSubscribe = if (showSubscribeAction) libraryBrowseViewModel::toggleSubscribePluginPlaylist else null,
        canDelete = canDelete,
        onDelete = if (canDelete) {
            { target ->
                libraryBrowseViewModel.deletePluginPlaylist(target)
                navigator.popRoute()
            }
        } else {
            null
        },
        canRename = canRename,
        onRename = if (canRename) libraryBrowseViewModel::renamePluginPlaylist else null,
        canReorderTracks = canReorderTracks,
        onReorderTrack = if (canReorderTracks) libraryBrowseViewModel::reorderPluginPlaylistTrack else null,
    )
}
