package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiAlignMode
import com.amplayer.navidrome.core.automation.navigation.UiCandidateItem
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.navigation.UiViewportAligner
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.BrowseScrollAnchor
import com.amplayer.navidrome.ui.player.NowPlayingSubView
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.settings.SettingsSubPage
import java.util.Locale

internal const val MENU_ACTION_ID_DOWNLOAD: String = "add_to_library"

internal data class HostPageResolution(
    val currentPage: String,
    val currentTab: String,
    val currentEntityId: String?,
    val currentSectionId: String?,
    val isPlayerExpanded: Boolean,
    val isQueueOpen: Boolean,
    val isLyricsOpen: Boolean,
    val isLyricsShareOpen: Boolean,
    val isSettingsOpen: Boolean,
    val settingsSubPage: String?,
    val isServersOpen: Boolean,
    val isLicensesOpen: Boolean = false,
    val isDownloadsOpen: Boolean = false,
)

internal data class IndexedCandidateMatch(
    val listIndex: Int,
    val id: String,
    val entryId: String,
    val title: String,
    val subtitle: String?,
    val occurrence: Int,
) {
    fun toUiCandidate(): UiCandidateItem = UiCandidateItem(
        entryId = entryId,
        occurrence = occurrence,
        title = title,
        subtitle = subtitle,
        index = listIndex,
    )
}

internal fun playlistTrackEntryId(index: Int, songId: String): String = "${index}_${songId}"

internal fun pluginSectionItemEntryId(index: Int, itemId: String): String =
    "plugin_section_item_${index}_${itemId}"

internal fun mapMenuActionIdForHost(rawActionId: String?): String = when (rawActionId?.trim()?.lowercase(Locale.ROOT)) {
    "cache", "download", "save_offline" -> MENU_ACTION_ID_DOWNLOAD
    "goto_album" -> "go_to_album"
    "goto_artist" -> "go_to_artist"
    "rating" -> "rate_song"
    else -> rawActionId?.trim().orEmpty()
}

internal fun Rect.toUiRectDp(density: Float): UiRectDp {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    return UiRectDp(left / safeDensity, top / safeDensity, right / safeDensity, bottom / safeDensity)
}

internal fun resolveActiveContextMenu(bindings: AppShellAutomationBindings): AmContextMenuState? = when {
    bindings.settingsSheetController.settingsContextMenuState.isOverlayActive ->
        bindings.settingsSheetController.settingsContextMenuState
    bindings.contextMenuState.isOverlayActive -> bindings.contextMenuState
    else -> null
}

