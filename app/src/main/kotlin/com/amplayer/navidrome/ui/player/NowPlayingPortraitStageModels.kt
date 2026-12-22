package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.ui.AmbientArtworkState
import kotlin.math.abs

/**
 * Low-frequency media, playback, settings, lyrics, and ambient artwork snapshot consumed by
 * [NowPlayingPortraitStage]. High-frequency progress/position providers remain top-level
 * parameters so per-frame ticks never rebuild this holder.
 */
@Immutable
internal data class NowPlayingStageMediaState(
    val currentSong: Song?,
    val playbackState: PlaybackUiState,
    val playbackSettings: PlaybackSettings,
    val lyricsState: LyricsUiState,
    val mediaInfo: PlayerMediaInfo,
    val ambient: AmbientArtworkState,
)

/**
 * Medium-frequency portrait stage UI chrome, sheet visibility, and sub-view state for
 * [NowPlayingPortraitStage].
 */
@Immutable
internal data class NowPlayingPortraitChromeState(
    val isExpanded: Boolean,
    val isMorphSettled: Boolean,
    val isMenuBackdropActive: Boolean,
    val volumeLevel: Float,
    val eqState: EqualizerState,
    val hasActiveSleepTimer: Boolean,
    val showExtrasSheet: Boolean,
    val showHifiDspSheet: Boolean,
    val subView: NowPlayingSubView,
    val activeDetailTargetPanel: NowPlayingDetailSwitchMath.Panel,
    val lyricsControlsShown: Boolean,
    val compactHeaderArtRect: Rect?,
    val preferredHighRefreshRateHz: Float = 120f,
)

/**
 * Stable portrait stage interaction, overlay, and layout anchor callbacks for
 * [NowPlayingPortraitStage].
 */
@Stable
internal data class NowPlayingPortraitStageActions(
    val onSubViewChange: (NowPlayingSubView) -> Unit,
    val onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    val onCompactArtworkBoundsChanged: ((Rect?) -> Unit)? = null,
    val onCompactHeaderArtRectChanged: (Rect) -> Unit,
    val onControlsGoToAnchorRectChanged: (Rect) -> Unit,
    val onCompactGoToAnchorRectChanged: (Rect) -> Unit,
    val onQualityBadgeAnchorRectChanged: (Rect) -> Unit,
    val onExtrasAnchorRectChanged: (Rect) -> Unit,
    val onVolumeChange: (Float) -> Unit,
    val onOpenQualityDialog: () -> Unit,
    val onOpenExtrasSheet: () -> Unit,
    val onOpenArtworkViewer: () -> Unit,
    val onOpenMoreMenu: (Rect, String) -> Unit,
    val onLongPressFavorite: ((Rect?) -> Unit)? = null,
    val onOpenGoToMenu: (Rect?, Boolean, String) -> Unit,
    val onOpenGoToSheet: (Boolean) -> Unit,
    val onLyricsControlsInteraction: () -> Unit,
    val onActiveLyricsLineIndexChanged: (Int) -> Unit,
    val onOpenShareSheet: (Int?) -> Unit,
    val onLyricsHighRefreshMotionChanged: ((Boolean) -> Unit)? = null,
)

/**
 * Evaluates whether the portrait bottom dock output and audio-effects button should highlight
 * an active indicator.
 *
 * Sleep timer always activates the indicator even under direct bypass; DSP, speed, equalizer,
 * and crossfade/automix indicators are suppressed when [PlaybackSettings.directBypass] is enabled.
 */
internal fun resolveNowPlayingHasActiveExtras(
    hasActiveSleepTimer: Boolean,
    playbackSettings: PlaybackSettings,
    eqState: EqualizerState,
    playbackSpeed: Float,
): Boolean {
    if (hasActiveSleepTimer) return true
    if (playbackSettings.directBypass) return false
    val dsp = playbackSettings.dspSettings
    return eqState.isEnabled ||
        (dsp.parametricEq.enabled && dsp.parametricEq.bands.isNotEmpty()) ||
        dsp.crossfeed > 0.001f ||
        abs(dsp.balance) > 0.001f ||
        dsp.mono ||
        dsp.limiter.enabled ||
        dsp.dither == DitherMode.TPDF ||
        abs(playbackSpeed - 1.0f) > 0.02f ||
        playbackSettings.isCrossfadeOrAutomixEnabled
}
