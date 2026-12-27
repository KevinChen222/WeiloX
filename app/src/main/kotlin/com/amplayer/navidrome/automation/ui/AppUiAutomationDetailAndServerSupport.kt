package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiStickyMetrics
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.navigation.AlbumZoomTarget
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import java.util.Locale

internal data class AlbumZoomPageInfo(
    val page: String,
    val entityId: String,
)

internal sealed interface AutoScrollActionPrep {
    data object Proceed : AutoScrollActionPrep
    data class ShortCircuit(val outcome: UiActionExecutionOutcome) : AutoScrollActionPrep
}

internal object AppUiAutomationDetailAndServerSupport {

    private val CLICK_FAMILY_ACTIONS = setOf(
        UiNavActions.CLICK,
        UiNavActions.LONG_CLICK,
        "open",
        "confirm",
        "cancel",
    )

    private val ALBUM_HERO_TOP_TARGETS = setOf(
        "library.album.detail.play",
        "library.album.detail.shuffle",
        "library.album.detail.artist",
    )

    private val PLAYLIST_HERO_TOP_TARGETS = setOf(
        "library.playlist.detail.play",
        "library.playlist.detail.shuffle",
    )

    fun resolveAlbumZoomPage(bindings: AppShellAutomationBindings): AlbumZoomPageInfo? {
        val zoom = bindings.albumZoomController ?: return null
        if (!zoom.isBlockingBackNavigation) return null
        return when (val target = zoom.activeTarget) {
            is AlbumZoomTarget.AlbumTarget -> AlbumZoomPageInfo("library.album.detail", target.album.id)
            is AlbumZoomTarget.PodcastTarget -> AlbumZoomPageInfo("library.podcast.detail", target.podcast.id)
            null -> null
        }
    }

    fun isZoomedDetailLoading(bindings: AppShellAutomationBindings): Boolean {
        val zoom = bindings.albumZoomController ?: return false
        if (!zoom.isBlockingBackNavigation) return false
        val vm = bindings.libraryBrowseViewModel
        return when (val target = zoom.activeTarget) {
            is AlbumZoomTarget.AlbumTarget ->
                vm.observeAlbumRouteState(target.album.serverId, target.album.id).value.isLoading
            is AlbumZoomTarget.PodcastTarget -> {
                val sid = target.podcast.serverId ?: bindings.serverSessionViewModel.activeServer.value?.id ?: return false
                vm.observePodcastRouteState(sid, target.podcast.id).value.isLoading
            }
            null -> false
        }
    }

    fun filterTargetsWithParams(
        all: List<RegisteredUiTarget>,
        params: Map<String, String>,
    ): List<RegisteredUiTarget> {
        if (all.isEmpty()) return all
        val entryId = (params["entryId"] ?: params["serverId"]?.takeIf { all.first().targetId.startsWith("servers.") })
            ?.trim()?.takeIf { it.isNotEmpty() }
        val dataId = (
            params["songId"] ?: params["trackId"] ?: params["albumId"] ?: params["playlistId"]
                ?: params["serverId"] ?: params["itemId"] ?: params["sectionId"] ?: params["tabId"]
            )?.trim()?.takeIf { it.isNotEmpty() }
        val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
        val occ = params["occurrence"]?.trim()?.toIntOrNull()
        val index = params["index"]?.trim()?.toIntOrNull()

        var filtered = all
        if (entryId != null) {
            filtered = filtered.filter { it.entryId == entryId || it.dataId == entryId }
        }
        if (dataId != null && (filtered.size > 1 || entryId == null)) {
            val byData = filtered.filter { it.dataId == dataId || it.entryId == dataId }
            if (byData.isNotEmpty() || entryId == null) filtered = byData
        }
        if (title != null && filtered.isNotEmpty()) {
            val exact = filtered.filter { it.label?.equals(title, ignoreCase = true) == true }
            filtered = if (exact.isNotEmpty()) {
                exact
            } else {
                filtered.filter { it.label?.contains(title, ignoreCase = true) == true }
            }
        }
        if (occ != null && filtered.size > 1) {
            filtered = filtered.filter { it.occurrence == occ }
        }
        if (index != null && filtered.size > 1) {
            val byIndexPrefix = filtered.filter { it.entryId?.startsWith("${index}_") == true }
            filtered = if (byIndexPrefix.isNotEmpty()) {
                byIndexPrefix
            } else {
                val ordered = filtered.sortedWith(
                    compareBy<RegisteredUiTarget> { it.boundsPx?.top ?: Float.MAX_VALUE }
                        .thenBy { it.boundsPx?.left ?: Float.MAX_VALUE }
                        .thenBy { it.token },
                )
                ordered.getOrNull(index)?.let(::listOf) ?: emptyList()
            }
        }
        return filtered
    }

