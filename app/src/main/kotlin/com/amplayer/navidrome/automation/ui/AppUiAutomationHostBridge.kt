package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.amplayer.navidrome.core.automation.navigation.UiCandidateItem
import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiStickyMetrics
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class AppUiAutomationHostBridge @Inject constructor(
    private val registry: UiAutomationRegistry,
    private val playbackController: PlaybackController,
) : UiAutomationHostBridge {

    private val stepExecutor = AppUiAutomationStepExecutor(registry, playbackController)
    private val childrenProvider = AppUiAutomationChildrenProvider(playbackController)

    override fun currentSnapshot(): UiHostSnapshot {
        val bindings = registry.bindings ?: return UiHostSnapshot(
            revision = registry.currentRevision,
            activeSourceKind = UiSourceKind.NONE,
            settled = false,
        )
        val pageInfo = resolveHostPage(bindings)
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val activeServerId = activeServer?.id
        val sourceKind = when {
            activeServerId == null -> UiSourceKind.NONE
            activeServerId.isLocalFolderId -> UiSourceKind.LOCAL
            activeServerId.isPluginId -> UiSourceKind.PLUGIN
            else -> UiSourceKind.SUBSONIC
        }
        val pluginState = bindings.libraryBrowseViewModel.pluginLibraryState.value
            .takeIf { it.serverId == activeServerId }
        val isLoggedIn = when (sourceKind) {
            UiSourceKind.PLUGIN -> pluginState?.supportsUserAuth != true || pluginState.isLoggedIn
            UiSourceKind.NONE -> false
            else -> true
        }
        val hasLocalSource = bindings.serverSessionViewModel.servers.value.any { it.isLocalFolder }
        val playback = playbackController.playbackState.value
        val hasPlaybackQueue = playback.currentSong != null || playback.queueSnapshot.items.isNotEmpty()
        val unavailableTargets = buildSet {
            if (!hasPlaybackQueue) addAll(PLAYER_TARGET_IDS)
            val offlineMode = bindings.uiSettingsViewModel.offlineMode.value
            val pluginSupportsDownload = pluginState?.capabilities?.supportsDownload == true
            if (offlineMode || sourceKind == UiSourceKind.LOCAL || (sourceKind == UiSourceKind.PLUGIN && !pluginSupportsDownload)) {
                add("library.playlist.track.more.cache")
            }
        }
        val activeMenu = resolveActiveContextMenu(bindings)
        val openMenuOwner = activeMenu?.takeIf { it.isVisible || it.isSettledOpen }?.activeAnchorId
        val pluginSearch = bindings.libraryBrowseViewModel.pluginSearchState.value
        val activeSearchTab = if (sourceKind == UiSourceKind.PLUGIN) {
            pluginSearch.activeCustomTabId ?: pluginSearch.activeType.name.lowercase(Locale.ROOT)
        } else {
            null
        }
        return UiHostSnapshot(
            revision = registry.currentRevision,
            currentPage = pageInfo.currentPage,
            currentTab = pageInfo.currentTab,
            currentEntityId = pageInfo.currentEntityId,
            currentSectionId = pageInfo.currentSectionId,
            isPlayerExpanded = pageInfo.isPlayerExpanded,
            isQueueOpen = pageInfo.isQueueOpen,
            isLyricsOpen = pageInfo.isLyricsOpen,
            isLyricsShareOpen = pageInfo.isLyricsShareOpen,
            isSettingsOpen = pageInfo.isSettingsOpen,
            settingsSubPage = pageInfo.settingsSubPage,
            isServersOpen = pageInfo.isServersOpen,
            openMenuOwner = openMenuOwner,
            blockingDialogTag = resolveBlockingDialogTag(bindings),
            searchQuery = bindings.libraryBrowseViewModel.searchQuery.value.takeIf { it.isNotEmpty() },
            activeSearchTab = activeSearchTab,
            activeSourceId = activeServerId?.value,
            activeSourceKind = sourceKind,
            isLoggedIn = isLoggedIn,
            hasLocalSource = hasLocalSource,
            unavailableTargets = unavailableTargets,
            density = bindings.densityProvider(),
            viewportHeightPx = bindings.viewportHeightPxProvider(),
            topInsetPx = bindings.topInsetPxProvider(),
            bottomInsetPx = bindings.bottomInsetPxProvider(),
            imeInsetPx = bindings.imeInsetPxProvider(),
            settled = isHostSettled(bindings),
        )
    }

    override fun listVisibleElements(): List<UiVisibleElement> {
        val bindings = registry.bindings ?: return emptyList()
        val density = bindings.densityProvider()
        val viewportHeight = bindings.viewportHeightPxProvider()
        val results = ArrayList<UiVisibleElement>()

        for (target in registry.snapshotTargets()) {
            val rect = target.boundsPx ?: continue
            if (rect.isEmpty) continue
            if (viewportHeight > 0f && (rect.bottom <= 0f || rect.top >= viewportHeight)) continue
            results += UiVisibleElement(
                targetId = target.targetId,
                role = target.role,
                label = target.label,
                dataId = target.dataId,
                entryId = target.entryId,
                occurrence = target.occurrence,
                boundsDp = rect.toUiRectDp(density),
                occluded = false,
                enabled = target.enabled,
                checked = target.checked,
                selected = target.selected,
                interactive = target.interactive,
            )
        }

        val activeMenu = resolveActiveContextMenu(bindings)
        if (activeMenu != null && activeMenu.isSettledOpen) {
            val owner = activeMenu.activeAnchorId
            for (item in activeMenu.visibleMenuItems) {
                val targetId = if (item.id == MENU_ACTION_ID_DOWNLOAD && owner?.startsWith("playlist_track_menu_") == true) {
                    "library.playlist.track.more.cache"
                } else {
                    "menu.item.${item.id}"
                }
                results += UiVisibleElement(
                    targetId = targetId,
                    role = "menu_item",
                    label = item.label,
                    dataId = item.id,
                    boundsDp = item.boundsPx?.toUiRectDp(density),
                    enabled = item.enabled,
                    interactive = true,
                    menuOwner = owner,
                )
            }
        }
        return results
    }

    override suspend fun listChildren(
        parentId: String,
        params: Map<String, String>,
    ): UiChildrenPage {
        val bindings = registry.bindings ?: return UiChildrenPage()
        return childrenProvider.listChildren(bindings, parentId, params)
    }

    override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome =
        stepExecutor.executeStep(step)

    override suspend fun waitForSettled(timeoutMs: Long): Boolean {
        val bindings = registry.bindings ?: return false
        return withContext(AndroidUiDispatcher.Main) {
            val settled = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                snapshotFlow { isHostSettled(bindings) }.first { it }
                true
            } ?: false
            if (settled) {
                withFrameNanos { }
                withFrameNanos { }
            }
            settled
        }
    }

    override suspend fun inspectTarget(
        targetId: String,
        params: Map<String, String>,
    ): UiTargetInspection {
        val bindings = registry.bindings ?: return UiTargetInspection(found = false)
        val density = bindings.densityProvider()
        val viewportHeight = bindings.viewportHeightPxProvider()
        val normalizedId = targetId.trim()

        if (normalizedId == "library.header.title") {
            return inspectLibraryStickyHeader(bindings, density)
        }
        if (normalizedId == "library.playlist.track.more.cache") {
            return inspectMenuActionTarget(bindings, MENU_ACTION_ID_DOWNLOAD, density)
        }

        val matchingRegistered = filterRegisteredTargets(registry.findTargetsById(normalizedId), params)
        if (matchingRegistered.size > 1) {
            val candidates = matchingRegistered.mapIndexed { idx, target ->
                UiCandidateItem(
                    entryId = target.entryId,
                    occurrence = target.occurrence ?: (idx + 1),
                    title = target.label ?: target.dataId ?: target.targetId,
                    index = idx,
                )
            }
            return UiTargetInspection(found = true, visible = true, candidates = candidates, settled = isHostSettled(bindings))
        }
        val target = matchingRegistered.firstOrNull()
        if (target != null) {
            val rect = target.boundsPx
            val visible = rect != null && !rect.isEmpty &&
                (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
            return UiTargetInspection(
                found = true,
                visible = visible,
                enabled = target.enabled,
                checked = target.checked,
                selected = target.selected,
                occluded = false,
                settled = isHostSettled(bindings),
                label = target.label,
                entryId = target.entryId,
                boundsDp = rect?.toUiRectDp(density),
            )
        }

        val pageInfo = resolveHostPage(bindings)
        if (pageInfo.currentPage == normalizedId ||
            (normalizedId == "player" && pageInfo.isPlayerExpanded)
        ) {
            return UiTargetInspection(
                found = true,
                visible = true,
                enabled = true,
                settled = isHostSettled(bindings),
                entryId = pageInfo.currentEntityId ?: pageInfo.currentSectionId,
            )
        }
        return UiTargetInspection(found = false, visible = false, settled = isHostSettled(bindings))
    }

    override suspend fun executeAction(
        targetId: String,
        action: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome {
        val bindings = registry.bindings ?: return UiActionExecutionOutcome(
            ok = false,
            errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
            message = "UI shell is not attached",
        )
        return withContext(AndroidUiDispatcher.Main) {
            val normalizedId = targetId.trim()
            val normalizedAction = action.trim().lowercase(Locale.ROOT)
            val density = bindings.densityProvider()

            if (normalizedId == "navigation.back" || normalizedAction == UiNavActions.BACK) {
                val res = stepExecutor.executeStep(UiNavStepSpec(1, UiNavigationPlanner.STEP_NAVIGATE_BACK, "", ""))
                return@withContext UiActionExecutionOutcome(
                    ok = res.ok,
                    actionExecuted = res.ok,
                    executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                    errorCode = res.errorCode,
                    message = res.message,
                )
            }

            if (normalizedId == "library.playlist.track.more.cache") {
                val menuState = resolveActiveContextMenu(bindings)
                if (menuState == null || !menuState.isSettledOpen) {
                    return@withContext UiActionExecutionOutcome(
                        ok = false,
                        errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                        message = "Track context menu is not open",
                    )
                }
                val owner = menuState.activeAnchorId
                val invoked = menuState.invokeActionById(MENU_ACTION_ID_DOWNLOAD)
                return@withContext UiActionExecutionOutcome(
                    ok = invoked,
                    actionExecuted = invoked,
                    executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                    menuOwner = owner,
                    mutationCommitted = invoked,
                    committedTargetKind = if (invoked) "offline_download" else null,
                    errorCode = if (invoked) null else UiNavErrorCodes.TARGET_NOT_FOUND,
                    message = if (invoked) null else "Cache action '$MENU_ACTION_ID_DOWNLOAD' not found in open menu",
                )
            }

            if (normalizedId == "search.input" && normalizedAction == UiNavActions.INPUT_TEXT) {
                val text = params["text"] ?: params["query"] ?: ""
                bindings.navState.activateSearchInput()
                bindings.libraryBrowseViewModel.updateSearchQuery(text)
                return@withContext UiActionExecutionOutcome(ok = true, actionExecuted = true)
            }

            val matches = filterRegisteredTargets(registry.findTargetsById(normalizedId), params)
            if (matches.size > 1) {
                val candidates = matches.mapIndexed { idx, target ->
                    UiCandidateItem(
                        entryId = target.entryId,
                        occurrence = target.occurrence ?: (idx + 1),
                        title = target.label ?: target.dataId ?: target.targetId,
                        index = idx,
                    )
                }
                return@withContext UiActionExecutionOutcome(
                    ok = false,
                    candidates = candidates,
                    errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET,
                    message = "Multiple targets match '$normalizedId'",
                )
            }
            val target = matches.firstOrNull() ?: return@withContext UiActionExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                message = "Target '$normalizedId' is not visible or registered",
            )
            if (!target.enabled) {
                return@withContext UiActionExecutionOutcome(
                    ok = false,
                    errorCode = UiNavErrorCodes.STEP_FAILED,
                    message = "Target '$normalizedId' is disabled",
                )
            }
            val invoked = when (normalizedAction) {
                UiNavActions.CLICK -> target.onClick?.let { it(); true } ?: false
                UiNavActions.LONG_CLICK -> target.onLongClick?.let { it(); true } ?: false
                UiNavActions.INPUT_TEXT -> {
                    val value = params["text"] ?: params["value"] ?: params["query"] ?: ""
                    target.onInputText?.let { it(value); true } ?: false
                }
                UiNavActions.SET_SLIDER -> {
                    val value = params["value"]?.trim()?.toFloatOrNull()
                    if (value != null && target.onSetSlider != null) { target.onSetSlider.invoke(value); true } else false
                }
                else -> false
            }
            UiActionExecutionOutcome(
                ok = invoked,
                actionExecuted = invoked,
                executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                boundsDp = target.boundsPx?.toUiRectDp(density),
                entryId = target.entryId,
                mutationCommitted = invoked,
                errorCode = if (invoked) null else UiNavErrorCodes.UNSUPPORTED_ACTION,
                message = if (invoked) null else "Action '$normalizedAction' is not supported on '$normalizedId'",
            )
        }
    }

    private fun inspectLibraryStickyHeader(
        bindings: AppShellAutomationBindings,
        density: Float,
    ): UiTargetInspection {
        val container = registry.findScrollContainer("library")
        val listState = container?.listState
        val scrollPx = if (listState == null) {
            0f
        } else if (listState.firstVisibleItemIndex == 0) {
            listState.firstVisibleItemScrollOffset.toFloat()
        } else {
            (container.collapseEndDp + container.pinThresholdDp) * density + 1f
        }
        val startPx = (container?.collapseStartDp ?: RegisteredScrollContainer.DEFAULT_COLLAPSE_START_DP) * density
        val pinPx = (container?.pinThresholdDp ?: RegisteredScrollContainer.DEFAULT_PIN_THRESHOLD_DP) * density
        val endPx = (container?.collapseEndDp ?: RegisteredScrollContainer.DEFAULT_COLLAPSE_END_DP) * density
        val isPinned = container?.collapseState?.isPinned ?: (scrollPx > pinPx)
        val registered = registry.findTargetsById("library.header.title").firstOrNull()
        return UiTargetInspection(
            found = container != null || registered != null,
            visible = container != null || registered != null,
            enabled = true,
            settled = isHostSettled(bindings),
            label = registered?.label,
            boundsDp = registered?.boundsPx?.toUiRectDp(density),
            stickyMetrics = UiStickyMetrics(
                currentScrollPx = scrollPx,
                collapseStartPx = startPx,
                pinThresholdPx = pinPx,
                collapseEndPx = endPx,
                isPinned = isPinned,
            ),
        )
    }

    private fun inspectMenuActionTarget(
        bindings: AppShellAutomationBindings,
        actionId: String,
        density: Float,
    ): UiTargetInspection {
        val menu = resolveActiveContextMenu(bindings)
            ?: return UiTargetInspection(found = false, visible = false, settled = isHostSettled(bindings))
        val item = menu.visibleMenuItems.firstOrNull { it.id == actionId }
            ?: return UiTargetInspection(found = false, visible = false, menuOwner = menu.activeAnchorId, settled = menu.isSettledOpen)
        return UiTargetInspection(
            found = true,
            visible = menu.isSettledOpen,
            enabled = item.enabled,
            settled = menu.isSettledOpen,
            label = item.label,
            menuOwner = menu.activeAnchorId,
            boundsDp = item.boundsPx?.toUiRectDp(density),
        )
    }

    private fun filterRegisteredTargets(
        all: List<RegisteredUiTarget>,
        params: Map<String, String>,
    ): List<RegisteredUiTarget> {
        if (all.size <= 1) return all
        val entryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
        val dataId = (params["trackId"] ?: params["itemId"] ?: params["sectionId"] ?: params["tabId"])
            ?.trim()?.takeIf { it.isNotEmpty() }
        val occ = params["occurrence"]?.trim()?.toIntOrNull()
        var filtered = all
        if (entryId != null) filtered = filtered.filter { it.entryId == entryId }
        if (dataId != null && filtered.size > 1) filtered = filtered.filter { it.dataId == dataId }
        if (occ != null && filtered.size > 1) filtered = filtered.filter { it.occurrence == occ }
        return filtered
    }

    private fun isHostSettled(bindings: AppShellAutomationBindings): Boolean {
        val player = bindings.playerSheetState
        val playerSettled = !player.isDragging && (!player.isVisible || player.isSettledExpanded)
        val modalSettled = bindings.navState.modalOverlay == bindings.navState.renderedModalOverlay &&
            bindings.isModalSettledProvider()
        val menu = resolveActiveContextMenu(bindings)
        val menuSettled = menu == null || !menu.isVisible || menu.isSettledOpen
        val routeSettled = !isActiveRouteLoading(bindings)
        return playerSettled && modalSettled && menuSettled && routeSettled
    }

    private fun isActiveRouteLoading(bindings: AppShellAutomationBindings): Boolean {
        val vm = bindings.libraryBrowseViewModel
        return when (val route = bindings.navState.currentRoute) {
            is BrowseRoute.PlaylistDetail -> vm.observePlaylistRouteState(route.serverId, route.playlistId).value.isLoading
            is BrowseRoute.AlbumDetail -> vm.observeAlbumRouteState(route.serverId, route.albumId).value.isLoading
            is BrowseRoute.ArtistDetail -> vm.observeArtistRouteState(route.serverId, route.artistId).value.isLoading
            is BrowseRoute.PodcastDetail -> vm.observePodcastRouteState(route.serverId, route.podcastId).value.isLoading
            is BrowseRoute.LibrarySub -> when (val sub = route.page) {
                is LibrarySubPage.CUSTOM_SECTION ->
                    vm.pluginLibraryState.value.customSections[sub.sectionId]?.isLoading == true
                else -> false
            }
            else -> false
        }
    }

    private fun resolveBlockingDialogTag(bindings: AppShellAutomationBindings): String? {
        if (bindings.serverSessionViewModel.pendingRemoval.value != null) return "server_removal_dialog"
        val vm = bindings.libraryBrowseViewModel
        return when {
            vm.artistPickerTargets.value.isNotEmpty() -> "artist_picker_dialog"
            vm.mediaInfoSong.value != null -> "media_info_dialog"
            vm.ratingSong.value != null -> "song_rating_dialog"
            else -> null
        }
    }

    private companion object {
        val PLAYER_TARGET_IDS: Set<String> = setOf(
            "player",
            "player.controls",
            "player.queue",
            "player.queue.current",
            "player.queue.item",
            "player.lyrics",
            "player.lyrics.share",
        )
    }
}
