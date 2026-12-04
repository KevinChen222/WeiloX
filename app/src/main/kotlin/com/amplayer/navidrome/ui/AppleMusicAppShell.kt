package com.amplayer.navidrome.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.amBottomChromeHeight
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.rememberCustomFontFamily
import com.amplayer.navidrome.debug.DebugPerfHudOverlay
import com.amplayer.navidrome.ui.common.CustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalWritablePlaylistIdsObserver
import com.amplayer.navidrome.ui.common.toStringRes
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.rememberAlbumZoomController
import com.amplayer.navidrome.ui.navigation.rememberAppShellNavigationState
import com.amplayer.navidrome.ui.navigation.rememberPlayerMorphAnchorState
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.PlaylistEditorHost
import com.amplayer.navidrome.ui.playlists.PlaylistEditorViewModel

/**
 * Thin top-level WeiloX application shell.
 *
 * Subscribes only to ultra-low-frequency root theme/session/chrome-presence signals while pushing
 * all Tab, Route Detail, Bottom Dock, Modal, Player, and Dialog subscriptions down into dedicated
 * child container hosts ([AppShellBrowseHost], [AppShellBottomDockHost],
 * [AppShellModalOverlayHost], [AppShellPlayerOverlayHost], [AppShellGlobalDialogsHost]).
 */
