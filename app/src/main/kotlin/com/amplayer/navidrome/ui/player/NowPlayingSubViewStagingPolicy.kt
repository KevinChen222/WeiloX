package com.amplayer.navidrome.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos

/**
 * Pure frame-staging policy for portrait Now Playing sub-view transitions (`Controls <-> Lyrics / Queue`)
 * when full-bleed dynamic artwork is active.
 *
 * Breaks Frame-0 work into separate 120Hz VSync windows while detail panel content alpha is still `0f`
 * (delayed until `detailProgress >= 0.62f`):
 * - Static morph cover/shadow layers are skipped entirely while dynamic artwork owns the morph.
 * - Dynamic artwork decoding pauses immediately on Frame 0 (`lyrics_or_queue_active`) so the
 *   current playback frame freezes synchronously at the exact tap moment (`activeDecoders == 0`).
 * - Heavy `NowPlayingDetailPanelStack` mount (Lyrics / Queue) is deferred 1–2 frames while
 *   `detailProgress < 0.20f` so Frame 0 only mounts the lightweight compact header and starts the spring.
 * - `activeNowPlayingBackdrop` FBO recording is deferred until `detailProgress >= 0.30f`.
 */
internal object NowPlayingSubViewStagingPolicy {

    const val DETAIL_PANEL_DEFER_PROGRESS_THRESHOLD: Float = 0.20f
    const val DETAIL_PANEL_DEFER_FRAME_COUNT: Int = 2
    const val INTERNAL_BACKDROP_DEFER_PROGRESS_THRESHOLD: Float = 0.30f

    fun shouldMountStaticMorphLayers(
        canMorphArtwork: Boolean,
        hasDynamicArtwork: Boolean,
        detailProgress: Float,
        isTargetControls: Boolean,
        isAnimating: Boolean,
    ): Boolean {
        if (!canMorphArtwork || hasDynamicArtwork) return false
        return NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
            detailProgress = detailProgress,
            isTargetControls = isTargetControls,
            isAnimating = isAnimating,
        )
    }

    fun shouldDeferDetailPanelMount(
        showDetailLayer: Boolean,
        isTargetControls: Boolean,
        hasDynamicArtwork: Boolean,
        detailProgress: Float,
        stagedFramesElapsed: Int,
    ): Boolean {
        if (!showDetailLayer || isTargetControls || !hasDynamicArtwork) return false
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        if (p >= DETAIL_PANEL_DEFER_PROGRESS_THRESHOLD) return false
        return stagedFramesElapsed < DETAIL_PANEL_DEFER_FRAME_COUNT
    }

    fun shouldEnableInternalBackdrop(
        isMorphSettled: Boolean,
        isWideLayout: Boolean,
        hasErrorMessage: Boolean,
        isSubViewControls: Boolean,
        hasDynamicArtwork: Boolean,
        detailProgress: Float,
    ): Boolean {
        if (!isMorphSettled) return false
        if (isWideLayout || hasErrorMessage) return true
        if (isSubViewControls) return false
        if (!hasDynamicArtwork) return true
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        return p >= INTERNAL_BACKDROP_DEFER_PROGRESS_THRESHOLD
    }

    /**
     * Immediately pauses dynamic artwork decoding on Frame 0 when entering portrait Lyrics/Queue
     * so the active frame freezes synchronously at the exact tap instant (`activeDecoders == 0`).
     */
    fun shouldPauseDynamicArtworkForSubView(
        isPortraitSubViewActive: Boolean,
        detailProgress: Float = 0f,
        hasPassedDeferFrame: Boolean = false,
    ): Boolean {
        if (!isPortraitSubViewActive) return false
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        return p >= 0f || hasPassedDeferFrame
    }

    /**
     * Defers cold `FluidArtworkBackground` (AGSL `RuntimeShader` + `PowerManager`/`Settings`
     * observer IPC) while full-bleed dynamic artwork covers portrait Controls during expand morph
     * and for 2 quiet post-settle VSync frames, eliminating Frame-0 expand GPU/main-thread spikes
     * without delaying static, landscape, error, or Lyrics/Queue fallback.
     */
    fun shouldMountStaticFluidBackdrop(
        hasMountedFluidBackdrop: Boolean,
        isDynamicArtworkVisualActive: Boolean,
        isWideLayout: Boolean,
        hasErrorMessage: Boolean,
        isSubViewControls: Boolean,
        detailProgress: Float,
        postSettleWarmReady: Boolean,
    ): Boolean {
        if (hasMountedFluidBackdrop) return true
        if (!isDynamicArtworkVisualActive) return true
        if (isWideLayout || hasErrorMessage || !isSubViewControls) return true
        if (detailProgress.isFinite() && detailProgress > 0.002f) return true
        return postSettleWarmReady
    }
}

/**
 * Stages `NowPlayingDetailPanelStack` mount across 2 VSync frames on portrait dynamic sub-view entry
 * without per-frame recomposition or mid-flight unmounting once mounted for the active session.
 */
