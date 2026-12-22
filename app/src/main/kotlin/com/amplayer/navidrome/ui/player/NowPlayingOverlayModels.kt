package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.AmbientArtworkState
import kotlinx.collections.immutable.ImmutableSet

/**
 * Fallback Go-To sheet visibility and anchor state shared between
 * [rememberNowPlayingMenuHandlers] and [NowPlayingModalOverlays].
 */
@Immutable
internal data class NowPlayingGoToOverlayState(
    val showGoToSheet: Boolean,
    val openedFromCompactHeader: Boolean,
    val controlsAnchorRect: Rect?,
    val compactAnchorRect: Rect?,
)

/**
 * Stable navigation-collapse and dismissal callbacks for the Go-To overlay group.
 */
@Stable
internal data class NowPlayingGoToOverlayActions(
    val navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit,
    val onDismissGoToSheet: () -> Unit,
)

/**
 * Low-to-medium-frequency song, lyrics, ambient, and mode context snapshot consumed by
 * [rememberNowPlayingMenuHandlers]. Deferred motion providers remain explicit top-level
 * parameters so per-frame animations never rebuild this holder.
 */
@Immutable
internal data class NowPlayingMenuContextState(
    val currentSong: Song?,
    val lyricsState: LyricsUiState,
    val ambient: AmbientArtworkState,
    val downloadedSongIds: ImmutableSet<String>,
    val isLyricsMode: Boolean,
    val activeLyricsLineIndex: Int,
)

/**
 * Stable sheet, collapse, and interaction callbacks consumed by [rememberNowPlayingMenuHandlers].
 */
@Stable
internal data class NowPlayingMenuCallbacks(
    val onCollapse: () -> Unit,
    val onNavigatingGoToCollapseChanged: (Boolean) -> Unit,
    val onLyricsControlsInteraction: () -> Unit,
    val onOpenLyricsControlsSheet: () -> Unit,
    val onOpenShareSheet: (Int?) -> Unit,
    val onDismissGoToSheet: () -> Unit,
    val onShowGoToSheetFallback: (Rect?, Boolean) -> Unit,
    val canRateSong: (Song) -> Boolean = { false },
    val onOpenRatingPopover: ((Song) -> Unit)? = null,
)

/**
 * Resolves the active root-space anchor rectangle for the Now Playing Go-To menu or fallback sheet.
 *
 * Non-empty [explicitBounds] from the trigger gesture always win; otherwise compact-header triggers
 * prefer [NowPlayingGoToOverlayState.compactAnchorRect] with fallback to
 * [NowPlayingGoToOverlayState.controlsAnchorRect].
 */
internal fun resolveNowPlayingGoToAnchorRect(
    state: NowPlayingGoToOverlayState,
    explicitBounds: Rect? = null,
): Rect? = explicitBounds?.takeIf { !it.isEmpty }
    ?: if (state.openedFromCompactHeader) {
        state.compactAnchorRect ?: state.controlsAnchorRect
    } else {
        state.controlsAnchorRect
    }

/**
 * Resolves the canonical Liquid Menu anchor identifier for the Go-To trigger source.
 */
internal fun resolveNowPlayingGoToAnchorId(openedFromCompactHeader: Boolean): String =
    if (openedFromCompactHeader) {
        NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID
    } else {
        NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID
    }

/**
 * Visibility, badge mode, and trigger anchor state for the Quality / Signal Path dialog overlay.
 */
@Immutable
internal data class NowPlayingQualityOverlayState(
    val showDialog: Boolean,
    val anchorRect: Rect?,
    val badgeMode: NowPlayingBadgeMode,
)

/**
 * Stable dismissal and mount-lifecycle callbacks for the Quality / Signal Path dialog overlay.
 */
@Stable
internal data class NowPlayingQualityOverlayActions(
    val onDismiss: () -> Unit,
    val onMountedChanged: (Boolean) -> Unit,
)

/**
 * Resolves whether the Quality / Signal Path dialog should be requested visible.
 * Exit-animation unmounting remains governed by [NowPlayingGlassOverlayMath.shouldStayMounted]
 * so closing springs finish before the backdrop capture is released.
 */
internal fun resolveNowPlayingQualityDialogVisible(
    isExpanded: Boolean,
    showDialog: Boolean,
    hasCurrentSong: Boolean,
): Boolean = isExpanded && showDialog && hasCurrentSong

/**
 * Independent, non-exclusive visibility, anchor, sleep-timer, and equalizer state for the
 * Extras and HiFi DSP overlay sheets.
 *
 * [showExtrasSheet] and [showHifiDspSheet] remain separate booleans so HiFi DSP can stack
 * on top of Extras without tearing down or mutating Extras underneath.
 */
@Immutable
internal data class NowPlayingExtrasOverlayState(
    val showExtrasSheet: Boolean,
    val showHifiDspSheet: Boolean,
    val anchorRect: Rect?,
    val sleepTimerState: SleepTimerState,
    val eqState: EqualizerState,
)

/**
 * Stable sheet navigation, dismissal, and mount-lifecycle callbacks for the Extras and HiFi DSP
 * overlay sheets.
 */
@Stable
internal data class NowPlayingExtrasOverlayActions(
    val onOpenHifiDsp: () -> Unit,
    val onDismissExtrasSheet: () -> Unit,
    val onExtrasOverlayMountedChanged: (Boolean) -> Unit,
    val onDismissHifiDspSheet: () -> Unit,
    val onHifiDspOverlayMountedChanged: (Boolean) -> Unit,
)

/**
 * Resolves whether an expanded-stage overlay sheet should be requested visible.
 */
internal fun resolveNowPlayingSheetVisible(
    isExpanded: Boolean,
    showSheet: Boolean,
): Boolean = isExpanded && showSheet
