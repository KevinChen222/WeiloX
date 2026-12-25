package com.amplayer.navidrome.ui.library

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.plugin.PluginLibraryState

internal fun resolveLibraryCategoryCountLabelMatrix(
    category: LibraryCategoryKey,
    counts: LibraryCountsState?,
    overview: LibraryOverviewState,
    realAlbumCount: Int,
    downloadedCount: Int,
    activeServer: ServerConfig,
    pluginLibrary: PluginLibraryState? = null,
): String {
    val scoped = if (activeServer.isPlugin) pluginLibrary?.takeIf { it.serverId == activeServer.id } else null
    if (activeServer.isPlugin && scoped?.capabilities?.supportsFullCatalogSync != true) {
        return when (category) {
            LibraryCategoryKey.DOWNLOADS -> downloadedCount.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.PLAYLISTS -> {
                val total = (scoped?.totalPlaylistCount ?: 0) + (counts?.playlistCount ?: 0)
                total.takeIf { it > 0 }?.toString().orEmpty()
            }
            LibraryCategoryKey.ARTISTS -> scoped?.followedArtists?.size?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.ALBUMS -> scoped?.savedAlbums?.size?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.SONGS -> scoped?.effectiveLikedSongCount?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.STARRED -> scoped?.totalStarredCount?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.PODCASTS -> scoped?.subscribedPodcasts?.size?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.GENRES,
            LibraryCategoryKey.MUSIC_FOLDERS,
            -> ""
        }
    }
    val effectiveAlbumCount = if (realAlbumCount > 0) realAlbumCount else (counts?.albumCount ?: 0)
    return when (category) {
        LibraryCategoryKey.DOWNLOADS -> downloadedCount.takeIf { it > 0 }?.toString().orEmpty()
        LibraryCategoryKey.PLAYLISTS -> (counts?.playlistCount ?: overview.playlists.size).toString()
        LibraryCategoryKey.ARTISTS -> (counts?.artistCount ?: overview.artists.size).toString()
        LibraryCategoryKey.ALBUMS -> effectiveAlbumCount.takeIf { it > 0 }?.toString().orEmpty()
        LibraryCategoryKey.SONGS -> (counts?.songCount ?: overview.songCount).takeIf { it > 0 }?.toString().orEmpty()
        LibraryCategoryKey.GENRES -> (counts?.genreCount ?: overview.genres.size).toString()
        LibraryCategoryKey.STARRED -> (
            counts?.starredCount ?: (
                overview.starred.albums.size +
                    overview.starred.artists.size +
                    overview.starred.songs.size
                )
            ).toString()
        LibraryCategoryKey.MUSIC_FOLDERS -> if (activeServer.isLocalFolder) {
            LocalFolderManifestCodec.decode(activeServer.primaryUrl).size.toString()
        } else {
            (counts?.musicFolderCount ?: overview.musicFolders.size).toString()
        }
        LibraryCategoryKey.PODCASTS -> ""
    }
}

internal fun shouldCollectFullLibraryOverviewMatrix(
    subPage: LibrarySubPage,
    isLocalFolder: Boolean,
): Boolean = when (subPage) {
    LibrarySubPage.ALL_ARTISTS,
    LibrarySubPage.ALL_PLAYLISTS,
    -> true
    LibrarySubPage.MUSIC_FOLDERS -> !isLocalFolder
    LibrarySubPage.ALL_ALBUMS,
    LibrarySubPage.ALL_SONGS,
    LibrarySubPage.ALL_GENRES,
    LibrarySubPage.STARRED,
    LibrarySubPage.GENRE_ALBUMS,
    is LibrarySubPage.GENRE_DETAIL,
    is LibrarySubPage.LOCAL_FOLDER,
    LibrarySubPage.ALL_PODCASTS,
    is LibrarySubPage.CUSTOM_SECTION,
    -> false
}

internal fun mapPluginHiddenCategoryTokenMatrix(token: String): LibraryCategoryKey? =
    when (token.trim().lowercase()) {
        "playlists" -> LibraryCategoryKey.PLAYLISTS
        "favorites" -> LibraryCategoryKey.STARRED
        "songs" -> LibraryCategoryKey.SONGS
        "albums" -> LibraryCategoryKey.ALBUMS
        "artists" -> LibraryCategoryKey.ARTISTS
        "podcasts" -> LibraryCategoryKey.PODCASTS
        else -> null
    }