@Composable
internal fun rememberPortraitDetailPanelMounted(
    showDetailLayer: Boolean,
    isTargetControls: Boolean,
    detailProgress: Animatable<Float, AnimationVector1D>,
    hasDynamicArtworkProvider: () -> Boolean,
): Boolean {
    var stagedFramesElapsed by remember { mutableIntStateOf(0) }
    LaunchedEffect(showDetailLayer, isTargetControls) {
        if (!showDetailLayer) {
            stagedFramesElapsed = 0
            return@LaunchedEffect
        }
        if (stagedFramesElapsed >= NowPlayingSubViewStagingPolicy.DETAIL_PANEL_DEFER_FRAME_COUNT) {
            return@LaunchedEffect
        }
        if (
            isTargetControls ||
            !hasDynamicArtworkProvider() ||
            detailProgress.value >= NowPlayingSubViewStagingPolicy.DETAIL_PANEL_DEFER_PROGRESS_THRESHOLD
        ) {
            stagedFramesElapsed = NowPlayingSubViewStagingPolicy.DETAIL_PANEL_DEFER_FRAME_COUNT
            return@LaunchedEffect
        }
        stagedFramesElapsed = 0
        repeat(NowPlayingSubViewStagingPolicy.DETAIL_PANEL_DEFER_FRAME_COUNT) {
            withFrameNanos { }
            stagedFramesElapsed += 1
        }
    }
    val shouldMount by remember(showDetailLayer, isTargetControls, detailProgress, hasDynamicArtworkProvider) {
        derivedStateOf {
            showDetailLayer && !NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = showDetailLayer,
                isTargetControls = isTargetControls,
                hasDynamicArtwork = hasDynamicArtworkProvider(),
                detailProgress = detailProgress.value,
                stagedFramesElapsed = stagedFramesElapsed,
            )
        }
    }
    return shouldMount
}

/**
 * Defers portrait dynamic sub-view `activeNowPlayingBackdrop` FBO recording until `detailProgress >= 0.30f`
 * while reading progress strictly inside `derivedStateOf`.
 */
@Composable
internal fun rememberInternalBackdropEnabled(
    isMorphSettled: Boolean,
    isWideLayout: Boolean,
    hasErrorMessage: Boolean,
    isSubViewControls: Boolean,
    detailProgress: Animatable<Float, AnimationVector1D>,
    hasDynamicArtworkProvider: () -> Boolean,
): Boolean {
    val enabled by remember(
        isMorphSettled,
        isWideLayout,
        hasErrorMessage,
        isSubViewControls,
        detailProgress,
        hasDynamicArtworkProvider,
    ) {
        derivedStateOf {
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = isMorphSettled,
                isWideLayout = isWideLayout,
                hasErrorMessage = hasErrorMessage,
                isSubViewControls = isSubViewControls,
                hasDynamicArtwork = hasDynamicArtworkProvider(),
                detailProgress = detailProgress.value,
            )
        }
    }
    return enabled
}

/**
 * Immediately blocks dynamic artwork decoding on Frame 0 when entering portrait Lyrics/Queue
 * without subscribing composition to 120Hz `detailProgress` ticks.
 */
@Composable
internal fun rememberDynamicSubViewPauseBlocking(
    isPortraitSubViewActive: Boolean,
    detailProgress: Animatable<Float, AnimationVector1D>,
): Boolean = remember(isPortraitSubViewActive, detailProgress) {
    NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
        isPortraitSubViewActive = isPortraitSubViewActive,
    )
}

/**
 * Defers cold static AGSL fluid backdrop initialization across dynamic expand morphs and 2 quiet
 * post-settle frames so `TextureView` mount and AGSL shader compile never stack in the same frame,
 * while immediately mounting on static tracks, landscape, errors, or Lyrics/Queue entry.
 */
@Composable
internal fun rememberNowPlayingStaticFluidBackdropMounted(
    isMorphSettled: Boolean,
    isDynamicArtworkVisualActive: Boolean,
    isWideLayout: Boolean,
    hasErrorMessage: Boolean,
    isSubViewControls: Boolean,
    detailProgress: Animatable<Float, AnimationVector1D>,
): Boolean {
    var hasMounted by remember { mutableStateOf(false) }
    var postSettleWarmReady by remember { mutableStateOf(false) }
    LaunchedEffect(isMorphSettled, isDynamicArtworkVisualActive) {
        if (hasMounted || !isDynamicArtworkVisualActive) return@LaunchedEffect
        if (!isMorphSettled) {
            postSettleWarmReady = false
            return@LaunchedEffect
        }
        repeat(NowPlayingSubViewStagingPolicy.DETAIL_PANEL_DEFER_FRAME_COUNT) { withFrameNanos { } }
        postSettleWarmReady = true
    }
    val shouldMount by remember(
        isDynamicArtworkVisualActive, isWideLayout, hasErrorMessage, isSubViewControls, detailProgress,
    ) {
        derivedStateOf {
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = hasMounted,
                isDynamicArtworkVisualActive = isDynamicArtworkVisualActive,
                isWideLayout = isWideLayout,
                hasErrorMessage = hasErrorMessage,
                isSubViewControls = isSubViewControls,
                detailProgress = detailProgress.value,
                postSettleWarmReady = postSettleWarmReady,
            )
        }
    }
    if (shouldMount && !hasMounted) {
        SideEffect { hasMounted = true }
    }
    return shouldMount
}
