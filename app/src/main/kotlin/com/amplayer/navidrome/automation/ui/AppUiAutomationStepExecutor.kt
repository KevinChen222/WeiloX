package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlannerOverlays
import com.amplayer.navidrome.core.automation.registry.NavigationStepHandler
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.player.NowPlayingSubView
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class AppUiAutomationStepExecutor(
    private val registry: UiAutomationRegistry,
    private val playbackController: PlaybackController,
    stepHandlers: Set<NavigationStepHandler> = emptySet(),
    private val uiDispatcher: CoroutineContext = AndroidUiDispatcher.Main,
    private val sourceRegistry: SourceRegistry? = null,
    private val libraryRepository: LibraryRepository? = null,
) {
    private val orderedStepHandlers: List<NavigationStepHandler> = stepHandlers.sortedBy { it.handlerId }
    private val scrollExecutor = AppUiAutomationScrollExecutor(registry, playbackController)

    suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
        val customHandler = orderedStepHandlers.firstOrNull { it.supports(step) }
        if (customHandler != null) {
            return withContext(uiDispatcher) { customHandler.execute(step) }
        }
        val bindings = registry.bindings
        if (bindings == null) {
            if (step.action == UiNavigationPlanner.STEP_NAVIGATE_BACK) {
                val localOverlay = registry.topLocalOverlay()
                if (localOverlay != null) {
                    return withContext(uiDispatcher) {
                        localOverlay.onBack.invoke()
                        UiStepExecutionOutcome(ok = true)
                    }
                }
            }
            return fail(
                UiNavErrorCodes.BRIDGE_UNAVAILABLE,
                "UI shell is not attached",
            )
        }
        return withContext(uiDispatcher) {
            when (step.action) {
                UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE -> {
                    bindings.nowPlayingUiController.dismissLyricsShareSheet()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_CLOSE_LYRICS -> {
                    bindings.nowPlayingUiController.closeLyrics()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_CLOSE_QUEUE -> {
                    bindings.nowPlayingUiController.openControls()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_COLLAPSE_PLAYER -> {
                    bindings.playerSheetState.collapse()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_EXPAND_PLAYER -> executeExpandPlayer(bindings)
                UiNavigationPlanner.STEP_OPEN_LYRICS -> {
                    bindings.nowPlayingUiController.openLyrics()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_OPEN_LYRICS_SHARE -> {
                    bindings.nowPlayingUiController.openLyricsShareSheet()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_OPEN_QUEUE -> {
                    bindings.nowPlayingUiController.openQueue()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_DISMISS_MENU -> {
                    bindings.contextMenuState.dismiss()
                    bindings.settingsSheetController.settingsContextMenuState.dismiss()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_OPEN_SETTINGS -> {
                    bindings.settingsSheetController.consumePendingResetOnOpen()
                    bindings.navState.openModal(
                        target = AppShellModalOverlay.SETTINGS,
                        forward = true,
                        onRefreshStorageStats = bindings.downloadsViewModel::refreshStorageStats,
                    )
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE ->
                    AppUiAutomationOverlaySteps.executeOpenSettingsSubPage(registry, bindings, step.params)
                UiNavigationPlanner.STEP_CLOSE_SETTINGS -> {
                    bindings.settingsSheetController.settingsContextMenuState.dismiss()
                    bindings.settingsSheetController.markDismissed()
                    bindings.navState.closeModal()
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_OPEN_SERVERS -> {
                    bindings.navState.openServersFrom(AppShellModalOverlay.NONE)
                    ok(bindings)
                }
                UiNavigationPlanner.STEP_OPEN_PLUGIN_DETAIL -> executeOpenPluginDetail(bindings, step.params)
                UiNavigationPlanner.STEP_OPEN_SHARES -> executeOpenShares(bindings)
                UiNavigationPlanner.STEP_CLOSE_SERVERS -> {
                    bindings.serversController.requestBackToOverview()
                    bindings.navState.closeModal()
                    ok(bindings)
                }
                UiNavigationPlannerOverlays.STEP_OPEN_LICENSES ->
                    AppUiAutomationOverlaySteps.executeOpenLicenses(registry, bindings)
                UiNavigationPlannerOverlays.STEP_CLOSE_LICENSES,
                UiNavigationPlannerOverlays.STEP_CLOSE_DOWNLOADS,
                -> {
                    bindings.navState.closeModal()
                    ok(bindings)
                }
                UiNavigationPlannerOverlays.STEP_OPEN_SECTION_ALL ->
                    AppUiAutomationOverlaySteps.executeOpenSectionAll(registry, scrollExecutor, bindings, step.params)
                UiNavigationPlannerOverlays.STEP_OPEN_LYRICS_CONTROLS -> {
                    val triggerId = if (registry.findTargetsById("player.subview.header.more").any { it.onClick != null }) {
                        "player.subview.header.more"
                    } else {
                        "player.lyrics.more"
                    }
                    AppUiAutomationOverlaySteps.executeOpenOverlayTrigger(registry, bindings, triggerId, "lyrics_controls", "player.lyrics.controls_sheet")
                }
                UiNavigationPlannerOverlays.STEP_OPEN_SIGNAL_PATH -> {
                    if (registry.findTargetsById("player.signal_path").none { it.onClick != null }) {
                        bindings.nowPlayingUiController.wakeLyricsControls()
                        withFrameNanos { }
                    }
                    AppUiAutomationOverlaySteps.executeOpenDirectPlayerOverlay(registry, bindings, "player.signal_path", "player.signal_path.sheet")
                }
                UiNavigationPlannerOverlays.STEP_OPEN_TOOLBOX -> {
                    if (registry.findTargetsById("player.toolbox").none { it.onClick != null }) {
                        bindings.nowPlayingUiController.wakeLyricsControls()
                        withFrameNanos { }
                    }
                    AppUiAutomationOverlaySteps.executeOpenDirectPlayerOverlay(registry, bindings, "player.toolbox", "player.toolbox.sheet")
                }
                UiNavigationPlanner.STEP_SELECT_TAB -> executeSelectTab(bindings, step.params)
                UiNavigationPlanner.STEP_OPEN_SUBPAGE -> executeOpenSubPage(bindings, step.params)
                UiNavigationPlanner.STEP_OPEN_ITEM -> executeOpenItem(bindings, step)
                UiNavigationPlanner.STEP_NAVIGATE_BACK -> executeNavigateBack(bindings)
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET -> scrollExecutor.executeScrollToTarget(bindings, step)
                UiNavigationPlanner.STEP_SCROLL_TO_SECTION -> scrollExecutor.executeScrollToSection(bindings, step)
                UiNavigationPlanner.STEP_SCROLL_TO_ITEM -> scrollExecutor.executeScrollToItem(bindings, step)
                UiNavigationPlanner.STEP_SCROLL_TO_CURRENT_QUEUE -> scrollExecutor.executeScrollToCurrentQueue(bindings)
                UiNavigationPlanner.STEP_ALIGN_STICKY_TITLE -> scrollExecutor.executeAlignStickyTitle(bindings, step.params)
                UiNavigationPlanner.STEP_OPEN_MORE_MENU -> scrollExecutor.executeOpenMoreMenu(bindings, step)
                UiNavigationPlanner.STEP_LOCATE_MENU_ITEM -> scrollExecutor.executeLocateMenuItem(bindings, step.params)
                UiNavigationPlanner.STEP_INPUT_SEARCH_QUERY -> executeInputSearchQuery(bindings, step.params)
                UiNavigationPlanner.STEP_SELECT_SEARCH_TAB -> executeSelectSearchTab(bindings, step.params)
                UiNavigationPlanner.STEP_OPEN_SEARCH_RESULT -> executeOpenItem(bindings, step)
                else -> fail(UiNavErrorCodes.STEP_FAILED, "Unsupported navigation step '${step.action}'")
            }
        }
    }

    private fun executeExpandPlayer(bindings: AppShellAutomationBindings): UiStepExecutionOutcome {
        if (playbackController.playbackState.value.currentSong == null) {
            return fail(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, "No active track in playback queue")
        }
        bindings.playerSheetState.expand()
        return ok(bindings)
    }

    private fun executeOpenPluginDetail(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val pluginId = resolvePluginScopeKeyParam(params)
            ?: return fail(UiNavErrorCodes.MISSING_REQUIRED_PARAM, "Missing pluginId, serverId, or packageId")
        bindings.serversController.requestOpenPluginDetail(pluginId)
        return ok(bindings)
    }

    private suspend fun executeOpenShares(bindings: AppShellAutomationBindings): UiStepExecutionOutcome {
        val sharesBtn = registry.findTargetsById("servers.manage.shares").firstOrNull()
        val onClick = sharesBtn?.onClick
            ?: return fail(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, "Share management action is unavailable")
        onClick.invoke()
        withTimeoutOrNull(OVERLAY_MOUNT_TIMEOUT_MS) {
            while (registry.topLocalOverlay()?.overlayId != "servers.shares") {
                delay(OVERLAY_POLL_STEP_MS)
            }
        }
        withFrameNanos { }
        return ok(bindings)
    }

    private fun resolvePluginScopeKeyParam(params: Map<String, String>): String? {
        params["pluginId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.removePrefix("plugin:") }
        params["serverId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.removePrefix("plugin:") }
        val pkg = params["packageId"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val inst = params["instanceId"]?.trim()?.takeIf { it.isNotEmpty() }
        return if (inst != null) "$pkg@$inst" else pkg
    }

    private fun executeSelectTab(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val tab = when (params["tab"]?.trim()?.lowercase(Locale.ROOT)) {
            "home" -> AmTabDestination.LISTEN_NOW
            "library" -> AmTabDestination.LIBRARY
            "search" -> AmTabDestination.SEARCH
            else -> return fail(UiNavErrorCodes.INVALID_ARGUMENT, "Unknown tab '${params["tab"]}'")
        }
        if (bindings.albumZoomController?.isBlockingBackNavigation == true) {
            bindings.albumZoomController.dismissImmediately()
        }
        bindings.navState.selectTab(tab) {
            bindings.libraryBrowseViewModel.updateSearchQuery("")
        }
        return ok(bindings)
    }

    private suspend fun executeOpenSubPage(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val subPageKey = params["subPage"]?.trim().orEmpty()
        if (bindings.albumZoomController?.isBlockingBackNavigation == true) {
            bindings.albumZoomController.dismissImmediately()
        }
        val nav = bindings.browseNavigator
        val serverId = bindings.libraryBrowseViewModel.activeServerId
        when (subPageKey) {
            "library.playlists" -> nav.openLibrarySub(LibrarySubPage.ALL_PLAYLISTS)
            "library.albums" -> nav.openLibrarySub(LibrarySubPage.ALL_ALBUMS)
            "library.artists" -> nav.openLibrarySub(LibrarySubPage.ALL_ARTISTS)
            "library.songs" -> nav.openLibrarySub(LibrarySubPage.ALL_SONGS)
            "library.genres" -> nav.openLibrarySub(LibrarySubPage.ALL_GENRES)
            "library.starred" -> nav.openLibrarySub(LibrarySubPage.STARRED)
            "library.folders" -> nav.openLibrarySub(LibrarySubPage.MUSIC_FOLDERS)
            "library.podcasts" -> nav.openLibrarySub(LibrarySubPage.ALL_PODCASTS)
            "library.downloads" -> return AppUiAutomationOverlaySteps.executeOpenDownloads(registry, scrollExecutor, bindings)
            "library.local_folder" -> {
                val root = bindings.serverSessionViewModel.activeLocalFolders.value.firstOrNull()
                nav.openLocalFolder(root?.uri.orEmpty(), "", root?.displayName.orEmpty())
            }
            else -> return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Unknown library subpage '$subPageKey'")
        }
        return ok(bindings)
    }

    private suspend fun executeOpenItem(
        bindings: AppShellAutomationBindings,
        step: UiNavStepSpec,
    ): UiStepExecutionOutcome {
        val vm = bindings.libraryBrowseViewModel
        val nav = bindings.browseNavigator
        val serverId = vm.activeServerId ?: return fail(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, "No active server")
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val useRoomCatalog = supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)
        val params = step.params
        return when (step.targetId) {
            "library.playlist.detail" -> {
                val playlists = if (useRoomCatalog && activeServer != null) {
                    AppUiAutomationChildrenProvider.resolveRoomPlaylists(
                        libraryRepository,
                        activeServer,
                        vm.libraryPlaylists.value,
                    ).ifEmpty { collectAllPlaylists(bindings, sourceRegistry).filter { it.serverId == activeServer.id } }
                } else {
                    collectAllPlaylists(bindings, sourceRegistry)
                }
                val requestedId = params["playlistId"]?.trim()?.takeIf { it.isNotEmpty() }
                val requestedTitle = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
                val requestedIdx = params["index"]?.trim()?.toIntOrNull()
                val matched = when {
                    requestedId != null -> playlists.firstOrNull { it.id == requestedId }
                    requestedTitle != null -> playlists.firstOrNull { it.name.equals(requestedTitle, ignoreCase = true) }
                        ?: playlists.firstOrNull { it.name.contains(requestedTitle, ignoreCase = true) }
                    requestedIdx != null -> playlists.getOrNull(requestedIdx)
                    else -> null
                }
                when {
                    matched != null -> { nav.openPlaylist(matched); ok(bindings) }
                    requestedId != null -> {
                        vm.ensurePlaylistPrepared(serverId, requestedId)
                        nav.pushRoute(BrowseRoute.PlaylistDetail(serverId, requestedId))
                        ok(bindings)
                    }
                    else -> fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Playlist not found for params=$params")
                }
            }
            "library.album.detail" -> {
                val albumId = params["albumId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: resolveAlbumId(bindings, params)
                    ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Album not found for params=$params")
                val usedZoom = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
                    registry, scrollExecutor, bindings, params, albumId,
                )
                AppUiAutomationAlbumZoomOpener.recordLastAlbumZoomUsed(albumId, usedZoom)
                if (!usedZoom) {
                    nav.openAlbumById(serverId, albumId)
                }
                ok(bindings)
            }
            "library.artist.detail" -> {
                val artists = if (!useRoomCatalog) {
                    vm.pluginLibraryState.value.takeIf { activeServer == null || it.serverId == activeServer.id }
                        ?.sortedFollowedArtists.orEmpty()
                } else if (activeServer != null) {
                    AppUiAutomationChildrenProvider.resolveRoomArtists(
                        libraryRepository,
                        activeServer,
                        vm.libraryArtists.value.sortedArtists,
                    )
                } else {
                    emptyList()
                }
                val artistId = params["artistId"]?.trim()?.takeIf { it.isNotEmpty() }
                val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
                val idx = params["index"]?.trim()?.toIntOrNull()
                val matched = when {
                    artistId != null -> artists.firstOrNull { it.id == artistId }
                    title != null -> artists.firstOrNull { it.name.equals(title, ignoreCase = true) }
                        ?: artists.firstOrNull { it.name.contains(title, ignoreCase = true) }
                    idx != null -> artists.getOrNull(idx)
                    else -> null
                }
                when {
                    matched != null -> { nav.openArtist(matched); ok(bindings) }
                    artistId != null -> { nav.openArtistByRef(serverId, ArtistRef(artistId, title.orEmpty())); ok(bindings) }
                    else -> fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Artist not found for params=$params")
                }
            }
            "library.genre.detail" -> {
                val genreName = params["genreId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: params["title"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Genre not specified")
                nav.openGenre(genreName)
                ok(bindings)
            }
            "library.podcast.detail" -> {
                val podcastId = params["podcastId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: resolvePodcastId(bindings, params)
                    ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Podcast not found for params=$params")
                nav.openPodcastById(serverId, podcastId)
                ok(bindings)
            }
            else -> fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Unsupported open_item target '${step.targetId}'")
        }
    }

    private fun executeNavigateBack(bindings: AppShellAutomationBindings): UiStepExecutionOutcome {
        val activeMenu = resolveActiveContextMenu(bindings)
        val np = bindings.nowPlayingUiController
        val localOverlay = registry.topLocalOverlay()
        when {
            activeMenu != null -> activeMenu.dismiss()
            localOverlay != null -> localOverlay.onBack.invoke()
            bindings.playerSheetState.isExpanded && np.showLyricsShareSheet -> np.dismissLyricsShareSheet()
            bindings.playerSheetState.isExpanded && np.subView != NowPlayingSubView.CONTROLS -> np.openControls()
            bindings.playerSheetState.isExpanded -> bindings.playerSheetState.collapse()
            bindings.navState.modalOverlay == AppShellModalOverlay.SETTINGS ->
                bindings.settingsSheetController.handleBack { bindings.settingsSheetController.markDismissed(); bindings.navState.closeModal() }
            bindings.navState.modalOverlay == AppShellModalOverlay.SERVERS -> {
                if (bindings.serversController.activePluginDetailId != null) {
                    bindings.serversController.requestBackToOverview()
                } else {
                    bindings.navState.closeModal()
                }
            }
            bindings.navState.isModalOpen -> bindings.navState.closeModal()
            bindings.albumZoomController?.isBlockingBackNavigation == true -> bindings.albumZoomController.dismissWithSpring()
            bindings.navState.canPopBrowseRoute -> bindings.browseNavigator.popRoute()
            else -> return fail(UiNavErrorCodes.STEP_FAILED, "Already at root with nothing to navigate back")
        }
        return ok(bindings)
    }

    private fun executeInputSearchQuery(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        bindings.navState.activateSearchInput()
        bindings.libraryBrowseViewModel.updateSearchQuery(params["query"].orEmpty())
        return ok(bindings)
    }

    private fun executeSelectSearchTab(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val tabId = params["tabId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fail(UiNavErrorCodes.MISSING_REQUIRED_PARAM, "Missing tabId")
        val vm = bindings.libraryBrowseViewModel
        val builtIn = PluginSearchType.entries.firstOrNull { it.name.equals(tabId, ignoreCase = true) }
        if (builtIn != null) {
            vm.selectPluginSearchType(builtIn)
            return ok(bindings)
        }
        if (vm.pluginSearchState.value.customTabs.any { it.id == tabId }) {
            vm.selectPluginCustomSearchTab(tabId)
            return ok(bindings)
        }
        val registered = registry.findTargetsById("search.tab")
            .firstOrNull { it.dataId.equals(tabId, ignoreCase = true) }
        if (registered?.onClick != null) {
            registered.onClick.invoke()
            return ok(bindings)
        }
        return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Search tab '$tabId' not found")
    }

    private suspend fun resolveAlbumId(bindings: AppShellAutomationBindings, params: Map<String, String>): String? {
        val vm = bindings.libraryBrowseViewModel
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
        val idx = params["index"]?.trim()?.toIntOrNull()
        val roomAlbums = if (activeServer != null && supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)) {
            AppUiAutomationChildrenProvider.loadRoomAlbums(libraryRepository, activeServer)
        } else {
            emptyList()
        }
        val albums = buildList {
            addAll(roomAlbums)
            addAll(vm.pluginLibraryState.value.savedAlbums)
            addAll(vm.pluginLibraryState.value.recentlyPlayedItems.filterIsInstance<HomeShelfItem.Album>().map { it.album })
            addAll(vm.listenNowSections.value.newestAlbums)
            addAll(vm.listenNowSections.value.recentItems.filterIsInstance<HomeShelfItem.Album>().map { it.album })
            addAll(vm.listenNowSections.value.recentAlbums)
            addAll(vm.searchState.value.results.albums)
        }.let { raw -> if (activeServer != null) raw.filter { it.serverId == activeServer.id } else raw }
            .distinctBy { it.id }
        return when {
            title != null -> albums.firstOrNull { it.title.equals(title, ignoreCase = true) }?.id
                ?: albums.firstOrNull { it.title.contains(title, ignoreCase = true) }?.id
            idx != null -> albums.getOrNull(idx)?.id
            else -> null
        }
    }

    private fun resolvePodcastId(bindings: AppShellAutomationBindings, params: Map<String, String>): String? {
        val vm = bindings.libraryBrowseViewModel
        val podcasts = buildList {
            addAll(vm.pluginLibraryState.value.subscribedPodcasts)
            addAll(vm.pluginLibraryState.value.recentlyPlayedItems.filterIsInstance<HomeShelfItem.Podcast>().map { it.podcast })
            addAll(vm.listenNowSections.value.recentItems.filterIsInstance<HomeShelfItem.Podcast>().map { it.podcast })
        }.distinctBy { it.id }
        val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
        val idx = params["index"]?.trim()?.toIntOrNull()
        return when {
            title != null -> podcasts.firstOrNull { it.title.equals(title, ignoreCase = true) }?.id
                ?: podcasts.firstOrNull { it.title.contains(title, ignoreCase = true) }?.id
            idx != null -> podcasts.getOrNull(idx)?.id
            else -> null
        }
    }

    private fun ok(bindings: AppShellAutomationBindings): UiStepExecutionOutcome =
        UiStepExecutionOutcome(ok = true, newPage = resolveHostPage(bindings).currentPage)

    private fun fail(errorCode: String, message: String): UiStepExecutionOutcome =
        UiStepExecutionOutcome(ok = false, errorCode = errorCode, message = message)

    private companion object {
        const val OVERLAY_MOUNT_TIMEOUT_MS: Long = 800L
        const val OVERLAY_POLL_STEP_MS: Long = 20L
    }
}
