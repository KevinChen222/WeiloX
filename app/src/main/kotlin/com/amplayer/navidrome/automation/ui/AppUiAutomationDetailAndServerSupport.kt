package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.core.automation.navigation.UiCandidateItem
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiStickyMetrics
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.album.AlbumDetailMetadataHelper
import com.amplayer.navidrome.ui.navigation.AlbumZoomTarget
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import java.util.Locale

internal data class AlbumZoomPageInfo(
    val page: String,
    val entityId: String,
)

internal data class ServerSwitchBackingState(
    val servers: List<ServerConfig>,
    val activeServer: ServerConfig?,
)

internal sealed interface AutoScrollActionPrep {
    data class Proceed(val resolvedParams: Map<String, String>? = null) : AutoScrollActionPrep
    data class ShortCircuit(val outcome: UiActionExecutionOutcome) : AutoScrollActionPrep
}

internal object AppUiAutomationDetailAndServerSupport {

    private val CLICK_FAMILY_ACTIONS = setOf(
        UiNavActions.CLICK, UiNavActions.LONG_CLICK, "open", "confirm", "cancel",
    )

    private val AUTO_SCROLL_ELIGIBLE_ACTIONS = CLICK_FAMILY_ACTIONS + setOf(
        "read", "enable", "disable", "toggle", "set", UiNavActions.SET_SLIDER, UiNavActions.SET_OPTION, "locate",
    )