internal fun resolveLibraryDisplayedCategoriesMatrix(
    normalizedOrder: List<LibraryCategoryKey>,
    workingOrder: List<LibraryCategoryKey>,
    pendingCommittedOrder: List<LibraryCategoryKey>?,
    hiddenCategories: Set<LibraryCategoryKey>,
    editMode: Boolean,
    showDownloads: Boolean,
    isPluginSource: Boolean = false,
    supportsPodcasts: Boolean = false,
    pluginCapabilities: SourceCapabilities? = null,
    pluginHiddenCategories: List<String> = emptyList(),
    hasFavoriteCustomSections: Boolean = false,
): List<LibraryCategoryKey> {
    val base = if (editMode) {
        workingOrder
    } else {
        (pendingCommittedOrder ?: normalizedOrder).filterNot { it in hiddenCategories }
    }
    val withoutDownloads = if (showDownloads) base else base.filterNot { it == LibraryCategoryKey.DOWNLOADS }
    val podcastAvailable = supportsPodcasts || (
        pluginCapabilities != null && (
            pluginCapabilities.supportsPodcasts ||
                pluginCapabilities.supportsUserSubscribedPodcasts ||
                pluginCapabilities.supportsRecommendPodcasts
            )
        )
    val withoutUnavailablePodcasts = if (podcastAvailable) {
        withoutDownloads
    } else {
        withoutDownloads.filterNot { it == LibraryCategoryKey.PODCASTS }
    }
    if (!isPluginSource) {
        return withoutUnavailablePodcasts
    }
    val pluginExplicitlyHidden = pluginHiddenCategories.mapNotNull(::mapPluginHiddenCategoryTokenMatrix).toSet()
    return withoutUnavailablePodcasts.filterNot { key ->
        if (key in pluginExplicitlyHidden) return@filterNot true
        val caps = pluginCapabilities ?: return@filterNot (
            key == LibraryCategoryKey.GENRES || key == LibraryCategoryKey.MUSIC_FOLDERS
            )
        val fullSync = caps.supportsFullCatalogSync
        when (key) {
            LibraryCategoryKey.PLAYLISTS -> false
            LibraryCategoryKey.SONGS -> !fullSync && !caps.supportsUserLikedSongs
            LibraryCategoryKey.ALBUMS -> !fullSync && !caps.supportsUserSavedAlbums
            LibraryCategoryKey.ARTISTS -> !fullSync && !caps.supportsUserFollowedArtists
            LibraryCategoryKey.PODCASTS -> !podcastAvailable
            LibraryCategoryKey.STARRED -> !fullSync && !(
                caps.supportsUserLikedSongs ||
                    caps.supportsUserSavedAlbums ||
                    caps.supportsUserFollowedArtists ||
                    caps.supportsUserSubscribedPodcasts ||
                    hasFavoriteCustomSections
                )
            LibraryCategoryKey.DOWNLOADS -> false
            LibraryCategoryKey.GENRES -> !(fullSync && caps.supportsGenres)
            LibraryCategoryKey.MUSIC_FOLDERS -> !(fullSync && caps.supportsMusicFolders)
        }
    }
}

internal fun reorderLibraryCategoriesMatrix(
    workingOrder: List<LibraryCategoryKey>,
    displayedOrder: List<LibraryCategoryKey>,
    fromIndex: Int,
    toIndex: Int,
): List<LibraryCategoryKey>? {
    if (fromIndex == toIndex) return null
    val movedItem = displayedOrder.getOrNull(fromIndex) ?: return null
    val targetItem = displayedOrder.getOrNull(toIndex) ?: return null
    if (movedItem == targetItem) return null
    val updated = workingOrder.toMutableList()
    val oldIndex = updated.indexOf(movedItem)
    val newIndex = updated.indexOf(targetItem)
    if (oldIndex < 0 || newIndex < 0 || oldIndex == newIndex) return null
    updated.removeAt(oldIndex)
    updated.add(newIndex, movedItem)
    return updated
}

internal fun resolveLibraryCategoryDividerInsetMatrix(editMode: Boolean): Dp =
    if (editMode) 56.dp + LibraryEditCheckSlotWidth else 56.dp
