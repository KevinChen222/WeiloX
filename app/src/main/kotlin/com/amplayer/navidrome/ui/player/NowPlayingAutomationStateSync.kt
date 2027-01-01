package com.amplayer.navidrome.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.amplayer.navidrome.automation.ui.AutomationLyricsTelemetry
import com.amplayer.navidrome.automation.ui.LocalUiAutomationRegistry
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideState
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState

/**
 * Synchronizes Now Playing live lyrics telemetry, auto-hide chrome visibility, focus-mode wake
 * handler, and zero-allocation sub-view morph progress probes into [NowPlayingUiController] and
 * [LocalUiAutomationRegistry] without triggering per-frame recompositions during 120Hz springs.
 */
@Composable
internal fun NowPlayingAutomationStateSync(
    uiController: NowPlayingUiController,
    lyricsState: LyricsUiState,
    lyricsControlsState: LyricsControlsAutoHideState,
    isWideLayout: Boolean,
    isPortraitLyricsActive: Boolean,
    lyricsControlsShown: Boolean,
    detailProgress: Animatable<Float, AnimationVector1D>,
    detailPanelProgress: Animatable<Float, AnimationVector1D>,
    widePanelProgress: Animatable<Float, AnimationVector1D>,
    onLyricsControlsInteraction: () -> Unit,
) {
    val latestIsWideLayout by rememberUpdatedState(isWideLayout)
    val latestOnInteraction by rememberUpdatedState(onLyricsControlsInteraction)

    val lyricsTrack = lyricsState.track
    LocalUiAutomationRegistry.current?.lyricsTelemetry = AutomationLyricsTelemetry(
        offsetMs = lyricsState.userOffsetMs,
        blurEnabled = lyricsState.inactiveLineBlurEnabled,
        immersive = isPortraitLyricsActive && !lyricsControlsShown,
        showTranslation = lyricsState.showTranslation,
        showRomanization = lyricsState.showRomanization,
        hasTranslation = lyricsTrack?.hasTranslation == true,
        hasRomanization = lyricsTrack?.hasRomanization == true,
        hasFurigana = lyricsTrack?.lines?.any { it.hasInlineRuby || it.backgroundLines.any { bg -> bg.hasInlineRuby } } == true,
    )

    SideEffect {
        uiController.isLyricsControlsShown = lyricsControlsShown
    }

    DisposableEffect(uiController, lyricsControlsState, detailProgress, detailPanelProgress, widePanelProgress) {
        val wakeHandler: () -> Unit = {
            lyricsControlsState.show()
            latestOnInteraction()
            uiController.isLyricsControlsShown = true
        }
        val transitionProbe: () -> NowPlayingSubViewTransitionSnapshot = {
            NowPlayingSubViewTransitionSnapshot(
                isWideLayout = latestIsWideLayout,
                detailProgress = detailProgress.value,
                isDetailRunning = detailProgress.isRunning,
                detailPanelProgress = detailPanelProgress.value,
                isDetailPanelRunning = detailPanelProgress.isRunning,
                widePanelProgress = widePanelProgress.value,
                isWidePanelRunning = widePanelProgress.isRunning,
            )
        }
        uiController.lyricsControlsWakeHandler = wakeHandler
        uiController.subViewTransitionProbe = transitionProbe
        onDispose {
            if (uiController.lyricsControlsWakeHandler === wakeHandler) {
                uiController.lyricsControlsWakeHandler = null
            }
            if (uiController.subViewTransitionProbe === transitionProbe) {
                uiController.subViewTransitionProbe = null
            }
            uiController.isLyricsControlsShown = true
        }
    }
}