internal fun resolveHostPage(bindings: AppShellAutomationBindings): HostPageResolution {
    val navState = bindings.navState
    val playerState = bindings.playerSheetState
    val npController = bindings.nowPlayingUiController
    val settingsController = bindings.settingsSheetController
    val serversController = bindings.serversController

    val currentTab = mapTabToCanonical(navState.selectedTab)
    val isPlayerExpanded = playerState.isExpanded
    val isLyricsShareOpen = isPlayerExpanded && npController.showLyricsShareSheet
    val isLyricsOpen = isPlayerExpanded && (isLyricsShareOpen || npController.isLyricsMode(bindings.isWideLayout))
    val isQueueOpen = isPlayerExpanded && !isLyricsOpen && npController.subView == NowPlayingSubView.QUEUE
    val isSettingsOpen = !isPlayerExpanded && navState.modalOverlay == AppShellModalOverlay.SETTINGS
    val isServersOpen = !isPlayerExpanded && navState.modalOverlay == AppShellModalOverlay.SERVERS
    val isLicensesOpen = !isPlayerExpanded && navState.modalOverlay == AppShellModalOverlay.LICENSES
    val isDownloadsOpen = !isPlayerExpanded && navState.modalOverlay == AppShellModalOverlay.DOWNLOADS
    val settingsSubPage = if (isSettingsOpen) mapSettingsSubPage(settingsController.activeSubPage) else null

    var entityId: String? = null
    var sectionId: String? = null
    val page = when {
        isLyricsShareOpen -> "player.lyrics.share"
        isLyricsOpen -> "player.lyrics"
        isQueueOpen -> "player.queue"
        isPlayerExpanded -> "player.controls"
        isLicensesOpen -> "settings.licenses"
        isSettingsOpen -> settingsSubPage ?: "settings"
        isServersOpen -> {
            val pluginId = serversController.activePluginDetailId
            if (pluginId != null) {
                entityId = pluginId
                "servers.plugin.detail"
            } else {
                "servers"
            }
        }
        isDownloadsOpen -> "library.downloads"
        bindings.serverSessionViewModel.activeServer.value == null &&
            navState.modalOverlay == AppShellModalOverlay.NONE -> "onboarding"
        else -> {
            val route = navState.currentRoute
            when (route) {
                BrowseRoute.TabRoot -> mapTabRootPage(navState.selectedTab)
                is BrowseRoute.AlbumDetail -> {
                    entityId = route.albumId
                    "library.album.detail"
                }
                is BrowseRoute.ArtistDetail -> {
                    entityId = route.artistId
                    "library.artist.detail"
                }
                is BrowseRoute.PlaylistDetail -> {
                    entityId = route.playlistId
                    "library.playlist.detail"
                }
                is BrowseRoute.PodcastDetail -> {
                    entityId = route.podcastId
                    "library.podcast.detail"
                }
                is BrowseRoute.LibrarySub -> {
                    when (val sub = route.page) {
                        is LibrarySubPage.CUSTOM_SECTION -> {
                            sectionId = sub.sectionId
                            "plugin.library.section"
                        }
                        is LibrarySubPage.GENRE_DETAIL -> {
                            entityId = sub.genreName
                            "library.genre.detail"
                        }
                        else -> mapLibrarySubPage(sub)
                    }
                }
            }
        }
    }

    return HostPageResolution(
        currentPage = page,
        currentTab = currentTab,
        currentEntityId = entityId,
        currentSectionId = sectionId,
        isPlayerExpanded = isPlayerExpanded,
        isQueueOpen = isQueueOpen,
        isLyricsOpen = isLyricsOpen,
        isLyricsShareOpen = isLyricsShareOpen,
        isSettingsOpen = isSettingsOpen,
        settingsSubPage = settingsSubPage,
        isServersOpen = isServersOpen,
        isLicensesOpen = isLicensesOpen,
        isDownloadsOpen = isDownloadsOpen,
    )
}

internal fun mapTabToCanonical(tab: AmTabDestination): String = when (tab) {
    AmTabDestination.LISTEN_NOW -> "home"
    AmTabDestination.SEARCH -> "search"
    else -> "library"
}

internal fun mapTabRootPage(tab: AmTabDestination): String = when (tab) {
    AmTabDestination.LISTEN_NOW -> "home"
    AmTabDestination.LIBRARY -> "library"
    AmTabDestination.SEARCH -> "search"
    AmTabDestination.PLAYLISTS -> "library.playlists"
    AmTabDestination.ARTISTS -> "library.artists"
    AmTabDestination.ALBUMS -> "library.albums"
    AmTabDestination.SONGS -> "library.songs"
    AmTabDestination.STARRED -> "library.starred"
    AmTabDestination.GENRES -> "library.genres"
    AmTabDestination.DOWNLOADS -> "library.downloads"
    AmTabDestination.MUSIC_FOLDERS -> "library.folders"
    AmTabDestination.PODCASTS -> "library.podcasts"
}

internal fun mapLibrarySubPage(subPage: LibrarySubPage): String = when (subPage) {
    LibrarySubPage.ALL_ALBUMS -> "library.albums"
    LibrarySubPage.ALL_SONGS -> "library.songs"
    LibrarySubPage.ALL_ARTISTS -> "library.artists"
    LibrarySubPage.ALL_PLAYLISTS -> "library.playlists"
    LibrarySubPage.ALL_GENRES -> "library.genres"
    LibrarySubPage.STARRED -> "library.starred"
    LibrarySubPage.MUSIC_FOLDERS -> "library.folders"
    LibrarySubPage.GENRE_ALBUMS -> "library.genre.detail"
    LibrarySubPage.ALL_PODCASTS -> "library.podcasts"
    is LibrarySubPage.GENRE_DETAIL -> "library.genre.detail"
    is LibrarySubPage.LOCAL_FOLDER -> "library.local_folder"
    is LibrarySubPage.CUSTOM_SECTION -> "plugin.library.section"
}