    fun buildAlbumDetailInspection(
        container: RegisteredScrollContainer?,
        density: Float,
        settled: Boolean,
        settleReason: String? = null,
        activeOverlay: String? = null,
        entityId: String? = null,
    ): UiTargetInspection {
        val listState = container?.listState
        val firstVisibleIndex = listState?.firstVisibleItemIndex ?: 0
        val scrollPx = when {
            listState == null -> 0f
            firstVisibleIndex == 0 -> listState.firstVisibleItemScrollOffset.toFloat()
            else -> (container.collapseEndDp + container.pinThresholdDp) * density + 1f
        }
        val startPx = (container?.collapseStartDp ?: ALBUM_COLLAPSE_START_DP) * density
        val pinPx = (container?.pinThresholdDp ?: ALBUM_PIN_THRESHOLD_DP) * density
        val endPx = (container?.collapseEndDp ?: ALBUM_COLLAPSE_END_DP) * density
        val isPinned = container?.collapseState?.isPinned ?: (scrollPx > pinPx)
        val found = container != null || entityId != null
        return UiTargetInspection(
            found = found,
            visible = found,
            enabled = true,
            settled = settled,
            settleReason = settleReason,
            activeOverlay = activeOverlay,
            entryId = entityId,
            stickyMetrics = UiStickyMetrics(scrollPx, startPx, pinPx, endPx, isPinned),
            properties = mapOf(
                "albumDetailFirstVisibleIndex" to firstVisibleIndex.toString(),
                "albumDetailTopBarPinned" to isPinned.toString(),
                "stickyPinned" to isPinned.toString(),
            ),
        )
    }

    fun resolveCurrentAlbumSongs(
        bindings: AppShellAutomationBindings,
        requestedAlbumId: String? = null,
    ): Pair<Album?, List<Song>> {
        val vm = bindings.libraryBrowseViewModel
        val zoomAlbum = bindings.albumZoomController
            ?.takeIf { it.isBlockingBackNavigation }
            ?.activeAlbum
        if (zoomAlbum != null && (requestedAlbumId.isNullOrBlank() || zoomAlbum.id == requestedAlbumId)) {
            val detail = vm.observeAlbumRouteState(zoomAlbum.serverId, zoomAlbum.id).value.detail
            return (detail?.album ?: zoomAlbum) to detail?.songs.orEmpty()
        }
        val route = bindings.navState.currentRoute as? BrowseRoute.AlbumDetail
        if (route != null && (requestedAlbumId.isNullOrBlank() || route.albumId == requestedAlbumId)) {
            val detail = vm.observeAlbumRouteState(route.serverId, route.albumId).value.detail
            return detail?.album to detail?.songs.orEmpty()
        }
        return null to emptyList()
    }

