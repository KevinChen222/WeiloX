package com.amplayer.navidrome.automation.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.amplayer.navidrome.core.automation.navigation.UiCandidateItem
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.registry.NavigationStepHandler
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiStickyMetrics
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.AnimatedArtworkPreferencesRepository
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkWarmCache
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.server.LegacyMigrationUiBridge
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class AppUiAutomationHostBridge internal constructor(
    private val registry: UiAutomationRegistry,
    private val playbackController: PlaybackController,
    private val targetRegistry: TargetRegistry,
    stepHandlers: Set<NavigationStepHandler>,
    private val uiDispatcher: CoroutineContext,
    private val pluginManager: PluginManager? = null,
    private val sourceRegistry: SourceRegistry? = null,
    private val legacyMigrationBridge: LegacyMigrationUiBridge? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val animatedArtworkWarmCache: AnimatedArtworkWarmCache? = null,
    private val animatedArtworkPreferences: AnimatedArtworkPreferencesRepository? = null,
    private val touchInjector: AppAutomationTouchInjector? = null,
    private val systemDarkModeProvider: () -> Boolean = { false },
    private val edgeBackInjectorProvider: (() -> AppAutomationEdgeBackInjector?)? = null,
) : UiAutomationHostBridge {

    @Inject
    constructor(
        registry: UiAutomationRegistry,
        playbackController: PlaybackController,
        targetRegistry: TargetRegistry,
        stepHandlers: Set<@JvmSuppressWildcards NavigationStepHandler>,
        optionalPluginManager: Optional<PluginManager>,
        optionalSourceRegistry: Optional<SourceRegistry>,
        optionalLegacyMigrationBridge: Optional<LegacyMigrationUiBridge>,
        libraryRepository: LibraryRepository,
        animatedArtworkWarmCache: AnimatedArtworkWarmCache,
        animatedArtworkPreferences: AnimatedArtworkPreferencesRepository,
        touchInjector: AppAutomationTouchInjector,
        edgeBackInjector: dagger.Lazy<AppAutomationEdgeBackInjector>,
        @ApplicationContext appContext: Context,
    ) : this(
        registry, playbackController, targetRegistry, stepHandlers, AndroidUiDispatcher.Main,
        optionalPluginManager.orElse(null), optionalSourceRegistry.orElse(null),
        optionalLegacyMigrationBridge.orElse(null), libraryRepository,
        animatedArtworkWarmCache, animatedArtworkPreferences, touchInjector,
        systemDarkModeProvider = {
            (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        },
        edgeBackInjectorProvider = { edgeBackInjector.get() },
    )

    private val stepExecutor = AppUiAutomationStepExecutor(registry, playbackController, stepHandlers, uiDispatcher, sourceRegistry, libraryRepository)
    private val scrollExecutor = AppUiAutomationScrollExecutor(registry, playbackController)
    private val actionExecutor = AppUiAutomationActionExecutor(
        registry, targetRegistry, playbackController, stepExecutor, scrollExecutor, uiDispatcher,
        touchInjector = touchInjector, edgeBackInjectorProvider = edgeBackInjectorProvider,
    )
    private val childrenProvider = AppUiAutomationChildrenProvider(
        playbackController, registry, libraryRepository, sourceRegistry,
        animatedArtworkWarmCache?.let { cache ->
            { album -> cache.peekHasCachedReadOnly(album, animatedArtworkPreferences?.latestSnapshot ?: AnimatedArtworkPrefsSnapshot()) }
        },
    )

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
            activeServerId.isSubsonicServerId -> UiSourceKind.SUBSONIC
            else -> UiSourceKind.NONE
        }
        val pluginState = bindings.libraryBrowseViewModel.pluginLibraryState.value
            .takeIf { it.serverId == activeServerId }
        val activeCaps = activeServerId?.let { sourceRegistry?.capabilitiesFor(it) } ?: pluginState?.capabilities
        val supportsFullCatalogSync = activeCaps?.supportsFullCatalogSync
            ?: (sourceKind == UiSourceKind.LOCAL)
        val supportsMusicFolders = activeCaps?.supportsMusicFolders ?: (sourceKind == UiSourceKind.SUBSONIC)
        val supportsPodcasts = activeCaps?.supportsPodcasts ?: (sourceKind == UiSourceKind.SUBSONIC)
        val supportsShareManagement = activeCaps?.supportsShareManagement ?: (sourceKind == UiSourceKind.SUBSONIC)
        val isLoggedIn = when (sourceKind) {
            UiSourceKind.PLUGIN -> pluginState?.supportsUserAuth != true || pluginState.isLoggedIn
            UiSourceKind.NONE -> false
            else -> true
        }
        val servers = bindings.serverSessionViewModel.servers.value
        val hasLocalSource = servers.any { it.isLocalFolder }
        val hasPendingLegacyMigration = (legacyMigrationBridge?.pendingLegacyCount?.value ?: 0) > 0 ||
            servers.any { it.id.isSubsonicServerId }
        val installedPluginCount = pluginManager?.installedPlugins?.value?.size ?: 0
        val playback = playbackController.playbackState.value
        val hasPlaybackQueue = playback.currentSong != null || playback.queueSnapshot.items.isNotEmpty()
        val unavailableTargets = LinkedHashSet<String>()
        val unavailableTargetReasons = LinkedHashMap<String, String>()
        if (!hasPlaybackQueue) {
            for (id in PLAYER_TARGET_IDS) {
                unavailableTargets += id
                unavailableTargetReasons[id] = "no_active_playback_queue"
            }
        }
        val offlineMode = bindings.uiSettingsViewModel.offlineMode.value
        val pluginSupportsDownload = activeCaps?.supportsDownload == true
        if (offlineMode || sourceKind == UiSourceKind.LOCAL || (sourceKind == UiSourceKind.PLUGIN && !pluginSupportsDownload)) {
            unavailableTargets += "library.playlist.track.more.cache"
            unavailableTargetReasons["library.playlist.track.more.cache"] = when {
                offlineMode -> "offline_mode_enabled"
                sourceKind == UiSourceKind.LOCAL -> "local_source_already_offline"
                else -> "source_lacks_download_support"
            }
        }
        for (id in resolveUnavailableArtistStyleTargets(bindings.uiSettingsViewModel.artistPageStyle.value)) {
            unavailableTargets += id
            unavailableTargetReasons[id] = "requires_ios27_artist_page_style"
        }
        val activeMenu = resolveActiveContextMenu(bindings)
        val openMenuOwner = activeMenu?.takeIf { it.isVisible || it.isSettledOpen }?.activeAnchorId
        val pluginSearch = bindings.libraryBrowseViewModel.pluginSearchState.value
        val activeSearchTab = if (sourceKind == UiSourceKind.PLUGIN) {
            pluginSearch.activeCustomTabId ?: pluginSearch.activeType.name.lowercase(Locale.ROOT)
        } else {
            null
        }
        val (settledNow, settleReasonNow) = resolveSettleState(bindings)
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
            isLicensesOpen = pageInfo.isLicensesOpen,
            isDownloadsOpen = pageInfo.isDownloadsOpen,
            activeOverlay = resolveActiveOverlayId(bindings, registry),
            openMenuOwner = openMenuOwner,
            blockingDialogTag = resolveShellBlockingDialogTag(bindings),
            searchQuery = bindings.libraryBrowseViewModel.searchQuery.value.takeIf { it.isNotEmpty() },
            activeSearchTab = activeSearchTab,
            activeSourceId = activeServerId?.value,
            activeSourceKind = sourceKind,
            isLoggedIn = isLoggedIn,
            hasLocalSource = hasLocalSource,
            unavailableTargets = unavailableTargets,
            unavailableTargetReasons = unavailableTargetReasons,
            density = bindings.densityProvider(),
            viewportHeightPx = bindings.viewportHeightPxProvider(),
            topInsetPx = bindings.topInsetPxProvider(),
            bottomInsetPx = bindings.bottomInsetPxProvider(),
            imeInsetPx = bindings.imeInsetPxProvider(),
            settled = settledNow,
            settleReason = settleReasonNow,
            pluginPackageId = activeServerId?.pluginPackageIdOrNull,
            pluginInstanceId = activeServerId?.pluginInstanceIdOrNull,
            installedPluginCount = installedPluginCount,
            hasPendingLegacyMigration = hasPendingLegacyMigration,
            supportsFullCatalogSync = supportsFullCatalogSync,
            supportsMusicFolders = supportsMusicFolders,
            supportsPodcasts = supportsPodcasts,
            supportsShareManagement = supportsShareManagement,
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
            val occluded = isTargetOccludedByOverlay(target.targetId, bindings, registry)
            results += UiVisibleElement(
                targetId = target.targetId,
                role = target.role,
                label = target.label,
                dataId = target.dataId,
                entryId = target.entryId,
                occurrence = target.occurrence,
                boundsDp = rect.toUiRectDp(density),
                occluded = occluded,
                enabled = target.enabled,
                checked = target.checked,
                selected = target.selected,
                interactive = target.interactive && !occluded,
            )
        }

        val activeMenu = resolveActiveContextMenu(bindings)
        if (activeMenu != null && activeMenu.isSettledOpen) {
            val owner = activeMenu.activeAnchorId
            for (item in activeMenu.visibleMenuItems) {
                val targetId = mapContextMenuItemToTargetId(item.id, owner)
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

    override suspend fun waitForSettled(timeoutMs: Long): Boolean =
        waitForSettledWithReason(timeoutMs).first

    override suspend fun waitForSettledWithReason(timeoutMs: Long): Pair<Boolean, String> {
        val bindings = registry.bindings ?: return false to "bridge_unavailable"
        return withContext(uiDispatcher) {
            withFrameNanos { }
            withFrameNanos { }
            val uiSettled = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                snapshotFlow { isUiTransitionSettled(bindings) }.first { it }
                true
            } ?: false
            if (!uiSettled) return@withContext false to "transition_timeout"
            withFrameNanos { }
            withFrameNanos { }
            if (isActiveRouteLoading(bindings)) {
                val metadataBudgetMs = minOf(METADATA_SETTLE_GRACE_MS, (timeoutMs / 4L).coerceAtLeast(50L))
                val metadataReady = withTimeoutOrNull(metadataBudgetMs) {
                    snapshotFlow { !isActiveRouteLoading(bindings) }.first { it }
                    true
                } ?: false
                if (!metadataReady) return@withContext true to "ui_settled_metadata_loading"
            }
            true to "settled"
        }
    }

    override suspend fun inspectTarget(targetId: String, params: Map<String, String>): UiTargetInspection {
        val bindings = registry.bindings ?: return UiTargetInspection(found = false)
        val density = bindings.densityProvider()
        val viewportHeight = bindings.viewportHeightPxProvider()
        val normalizedId = targetId.trim()
        if (normalizedId == "library.header.title") return inspectLibraryStickyHeader(bindings, density)
        val activeOverlay = resolveActiveOverlayId(bindings, registry)
        val (settledNow, settleReasonNow) = resolveSettleState(bindings)
        val themeProps = AppAutomationTouchInjector.buildThemeInspectionProperties(
            bindings.uiSettingsViewModel.themeMode.value, systemDarkModeProvider(),
        )
        if (normalizedId == SettingsAutomationContributor.TARGET_THEME_MODE) {
            return AppAutomationTouchInjector.inspectThemeModeTarget(
                registry, bindings, density, viewportHeight, settledNow, settleReasonNow, activeOverlay, systemDarkModeProvider(),
            )
        }
        if (normalizedId == AppAutomationTouchInjector.TARGET_UI_VIEWPORT) {
            return UiTargetInspection(
                found = true, visible = true, enabled = true, settled = settledNow,
                settleReason = settleReasonNow, activeOverlay = activeOverlay,
                properties = themeProps + ("page" to resolveHostPage(bindings).currentPage),
            )
        }
        if (normalizedId == "library.album.detail" || normalizedId == "album.detail") {
            val pageInfo = resolveHostPage(bindings)
            val entityId = pageInfo.currentEntityId.takeIf { pageInfo.currentPage == "library.album.detail" }
            val base = AppUiAutomationDetailAndServerSupport.buildAlbumDetailInspection(
                container = registry.findScrollContainer("library.album.detail") ?: registry.findScrollContainer("album.detail"),
                density = density, settled = settledNow, settleReason = settleReasonNow,
                activeOverlay = activeOverlay, entityId = entityId, bindings = bindings, registry = registry,
            )
            val zoomProp = AppUiAutomationAlbumZoomOpener.resolveAlbumZoomUsed(bindings, entityId)
                ?.let { mapOf("albumZoomUsed" to it.toString()) }.orEmpty()
            return base.copy(properties = base.properties + themeProps + zoomProp)
        }
        resolveHostMenuActionIdForTarget(normalizedId)?.let { return inspectMenuActionTarget(bindings, it, density) }
        val resolvedId = AppUiAutomationTargetPrepSupport.resolveAliasTargetId(registry, bindings, normalizedId)
        val matchingRegistered = filterRegisteredTargets(registry.findTargetsById(resolvedId), params)
        if (matchingRegistered.size > 1) {
            val candidates = matchingRegistered.mapIndexed { idx, t ->
                UiCandidateItem(t.entryId, t.occurrence ?: (idx + 1), t.label ?: t.dataId ?: t.targetId, index = idx)
            }
            return UiTargetInspection(true, true, candidates = candidates, settled = settledNow, settleReason = settleReasonNow, activeOverlay = activeOverlay)
        }
        val target = matchingRegistered.firstOrNull()
        if (target != null) {
            val rect = target.boundsPx
            val visible = rect != null && !rect.isEmpty && (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
            val occluded = isTargetOccludedByOverlay(target.targetId, bindings, registry)
            return UiTargetInspection(
                found = true, visible = visible, enabled = target.enabled, checked = target.checked,
                selected = target.selected, occluded = occluded, settled = settledNow,
                settleReason = settleReasonNow, activeOverlay = activeOverlay, label = target.label,
                entryId = target.entryId, boundsDp = rect?.toUiRectDp(density),
                properties = target.value?.let { mapOf("value" to it) }.orEmpty(),
            )
        }
        if (activeOverlay == normalizedId) {
            val sheetRect = registry.findTargetsById("$normalizedId.sheet").firstOrNull()?.boundsPx
            return UiTargetInspection(true, true, true, settled = settledNow, settleReason = settleReasonNow, activeOverlay = activeOverlay, boundsDp = sheetRect?.toUiRectDp(density))
        }
        val pageInfo = resolveHostPage(bindings)
        if (pageInfo.currentPage == normalizedId || (normalizedId == "player" && pageInfo.isPlayerExpanded)) {
            val pageProps = if (normalizedId == "library.artist.detail") {
                themeProps + ("artistPageStyle" to bindings.uiSettingsViewModel.artistPageStyle.value.wireKey)
            } else themeProps
            return UiTargetInspection(
                found = true, visible = true, enabled = true, settled = settledNow, settleReason = settleReasonNow,
                activeOverlay = activeOverlay, entryId = pageInfo.currentEntityId ?: pageInfo.currentSectionId, properties = pageProps,
            )
        }
        return UiTargetInspection(false, false, settled = settledNow, settleReason = settleReasonNow, activeOverlay = activeOverlay)
    }

    override suspend fun executeAction(
        targetId: String,
        action: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome = if (PlayerAutomationCollapseHandler.shouldHandle(targetId, action)) {
        PlayerAutomationCollapseHandler.handleDismiss(registry, targetId, params, uiDispatcher)
    } else {
        actionExecutor.executeAction(targetId, action, params)
    }

    private fun inspectLibraryStickyHeader(bindings: AppShellAutomationBindings, density: Float): UiTargetInspection {
        val (settledNow, settleReasonNow) = resolveSettleState(bindings)
        return buildLibraryStickyHeaderInspection(
            container = registry.findScrollContainer("library"),
            registered = registry.findTargetsById("library.header.title").firstOrNull(),
            density = density, settled = settledNow, settleReason = settleReasonNow,
            activeOverlay = resolveActiveOverlayId(bindings, registry),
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
            found = true, visible = menu.isSettledOpen, enabled = item.enabled, settled = menu.isSettledOpen,
            label = item.label, menuOwner = menu.activeAnchorId, boundsDp = item.boundsPx?.toUiRectDp(density),
        )
    }

    private fun filterRegisteredTargets(all: List<RegisteredUiTarget>, params: Map<String, String>): List<RegisteredUiTarget> =
        AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(all, params)

    private fun isUiTransitionSettled(bindings: AppShellAutomationBindings): Boolean {
        val player = bindings.playerSheetState
        val playerSettled = !player.isDragging && (!player.isVisible || player.isSettledExpanded)
        val subViewSettled = !bindings.nowPlayingUiController.isSubViewTransitioning
        val modalSettled = bindings.navState.modalOverlay == bindings.navState.renderedModalOverlay &&
            bindings.isModalSettledProvider()
        val menu = resolveActiveContextMenu(bindings)
        val menuSettled = menu == null || !menu.isVisible || menu.isSettledOpen
        val zoomSettled = bindings.albumZoomController?.isTransitioning != true
        return playerSettled && subViewSettled && modalSettled && menuSettled && zoomSettled
    }

    private fun resolveSettleState(bindings: AppShellAutomationBindings): Pair<Boolean, String> = when {
        !isUiTransitionSettled(bindings) -> false to "transition_in_progress"
        isActiveRouteLoading(bindings) -> true to "ui_settled_metadata_loading"
        else -> true to "settled"
    }

    private fun isHostSettled(bindings: AppShellAutomationBindings): Boolean = isUiTransitionSettled(bindings)

    private fun isActiveRouteLoading(bindings: AppShellAutomationBindings): Boolean {
        if (AppUiAutomationDetailAndServerSupport.isZoomedDetailLoading(bindings)) return true
        val vm = bindings.libraryBrowseViewModel
        return when (val route = bindings.navState.currentRoute) {
            is BrowseRoute.PlaylistDetail -> vm.observePlaylistRouteState(route.serverId, route.playlistId).value.isLoading
            is BrowseRoute.AlbumDetail -> vm.observeAlbumRouteState(route.serverId, route.albumId).value.isLoading
            is BrowseRoute.ArtistDetail -> vm.observeArtistRouteState(route.serverId, route.artistId).value.isLoading ||
                (route.serverId.isPluginId && vm.observePluginArtistSections(route.serverId, route.artistId).value is com.amplayer.navidrome.ui.browse.PluginArtistSectionsLoadState.Loading)
            is BrowseRoute.PodcastDetail -> vm.observePodcastRouteState(route.serverId, route.podcastId).value.isLoading
            is BrowseRoute.LibrarySub -> when (val sub = route.page) {
                is LibrarySubPage.CUSTOM_SECTION -> vm.pluginLibraryState.value.customSections[sub.sectionId]?.isLoading == true
                else -> false
            }
            else -> false
        }
    }

    internal companion object {
        private const val METADATA_SETTLE_GRACE_MS: Long = 300L

        val IOS27_ONLY_ARTIST_TARGET_IDS: Set<String> = setOf(
            "library.artist.detail.share", "library.artist.detail.info", "library.artist.detail.latest_release",
        )

        fun resolveUnavailableArtistStyleTargets(artistPageStyle: ArtistPageStyle): Set<String> =
            if (artistPageStyle == ArtistPageStyle.IOS_27) emptySet() else IOS27_ONLY_ARTIST_TARGET_IDS

        internal fun buildLibraryStickyHeaderInspection(
            container: RegisteredScrollContainer?,
            registered: RegisteredUiTarget?,
            density: Float,
            settled: Boolean,
            settleReason: String? = null,
            activeOverlay: String? = null,
        ): UiTargetInspection {
            val listState = container?.listState
            val scrollPx = when {
                listState == null -> 0f
                listState.firstVisibleItemIndex == 0 -> listState.firstVisibleItemScrollOffset.toFloat()
                else -> (container.collapseEndDp + container.pinThresholdDp) * density + 1f
            }
            val startPx = (container?.collapseStartDp ?: RegisteredScrollContainer.DEFAULT_COLLAPSE_START_DP) * density
            val pinPx = (container?.pinThresholdDp ?: RegisteredScrollContainer.DEFAULT_PIN_THRESHOLD_DP) * density
            val endPx = (container?.collapseEndDp ?: RegisteredScrollContainer.DEFAULT_COLLAPSE_END_DP) * density
            val isPinned = container?.collapseState?.isPinned ?: (scrollPx > pinPx)
            return UiTargetInspection(
                found = container != null || registered != null,
                visible = container != null || registered != null,
                enabled = true, settled = settled, settleReason = settleReason, activeOverlay = activeOverlay,
                label = registered?.label, boundsDp = registered?.boundsPx?.toUiRectDp(density),
                stickyMetrics = UiStickyMetrics(scrollPx, startPx, pinPx, endPx, isPinned),
            )
        }

        val PLAYER_TARGET_IDS: Set<String> = setOf(
            "player", "player.collapse", "player.controls", "player.play_pause", "player.previous", "player.next",
            "player.seek_bar", "player.favorite", "player.more", "player.signal_path", "player.toolbox",
            "player.lyrics_button", "player.queue_button", "player.queue", "player.queue.current",
            "player.subview.header.current", "player.subview.header.more",
            "player.queue.item", "player.queue.shuffle", "player.queue.repeat", "player.queue.autoplay",
            "player.queue.history", "player.lyrics", "player.lyrics.canvas", "player.lyrics.more",
            "player.lyrics.toggle_translation", "player.lyrics.toggle_romanization", "player.lyrics.controls_sheet",
            "player.lyrics.share", "player.lyrics.share.sheet", "player.lyrics.share.close",
            "player.lyrics.share.selector", "player.lyrics.share.line", "player.lyrics.share.theme",
            "player.lyrics.share.toggle_translation", "player.lyrics.share.save_gallery",
            "player.lyrics.share.system_send", "player.lyrics.share.status",
        )
    }
}
