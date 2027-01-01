package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.LocalAutomationOverlayRegistrar
import com.amplayer.navidrome.core.designsystem.automation.LocalAutomationScrollContainerRegistrar
import com.amplayer.navidrome.core.designsystem.automation.LocalAutomationTargetDecorator
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.PlayerSheetState
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomTarget
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.player.LocalNowPlayingUiController
import com.amplayer.navidrome.ui.player.rememberNowPlayingUiController
import com.amplayer.navidrome.ui.settings.LocalSettingsSheetController
import com.amplayer.navidrome.ui.settings.rememberSettingsSheetController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ui.feice.mochi.anim.mochiReduceMotion

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface UiAutomationRegistryEntryPoint {
    fun uiAutomationRegistry(): UiAutomationRegistry
}

@Composable
private fun rememberUiAutomationRegistry(): UiAutomationRegistry? {
    val context = LocalContext.current
    return remember(context) {
        val appContext = context.applicationContext ?: context
        try {
            EntryPointAccessors.fromApplication(
                appContext,
                UiAutomationRegistryEntryPoint::class.java,
            ).uiAutomationRegistry()
        } catch (_: IllegalStateException) {
            null
        }
    }
}

private data class AutomationRevisionSignal(
    val selectedTabName: String,
    val currentEntryId: Long,
    val modalOverlayName: String,
    val isPlayerExpanded: Boolean,
    val nowPlayingSubViewName: String,
    val showLyricsShare: Boolean,
    val settingsSubPageName: String,
    val serversSubPageKey: String,
    val openMenuAnchorId: String?,
    val isAlbumZoomBlockingBack: Boolean,
    val albumZoomTargetKey: String?,
)