internal fun mapSettingsSubPage(subPage: SettingsSubPage): String? = subPage.routeId

internal fun supportsFullCatalogSyncForActiveServer(
    bindings: AppShellAutomationBindings,
    sourceRegistry: SourceRegistry? = null,
): Boolean {
    val activeServer = bindings.serverSessionViewModel.activeServer.value ?: return false
    if (activeServer.isLocalFolder) return true
    if (activeServer.isPlugin) {
        val caps = sourceRegistry?.capabilitiesFor(activeServer.id)
            ?: bindings.libraryBrowseViewModel.pluginLibraryState.value
                .takeIf { it.serverId == activeServer.id }?.capabilities
        return caps?.supportsFullCatalogSync == true
    }
    return false
}

internal fun collectAllPlaylists(
    bindings: AppShellAutomationBindings,
    sourceRegistry: SourceRegistry? = null,
): List<Playlist> {
    val vm = bindings.libraryBrowseViewModel
    val activeServer = bindings.serverSessionViewModel.activeServer.value
    val isFullSync = supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)
    if (activeServer?.isPlugin == true && !isFullSync) {
        return collectPluginMemoryPlaylists(vm, activeServer.id)
    }
    val roomPlaylists = vm.libraryPlaylists.value
    return if (roomPlaylists.isNotEmpty() || activeServer?.isPlugin != true) {
        roomPlaylists
    } else {
        collectPluginMemoryPlaylists(vm, activeServer.id)
    }
}

private fun collectPluginMemoryPlaylists(
    vm: com.amplayer.navidrome.ui.LibraryBrowseViewModel,
    serverId: ServerId,
): List<Playlist> {
    val scoped = vm.pluginLibraryState.value.takeIf { it.serverId == serverId }
    return buildList {
        scoped?.likedPlaylist?.let(::add)
        scoped?.createdPlaylists?.let(::addAll)
        scoped?.subscribedPlaylists?.let(::addAll)
        addAll(vm.devicePlaylists.value)
    }.distinctBy { "${it.serverId.value}:${it.id}" }
}

internal fun resolveCurrentPlaylistSongs(
    bindings: AppShellAutomationBindings,
    requestedPlaylistId: String? = null,
): Pair<String?, List<Song>> {
    val vm = bindings.libraryBrowseViewModel
    val route = bindings.navState.currentRoute as? BrowseRoute.PlaylistDetail
    val serverId: ServerId = route?.serverId ?: vm.activeServerId ?: return null to emptyList()
    val playlistId = requestedPlaylistId?.trim()?.takeIf { it.isNotEmpty() }
        ?: route?.playlistId
        ?: return null to emptyList()
    val stateSongs = vm.observePlaylistRouteState(serverId, playlistId).value.detail?.songs
    if (!stateSongs.isNullOrEmpty()) return playlistId to stateSongs
    val cached = vm.cachedPluginPlaylistSongsSnapshot(serverId, playlistId)?.first
    return playlistId to cached.orEmpty()
}

internal fun matchPlaylistTracks(
    songs: List<Song>,
    params: Map<String, String>,
): List<IndexedCandidateMatch> {
    val entryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
    val trackId = (params["trackId"] ?: params["itemId"])?.trim()?.takeIf { it.isNotEmpty() }
    val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
    val indexParam = params["index"]?.trim()?.toIntOrNull()

    val counts = HashMap<String, Int>()
    val all = songs.mapIndexed { idx, song ->
        val occ = (counts[song.id] ?: 0) + 1
        counts[song.id] = occ
        IndexedCandidateMatch(
            listIndex = idx,
            id = song.id,
            entryId = playlistTrackEntryId(idx, song.id),
            title = song.title,
            subtitle = song.displayArtist.takeIf { it.isNotBlank() },
            occurrence = occ,
        )
    }
    return filterIndexedMatches(all, entryId, trackId, title, indexParam)
}

