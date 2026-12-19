package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.lyrics.physics.LyricsMonotonicPositionGuard
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.lyrics.physics.MutableInterludeVisualState
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.VoiceAgent
import kotlin.math.roundToInt

/**
 * Three-dot breathing interlude row:
 *
 * - Expands to `40.dp` with a soft spring when active and collapses cleanly to `0.dp` when inactive
 *   (deferred to the layout phase so expand/collapse causes zero recompositions).
 * - Draws 3 circles (`9.dp` diameter, `7.dp` spacing) with 3-segment progressive fill, `120°`
 *   phase-shifted breathing wave, and pre-vocal `380ms` anticipation pop-and-collapse exit using
 *   zero per-frame heap allocations and zero per-frame `Settings` IPC.
 * - Adapts frame pacing cleanly (60Hz on 120Hz+ panels to save display/GPU power; native VSync on
 *   60Hz/90Hz panels to prevent beat-aliasing) and skips redraws whenever inactive, paused, or
 *   buffering.
 */
@Composable
fun InterludeDotsRow(
    line: LyricLine,
    isActive: Boolean,
    isPlaying: Boolean,
    positionProvider: PositionProvider,
    offsetMs: Long,
    modifier: Modifier = Modifier,
    redrawSignalProvider: (() -> Long)? = null,
    isStartedOverride: Boolean? = null,
    animationsDisabledOverride: Boolean? = null,
) {
    val density = LocalDensity.current
    val isStarted = if (isStartedOverride != null) {
        isStartedOverride
    } else {
        val lifecycleOwner = LocalLifecycleOwner.current
        val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
        lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    }
    val animationsDisabled = if (animationsDisabledOverride != null) {
        animationsDisabledOverride
    } else {
        val disabled by rememberAnimationsDisabledState()
        disabled
    }

    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val animatedHeightState = animateDpAsState(
        targetValue = if (isActive) INTERLUDE_EXPANDED_HEIGHT_DP.dp else 0.dp,
        animationSpec = spring(
            dampingRatio = 0.75f,
            stiffness = 280f,
        ),
        label = "interludeHeight",
    )

    val frameTick = remember { mutableLongStateOf(0L) }
    val positionGuard = remember(line) { LyricsMonotonicPositionGuard() }
    val visualScratch = remember { MutableInterludeVisualState() }

    val endMs = line.endTimeMs ?: (line.startTimeMs + 5_000L)

    LaunchedEffect(isActive, isPlaying, isStarted, line, offsetMs, animationsDisabled) {
        positionGuard.reset()
        if (!isActive || !isPlaying || !isStarted || animationsDisabled) return@LaunchedEffect

        var lastFrameNanos = 0L
        var lastDrawNanos = 0L
        var lastDrawnPositionMs = Long.MIN_VALUE
        var estimatedVsyncNanos = 0L

        while (true) {
            withInfiniteAnimationFrameNanos { frameNanos ->
                if (lastFrameNanos > 0L) {
                    val delta = frameNanos - lastFrameNanos
                    if (delta in 3_000_000L..40_000_000L) {
                        estimatedVsyncNanos = if (estimatedVsyncNanos == 0L) {
                            delta
                        } else {
                            (estimatedVsyncNanos * 3L + delta) / 4L
                        }
                    }
                }
                lastFrameNanos = frameNanos

                val rawPosMs = latestPositionProvider() + offsetMs
                val filteredPosMs = positionGuard.filter(rawPosMs, isPlaying = true)
                val elapsedSinceDraw = if (lastDrawNanos == 0L) Long.MAX_VALUE else frameNanos - lastDrawNanos
                if (
                    LyricsSweepMath.shouldRedrawInterludeFrame(
                        isActive = true,
                        isPlaying = true,
                        isStarted = true,
                        animationsDisabled = false,
                        positionMs = filteredPosMs,
                        lastDrawnPositionMs = lastDrawnPositionMs,
                        startTimeMs = line.startTimeMs,
                        endTimeMs = endMs,
                        elapsedSinceLastDrawNanos = elapsedSinceDraw,
                        estimatedVsyncPeriodNanos = estimatedVsyncNanos,
                    )
                ) {
                    lastDrawNanos = frameNanos
                    lastDrawnPositionMs = filteredPosMs
                    frameTick.longValue = frameNanos
                }
            }
        }
    }

    val horizontalAlignment = if (line.voiceAgent == VoiceAgent.SECONDARY) {
        Alignment.CenterEnd
    } else {
        Alignment.CenterStart
    }
    val expandedHeightPx = with(density) { INTERLUDE_EXPANDED_HEIGHT_DP.dp.toPx() }.coerceAtLeast(1f)
    val minVisibleHeightPx = with(density) { 1.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val targetHeightPx = animatedHeightState.value.toPx().coerceAtLeast(0f).roundToInt()
                val placeable = measurable.measure(
                    constraints.copy(
                        minHeight = targetHeightPx,
                        maxHeight = targetHeightPx,
                    ),
                )
                layout(placeable.width, targetHeightPx) {
                    if (targetHeightPx > 0) {
                        placeable.place(0, 0)
                    }
                }
            }
            .testTag("lyrics_interlude_dots"),
        contentAlignment = horizontalAlignment,
    ) {
        Canvas(
            modifier = Modifier
                .width(56.dp)
                .height(24.dp),
        ) {
            val currentHeightPx = animatedHeightState.value.toPx()
            if (currentHeightPx <= minVisibleHeightPx) return@Canvas

            redrawSignalProvider?.invoke()
            if (isActive) {
                @Suppress("UNUSED_EXPRESSION")
                frameTick.longValue
            }
            val animationsEnabled = !animationsDisabled
            val rawPosMs = latestPositionProvider() + offsetMs
            val posMs = positionGuard.filter(rawPosMs, isPlaying = latestIsPlaying)
            LyricsPhysicsMath.fillInterludeState(
                positionMs = posMs,
                startTimeMs = line.startTimeMs,
                endTimeMs = endMs,
                animationsEnabled = animationsEnabled,
                out = visualScratch,
            )

            val entryAlpha = (currentHeightPx / expandedHeightPx).coerceIn(0f, 1f)
            val containerAlpha = visualScratch.containerAlpha * entryAlpha
            val containerScale = visualScratch.containerScale
            if (containerAlpha <= 0.01f || containerScale <= 0.01f) return@Canvas

            val dotRadiusPx = (9.dp.toPx() * 0.5f) * containerScale
            val gapPx = 7.dp.toPx() * containerScale
            val stepPx = dotRadiusPx * 2f + gapPx
            val centerY = size.height * 0.5f
            val startX = (size.width - stepPx * 2f) * 0.5f

            drawCircle(
                color = Color.White.copy(alpha = (visualScratch.alpha0 * containerAlpha).coerceIn(0f, 1f)),
                radius = dotRadiusPx * visualScratch.scale0,
                center = Offset(startX, centerY),
            )
            drawCircle(
                color = Color.White.copy(alpha = (visualScratch.alpha1 * containerAlpha).coerceIn(0f, 1f)),
                radius = dotRadiusPx * visualScratch.scale1,
                center = Offset(startX + stepPx, centerY),
            )
            drawCircle(
                color = Color.White.copy(alpha = (visualScratch.alpha2 * containerAlpha).coerceIn(0f, 1f)),
                radius = dotRadiusPx * visualScratch.scale2,
                center = Offset(startX + stepPx * 2f, centerY),
            )
        }
    }
}

private const val INTERLUDE_EXPANDED_HEIGHT_DP: Int = 40