@Composable
fun AppleMusicAppShell(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    playlistEditorViewModel: PlaylistEditorViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    onDarkModeResolved: (Boolean) -> Unit,
    initialShortcutAction: String? = null,
    isWideLayout: Boolean = false,
) {
    val themeMode by uiSettingsViewModel.themeMode.collectAsStateWithLifecycle()
    val glassTier by uiSettingsViewModel.glassTier.collectAsStateWithLifecycle()
    val customFontPath by uiSettingsViewModel.customFontPath.collectAsStateWithLifecycle()
    val activeServerId by serverSessionViewModel.activeServerId.collectAsStateWithLifecycle()
    val hasCurrentSong by libraryBrowseViewModel.hasCurrentSong.collectAsStateWithLifecycle()

    val navState = rememberAppShellNavigationState()
    val playerSheetState = rememberPlayerSheetState()
    val albumZoomController = rememberAlbumZoomController()
    val morphAnchors = rememberPlayerMorphAnchorState()
    val dockBackdropScrollSignal = remember { AmDockBackdropScrollSignal() }
    val dockBackdropDarkness = remember { mutableStateOf<(() -> Float)?>(null) }
    val onDockBackdropProviderChanged: (() -> Float) -> Unit = remember {
        { dockBackdropDarkness.value = it }
    }
    val dockBackdropDarknessProvider: () -> Float? = remember {
        { dockBackdropDarkness.value?.invoke() }
    }
    val isBrowseBackdropAllowed: () -> Boolean = remember(playerSheetState, navState) {
        { !playerSheetState.isSettledExpanded && !navState.isModalOpen }
    }
    val albumBackdropPolarityRegistry = remember { AlbumBackdropPolarityRegistry() }

    val isSignedIn = activeServerId != null
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        AmThemeMode.SYSTEM -> systemDark
        AmThemeMode.LIGHT -> false
        AmThemeMode.DARK, AmThemeMode.OLED_BLACK -> true
    }

    AppShellLifecycleAndEffectsHost(
        activeServerId = activeServerId,
        initialShortcutAction = initialShortcutAction,
        serverSessionViewModel = serverSessionViewModel,
        libraryBrowseViewModel = libraryBrowseViewModel,
        navState = navState,
        playerSheetState = playerSheetState,
        albumZoomController = albumZoomController,
    )

    AdaptiveAppShellSystemBarEffect(
        isDark = isDark,
        isSignedIn = isSignedIn,
        navState = navState,
        playerSheetState = playerSheetState,
        albumZoomController = albumZoomController,
        albumBackdropPolarityRegistry = albumBackdropPolarityRegistry,
        onDarkModeResolved = onDarkModeResolved,
    )

    AppShellDockBackdropSignalEffect(
        navState = navState,
        albumZoomController = albumZoomController,
        signal = dockBackdropScrollSignal,
    )

    val customFontFamily = rememberCustomFontFamily(filePath = customFontPath)

    AppleMusicTheme(
        themeMode = themeMode,
        customFontFamily = customFontFamily,
    ) {
        val amColors = AmTheme.colors
        val bridgedM0Colors = remember(amColors) {
            AmM0Colors(
                isDark = amColors.isDark,
                brandPrimary = amColors.brandPrimary,
                brandContainer = amColors.brandContainer,
                bgCanvas = amColors.bgCanvas,
                bgGrouped = amColors.bgGroupedPrimary,
                surfaceCard = amColors.surfaceCard,
                surfaceElevated = amColors.surfaceElevated,
                labelPrimary = amColors.labelPrimary,
                labelSecondary = amColors.labelSecondary,
                labelTertiary = amColors.labelTertiary,
                separatorHairline = amColors.separatorHairline,
                cardBorder = amColors.artworkBorder,
            )
        }

        val contextMenuState = rememberAmContextMenuState()
        val liquidBackdrop = rememberLiquidBackdrop()

        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottomChromeClearance = amBottomChromeHeight(
            showMiniPlayer = isSignedIn && hasCurrentSong,
            navigationBarBottom = navBarBottom,
            tabBarHeight = AmTheme.spacing.tabBarHeight,
            miniPlayerHeight = AmTheme.spacing.miniPlayerHeight,
            gap = AmTheme.spacing.bottomChromeGap,
            bottomMargin = 4.dp,
        )

        val customArtworkController = remember(uiSettingsViewModel) {
            object : CustomArtworkController {
                override fun importPlaylistCover(serverId: ServerId, playlistId: String, uri: Uri) =
                    uiSettingsViewModel.importPlaylistCover(serverId, playlistId, uri)

                override fun resetPlaylistCover(serverId: ServerId, playlistId: String) =
                    uiSettingsViewModel.resetPlaylistCover(serverId, playlistId)

                override fun importArtistImage(serverId: ServerId, artistId: String, uri: Uri) =
                    uiSettingsViewModel.importArtistImage(serverId, artistId, uri)

                override fun resetArtistImage(serverId: ServerId, artistId: String) =
                    uiSettingsViewModel.resetArtistImage(serverId, artistId)
            }
        }
        val writablePlaylistIdsObserver = remember(playlistEditorViewModel) {
            playlistEditorViewModel::writablePlaylistIds
        }

        CompositionLocalProvider(
            LocalCustomAvatarPath provides uiSettingsViewModel.customAvatarPath.collectAsStateWithLifecycle().value,
            LocalCustomArtworkState provides uiSettingsViewModel.customArtworkState.collectAsStateWithLifecycle().value,
            LocalCustomArtworkController provides customArtworkController,
            LocalWritablePlaylistIdsObserver provides writablePlaylistIdsObserver,
            LocalAmM0Colors provides bridgedM0Colors,
            LocalPlaylistActions provides playlistEditorViewModel.editor,
            LocalAmBottomChromePadding provides bottomChromeClearance,
            LocalAmBrowseBackdropAllowed provides isBrowseBackdropAllowed,
            LocalAmDockBackdropScrollSignal provides dockBackdropScrollSignal,
            LocalLiquidGlassTier provides glassTier,
            LocalLiquidBackdrop provides liquidBackdrop,
            LocalAlbumZoomController provides albumZoomController,
            LocalAlbumBackdropPolarityRegistry provides albumBackdropPolarityRegistry,
        ) {
            AmContextMenuHost(state = contextMenuState) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(amColors.bgCanvas),
                ) {
                    // Base Stage (Main Content Tree + Bottom Dock) stays mounted without scaling
                    // so LiquidBackdrop sources are never re-recorded per frame during modals.
                    Box(modifier = Modifier.fillMaxSize()) {
                        AppShellBrowseHost(
                            activeServerId = activeServerId,
                            serverSessionViewModel = serverSessionViewModel,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            playerSheetState = playerSheetState,
                            albumZoomController = albumZoomController,
                            contextMenuState = contextMenuState,
                            liquidBackdrop = liquidBackdrop,
                        )

                        val miniPlayerLongPressCallbacks = rememberMiniPlayerLongPressMenuCallbacks(
                            activeServerId = activeServerId,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            playerSheetState = playerSheetState,
                            albumZoomController = albumZoomController,
                            morphAnchors = morphAnchors,
                            backdrop = liquidBackdrop,
                        )

                        if (isSignedIn) {
                            AppShellBottomDockHost(
                                libraryBrowseViewModel = libraryBrowseViewModel,
                                navState = navState,
                                playerSheetState = playerSheetState,
                                albumZoomController = albumZoomController,
                                morphAnchors = morphAnchors,
                                glassTier = glassTier,
                                liquidBackdrop = liquidBackdrop,
                                onBackdropDarknessProviderChanged = onDockBackdropProviderChanged,
                                miniPlayerLongPressMenuCallbacks = miniPlayerLongPressCallbacks,
                            )
                        }
                    }

                    // Layer 1.5: GPU-cheap modal overlay for Settings / Downloads / Servers / Licenses
                    AppShellModalOverlayHost(
                        isSignedIn = isSignedIn,
                        serverSessionViewModel = serverSessionViewModel,
                        libraryBrowseViewModel = libraryBrowseViewModel,
                        uiSettingsViewModel = uiSettingsViewModel,
                        lyricsViewModel = lyricsViewModel,
                        downloadsViewModel = downloadsViewModel,
                        navState = navState,
                    )

                    // Layer 2: Persistent M4/M5 Full-Screen Fluid Now Playing Sheet Overlay
                    AppShellPlayerOverlayHost(
                        activeServerId = activeServerId,
                        libraryBrowseViewModel = libraryBrowseViewModel,
                        uiSettingsViewModel = uiSettingsViewModel,
                        lyricsViewModel = lyricsViewModel,
                        downloadsViewModel = downloadsViewModel,
                        navState = navState,
                        playerSheetState = playerSheetState,
                        albumZoomController = albumZoomController,
                        morphAnchors = morphAnchors,
                        isWideLayout = isWideLayout,
                        backdropDarknessProvider = dockBackdropDarknessProvider,
                        miniPlayerLongPressMenuCallbacks = rememberMiniPlayerLongPressMenuCallbacks(
                            activeServerId = activeServerId,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            playerSheetState = playerSheetState,
                            albumZoomController = albumZoomController,
                            morphAnchors = morphAnchors,
                            backdrop = liquidBackdrop,
                        ),
                    )

                    // Layer 3: Debug-only floating performance HUD (eliminated in Release)
                    DebugPerfHudOverlay()

                    PlaylistEditorHost(playlistEditorViewModel, activeServerId)
                    CustomArtworkFeedbackHost(uiSettingsViewModel)
                    AlbumPlaybackNoticeHost(libraryBrowseViewModel)

                    // Global dialogs
                    AppShellGlobalDialogsHost(
                        activeServerId = activeServerId,
                        libraryBrowseViewModel = libraryBrowseViewModel,
                        navState = navState,
                        albumZoomController = albumZoomController,
                    )

                    // Registered LAST so Back dismisses any open Context Menu before Modals or
                    // Now Playing, and isolated so menu open/close never recomposes root shell.
                    AppShellContextMenuBackHandler(contextMenuState = contextMenuState)
                }
            }
        }
    }
}

