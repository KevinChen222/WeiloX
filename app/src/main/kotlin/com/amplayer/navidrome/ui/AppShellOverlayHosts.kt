package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.miniplayer.MiniPlayerUiData
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.automation.diagnostics.DiagnosticsSyncMarkerOverlay
import com.amplayer.navidrome.shortcuts.AmAppShortcuts
import com.amplayer.navidrome.ui.common.SongRatingDialog
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.plugin.AdbPluginInstallConfirmHost
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

internal fun MiniPlayerSnapshot.toMiniPlayerUiData(): MiniPlayerUiData = MiniPlayerUiData(
    title = title,
    artist = displayArtist,
    coverRequest = coverArtId?.takeUnless(String::isBlank)?.let {
        SubsonicCoverRequest(
            serverId = serverId,
            coverArtId = it,
            tier = CoverArtTier.THUMBNAIL_240,
            album = coverAlbum,
        )
    },
    isPlaying = isPlaying,
    isBuffering = isBuffering,
    hasNext = hasNext,
)

/**
 * Isolates system bar light/dark contrast reads (`playerSheetState.isExpanded`, `modalOverlay`,
 * `currentRoute`) away from the root `AppleMusicAppShell`.
 */
@Composable
internal fun AppShellSystemBarEffect(
    isDark: Boolean,
    isSignedIn: Boolean,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
    onDarkModeResolved: (Boolean) -> Unit,
) {
    val isZoomControllingStatusBar = albumZoomController?.isActive == true &&
        albumZoomController.phase != JellyZoomPhase.CLOSING
    val effectiveDarkSystemBars = isDark || playerSheetState.isExpanded ||
        (isSignedIn && !navState.isModalOpen &&
            (isZoomControllingStatusBar ||
                navState.currentRoute is BrowseRoute.AlbumDetail))

    DisposableEffect(effectiveDarkSystemBars) {
        onDarkModeResolved(effectiveDarkSystemBars)
        onDispose {}
    }
}

/**
 * Isolates lifecycle foreground rescans, server-switch navigation reset, Glance widget updates,
 * and App Shortcut routing away from the root `AppleMusicAppShell`.
 */
@Composable
internal fun AppShellLifecycleAndEffectsHost(
    activeServerId: ServerId?,
    initialShortcutAction: String?,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val isSessionReady by serverSessionViewModel.isSessionReady.collectAsStateWithLifecycle()

    // Re-check watched local folder incrementally whenever returning to foreground
    DisposableEffect(lifecycleOwner, libraryBrowseViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                libraryBrowseViewModel.onAppForegrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Reset navigation and collapse sheet ONLY on an actual server switch or sign-out
    // (never on cold start, screen rotation, or DataStore warmup after process death).
    var lastObservedServerIdValue by rememberSaveable { mutableStateOf(activeServerId?.value) }
    LaunchedEffect(activeServerId, isSessionReady) {
        if (!isSessionReady) return@LaunchedEffect
        val nextId = activeServerId?.value
        val previousId = lastObservedServerIdValue
        if (previousId != null && previousId != nextId) {
            albumZoomController?.dismissImmediately()
            navState.resetForServerSwitch(
                nextServerId = activeServerId,
                onCollapseSheet = {
                    if (playerSheetState.isExpanded) {
                        playerSheetState.collapse()
                    }
                },
            )
        }
        lastObservedServerIdValue = nextId
    }

    // Handle App Shortcut launch actions at most once per launch (persisted across rotation / server switches)
    var handledShortcutAction by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialShortcutAction, activeServerId) {
        if (
            activeServerId != null &&
            initialShortcutAction != null &&
            handledShortcutAction != initialShortcutAction
        ) {
            handledShortcutAction = initialShortcutAction
            when (initialShortcutAction) {
                AmAppShortcuts.ACTION_SEARCH -> {
                    albumZoomController?.dismissImmediately()
                    navState.openSearchFromShortcut(
                        onClearSearchQuery = { libraryBrowseViewModel.updateSearchQuery("") },
                    )
                }
                AmAppShortcuts.ACTION_SHUFFLE_FAVORITES -> {
                    libraryBrowseViewModel.shuffleFavoriteSongs(activeServerId)
                }
                AmAppShortcuts.ACTION_RESUME -> {
                    val playback = libraryBrowseViewModel.playbackState.value
                    if (playback.currentSong != null && !playback.isPlaying) {
                        libraryBrowseViewModel.togglePlayPause()
                    }
                }
            }
        }
    }
}