    suspend fun scrollAlbumTrack(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val (album, songs) = resolveCurrentAlbumSongs(bindings, params["albumId"])
        if (songs.isEmpty()) {
            return UiStepExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                message = "No loaded tracks in active album",
            )
        }
        val normalizedParams = if (params["trackId"].isNullOrBlank() && !params["songId"].isNullOrBlank()) {
            params + ("trackId" to params["songId"].orEmpty())
        } else {
            params
        }
        val matches = matchPlaylistTracks(songs, normalizedParams)
        val (resolved, candidates) = resolveSingleCandidateOrAmbiguous(matches, normalizedParams)
        if (resolved == null) {
            val code = if (candidates.size > 1) UiNavErrorCodes.AMBIGUOUS_TARGET else UiNavErrorCodes.TARGET_NOT_FOUND
            return UiStepExecutionOutcome(
                ok = false,
                candidates = candidates,
                errorCode = code,
                message = "Could not uniquely resolve album track for params=$params",
            )
        }
        val container = registry.findScrollContainer("library.album.detail")
            ?: registry.findScrollContainer("album.detail")
        val listState = container?.listState
            ?: return UiStepExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                message = "Album detail list state is not registered",
            )
        val listItemIndex = computeAlbumTrackLazyItemIndex(album != null, songs, resolved.listIndex)
        val alignErr = scrollLazyListWithAlignment(
            listState = listState,
            anchor = container.scrollAnchor,
            targetItemIndex = listItemIndex,
            bindings = bindings,
            params = params,
        )
        val bounds = registry.findTargetsById("library.album.detail.track")
            .firstOrNull { it.entryId == resolved.entryId || it.dataId == resolved.id }
            ?.boundsPx?.toUiRectDp(bindings.densityProvider())
        return UiStepExecutionOutcome(
            ok = true,
            newPage = resolveHostPage(bindings).currentPage,
            actualAlignErrorDp = alignErr,
            entryId = resolved.entryId,
            boundsDp = bounds,
        )
    }

    internal fun computeAlbumTrackLazyItemIndex(
        hasHero: Boolean,
        songs: List<Song>,
        flatTrackIndex: Int,
    ): Int {
        val discGroups = songs.groupBy { it.discNumber }.toSortedMap().entries.toList()
        val hasMultipleDiscs = discGroups.size > 1
        var itemIdx = if (hasHero) 1 else 0
        if (!hasMultipleDiscs) {
            // Single-disc albums render a top divider item before track rows.
            return itemIdx + 1 + flatTrackIndex
        }
        var remaining = flatTrackIndex
        for ((_, discSongs) in discGroups) {
            itemIdx += 1 // disc header
            if (remaining < discSongs.size) {
                return itemIdx + remaining
            }
            itemIdx += discSongs.size
            remaining -= discSongs.size
        }
        return itemIdx
    }

    suspend fun prepareTargetForAction(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings?,
        normalizedId: String,
        normalizedAction: String,
        params: Map<String, String>,
        currentMatches: List<RegisteredUiTarget>,
        viewportHeight: Float,
    ): AutoScrollActionPrep {
        if (bindings == null || normalizedAction !in CLICK_FAMILY_ACTIONS) return AutoScrollActionPrep.Proceed
        val visibleMatch = currentMatches.firstOrNull { t ->
            val r = t.boundsPx
            r != null && !r.isEmpty && (viewportHeight <= 0f || (r.bottom > 0f && r.top < viewportHeight))
        }
        if (currentMatches.size == 1 && visibleMatch != null) return AutoScrollActionPrep.Proceed

        when {
            normalizedId == "servers.manage.switch_source" -> {
                val reqServerId = (params["entryId"] ?: params["serverId"])?.trim()?.takeIf { it.isNotEmpty() }
                val scrollParams = if (reqServerId != null) params + ("entryId" to reqServerId) else params
                scrollExecutor.executeScrollToTarget(
                    bindings = bindings,
                    step = UiNavStepSpec(
                        step = 1,
                        action = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                        from = "",
                        to = normalizedId,
                        targetId = normalizedId,
                        params = scrollParams,
                    ),
                )
                withFrameNanos { }
                if (reqServerId != null) {
                    val afterMatches = filterTargetsWithParams(registry.findTargetsById(normalizedId), scrollParams)
                    if (afterMatches.isEmpty() && bindings.serverSessionViewModel.activeServer.value?.id?.value == reqServerId) {
                        return AutoScrollActionPrep.ShortCircuit(
                            UiActionExecutionOutcome(
                                ok = true,
                                actionExecuted = false,
                                visible = true,
                                enabled = true,
                                selected = true,
                                entryId = reqServerId,
                                mutationCommitted = false,
                            ),
                        )
                    }
                }
            }

            normalizedId == "library.album.detail.track" || normalizedId == "library.album.detail.track_more" -> {
                if (hasTrackLocatorParams(params)) {
                    scrollAlbumTrack(registry, bindings, params)
                    withFrameNanos { }
                }
            }

            normalizedId in ALBUM_HERO_TOP_TARGETS -> {
                val container = registry.findScrollContainer("library.album.detail")
                    ?: registry.findScrollContainer("album.detail")
                container?.listState?.scrollToItem(0, 0)
                withFrameNanos { }
            }

            normalizedId in PLAYLIST_HERO_TOP_TARGETS -> {
                registry.findScrollContainer("library.playlist.detail")?.listState?.scrollToItem(0, 0)
                withFrameNanos { }
            }
        }
        return AutoScrollActionPrep.Proceed
    }

    private fun hasTrackLocatorParams(params: Map<String, String>): Boolean =
        listOf("songId", "trackId", "title", "index", "entryId").any { !params[it].isNullOrBlank() }

    private const val ALBUM_COLLAPSE_START_DP: Float = 240f
    private const val ALBUM_PIN_THRESHOLD_DP: Float = 285f
    private const val ALBUM_COLLAPSE_END_DP: Float = 315f
}
