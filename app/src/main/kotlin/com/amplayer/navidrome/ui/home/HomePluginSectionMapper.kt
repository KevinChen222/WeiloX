package com.amplayer.navidrome.ui.home

import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.ListenNowSectionIds
import com.amplayer.navidrome.ui.isNewestAddedCustomSection
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState

internal fun resolveHomeSectionSeeAllSubPage(
    section: HomeSectionSpec,
    activeServer: ServerConfig,
    scopedPluginLibrary: PluginLibraryState?,
): LibrarySubPage? {
    val customTargetId = section.seeAllTargetId?.trim()?.takeIf { it.isNotEmpty() }
    if (customTargetId != null) {
        val hasLibrarySection = scopedPluginLibrary?.librarySections?.any { it.id == customTargetId } == true
        if (hasLibrarySection) return LibrarySubPage.CUSTOM_SECTION(customTargetId)
    }
    val supportsFullSync = !activeServer.isPlugin ||
        scopedPluginLibrary?.capabilities?.supportsFullCatalogSync == true
    if (!supportsFullSync) return null
    return when {
        section.id == ListenNowSectionIds.NEWEST ||
            isNewestAddedCustomSection(section, newestTitle = "") -> LibrarySubPage.ALL_ALBUMS
        section.id == ListenNowSectionIds.STARRED ||
            section.id == ListenNowSectionIds.STARRED_SONGS -> LibrarySubPage.STARRED
        section.id == ListenNowSectionIds.PLAYLISTS -> LibrarySubPage.ALL_PLAYLISTS
        section.id == ListenNowSectionIds.GENRES -> LibrarySubPage.ALL_GENRES
        section.id == ListenNowSectionIds.RANDOM_ARTISTS -> LibrarySubPage.ALL_ARTISTS
        else -> null
    }
}

internal fun canOpenHomeSectionAttribution(attribution: PluginSectionAttribution?): Boolean {
    if (attribution == null || !attribution.hasDestination) return false
    return when (attribution.targetType) {
        PluginItemType.ALBUM,
        PluginItemType.ARTIST,
        PluginItemType.PLAYLIST,
        PluginItemType.PODCAST,
        -> true
        else -> false
    }
}

internal fun navigateHomeSectionAttribution(
    attribution: PluginSectionAttribution,
    activeServerId: ServerId,
    navigator: BrowseNavigator,
) {
    val targetId = attribution.targetId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    when (attribution.targetType) {
        PluginItemType.ALBUM -> navigator.openAlbumById(activeServerId, targetId)
        PluginItemType.ARTIST -> navigator.openArtistByRef(activeServerId, ArtistRef(id = targetId, name = attribution.title))
        PluginItemType.PLAYLIST -> navigator.openPlaylist(
            Playlist(
                id = targetId,
                serverId = activeServerId,
                name = attribution.title,
                coverArtId = attribution.coverArtId,
            ),
        )
        PluginItemType.PODCAST -> navigator.openPodcastById(activeServerId, targetId)
        else -> Unit
    }
}