/**
 * Isolated observer that triggers a single settled behind-dock luminance sample on discrete
 * tab, route, modal, or album-zoom changes without recomposing [AppleMusicAppShell].
 * Deliberately excludes `isDockMinimized` so scroll-driven dock collapse/expand never triggers
 * GPU readbacks mid-scroll.
 */
@Composable
private fun AppShellDockBackdropSignalEffect(
    navState: com.amplayer.navidrome.ui.navigation.AppShellNavigationState,
    albumZoomController: AlbumZoomController,
    signal: AmDockBackdropScrollSignal,
) {
    val selectedTab = navState.selectedTab
    val entryId = navState.currentEntry.id
    val isModalOpen = navState.isModalOpen
    val isZoomActive = albumZoomController.isActive
    val zoomInFlight = albumZoomController.isTransitioning
    // Keep the pending route sample until Layer 0 contains the settled destination.
    DisposableEffect(signal, albumZoomController, zoomInFlight) {
        signal.setSourceScrolling(albumZoomController, zoomInFlight)
        onDispose { signal.clearSource(albumZoomController) }
    }
    var initialized by remember { mutableStateOf(false) }

    LaunchedEffect(selectedTab, entryId, isModalOpen, isZoomActive, signal) {
        if (!initialized) {
            initialized = true
        } else if (!isModalOpen) {
            signal.requestSettledSample()
        }
    }
}