internal fun matchQueueItems(
    items: List<PlaybackQueueItem>,
    params: Map<String, String>,
): List<IndexedCandidateMatch> {
    val entryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
    val trackId = (params["trackId"] ?: params["itemId"])?.trim()?.takeIf { it.isNotEmpty() }
    val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
    val indexParam = params["index"]?.trim()?.toIntOrNull()

    val counts = HashMap<String, Int>()
    val all = items.mapIndexed { idx, item ->
        val occ = (counts[item.song.id] ?: 0) + 1
        counts[item.song.id] = occ
        IndexedCandidateMatch(
            listIndex = idx,
            id = item.song.id,
            entryId = item.queueItemId,
            title = item.song.title,
            subtitle = item.song.displayArtist.takeIf { it.isNotBlank() },
            occurrence = occ,
        )
    }
    return filterIndexedMatches(all, entryId, trackId, title, indexParam)
}

internal fun matchPluginSectionItems(
    spec: PluginLibrarySectionSpec,
    state: PluginCustomLibrarySectionState,
    params: Map<String, String>,
): List<IndexedCandidateMatch> {
    val entryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
    val itemId = (params["itemId"] ?: params["trackId"])?.trim()?.takeIf { it.isNotEmpty() }
    val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
    val indexParam = params["index"]?.trim()?.toIntOrNull()

    val rawPairs: List<Triple<String, String, String?>> = when (spec.itemType) {
        PluginItemType.SONG, PluginItemType.PODCAST_EPISODE ->
            state.songs.map { Triple(it.id, it.title, it.displayArtist.takeIf { a -> a.isNotBlank() }) }
        PluginItemType.ALBUM ->
            state.albums.map { Triple(it.id, it.title, it.displayArtist.takeIf { a -> a.isNotBlank() }) }
        PluginItemType.ARTIST ->
            state.artists.map { Triple(it.id, it.name, null) }
        PluginItemType.PLAYLIST ->
            state.playlists.map { Triple(it.id, it.name, null) }
        PluginItemType.PODCAST ->
            state.podcasts.map { Triple(it.id, it.title, it.host.takeIf { h -> h.isNotBlank() }) }
    }
    val counts = HashMap<String, Int>()
    val all = rawPairs.mapIndexed { idx, (id, label, subtitle) ->
        val occ = (counts[id] ?: 0) + 1
        counts[id] = occ
        IndexedCandidateMatch(
            listIndex = idx,
            id = id,
            entryId = pluginSectionItemEntryId(idx, id),
            title = label,
            subtitle = subtitle,
            occurrence = occ,
        )
    }
    return filterIndexedMatches(all, entryId, itemId, title, indexParam)
}

private fun filterIndexedMatches(
    all: List<IndexedCandidateMatch>,
    entryId: String?,
    id: String?,
    title: String?,
    indexParam: Int?,
): List<IndexedCandidateMatch> = when {
    entryId != null -> all.filter { it.entryId == entryId }
    id != null -> all.filter { it.id == id }
    title != null -> {
        val exact = all.filter { it.title.equals(title, ignoreCase = true) }
        if (exact.isNotEmpty()) exact else all.filter { it.title.contains(title, ignoreCase = true) }
    }
    indexParam != null -> listOfNotNull(all.getOrNull(indexParam))
    else -> emptyList()
}

internal fun resolveSingleCandidateOrAmbiguous(
    matches: List<IndexedCandidateMatch>,
    params: Map<String, String>,
): Pair<IndexedCandidateMatch?, List<UiCandidateItem>> {
    if (matches.isEmpty()) return null to emptyList()
    val entryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
    val rawOcc = params["occurrence"]?.trim()?.toIntOrNull()
    if (matches.size == 1) {
        val only = matches.single()
        if (entryId != null && only.entryId != entryId) return null to matches.map { it.toUiCandidate() }
        if (rawOcc != null && rawOcc != only.occurrence && rawOcc != 1) return null to matches.map { it.toUiCandidate() }
        return only to matches.map { it.toUiCandidate() }
    }
    if (entryId != null) {
        return matches.firstOrNull { it.entryId == entryId } to matches.map { it.toUiCandidate() }
    }
    if (rawOcc != null && rawOcc >= 1) {
        val hit = matches.firstOrNull { it.occurrence == rawOcc } ?: matches.getOrNull(rawOcc - 1)
        return hit to matches.map { it.toUiCandidate() }
    }
    return null to matches.map { it.toUiCandidate() }
}