    private val ALBUM_HERO_TOP_TARGETS = setOf(
        "library.album.detail.play", "library.album.detail.shuffle", "library.album.detail.artist",
        "library.album.detail.metadata", "library.album.detail.description", "library.album.detail.description.toggle",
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
        album: Album? = null,
        songs: List<Song> = emptyList(),
        hasMoreSongs: Boolean? = null,
        isLoadingMoreSongs: Boolean? = null,
        bindings: AppShellAutomationBindings? = null,
        registry: UiAutomationRegistry? = null,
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
        val (resolvedAlbum, resolvedSongs) = if (album != null || songs.isNotEmpty() || bindings == null) {
            album to songs
        } else {
            resolveCurrentAlbumSongs(bindings, entityId)
        }
        val pagination = if (resolvedAlbum != null && resolvedAlbum.serverId.isPluginId && bindings != null) {
            bindings.libraryBrowseViewModel.observePluginAlbumPaginationState(resolvedAlbum.serverId, resolvedAlbum.id).value
        } else null
        val metaProps = AlbumDetailMetadataHelper.buildAlbumDetailInspectionMetadataProperties(
            album = resolvedAlbum, songs = resolvedSongs,
            hasMoreSongs = hasMoreSongs ?: (pagination?.hasMoreSongs == true),
            isLoadingMoreSongs = isLoadingMoreSongs ?: (pagination?.isLoadingMoreSongs == true),
            registry = registry,
        )
        return UiTargetInspection(
            found = found, visible = found, enabled = true, settled = settled,
            settleReason = settleReason, activeOverlay = activeOverlay, entryId = entityId,
            stickyMetrics = UiStickyMetrics(scrollPx, startPx, pinPx, endPx, isPinned),
            properties = mapOf(
                "albumDetailFirstVisibleIndex" to firstVisibleIndex.toString(),
                "albumDetailTopBarPinned" to isPinned.toString(),
                "stickyPinned" to isPinned.toString(),
            ) + metaProps,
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
            val state = vm.observeAlbumRouteState(route.serverId, route.albumId).value
            return (state.detail?.album ?: state.summary) to state.detail?.songs.orEmpty()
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
        serverSwitchBacking: ServerSwitchBackingState? = null,
        serverSwitchScrollToItem: (suspend (LazyListState, Int) -> Unit)? = null,
    ): AutoScrollActionPrep {
        if (normalizedAction !in AUTO_SCROLL_ELIGIBLE_ACTIONS) return AutoScrollActionPrep.Proceed()
        if (normalizedId == "servers.manage.switch_source" && normalizedAction in CLICK_FAMILY_ACTIONS) {
            val backing = serverSwitchBacking ?: bindings?.serverSessionViewModel?.let {
                ServerSwitchBackingState(it.servers.value, it.activeServer.value)
            }
            if (backing != null || bindings != null) {
                return prepareServerSwitchTarget(
                    registry, scrollExecutor, bindings, backing, params, viewportHeight, serverSwitchScrollToItem,
                )
            }
            return AutoScrollActionPrep.Proceed()
        }
        if (bindings == null) return AutoScrollActionPrep.Proceed()
        if (AppUiAutomationTargetPrepSupport.wakeAutoHidingPlayerControlsIfNeeded(
                registry, bindings, normalizedId, params, currentMatches,
            )
        ) {
            return AutoScrollActionPrep.Proceed()
        }
        val visibleMatch = currentMatches.firstOrNull { isTargetVisible(it, viewportHeight) }
        if (currentMatches.isNotEmpty() && visibleMatch != null) return AutoScrollActionPrep.Proceed()

        when {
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
            else -> AppUiAutomationTargetPrepSupport.tryGenericAutoScrollForTarget(
                registry, scrollExecutor, bindings, normalizedId, params,
            )
        }
        return AutoScrollActionPrep.Proceed()
    }

    private suspend fun prepareServerSwitchTarget(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings?,
        backing: ServerSwitchBackingState?,
        params: Map<String, String>,
        viewportHeight: Float,
        scrollToItemOverride: (suspend (LazyListState, Int) -> Unit)? = null,
    ): AutoScrollActionPrep {
        val activeServer = backing?.activeServer
        val otherServers = backing?.servers?.filterNot { it.id == activeServer?.id }.orEmpty()
        val reqServerId = (params["entryId"] ?: params["serverId"])?.trim()?.takeIf { it.isNotEmpty() }
        val reqTitle = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
        val reqIndex = params["index"]?.trim()?.toIntOrNull()
        val reqOcc = params["occurrence"]?.trim()?.toIntOrNull()

        var resolvedIndex = -1
        var resolvedServer: ServerConfig? = null
        if (backing != null) {
            when {
                reqServerId != null -> {
                    if (activeServer?.id?.value == reqServerId) {
                        return alreadyActiveOutcome(reqServerId)
                    }
                    resolvedIndex = otherServers.indexOfFirst { it.id.value == reqServerId }
                    resolvedServer = otherServers.getOrNull(resolvedIndex)
                }
                reqTitle != null -> {
                    val exact = otherServers.withIndex().filter { (_, s) -> s.name.equals(reqTitle, ignoreCase = true) }
                    val hits = exact.ifEmpty {
                        otherServers.withIndex().filter { (_, s) -> s.name.contains(reqTitle, ignoreCase = true) }
                    }
                    when {
                        hits.size == 1 -> {
                            resolvedIndex = hits.single().index
                            resolvedServer = hits.single().value
                        }
                        hits.size > 1 -> {
                            val picked = reqOcc?.takeIf { it >= 1 }?.let { hits.getOrNull(it - 1) }
                                ?: reqIndex?.let { hits.getOrNull(it) }
                            if (picked != null) {
                                resolvedIndex = picked.index
                                resolvedServer = picked.value
                            } else {
                                val candidates = hits.mapIndexed { i, it ->
                                    UiCandidateItem(it.value.id.value, i + 1, it.value.name, index = it.index)
                                }
                                return AutoScrollActionPrep.ShortCircuit(
                                    UiActionExecutionOutcome(
                                        ok = false, candidates = candidates,
                                        errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET,
                                        message = "Multiple sources match title '$reqTitle'",
                                    ),
                                )
                            }
                        }
                        activeServer != null &&
                            (activeServer.name.equals(reqTitle, ignoreCase = true) || activeServer.name.contains(reqTitle, ignoreCase = true)) ->
                            return alreadyActiveOutcome(activeServer.id.value)
                    }
                }
                reqIndex != null -> {
                    if (reqIndex in otherServers.indices) {
                        resolvedIndex = reqIndex
                        resolvedServer = otherServers[reqIndex]
                    } else {
                        return AutoScrollActionPrep.ShortCircuit(
                            UiActionExecutionOutcome(
                                ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                                message = "Source index $reqIndex is out of range (0..${otherServers.lastIndex})",
                            ),
                        )
                    }
                }
                otherServers.size == 1 -> {
                    resolvedIndex = 0
                    resolvedServer = otherServers.single()
                }
                otherServers.size > 1 -> {
                    val candidates = otherServers.mapIndexed { idx, s ->
                        UiCandidateItem(s.id.value, idx + 1, s.name, index = idx)
                    }
                    return AutoScrollActionPrep.ShortCircuit(
                        UiActionExecutionOutcome(
                            ok = false, candidates = candidates,
                            errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET,
                            message = "Multiple targets match 'servers.manage.switch_source'",
                        ),
                    )
                }
            }
        }

        val resolvedParams = when {
            resolvedServer != null -> mapOf("entryId" to resolvedServer.id.value, "serverId" to resolvedServer.id.value)
            reqServerId != null -> params + ("entryId" to reqServerId)
            else -> params
        }
        fun findVisibleMatch(): RegisteredUiTarget? = filterTargetsWithParams(
            registry.findTargetsById("servers.manage.switch_source"), resolvedParams,
        ).firstOrNull { isTargetVisible(it, viewportHeight) }
        if (findVisibleMatch() != null) return AutoScrollActionPrep.Proceed(resolvedParams)

        if (resolvedServer != null && resolvedIndex >= 0) {
            val container = registry.findScrollContainer("servers.manage.list")
                ?: registry.findScrollContainer("servers.manage")
                ?: registry.findScrollContainer("servers")
            val listState = container?.listState
            if (listState != null) {
                val estimatedItemIndex = (if (activeServer != null) 1 else 0) + resolvedIndex
                when {
                    scrollToItemOverride != null -> { scrollToItemOverride(listState, estimatedItemIndex); withFrameNanos { } }
                    bindings != null -> scrollLazyListWithAlignment(listState, container.scrollAnchor, estimatedItemIndex, bindings, params)
                    else -> { listState.scrollToItem(estimatedItemIndex, 0); withFrameNanos { } }
                }
                if (findVisibleMatch() == null) withFrameNanos { }
            }
        }

        if (findVisibleMatch() == null && bindings != null) {
            scrollExecutor.executeScrollToTarget(
                bindings = bindings,
                step = UiNavStepSpec(
                    1, UiNavigationPlanner.STEP_SCROLL_TO_TARGET, "",
                    "servers.manage.switch_source", "servers.manage.switch_source", resolvedParams,
                ),
            )
            withFrameNanos { }
        }
        return AutoScrollActionPrep.Proceed(resolvedParams)
    }

    private fun alreadyActiveOutcome(serverId: String): AutoScrollActionPrep.ShortCircuit =
        AutoScrollActionPrep.ShortCircuit(
            UiActionExecutionOutcome(
                ok = true, actionExecuted = false, visible = true, enabled = true,
                selected = true, entryId = serverId, mutationCommitted = false,
            ),
        )

    private fun isTargetVisible(target: RegisteredUiTarget, viewportHeight: Float): Boolean {
        val r = target.boundsPx
        return r != null && !r.isEmpty && (viewportHeight <= 0f || (r.bottom > 0f && r.top < viewportHeight))
    }

    private fun hasTrackLocatorParams(params: Map<String, String>): Boolean =
        listOf("songId", "trackId", "title", "index", "entryId").any { !params[it].isNullOrBlank() }

    private const val ALBUM_COLLAPSE_START_DP: Float = 240f
    private const val ALBUM_PIN_THRESHOLD_DP: Float = 285f
    private const val ALBUM_COLLAPSE_END_DP: Float = 315f
}