/**
 * Isolates global MediaInfo and MultiArtistPicker dialog subscriptions away from the root shell.
 */
@Composable
internal fun AppShellGlobalDialogsHost(
    activeServerId: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    albumZoomController: AlbumZoomController? = null,
) {
    val mediaInfoSong by libraryBrowseViewModel.mediaInfoSong.collectAsStateWithLifecycle()
    val ratingSong by libraryBrowseViewModel.ratingSong.collectAsStateWithLifecycle()
    val artistPickerTargets by libraryBrowseViewModel.artistPickerTargets.collectAsStateWithLifecycle()

    var lastMediaInfoSong by remember { mutableStateOf<Song?>(null) }
    if (mediaInfoSong != null) {
        lastMediaInfoSong = mediaInfoSong
    }
    lastMediaInfoSong?.let { song ->
        MediaInfoDialog(
            song = song,
            visible = mediaInfoSong != null,
            onDismiss = libraryBrowseViewModel::dismissMediaInfo,
        )
    }

    var lastRatingSong by remember { mutableStateOf<Song?>(null) }
    if (ratingSong != null) {
        lastRatingSong = ratingSong
    }
    lastRatingSong?.let { song ->
        SongRatingDialog(
            song = song,
            visible = ratingSong != null,
            onSelectRating = { rating -> libraryBrowseViewModel.setSongRating(song, rating) },
            onDismiss = libraryBrowseViewModel::dismissRateSong,
        )
    }

    val showArtistPicker = artistPickerTargets.isNotEmpty() && activeServerId != null
    var lastArtistPickerTargets by remember {
        mutableStateOf<ImmutableList<ArtistRef>>(persistentListOf())
    }
    var lastArtistPickerServerId by remember { mutableStateOf<ServerId?>(null) }
    if (showArtistPicker) {
        lastArtistPickerTargets = artistPickerTargets
        lastArtistPickerServerId = activeServerId
    }
    val pickerServerId = lastArtistPickerServerId
    if (lastArtistPickerTargets.isNotEmpty() && pickerServerId != null) {
        val syncRoute = remember(libraryBrowseViewModel) {
            { route: BrowseRoute -> syncBrowseViewModelToRoute(libraryBrowseViewModel, route) }
        }
        MultiArtistPickerDialog(
            artists = lastArtistPickerTargets,
            visible = showArtistPicker,
            onSelectArtist = { ref ->
                navigateToArtistPreservingZoom(
                    serverId = pickerServerId,
                    ref = ref,
                    navState = navState,
                    albumZoomController = albumZoomController,
                    onEnsureAlbumPrepared = libraryBrowseViewModel::ensureAlbumPrepared,
                    onOpenArtistByRef = libraryBrowseViewModel::openArtistByRef,
                    onSyncRoute = syncRoute,
                )
            },
            onDismiss = libraryBrowseViewModel::dismissArtistPicker,
        )
    }

    AdbPluginInstallConfirmHost()
    DiagnosticsSyncMarkerOverlay()
}

/**
 * Isolates Context Menu back-button handling so opening/closing any context menu never
 * recomposes the root `AppleMusicAppShell`, while registering last for top BackHandler priority.
 */
@Composable
internal fun AppShellContextMenuBackHandler(
    contextMenuState: AmContextMenuState,
) {
    BackHandler(enabled = contextMenuState.isVisible) {
        contextMenuState.dismiss()
    }
}
