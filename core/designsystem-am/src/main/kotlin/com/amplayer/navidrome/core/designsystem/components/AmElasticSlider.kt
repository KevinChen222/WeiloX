package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlin.math.abs
import kotlin.math.exp
import kotlinx.coroutines.launch

/**
 * Overscroll deformation parameters computed by [RubberBandMath.computeOverscroll].
 *
 * @property stretchPx bounded horizontal extension in pixels (`>= 0f`, strictly `< maxStretchPx`).
 * @property heightScale Poisson volume-conserving thinning factor in `[0.76f, 1.0f]`.
 * @property edgeDirection `-1` for left boundary overscroll, `+1` for right boundary, `0` in bounds.
 */
@Immutable
data class OverscrollDeformation(
    val stretchPx: Float,
    val heightScale: Float,
    val edgeDirection: Int,
)

/**
 * Pure Kotlin rubber-band overscroll math (`APPLE_MUSIC_UI_SPEC.md` §2.5).
 */
@Immutable
object RubberBandMath {
    const val POISSON_THINNING_RATIO: Float = 0.24f
    const val DAMPING_WIDTH_FACTOR: Float = 0.35f

    /**
     * Computes bounded monotonic overscroll stretch & Poisson track thinning when [rawFraction]
     * moves past `0f` or `1f`.
     */
    fun computeOverscroll(
        rawFraction: Float,
        trackWidthPx: Float,
        maxStretchPx: Float,
    ): OverscrollDeformation {
        if (trackWidthPx <= 0f || maxStretchPx <= 0f || rawFraction in 0f..1f) {
            return OverscrollDeformation(
                stretchPx = 0f,
                heightScale = 1f,
                edgeDirection = 0,
            )
        }
        val edgeDirection = if (rawFraction < 0f) -1 else 1
        val overFraction = if (rawFraction < 0f) -rawFraction else (rawFraction - 1f)
        val overPx = overFraction * trackWidthPx
        val decayDenom = (DAMPING_WIDTH_FACTOR * trackWidthPx).coerceAtLeast(1f)
        val normalized = (1.0 - exp((-overPx / decayDenom).toDouble())).toFloat().coerceIn(0f, 1f)
        val stretchPx = maxStretchPx * normalized
        val heightScale = (1f - POISSON_THINNING_RATIO * normalized).coerceIn(1f - POISSON_THINNING_RATIO, 1f)
        return OverscrollDeformation(
            stretchPx = stretchPx,
            heightScale = heightScale,
            edgeDirection = edgeDirection,
        )
    }
}

/**
 * Apple Music elastic thickening + relative-delta + rubber-band overscroll scrubber
 * (`APPLE_MUSIC_UI_SPEC.md` §2.5):
 * - No circular thumb; resting `4dp` capsule track springs to `10dp` immediately on touch.
 * - Pressing anywhere inside the `36dp` hit target never jumps the value; horizontal dragging
 *   applies relative delta `startFraction + (x - downX) / trackWidth`.
 * - Dragging past `0f` or `1f` triggers logarithmic rubber-band track elongation with Poisson
 *   thinning and a single boundary [AmHapticController.segmentTick], springing cleanly back on release.
 * - Reads [value] strictly inside `Canvas`, keeping parent recompositions at **0** during playback.
 */
