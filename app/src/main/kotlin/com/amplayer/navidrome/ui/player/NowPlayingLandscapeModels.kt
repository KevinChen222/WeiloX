package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect

/**
 * Medium-frequency wide/landscape stage UI chrome and detail-panel selection state for
 * [NowPlayingLandscapeLayout]. High-frequency progress/position providers remain top-level
 * parameters so per-frame updates never rebuild this holder.
 */
@Immutable
internal data class NowPlayingLandscapeChromeState(
    val isExpanded: Boolean,
    val isMorphSettled: Boolean,
    val isMenuBackdropActive: Boolean,
    val volumeLevel: Float,
    val wideRightPanel: NowPlayingSubView,
    val wideTargetPanel: NowPlayingDetailSwitchMath.Panel,
    val preferredHighRefreshRateHz: Float = 120f,
)

/**
 * Stable wide/landscape stage interaction, menu, overlay, and layout anchor callbacks for
 * [NowPlayingLandscapeLayout].
 */
@Stable
internal data class NowPlayingLandscapeActions(
    val onSelectWideRightPanel: (NowPlayingSubView) -> Unit,
    val onVolumeChange: (Float) -> Unit,
    val onQualityBadgeClick: () -> Unit,
    val onQualityBadgeBoundsChanged: (Rect) -> Unit,
    val onOpenMoreMenu: (Rect, String) -> Unit,
    val onLongPressFavorite: ((Rect?) -> Unit)? = null,
    val onOpenGoToMenu: (Rect?, Boolean, String) -> Unit,
    val onOpenGoToSheet: (Boolean) -> Unit,
    val onHeroArtworkBoundsChanged: ((Rect) -> Unit)?,
    val onGoToAnchorBoundsChanged: (Rect) -> Unit,
    val onArtworkClick: () -> Unit,
    val onOpenShareSheet: (Int?) -> Unit,
    val onLyricsHighRefreshMotionChanged: ((Boolean) -> Unit)? = null,
)