internal suspend fun scrollLazyListWithAlignment(
    listState: LazyListState,
    anchor: BrowseScrollAnchor?,
    targetItemIndex: Int,
    bindings: AppShellAutomationBindings,
    params: Map<String, String>,
): Float {
    val align = UiAlignMode.fromWireName(params["align"]) ?: UiAlignMode.CENTER
    val density = bindings.densityProvider()
    val offsetPx = (params["offsetDp"]?.trim()?.toFloatOrNull() ?: 0f) * density
    val viewportHeight = bindings.viewportHeightPxProvider()
    val topInset = bindings.topInsetPxProvider()
    val bottomInset = bindings.bottomInsetPxProvider()
    val imeInset = bindings.imeInsetPxProvider()

    val safeIndex = targetItemIndex.coerceAtLeast(0)
    anchor?.beginExplicitPositioning(safeIndex, 0)
    return try {
        listState.scrollToItem(safeIndex, 0)
        withFrameNanos { }
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == safeIndex }
        val itemHeight = (info?.size ?: 0).toFloat()
        val desiredTop = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = viewportHeight,
            topInsetPx = topInset,
            bottomInsetPx = bottomInset,
            imeInsetPx = imeInset,
            itemHeightPx = itemHeight,
            align = align,
            offsetPx = offsetPx,
            currentItemTopPx = info?.offset?.toFloat(),
        )
        val deltaPx = (info?.offset?.toFloat() ?: 0f) - desiredTop
        if (deltaPx != 0f && deltaPx.isFinite()) {
            listState.scrollBy(deltaPx)
            withFrameNanos { }
        }
        val after = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == safeIndex }
        val actualTop = after?.offset?.toFloat() ?: desiredTop
        UiViewportAligner.computeClampedAlignErrorDp(desiredTop, actualTop, density)
    } finally {
        anchor?.commitExplicitPositioning(
            actualIndex = listState.firstVisibleItemIndex,
            actualOffsetPx = listState.firstVisibleItemScrollOffset,
        )
    }
}

internal suspend fun scrollLazyGridWithAlignment(
    gridState: LazyGridState,
    anchor: BrowseScrollAnchor?,
    targetItemIndex: Int,
    bindings: AppShellAutomationBindings,
    params: Map<String, String>,
): Float {
    val align = UiAlignMode.fromWireName(params["align"]) ?: UiAlignMode.CENTER
    val density = bindings.densityProvider()
    val offsetPx = (params["offsetDp"]?.trim()?.toFloatOrNull() ?: 0f) * density
    val safeIndex = targetItemIndex.coerceAtLeast(0)
    anchor?.beginExplicitPositioning(safeIndex, 0)
    return try {
        gridState.scrollToItem(safeIndex, 0)
        withFrameNanos { }
        val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == safeIndex }
        val itemHeight = (info?.size?.height ?: 0).toFloat()
        val desiredTop = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = bindings.viewportHeightPxProvider(),
            topInsetPx = bindings.topInsetPxProvider(),
            bottomInsetPx = bindings.bottomInsetPxProvider(),
            imeInsetPx = bindings.imeInsetPxProvider(),
            itemHeightPx = itemHeight,
            align = align,
            offsetPx = offsetPx,
            currentItemTopPx = info?.offset?.y?.toFloat(),
        )
        val deltaPx = (info?.offset?.y?.toFloat() ?: 0f) - desiredTop
        if (deltaPx != 0f && deltaPx.isFinite()) {
            gridState.scrollBy(deltaPx)
            withFrameNanos { }
        }
        val after = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == safeIndex }
        val actualTop = after?.offset?.y?.toFloat() ?: desiredTop
        UiViewportAligner.computeClampedAlignErrorDp(desiredTop, actualTop, density)
    } finally {
        anchor?.commitExplicitPositioning(
            actualIndex = gridState.firstVisibleItemIndex,
            actualOffsetPx = gridState.firstVisibleItemScrollOffset,
        )
    }
}
