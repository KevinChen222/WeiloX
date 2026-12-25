package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiAlignMode
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.navigation.UiStickyTitleState
import com.amplayer.navidrome.core.automation.navigation.UiViewportAligner
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class AppUiAutomationScrollExecutor(
    private val registry: UiAutomationRegistry,
    private val playbackController: PlaybackController,
) {
    suspend fun executeScrollToTarget(
        bindings: AppShellAutomationBindings,
        step: UiNavStepSpec,
    ): UiStepExecutionOutcome {
        val targetId = step.targetId ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Missing targetId")
        val density = bindings.densityProvider()
        val viewportHeight = bindings.viewportHeightPxProvider()
        val align = UiAlignMode.fromWireName(step.params["align"])
        val offsetPx = (step.params["offsetDp"]?.trim()?.toFloatOrNull() ?: 0f) * density
        val sectionId = step.params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() }
        val entryId = step.params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
        val findBounds: () -> Rect? = {
            val all = registry.findTargetsById(targetId)
            val filtered = when {
                entryId != null -> all.filter { it.entryId == entryId }
                sectionId != null -> all.filter { it.dataId == sectionId || it.entryId == sectionId }
                else -> all
            }
            filtered.firstNotNullOfOrNull { target ->
                target.boundsPx?.takeUnless { it.isEmpty }
            }
        }
        val existingBounds = findBounds()
        val alreadyVisible = existingBounds != null &&
            (viewportHeight <= 0f || (existingBounds.bottom > 0f && existingBounds.top < viewportHeight))
        if (alreadyVisible && align == null && offsetPx == 0f) {
            return ok(bindings, boundsDp = existingBounds.toUiRectDp(density))
        }

        val currentPage = resolveHostPage(bindings).currentPage
        var container = awaitOwningScrollContainer(bindings, targetId, currentPage, findBounds)
        var listState = container?.listState
            ?: bindings.settingsSheetController.activeListState().takeIf { currentPage == "settings" || currentPage.startsWith("settings.") }
        var gridState = container?.gridState
        var scrollState = container?.scrollState

        if (listState == null && gridState == null && scrollState == null) {
            awaitLayoutSettleFrames()
            container = resolveOwningScrollContainer(targetId, currentPage, registry.snapshotScrollContainers())
            listState = container?.listState
                ?: bindings.settingsSheetController.activeListState().takeIf { currentPage == "settings" || currentPage.startsWith("settings.") }
            gridState = container?.gridState
            scrollState = container?.scrollState
        }

        if (listState == null && gridState == null && scrollState == null) {
            val located = findBounds()
            val registered = registry.findTargetsById(targetId).firstOrNull()
            return if (located != null || registered != null) {
                ok(bindings, boundsDp = (located ?: registered?.boundsPx)?.toUiRectDp(density))
            } else {
                fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Target '$targetId' is not registered in active tree")
            }
        }

        val anchor = container?.scrollAnchor
        val scanOutcome = try {
            progressiveScrollScanForTarget(
                findTargetBoundsPx = findBounds,
                viewportHeightPx = viewportHeight,
                topInsetPx = bindings.topInsetPxProvider(),
                bottomInsetPx = bindings.bottomInsetPxProvider(),
                imeInsetPx = bindings.imeInsetPxProvider(),
                density = density,
                align = align,
                offsetPx = offsetPx,
                canScrollForward = {
                    listState?.canScrollForward ?: gridState?.canScrollForward ?: scrollState?.canScrollForward ?: false
                },
                isAtTop = {
                    when {
                        listState != null -> listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                        gridState != null -> gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
                        else -> (scrollState?.value ?: 0) == 0
                    }
                },
                scrollByPx = { delta ->
                    when {
                        listState != null -> listState.scrollBy(delta)
                        gridState != null -> gridState.scrollBy(delta)
                        scrollState != null -> scrollState.scrollBy(delta)
                        else -> 0f
                    }
                },
                scrollToTop = {
                    when {
                        listState != null -> listState.scrollToItem(0, 0)
                        gridState != null -> gridState.scrollToItem(0, 0)
                        scrollState != null -> scrollState.scrollTo(0)
                    }
                },
                awaitFrame = ::awaitLayoutSettleFrames,
            )
        } finally {
            if (anchor != null) {
                when {
                    listState != null -> anchor.commitExplicitPositioning(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
                    gridState != null -> anchor.commitExplicitPositioning(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                }
            }
        }
        if (!scanOutcome.found) {
            return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Target '$targetId' is not registered in active tree")
        }
        val locatedBounds = findBounds()
        return ok(
            bindings = bindings,
            actualAlignErrorDp = scanOutcome.actualAlignErrorDp,
            boundsDp = locatedBounds?.toUiRectDp(density),
        )
    }

    private suspend fun awaitOwningScrollContainer(
        bindings: AppShellAutomationBindings,
        targetId: String,
        currentPage: String,
        findBounds: () -> Rect?,
    ): RegisteredScrollContainer? {
        repeat(CONTAINER_MOUNT_SETTLE_FRAMES) { attempt ->
            val container = resolveOwningScrollContainer(targetId, currentPage, registry.snapshotScrollContainers())
            if (container != null || findBounds() != null) return container
            val hasFallbackPersonalization = (currentPage == "settings" || currentPage.startsWith("settings.")) &&
                bindings.settingsSheetController.activeListState().layoutInfo.totalItemsCount > 0
            if (hasFallbackPersonalization) return null
            if (attempt + 1 < CONTAINER_MOUNT_SETTLE_FRAMES) {
                withFrameNanos { }
            }
        }
        return resolveOwningScrollContainer(targetId, currentPage, registry.snapshotScrollContainers())
    }

    private suspend fun awaitLayoutSettleFrames() {
        withFrameNanos { }
        withFrameNanos { }
    }

    suspend fun executeScrollToSection(
        bindings: AppShellAutomationBindings,
        step: UiNavStepSpec,
    ): UiStepExecutionOutcome {
        if (step.targetId == "plugin.library.section") {
            val sections = bindings.libraryBrowseViewModel.pluginLibraryState.value.librarySections
            val reqId = step.params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() }
            val reqTitle = (step.params["sectionTitle"] ?: step.params["title"])?.trim()?.takeIf { it.isNotEmpty() }
            val reqIdx = step.params["index"]?.trim()?.toIntOrNull()
            val spec = when {
                reqId != null -> sections.firstOrNull { it.id == reqId }
                reqTitle != null -> sections.firstOrNull { it.title.equals(reqTitle, ignoreCase = true) }
                    ?: sections.firstOrNull { it.title.contains(reqTitle, ignoreCase = true) }
                reqIdx != null -> sections.getOrNull(reqIdx)
                else -> null
            } ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Plugin library section not found")
            bindings.browseNavigator.openLibrarySub(LibrarySubPage.CUSTOM_SECTION(spec.id))
            bindings.libraryBrowseViewModel.ensurePluginCustomSectionLoaded(spec)
            withFrameNanos { }
            return ok(bindings, entryId = spec.id)
        }
        var homeContainer = registry.findScrollContainer("home") ?: registry.findScrollContainer("home.section")
        if (homeContainer == null) {
            repeat(CONTAINER_MOUNT_SETTLE_FRAMES) {
                withFrameNanos { }
                homeContainer = registry.findScrollContainer("home") ?: registry.findScrollContainer("home.section")
                if (homeContainer != null) return@repeat
            }
        }
        val activeHome = homeContainer
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Home scroll container is not registered")
        val hasSectionFilter = !step.params["sectionId"].isNullOrBlank() || !step.params["sectionTitle"].isNullOrBlank()
        if (hasSectionFilter && step.params["index"].isNullOrBlank()) {
            return executeScrollToTarget(bindings, step.copy(targetId = step.targetId ?: "home.section"))
        }
        val idx = step.params["index"]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val alignErr = when {
            activeHome.listState != null -> scrollLazyListWithAlignment(activeHome.listState, activeHome.scrollAnchor, idx, bindings, step.params)
            activeHome.gridState != null -> scrollLazyGridWithAlignment(activeHome.gridState, activeHome.scrollAnchor, idx, bindings, step.params)
            else -> return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Home scroll container has no list or grid state")
        }
        return ok(bindings, actualAlignErrorDp = alignErr)
    }

    suspend fun executeScrollToItem(
        bindings: AppShellAutomationBindings,
        step: UiNavStepSpec,
    ): UiStepExecutionOutcome = when (step.targetId) {
        "library.playlist.track" -> scrollPlaylistTrack(bindings, step.params)
        "plugin.library.section.item" -> scrollPluginSectionItem(bindings, step.params)
        "player.queue.item" -> scrollQueueItem(bindings, step.params)
        "settings.licenses.item" -> scrollLicenseItem(bindings, step.params)
        else -> ok(bindings)
    }

    private suspend fun scrollLicenseItem(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val entries = registry.openSourceLicenseItems
        if (entries.isEmpty()) return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "No open-source licenses loaded")
        val reqId = (params["itemId"] ?: params["entryId"])?.trim()?.takeIf { it.isNotEmpty() }
        val reqTitle = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
        val reqIndex = params["index"]?.trim()?.toIntOrNull()
        val idx = when {
            reqId != null -> entries.indexOfFirst { it.id == reqId }
            reqTitle != null -> entries.indexOfFirst { it.name.equals(reqTitle, ignoreCase = true) }
                .takeIf { it >= 0 } ?: entries.indexOfFirst { it.name.contains(reqTitle, ignoreCase = true) }
            reqIndex != null -> if (reqIndex in entries.indices) reqIndex else -1
            else -> 0
        }
        if (idx < 0) return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "License entry not found for params=$params")
        val container = registry.findScrollContainer("settings.licenses")
        val listState = container?.listState
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Licenses scroll container is not registered")
        val alignErr = scrollLazyListWithAlignment(listState, container.scrollAnchor, idx, bindings, params)
        val entry = entries[idx]
        val bounds = registry.findTargetsById("settings.licenses.item")
            .firstOrNull { it.entryId == entry.id }
            ?.boundsPx?.toUiRectDp(bindings.densityProvider())
        return ok(bindings, actualAlignErrorDp = alignErr, entryId = entry.id, boundsDp = bounds)
    }

    suspend fun scrollPlaylistTrack(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val (_, songs) = resolveCurrentPlaylistSongs(bindings, params["playlistId"])
        if (songs.isEmpty()) {
            return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "No loaded tracks in active playlist")
        }
        val matches = matchPlaylistTracks(songs, params)
        val (resolved, candidates) = resolveSingleCandidateOrAmbiguous(matches, params)
        if (resolved == null) {
            val code = if (candidates.size > 1) UiNavErrorCodes.AMBIGUOUS_TARGET else UiNavErrorCodes.TARGET_NOT_FOUND
            return UiStepExecutionOutcome(
                ok = false,
                candidates = candidates,
                errorCode = code,
                message = "Could not uniquely resolve playlist track for params=$params",
            )
        }
        val container = registry.findScrollContainer("library.playlist.detail")
        val listState = container?.listState
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Playlist detail list state is not registered")
        // Item index 0 is playlist_hero when playlist != null, so track rows start at listIndex + 1.
        val alignErr = scrollLazyListWithAlignment(
            listState = listState,
            anchor = container.scrollAnchor,
            targetItemIndex = resolved.listIndex + 1,
            bindings = bindings,
            params = params,
        )
        val bounds = registry.findTargetsById("library.playlist.track")
            .firstOrNull { it.entryId == resolved.entryId }
            ?.boundsPx?.toUiRectDp(bindings.densityProvider())
        return ok(bindings, actualAlignErrorDp = alignErr, entryId = resolved.entryId, boundsDp = bounds)
    }

    suspend fun scrollPluginSectionItem(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val route = bindings.navState.currentRoute as? BrowseRoute.LibrarySub
        val sectionId = (route?.page as? LibrarySubPage.CUSTOM_SECTION)?.sectionId
            ?: params["sectionId"]?.trim()
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "No active plugin library section")
        val pluginState = bindings.libraryBrowseViewModel.pluginLibraryState.value
        val spec = pluginState.librarySections.firstOrNull { it.id == sectionId }
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Unknown plugin section '$sectionId'")
        val sectionState = pluginState.customSections[sectionId]
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Plugin section '$sectionId' has no loaded items")
        val matches = matchPluginSectionItems(spec, sectionState, params)
        val (resolved, candidates) = resolveSingleCandidateOrAmbiguous(matches, params)
        if (resolved == null) {
            val code = if (candidates.size > 1) UiNavErrorCodes.AMBIGUOUS_TARGET else UiNavErrorCodes.TARGET_NOT_FOUND
            return UiStepExecutionOutcome(
                ok = false,
                candidates = candidates,
                errorCode = code,
                message = "Could not uniquely resolve plugin section item for params=$params",
            )
        }
        val container = registry.findScrollContainer("plugin.library.section:$sectionId")
            ?: registry.findScrollContainer("plugin.library.section")
        val gridState = container?.gridState
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Plugin section grid state is not registered")
        val headerOffset = if (spec.supportsPlayAll && sectionState.songs.isNotEmpty()) 2 else 1
        val alignErr = scrollLazyGridWithAlignment(
            gridState = gridState,
            anchor = container.scrollAnchor,
            targetItemIndex = resolved.listIndex + headerOffset,
            bindings = bindings,
            params = params,
        )
        val bounds = registry.findTargetsById("plugin.library.section.item")
            .firstOrNull { it.entryId == resolved.entryId }
            ?.boundsPx?.toUiRectDp(bindings.densityProvider())
        return ok(bindings, actualAlignErrorDp = alignErr, entryId = resolved.entryId, boundsDp = bounds)
    }

    private suspend fun scrollQueueItem(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val snapshot = playbackController.playbackState.value.queueSnapshot
        val minUpcoming = (snapshot.currentIndex + 1).coerceAtLeast(0)
        val upcoming = if (minUpcoming <= snapshot.items.lastIndex) {
            snapshot.items.subList(minUpcoming, snapshot.items.size)
        } else {
            emptyList()
        }
        val matches = matchQueueItems(upcoming, params)
        val (resolved, candidates) = resolveSingleCandidateOrAmbiguous(matches, params)
        if (resolved == null) {
            val code = if (candidates.size > 1) UiNavErrorCodes.AMBIGUOUS_TARGET else UiNavErrorCodes.TARGET_NOT_FOUND
            return UiStepExecutionOutcome(
                ok = false,
                candidates = candidates,
                errorCode = code,
                message = "Could not uniquely resolve queue item for params=$params",
            )
        }
        val container = registry.findScrollContainer("player.queue")
        val listState = container?.listState
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Queue list state is not registered")
        val alignErr = scrollLazyListWithAlignment(listState, container.scrollAnchor, resolved.listIndex, bindings, params)
        return ok(bindings, actualAlignErrorDp = alignErr, entryId = resolved.entryId)
    }

    suspend fun executeScrollToCurrentQueue(
        bindings: AppShellAutomationBindings,
    ): UiStepExecutionOutcome {
        bindings.nowPlayingUiController.openQueue()
        registry.findScrollContainer("player.queue")?.listState?.scrollToItem(index = 0, scrollOffset = 0)
        withFrameNanos { }
        val bounds = registry.findTargetsById("player.queue.current").firstOrNull()
            ?.boundsPx?.toUiRectDp(bindings.densityProvider())
        return ok(bindings, actualAlignErrorDp = 0f, boundsDp = bounds)
    }

    suspend fun executeAlignStickyTitle(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val stickyState = UiStickyTitleState.fromWireName(params["stickyState"])
            ?: return fail(UiNavErrorCodes.INVALID_ARGUMENT, "Invalid stickyState '${params["stickyState"]}'")
        val container = registry.findScrollContainer("library")
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Library scroll container is not registered")
        val listState = container.listState
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Library list state is not registered")
        val density = bindings.densityProvider()
        val topInsetPx = bindings.topInsetPxProvider()
        val unscrolledHeaderTopPx = if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
            registry.findTargetsById("library.header.title").firstOrNull()?.boundsPx?.top ?: topInsetPx
        } else {
            topInsetPx
        }
        val targetScrollPx = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = container.collapseStartDp * density,
            pinThresholdPx = container.pinThresholdDp * density,
            collapseEndPx = container.collapseEndDp * density,
            stickyState = stickyState,
            topInsetPx = topInsetPx,
            unscrolledHeaderTopPx = unscrolledHeaderTopPx,
        ).roundToInt().coerceAtLeast(0)
        val anchor = container.scrollAnchor
        anchor?.beginExplicitPositioning(0, targetScrollPx)
        try {
            listState.scrollToItem(index = 0, scrollOffset = targetScrollPx)
            withFrameNanos { }
        } finally {
            anchor?.commitExplicitPositioning(
                actualIndex = listState.firstVisibleItemIndex,
                actualOffsetPx = listState.firstVisibleItemScrollOffset,
            )
        }
        val boundsDp = registry.findTargetsById("library.header.title")
            .firstOrNull()
            ?.boundsPx
            ?.toUiRectDp(density)
        return ok(bindings, actualAlignErrorDp = 0f, boundsDp = boundsDp)
    }

    suspend fun executeOpenMoreMenu(
        bindings: AppShellAutomationBindings,
        step: UiNavStepSpec,
    ): UiStepExecutionOutcome {
        val targetId = step.targetId ?: "library.playlist.track.more"
        var resolvedEntryId = step.params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
        if (targetId == "library.playlist.track.more") {
            val scrollOutcome = scrollPlaylistTrack(bindings, step.params)
            if (!scrollOutcome.ok) return scrollOutcome
            resolvedEntryId = scrollOutcome.entryId ?: resolvedEntryId
        } else if (targetId == "plugin.library.section.item.more") {
            val scrollOutcome = scrollPluginSectionItem(bindings, step.params)
            if (!scrollOutcome.ok) return scrollOutcome
            resolvedEntryId = scrollOutcome.entryId ?: resolvedEntryId
        }
        withFrameNanos { }
        val candidates = registry.findTargetsById(targetId)
        val matched = if (resolvedEntryId != null) {
            candidates.firstOrNull { it.entryId == resolvedEntryId }
        } else {
            candidates.firstOrNull()
        } ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "More menu trigger '$targetId' ($resolvedEntryId) not found")
        val click = matched.onClick
            ?: return fail(UiNavErrorCodes.STEP_FAILED, "More menu trigger '$targetId' has no semantic callback")
        click.invoke()
        val menuOwner = bindings.contextMenuState.activeAnchorId ?: resolvedEntryId
        return ok(
            bindings = bindings,
            entryId = matched.entryId ?: resolvedEntryId,
            menuOwner = menuOwner,
            boundsDp = matched.boundsPx?.toUiRectDp(bindings.densityProvider()),
        )
    }

    suspend fun executeLocateMenuItem(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val menuState = resolveActiveContextMenu(bindings) ?: bindings.contextMenuState
        val settledOpen = withTimeoutOrNull(MENU_SETTLE_TIMEOUT_MS) {
            snapshotFlow { menuState.isSettledOpen || !menuState.isOverlayActive }.first { it }
            menuState.isSettledOpen
        } ?: false
        if (!settledOpen) {
            return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Context menu did not settle open")
        }
        val expectedActionId = mapMenuActionIdForHost(params["actionId"])
        val visibleItem = menuState.visibleMenuItems.firstOrNull { item ->
            item.id == expectedActionId || item.id == params["actionId"]
        } ?: return fail(
            UiNavErrorCodes.TARGET_NOT_FOUND,
            "Menu item '$expectedActionId' is not visible in open menu '${menuState.activeAnchorId}'",
        )
        return ok(
            bindings = bindings,
            entryId = params["entryId"],
            menuOwner = menuState.activeAnchorId,
            boundsDp = visibleItem.boundsPx?.toUiRectDp(bindings.densityProvider()),
        )
    }

    private fun ok(
        bindings: AppShellAutomationBindings,
        actualAlignErrorDp: Float? = null,
        entryId: String? = null,
        menuOwner: String? = null,
        boundsDp: UiRectDp? = null,
    ): UiStepExecutionOutcome = UiStepExecutionOutcome(
        ok = true,
        newPage = resolveHostPage(bindings).currentPage,
        actualAlignErrorDp = actualAlignErrorDp,
        entryId = entryId,
        menuOwner = menuOwner,
        boundsDp = boundsDp,
    )

    private fun fail(errorCode: String, message: String): UiStepExecutionOutcome =
        UiStepExecutionOutcome(ok = false, errorCode = errorCode, message = message)

    private companion object {
        const val MENU_SETTLE_TIMEOUT_MS: Long = 1_500L
        const val CONTAINER_MOUNT_SETTLE_FRAMES: Int = 4
    }
}
