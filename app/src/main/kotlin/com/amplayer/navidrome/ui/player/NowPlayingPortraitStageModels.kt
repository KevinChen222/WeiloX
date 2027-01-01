package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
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

internal const val DYNAMIC_DETAIL_OPEN_FADE_START: Float = 0.62f
internal const val DYNAMIC_DETAIL_OPEN_FADE_END: Float = 0.94f
internal const val DYNAMIC_DETAIL_CLOSE_FADE_START: Float = 0.96f
internal const val DYNAMIC_DETAIL_CLOSE_FADE_END: Float = 0.70f

/**
 * Zero-allocation detail panel (Lyrics / Queue / Compact Header) content alpha for portrait
 * Controls <-> Lyrics/Queue morphs:
 * - Static artwork (`dynamicBlend <= VISIBLE_THRESHOLD`): legacy `[0.08f, 0.90f]` linear ramp.
 * - Dynamic artwork: delays text fade-in to `[0.62f, 0.94f]` on open and fades out early across
 *   `[0.96f, 0.70f]` on close, preventing half-lit clipped text behind/over the morphing tall card.
 */
internal fun computeDetailPanelContentAlpha(
    detailProgress: Float,
    dynamicBlend: Float,
    isClosingToControls: Boolean,
): Float {
    val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
    val staticAlpha = ((p - 0.08f) / 0.82f).coerceIn(0f, 1f)
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return staticAlpha
    val dynamicAlpha = if (isClosingToControls) {
        AnimatedArtworkTransitionMath.smoothstep(
            ((p - DYNAMIC_DETAIL_CLOSE_FADE_END) / (DYNAMIC_DETAIL_CLOSE_FADE_START - DYNAMIC_DETAIL_CLOSE_FADE_END))
                .coerceIn(0f, 1f),
        )
    } else {
        AnimatedArtworkTransitionMath.smoothstep(
            ((p - DYNAMIC_DETAIL_OPEN_FADE_START) / (DYNAMIC_DETAIL_OPEN_FADE_END - DYNAMIC_DETAIL_OPEN_FADE_START))
                .coerceIn(0f, 1f),
        )
    }
    val blendT = AnimatedArtworkTransitionMath.smoothstep(blend)
    return (staticAlpha + (dynamicAlpha - staticAlpha) * blendT).coerceIn(0f, 1f)
}

internal const val LYRICS_SUBVIEW_BLUR_DEFER_THRESHOLD: Float = 0.88f

/**
 * Returns `true` while the portrait Controls <-> Detail morph has not yet reached
 * [LYRICS_SUBVIEW_BLUR_DEFER_THRESHOLD] (or has non-finite progress), deferring RenderEffect
 * inactive-line blur and offscreen lyric pre-warming for the main opening spring (~150ms)
 * without waiting for the ~440ms settling tail.
 */
internal fun isPortraitSubViewBlurDeferred(detailProgress: Float): Boolean =
    !detailProgress.isFinite() || detailProgress < LYRICS_SUBVIEW_BLUR_DEFER_THRESHOLD

/**
 * Defers hardware inactive-line blur on [NowPlayingLyricsSlot] while the MiniPlayer -> NowPlaying
 * expand morph (`!isMorphSettled`) or portrait sub-view blur deferral window (`isSubViewMorphing`,
 * driven by [isPortraitSubViewBlurDeferred]) is active, eliminating per-frame RenderEffect blur
 * overhead during the main opening spring.
 */
internal fun resolvePortraitMorphLyricsState(
    lyricsState: LyricsUiState,
    isMorphSettled: Boolean,
    isSubViewMorphing: Boolean = false,
): LyricsUiState = if ((isMorphSettled && !isSubViewMorphing) || !lyricsState.inactiveLineBlurEnabled) {
    lyricsState
} else {
    lyricsState.copy(inactiveLineBlurEnabled = false)
}

/**
 * Gates portrait [NowPlayingLyricsSlot] high-frequency lyric sync / wave / scroll side effects
 * until the sheet expand morph settles. Sub-view morphing no longer gates activation so the
 * karaoke word clock starts immediately when the lyrics panel mounts without a ~360ms freeze.
 */
internal fun resolvePortraitLyricsSlotActive(
    isExpanded: Boolean,
    isMorphSettled: Boolean,
    subView: NowPlayingSubView,
    isSubViewMorphing: Boolean = false,
): Boolean = isExpanded && isMorphSettled && subView == NowPlayingSubView.LYRICS
