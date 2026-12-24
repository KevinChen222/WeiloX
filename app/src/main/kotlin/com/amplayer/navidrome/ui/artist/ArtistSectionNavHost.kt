package com.amplayer.navidrome.ui.artist

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.IosParallaxSlideConfig
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController

internal const val ARTIST_ROOT_ROUTE: String = "artist:root"

@Stable
internal class ArtistSectionNavHolder {
    var isTransitioning: Boolean by mutableStateOf(false)
    var slideCoverProvider: (() -> Float)? by mutableStateOf(null)
    val readSlideCover: () -> Float = { slideCoverProvider?.invoke() ?: 0f }
    val readIsTransitioning: () -> Boolean = { isTransitioning }
}

@Composable
internal fun ArtistSectionAutomationAndBackGuard(
    activeSectionRouteKeyState: MutableState<String?>,
    handleSystemBack: Boolean,
    onRootBack: () -> Unit,
    onPopSection: () -> Unit,
) {
    val isSectionAllOpen = activeSectionRouteKeyState.value != null
    BackHandler(enabled = handleSystemBack && !isSectionAllOpen, onBack = onRootBack)
    if (isSectionAllOpen) {
        RegisterAutomationOverlay(
            overlayId = "library.artist.detail.section_all",
            occludedTargetPrefix = "library.artist.detail",
            onBack = onPopSection,
        )
    }
}

internal fun shouldEnableArtistSectionSystemBack(
    isSectionAllOpen: Boolean,
    isTopRoute: Boolean = true,
    showFullBiographyDialog: Boolean = false,
    isContextMenuVisible: Boolean = false,
    isAlbumZoomBlockingBack: Boolean = false,
    isPlayerExpanded: Boolean = false,
    isModalOpen: Boolean = false,
): Boolean = isSectionAllOpen &&
    isTopRoute &&
    !showFullBiographyDialog &&
    !isContextMenuVisible &&
    !isAlbumZoomBlockingBack &&
    !isPlayerExpanded &&
    !isModalOpen

@Composable
internal fun ArtistSectionNavStage(
    activeSectionRouteKeyState: MutableState<String?>,
    destinationRegistry: SnapshotStateMap<String, ArtistFullListDestination>,
    showFullBiographyDialog: Boolean,
    isOuterBackBlocked: () -> Boolean,
    sectionNavHolder: ArtistSectionNavHolder,
    bgCanvas: Color,
    resolvedPage: ArtistResolvedPageData,
    onPopSection: () -> Unit,
    rootContent: @Composable () -> Unit,
    sectionBodyContent: @Composable (ArtistFullListDestination, Boolean) -> Unit,
) {
    val activeSectionKey = activeSectionRouteKeyState.value
    val isSectionAllOpen = activeSectionKey != null
    val activeRoute = activeSectionKey ?: ARTIST_ROOT_ROUTE
    val contextMenuState = LocalAmContextMenuState.current
    val albumZoomController = LocalAlbumZoomController.current
    val allowSectionSystemBack = if (isSectionAllOpen) {
        shouldEnableArtistSectionSystemBack(
            isSectionAllOpen = true,
            isTopRoute = !isOuterBackBlocked(),
            showFullBiographyDialog = showFullBiographyDialog,
            isContextMenuVisible = contextMenuState?.isVisible == true,
            isAlbumZoomBlockingBack = albumZoomController?.isBlockingBackNavigation == true,
        )
    } else {
        false
    }
    val slideConfig = remember(sectionNavHolder, allowSectionSystemBack, onPopSection) {
        IosParallaxSlideConfig(
            retainKey = ARTIST_ROOT_ROUTE,
            retainState = ARTIST_ROOT_ROUTE,
            onTransitioningChanged = { transitioning -> sectionNavHolder.isTransitioning = transitioning },
            onSlideCoverProviderReady = { provider -> sectionNavHolder.slideCoverProvider = provider },
            enableInteractiveSlideBack = true,
            enablePredictiveBack = allowSectionSystemBack,
            onInteractiveSlideBackPop = onPopSection,
        )
    }
    IosParallaxNavHost(
        targetState = activeRoute,
        isRootSwitch = false,
        isForward = activeSectionKey != null,
        modifier = Modifier.fillMaxSize(),
        containerColor = bgCanvas,
        slideConfig = slideConfig,
    ) { route ->
        if (route == ARTIST_ROOT_ROUTE) {
            rootContent()
        } else {
            val destination = destinationRegistry[route] ?: parseArtistFullListDestination(route, resolvedPage)
            if (destination != null) {
                sectionBodyContent(destination, activeRoute == route)
            } else {
                LaunchedEffect(route) {
                    if (activeSectionRouteKeyState.value == route) onPopSection()
                }
            }
        }
    }
}

@Composable
internal fun ArtistSectionTopChromeHost(
    activeSectionRouteKeyState: MutableState<String?>,
    destinationRegistry: SnapshotStateMap<String, ArtistFullListDestination>,
    resolvedPage: ArtistResolvedPageData,
    isRankedTopSongs: Boolean,
    baseChromeState: ArtistTopChromeUiState,
    actions: ArtistTopChromeActions,
    modifier: Modifier = Modifier,
) {
    val activeSectionKey = activeSectionRouteKeyState.value
    val isSectionAllOpen = activeSectionKey != null
    val activeDestination = activeSectionKey?.let { key ->
        destinationRegistry[key] ?: parseArtistFullListDestination(key, resolvedPage)
    }
    val activeSectionAllTitle = activeDestination?.let { dest ->
        resolveArtistFullListTitle(dest, resolvedPage, isRankedTopSongs)
    }.orEmpty()
    ArtistSharedTopChrome(
        state = baseChromeState.copy(
            isSectionAllOpen = isSectionAllOpen,
            sectionAllTitle = activeSectionAllTitle,
        ),
        actions = actions,
        modifier = modifier,
    )
}