@Composable
fun AmElasticSlider(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: ((Float) -> Unit)? = null,
    enabled: Boolean = true,
    inactiveTrackHeight: Dp = 6.dp,
    activeTrackHeight: Dp = 12.dp,
    touchTargetHeight: Dp = 34.dp,
    maxOverscrollStretch: Dp = 14.dp,
    activeTrackColor: Color = AmTheme.colors.onArtworkPrimary,
    inactiveTrackColor: Color = AmTheme.colors.onArtworkTrackInactive,
    onActiveStateChanged: ((Boolean) -> Unit)? = null,
) {
    val haptics = rememberAmHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val currentValueProvider by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    val currentOnActiveChanged by rememberUpdatedState(onActiveStateChanged)

    val activeProgressAnim = remember { Animatable(0f) }
    val overscrollSignedAnim = remember { Animatable(0f) }
    val outlinePath = remember { Path() }
    var isScrubbing by remember { mutableStateOf(false) }
    var lastEdgeHaptic by remember { mutableIntStateOf(0) }

    val maxStretchPx = with(density) { maxOverscrollStretch.toPx() }
    val inactiveHeightPx = with(density) { inactiveTrackHeight.toPx() }
    val activeHeightPx = with(density) { activeTrackHeight.toPx() }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(touchTargetHeight)
            .graphicsLayer {
                val expand = activeProgressAnim.value.coerceIn(0f, 1.15f)
                val barScale = lerp(1f, 1.04f, expand)
                scaleX = barScale
                scaleY = barScale
            }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = currentValueProvider().coerceIn(0f, 1f),
                    range = 0f..1f,
                )
            }
            .pointerInput(enabled, maxStretchPx) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()

                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    val startFraction = currentValueProvider().coerceIn(0f, 1f)
                    var rawFraction = startFraction
                    var lastClamped = startFraction
                    var totalDragPx = 0f

                    isScrubbing = true
                    lastEdgeHaptic = 0
                    currentOnActiveChanged?.invoke(true)
                    scope.launch {
                        activeProgressAnim.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(dampingRatio = 0.60f, stiffness = 220f),
                        )
                    }

                    val pointerId = down.id
                    var completedNormally = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                change.consume()
                                completedNormally = true
                                break
                            }
                            val deltaX = change.positionChange().x
                            if (deltaX != 0f) {
                                change.consume()
                                totalDragPx += abs(deltaX)
                                rawFraction += deltaX / widthPx
                                val clamped = rawFraction.coerceIn(0f, 1f)
                                if (clamped != lastClamped) {
                                    lastClamped = clamped
                                    currentOnValueChange(clamped)
                                }

                                val deformation = RubberBandMath.computeOverscroll(
                                    rawFraction = rawFraction,
                                    trackWidthPx = widthPx,
                                    maxStretchPx = maxStretchPx,
                                )
                                if (deformation.edgeDirection != 0 && deformation.edgeDirection != lastEdgeHaptic) {
                                    lastEdgeHaptic = deformation.edgeDirection
                                    haptics.segmentTick()
                                } else if (deformation.edgeDirection == 0) {
                                    lastEdgeHaptic = 0
                                }
                                scope.launch {
                                    overscrollSignedAnim.snapTo(deformation.stretchPx * deformation.edgeDirection)
                                }
                            }
                        }
                    } finally {
                        isScrubbing = false
                        lastEdgeHaptic = 0
                        currentOnActiveChanged?.invoke(false)
                        if (completedNormally && totalDragPx > 0f) {
                            currentOnFinished?.invoke(lastClamped)
                        }
                        scope.launch {
                            activeProgressAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.65f, stiffness = 240f),
                            )
                        }
                        scope.launch {
                            overscrollSignedAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
                            )
                        }
                    }
                }
            },
    ) {
        val activeT = activeProgressAnim.value.coerceIn(0f, 1.15f)
        val signedStretch = overscrollSignedAnim.value
        val stretchAbs = abs(signedStretch)
        val stretchNorm = if (maxStretchPx > 0f) (stretchAbs / maxStretchPx).coerceIn(0f, 1f) else 0f
        val poissonScale = 1f - RubberBandMath.POISSON_THINNING_RATIO * stretchNorm

        val baseHeight = lerp(inactiveHeightPx, activeHeightPx, activeT.coerceAtMost(1f))
        val effectiveHeight = (baseHeight * poissonScale).coerceAtLeast(2.dp.toPx())
        val trackTop = (size.height - effectiveHeight) * 0.5f

        val leftExtend = if (signedStretch < 0f) -stretchAbs else 0f
        val totalWidth = (size.width + stretchAbs).coerceAtLeast(effectiveHeight)

        val corner = CornerRadius(effectiveHeight * 0.5f, effectiveHeight * 0.5f)
        val progressFraction = currentValueProvider().coerceIn(0f, 1f)
        val fillWidth = (totalWidth * progressFraction).coerceIn(0f, totalWidth)

        // Single outer capsule clip so active fill ends crisply flat inside the rounded pill
        // (matching MeiloX / Apple Music progress bar geometry near 0% and 100%).
        val trackAlpha = lerp(0.76f, 0.98f, activeT.coerceIn(0f, 1f))
        outlinePath.reset()
        outlinePath.addRoundRect(
            RoundRect(
                rect = Rect(leftExtend, trackTop, leftExtend + totalWidth, trackTop + effectiveHeight),
                cornerRadius = corner,
            ),
        )
        clipPath(outlinePath) {
            drawRect(
                color = inactiveTrackColor.copy(alpha = (inactiveTrackColor.alpha * lerp(1.12f, 1.38f, activeT.coerceIn(0f, 1f))).coerceIn(0f, 0.55f)),
                topLeft = Offset(leftExtend, trackTop),
                size = Size(totalWidth, effectiveHeight),
            )
            if (fillWidth > 0.5f) {
                drawRect(
                    color = activeTrackColor.copy(alpha = (activeTrackColor.alpha * trackAlpha).coerceIn(0f, 1f)),
                    topLeft = Offset(leftExtend, trackTop),
                    size = Size(fillWidth, effectiveHeight),
                )
            }
        }
    }
}