@Composable
internal fun AppShellAutomationHost(
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    contextMenuState: AmContextMenuState,
    browseNavigator: BrowseNavigator,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    serverSessionViewModel: ServerSessionViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    isWideLayout: Boolean,
    isModalSettledProvider: () -> Boolean = { true },
    content: @Composable () -> Unit,
) {
    val registry = rememberUiAutomationRegistry()
    val settingsSheetController = rememberSettingsSheetController()
    val nowPlayingUiController = rememberNowPlayingUiController()
    val serversController = remember { ServersAutomationController() }

    val density = LocalDensity.current
    val view = LocalView.current
    val statusBarsInsets = WindowInsets.statusBars
    val imeInsets = WindowInsets.ime
    val bottomChromeClearance: Dp = LocalAmBottomChromePadding.current
    val mochiCardExpandRegistry = LocalMochiCardExpandRegistry.current
    val albumZoomController = LocalAlbumZoomController.current
    val effectiveReduceMotion = mochiReduceMotion()

    val currentDensity by rememberUpdatedState(density)
    val currentView by rememberUpdatedState(view)
    val currentStatusBars by rememberUpdatedState(statusBarsInsets)
    val currentIme by rememberUpdatedState(imeInsets)
    val currentBottomClearance by rememberUpdatedState(bottomChromeClearance)
    val currentModalSettledProvider by rememberUpdatedState(isModalSettledProvider)

    if (registry != null) {
        val bindings = remember(
            navState,
            playerSheetState,
            settingsSheetController,
            nowPlayingUiController,
            contextMenuState,
            serversController,
            browseNavigator,
            libraryBrowseViewModel,
            serverSessionViewModel,
            uiSettingsViewModel,
            downloadsViewModel,
            isWideLayout,
            mochiCardExpandRegistry,
            albumZoomController,
        ) {
            AppShellAutomationBindings(
                navState = navState,
                playerSheetState = playerSheetState,
                settingsSheetController = settingsSheetController,
                nowPlayingUiController = nowPlayingUiController,
                contextMenuState = contextMenuState,
                serversController = serversController,
                browseNavigator = browseNavigator,
                libraryBrowseViewModel = libraryBrowseViewModel,
                serverSessionViewModel = serverSessionViewModel,
                uiSettingsViewModel = uiSettingsViewModel,
                downloadsViewModel = downloadsViewModel,
                isWideLayout = isWideLayout,
                densityProvider = { currentDensity.density.coerceAtLeast(1f) },
                viewportHeightPxProvider = { currentView.height.toFloat().coerceAtLeast(0f) },
                topInsetPxProvider = { currentStatusBars.getTop(currentDensity).toFloat() },
                bottomInsetPxProvider = { with(currentDensity) { currentBottomClearance.toPx() } },
                imeInsetPxProvider = { currentIme.getBottom(currentDensity).toFloat() },
                isModalSettledProvider = { currentModalSettledProvider() },
                mochiCardExpandRegistry = mochiCardExpandRegistry,
                albumZoomController = albumZoomController,
            )
        }

        SideEffect {
            registry.effectiveReduceMotion = effectiveReduceMotion
        }

        DisposableEffect(registry, bindings) {
            registry.effectiveReduceMotion = effectiveReduceMotion
            registry.bindShell(bindings)
            onDispose { registry.unbindShell(bindings) }
        }

        LaunchedEffect(registry, serverSessionViewModel) {
            serverSessionViewModel.activeServerId.collect { registry.bumpRevision() }
        }

        LaunchedEffect(registry, uiSettingsViewModel) {
            uiSettingsViewModel.artistPageStyle.collect { registry.bumpRevision() }
        }

        LaunchedEffect(registry, libraryBrowseViewModel) {
            libraryBrowseViewModel.pluginLibraryState
                .map { state ->
                    Triple(
                        state.serverId?.value,
                        state.authRevision,
                        state.librarySections.map { it.id },
                    )
                }
                .distinctUntilChanged()
                .collect { registry.bumpRevision() }
        }

        LaunchedEffect(
            registry,
            navState,
            playerSheetState,
            nowPlayingUiController,
            settingsSheetController,
            serversController,
            contextMenuState,
            albumZoomController,
        ) {
            snapshotFlow {
                val activeMenuAnchor = contextMenuState.activeAnchorId
                    ?: settingsSheetController.settingsContextMenuState.activeAnchorId
                val zoomTargetKey = when (val target = albumZoomController?.activeTarget) {
                    is AlbumZoomTarget.AlbumTarget -> "album:${target.album.serverId.value}:${target.album.id}"
                    is AlbumZoomTarget.PodcastTarget -> "podcast:${target.podcast.serverId?.value.orEmpty()}:${target.podcast.id}"
                    null -> null
                }
                AutomationRevisionSignal(
                    selectedTabName = navState.selectedTab.name,
                    currentEntryId = navState.currentEntry.id,
                    modalOverlayName = navState.modalOverlay.name,
                    isPlayerExpanded = playerSheetState.isExpanded,
                    nowPlayingSubViewName = nowPlayingUiController.subView.name,
                    showLyricsShare = nowPlayingUiController.showLyricsShareSheet,
                    settingsSubPageName = settingsSheetController.activeSubPage.name,
                    serversSubPageKey = serversController.currentSubPageRouteKey,
                    openMenuAnchorId = activeMenuAnchor,
                    isAlbumZoomBlockingBack = albumZoomController?.isBlockingBackNavigation == true,
                    albumZoomTargetKey = zoomTargetKey,
                )
            }
                .distinctUntilChanged()
                .collect { registry.bumpRevision() }
        }
    }

    val targetHookDecorator: (AutomationTargetHookSpec) -> Modifier = remember {
        { spec ->
            Modifier.uiAutomationTarget(
                targetId = spec.id,
                role = spec.role,
                label = spec.label,
                dataId = spec.dataId,
                entryId = spec.entryId,
                occurrence = spec.occurrence,
                enabled = spec.enabled,
                checked = spec.checked,
                selected = spec.selected,
                value = spec.value,
                interactive = spec.interactive,
                onClick = spec.onClick,
                onLongClick = spec.onLongClick,
                onSetSlider = spec.onSetSlider,
                onInputText = spec.onInputText,
            )
        }
    }

    CompositionLocalProvider(
        LocalUiAutomationRegistry provides registry,
        LocalAutomationTargetDecorator provides targetHookDecorator,
        LocalAutomationOverlayRegistrar provides { overlayId, occludedPrefix, allowedPrefixes, onDismiss ->
            RegisterAutomationOverlay(
                overlayId = overlayId,
                occludedTargetPrefix = occludedPrefix,
                onBack = onDismiss,
                allowedTargetPrefixes = allowedPrefixes,
            )
        },
        LocalAutomationScrollContainerRegistrar provides { containerId, listState, scrollState ->
            RegisterAutomationScrollContainer(
                containerId = containerId,
                listState = listState,
                scrollState = scrollState,
            )
        },
        LocalSettingsSheetController provides settingsSheetController,
        LocalNowPlayingUiController provides nowPlayingUiController,
        LocalServersAutomationController provides serversController,
        content = content,
    )
}