/**
 * Stack-safe registry tracking whether the currently visible [AlbumDetailScreen] renders a light
 * solid backdrop (`true` -> dark status bar icons) or dark solid backdrop (`false` -> light icons).
 *
 * Keyed by per-screen tokens so overlapping parallax transitions never clobber the incoming screen.
 */
@Stable
internal class AlbumBackdropPolarityRegistry {
    private val entries = mutableStateListOf<Pair<Any, Boolean>>()

    val currentIsLight: Boolean?
        get() = entries.lastOrNull()?.second

    fun update(token: Any, isLight: Boolean) {
        val existingIdx = entries.indexOfFirst { it.first === token }
        if (existingIdx >= 0) {
            if (entries[existingIdx].second != isLight) {
                entries[existingIdx] = token to isLight
            }
        } else {
            entries.add(token to isLight)
        }
    }

    fun clear(token: Any) {
        val existingIdx = entries.indexOfFirst { it.first === token }
        if (existingIdx >= 0) {
            entries.removeAt(existingIdx)
        }
    }
}

internal val LocalAlbumBackdropPolarityRegistry:
    ProvidableCompositionLocal<AlbumBackdropPolarityRegistry?> =
    staticCompositionLocalOf { null }

/**
 * Isolated system-bar contrast controller that adapts status bar icon polarity to:
 * - Now Playing expanded: always light icons (atmospheric dark-mid fluid backdrop).
 * - Album Detail active: dynamically driven by the active album's cover-extracted solid backdrop
 *   luminance (`isLightBackdrop == true` -> dark icons; `false` -> light icons), independent of
 *   the global Light/Dark/OLED app theme.
 * - All other routes / modals: follows global app theme (`isDark`).
 */
@Composable
private fun AdaptiveAppShellSystemBarEffect(
    isDark: Boolean,
    isSignedIn: Boolean,
    navState: com.amplayer.navidrome.ui.navigation.AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController?,
    albumBackdropPolarityRegistry: AlbumBackdropPolarityRegistry,
    onDarkModeResolved: (Boolean) -> Unit,
) {
    val isPlayerExpanded = playerSheetState.isExpanded
    val isZoomControllingStatusBar = albumZoomController?.isActive == true &&
        albumZoomController.phase != JellyZoomPhase.CLOSING
    val isAlbumActive = isSignedIn && !navState.isModalOpen &&
        (isZoomControllingStatusBar || navState.currentRoute is BrowseRoute.AlbumDetail)
    val albumBackdropIsLight = albumBackdropPolarityRegistry.currentIsLight

    val effectiveDarkSystemBars = when {
        isPlayerExpanded -> true
        isAlbumActive && albumBackdropIsLight != null -> !albumBackdropIsLight
        else -> isDark
    }

    DisposableEffect(effectiveDarkSystemBars) {
        onDarkModeResolved(effectiveDarkSystemBars)
        onDispose {}
    }
}

@Composable
private fun CustomArtworkFeedbackHost(uiSettingsViewModel: UiSettingsViewModel) {
    val context = LocalContext.current
    LaunchedEffect(uiSettingsViewModel, context) {
        uiSettingsViewModel.customArtworkEvents.collect { event ->
            Toast.makeText(
                context,
                context.getString(event.message.toStringRes()),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
}

@Composable
private fun AlbumPlaybackNoticeHost(libraryBrowseViewModel: LibraryBrowseViewModel) {
    val context = LocalContext.current
    LaunchedEffect(libraryBrowseViewModel, context) {
        libraryBrowseViewModel.albumPlaybackNotices.collect { notice ->
            val message = when (notice) {
                is AlbumPlaybackNotice.PartialCacheFallback -> context.getString(
                    R.string.album_quick_play_partial_cache_notice,
                    notice.cachedCount,
                    notice.expectedCount,
                )
                AlbumPlaybackNotice.LoadFailed -> context.getString(
                    R.string.album_quick_play_load_failed,
                )
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}
