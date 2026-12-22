package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Low-frequency visual theme, spacing metrics, and test-tag prefix for [NowPlayingPlaybackConsole].
 */
@Immutable
internal data class NowPlayingConsoleAppearance(
    val ambientColor: Color = Color(0xFF1D1E22),
    val backdropShadowLuminance: Float = ambientColor.luminance(),
    val metrics: NowPlayingConsoleMetrics = NowPlayingConsoleMetrics.Standard,
    val testTagPrefix: String = "now_playing",
)

/**
 * Stable playback scrubber, transport, volume, and quality-badge callbacks for
 * [NowPlayingPlaybackConsole] and [NowPlayingControlsView].
 */
@Stable
internal data class NowPlayingConsoleActions(
    val onSeekTo: (Long) -> Unit,
    val onScrubInteraction: () -> Unit = {},
    val onVolumeChange: (Float) -> Unit,
    val onQualityBadgeClick: () -> Unit,
    val onQualityBadgeBoundsChanged: ((Rect) -> Unit)? = null,
    val onTogglePlayPause: () -> Unit,
    val onSkipPrevious: () -> Unit,
    val onSkipNext: () -> Unit,
    val onSeekBy: (Long) -> Unit = {},
)

/**
 * Low-to-medium-frequency visual and layout configuration for [NowPlayingControlsView].
 * Deferred per-frame motion providers remain top-level composable parameters so animations
 * never rebuild this holder.
 */
@Immutable
internal data class NowPlayingControlsConfig(
    val shadowColor: Color,
    val ambientColor: Color = shadowColor,
    val compactSpacing: Boolean,
    val showEmbeddedPlaybackConsole: Boolean = true,
    val consoleMetrics: NowPlayingConsoleMetrics = if (compactSpacing) {
        NowPlayingConsoleMetrics.Wide
    } else {
        NowPlayingConsoleMetrics.Standard
    },
    val moreMenuAnchorId: String = "now_playing_more_portrait",
    val goToMenuAnchorId: String = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
    val marqueeEnabled: Boolean = true,
    val artworkHorizontalPadding: Dp = 0.dp,
    val controlsHorizontalPadding: Dp = 0.dp,
    val loadOriginalArtwork: Boolean = true,
)

/**
 * Stable track-chrome, menu, artwork, and bounds-reporting callbacks for [NowPlayingControlsView].
 */
@Stable
internal data class NowPlayingControlsChromeActions(
    val onToggleFavoriteCurrent: () -> Unit,
    val onLongPressFavorite: ((Rect?) -> Unit)? = null,
    val onOpenMoreMenu: (Rect, String) -> Unit,
    val onOpenGoToMenu: ((Rect, String) -> Unit)? = null,
    val onArtistClick: () -> Unit,
    val onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    val onGoToAnchorBoundsChanged: ((Rect) -> Unit)? = null,
    val onArtworkClick: (() -> Unit)? = null,
)
