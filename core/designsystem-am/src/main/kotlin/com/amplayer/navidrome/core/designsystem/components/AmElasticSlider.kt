package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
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
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import kotlin.math.abs
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.elastic.rubberBand
import ui.feice.mochi.utils.MochiHapticProfile
import ui.feice.mochi.utils.rememberMochiHaptics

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
 * Pure Kotlin rubber-band overscroll math backed by Mochi's UIScrollView `rubberBand` curve
 * (`c = 0.55` + soft `maxStretchPx` ceiling) with Poisson volume-conserving track thinning.
 */
@Immutable
object RubberBandMath {
    const val POISSON_THINNING_RATIO: Float = 0.24f
    const val DAMPING_WIDTH_FACTOR: Float = 0.35f
    const val MOCHI_RUBBER_BAND_COEFFICIENT: Float = 0.55f

    /**
     * Computes bounded monotonic overscroll stretch & Poisson track thinning when [rawFraction]
     * moves past `0f` or `1f` via Mochi [rubberBand].
     */
    fun computeOverscroll(
        rawFraction: Float,
        trackWidthPx: Float,
        maxStretchPx: Float,
    ): OverscrollDeformation {
        if (rawFraction.isNaN() || trackWidthPx <= 0f || maxStretchPx <= 0f || rawFraction in 0f..1f) {
            return OverscrollDeformation(
                stretchPx = 0f,
                heightScale = 1f,
                edgeDirection = 0,
            )
        }
        val edgeDirection = if (rawFraction < 0f) -1 else 1
        val overshootPx = if (rawFraction < 0f) {
            rawFraction * trackWidthPx
        } else {
            (rawFraction - 1f) * trackWidthPx
        }
        val signedStretch = rubberBand(
            overshoot = overshootPx,
            dimension = trackWidthPx,
            max = maxStretchPx,
        )
        val stretchPx = abs(signedStretch).coerceIn(0f, maxStretchPx)
        val normalized = (stretchPx / maxStretchPx).coerceIn(0f, 1f)
        val heightScale = (1f - POISSON_THINNING_RATIO * normalized)
            .coerceIn(1f - POISSON_THINNING_RATIO, 1f)
        return OverscrollDeformation(
            stretchPx = stretchPx,
            heightScale = heightScale,
            edgeDirection = edgeDirection,
        )
    }
}

/**
 * Apple Music thumb-less elastic thickening + relative-delta + Mochi rubber-band overscroll
 * scrubber:
 * - No circular thumb; resting capsule track springs smoothly to [activeTrackHeight] on touch
 *   using [AmMotion.PressDown] (`0.62f / 815.67f`) and rebounds with [AmMotion.PressRelease]
 *   (`0.62f / 273.40f`), honoring `LocalJellyTimeScale` and `LocalMochiReduceMotion`.
 * - Pressing anywhere inside [touchTargetHeight] never jumps the value; horizontal dragging
 *   applies relative delta `startFraction + (x - downX) / trackWidth`.
 * - Dragging past `0f` or `1f` applies Mochi [rubberBand] elongation with Poisson thinning and
 *   deduplicated boundary [MochiHaptics.tick], springing cleanly back on release.
 * - Reads [value] strictly inside `Canvas` / semantics / pointer-down, keeping parent
 *   recompositions at **0** during high-frequency playback ticks.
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
    hapticProfile: MochiHapticProfile = MochiHapticProfile.IosLike,
) {
    val mochiHaptics = rememberMochiHaptics(profile = hapticProfile)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reduceMotion = mochiReduceMotion()
    val pressDownSpec = rememberScaledMochiSpring(AmMotion.PressDown)
    val pressReleaseSpec = rememberScaledMochiSpring(AmMotion.PressRelease)

    val currentValueProvider by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    val currentOnActiveChanged by rememberUpdatedState(onActiveStateChanged)
    val currentHaptics by rememberUpdatedState(mochiHaptics)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentPressDownSpec by rememberUpdatedState(pressDownSpec)
    val currentPressReleaseSpec by rememberUpdatedState(pressReleaseSpec)

    val activeProgressAnim = remember { Animatable(0f) }
    val overscrollSignedAnim = remember { Animatable(0f) }

    val maxStretchPx = with(density) { maxOverscrollStretch.toPx() }
    val inactiveHeightPx = with(density) { inactiveTrackHeight.toPx() }
    val activeHeightPx = with(density) { activeTrackHeight.toPx() }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(touchTargetHeight)
            .graphicsLayer {
                val expand = activeProgressAnim.value.coerceIn(0f, 1.15f)
                val barScale = if (currentReduceMotion) 1f else lerp(1f, 1.04f, expand)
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
                    var engagedScrub = false
                    var lastBoundaryEdge = 0

                    currentOnActiveChanged?.invoke(true)
                    scope.launch {
                        activeProgressAnim.animateTo(
                            targetValue = 1f,
                            animationSpec = currentPressDownSpec,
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
                                if (!engagedScrub) {
                                    engagedScrub = true
                                    currentHaptics.tapOpen()
                                }
                                totalDragPx += abs(deltaX)
                                rawFraction += deltaX / widthPx
                                val clamped = rawFraction.coerceIn(0f, 1f)
                                val hitBoundaryEdge = when {
                                    clamped == 0f && lastClamped > 0f -> -1
                                    clamped == 1f && lastClamped < 1f -> 1
                                    else -> 0
                                }
                                if (clamped != lastClamped) {
                                    lastClamped = clamped
                                    currentOnValueChange(clamped)
                                }

                                val deformation = if (currentReduceMotion) {
                                    OverscrollDeformation(
                                        stretchPx = 0f,
                                        heightScale = 1f,
                                        edgeDirection = when {
                                            rawFraction < 0f -> -1
                                            rawFraction > 1f -> 1
                                            else -> 0
                                        },
                                    )
                                } else {
                                    RubberBandMath.computeOverscroll(
                                        rawFraction = rawFraction,
                                        trackWidthPx = widthPx,
                                        maxStretchPx = maxStretchPx,
                                    )
                                }

                                val activeEdge = when {
                                    deformation.edgeDirection != 0 -> deformation.edgeDirection
                                    hitBoundaryEdge != 0 -> hitBoundaryEdge
                                    clamped > 0f && clamped < 1f -> 0
                                    else -> lastBoundaryEdge
                                }
                                if (activeEdge != 0 && activeEdge != lastBoundaryEdge) {
                                    lastBoundaryEdge = activeEdge
                                    currentHaptics.tick()
                                } else if (activeEdge == 0) {
                                    lastBoundaryEdge = 0
                                }

                                val targetOverscroll = deformation.stretchPx * deformation.edgeDirection
                                if (overscrollSignedAnim.value != targetOverscroll) {
                                    scope.launch {
                                        overscrollSignedAnim.snapTo(targetOverscroll)
                                    }
                                }
                            }
                        }
                    } finally {
                        currentOnActiveChanged?.invoke(false)
                        if (completedNormally && totalDragPx > 0f) {
                            currentOnFinished?.invoke(lastClamped)
                        }
                        scope.launch {
                            activeProgressAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = currentPressReleaseSpec,
                            )
                        }
                        scope.launch {
                            overscrollSignedAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = currentPressReleaseSpec,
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

        val baseHeight = lerp(inactiveHeightPx, activeHeightPx, activeT.coerceAtMost(1.08f))
        val effectiveHeight = (baseHeight * poissonScale).coerceAtLeast(2.dp.toPx())
        val trackTop = (size.height - effectiveHeight) * 0.5f

        val leftExtend = if (signedStretch < 0f) -stretchAbs else 0f
        val totalWidth = (size.width + stretchAbs).coerceAtLeast(effectiveHeight)

        val corner = CornerRadius(effectiveHeight * 0.5f, effectiveHeight * 0.5f)
        val progressFraction = currentValueProvider().coerceIn(0f, 1f)
        val fillWidth = (totalWidth * progressFraction).coerceIn(0f, totalWidth)

        // Hardware RRect + axis-aligned clipRect eliminates per-frame Path mask generation while
        // keeping the active fill flat-cut inside the outer rounded pill near 0% and 100%.
        val trackAlpha = lerp(0.76f, 0.98f, activeT.coerceIn(0f, 1f))
        val trackTopLeft = Offset(leftExtend, trackTop)
        val trackSize = Size(totalWidth, effectiveHeight)
        drawRoundRect(
            color = inactiveTrackColor.copy(alpha = (inactiveTrackColor.alpha * lerp(1.12f, 1.38f, activeT.coerceIn(0f, 1f))).coerceIn(0f, 0.55f)),
            topLeft = trackTopLeft,
            size = trackSize,
            cornerRadius = corner,
        )
        if (fillWidth > 0.5f) {
            val activeColor = activeTrackColor.copy(alpha = (activeTrackColor.alpha * trackAlpha).coerceIn(0f, 1f))
            if (fillWidth >= totalWidth - 0.5f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = trackTopLeft,
                    size = trackSize,
                    cornerRadius = corner,
                )
            } else {
                clipRect(
                    left = leftExtend,
                    top = trackTop,
                    right = leftExtend + fillWidth,
                    bottom = trackTop + effectiveHeight,
                ) {
                    drawRoundRect(
                        color = activeColor,
                        topLeft = trackTopLeft,
                        size = trackSize,
                        cornerRadius = corner,
                    )
                }
            }
        }
    }
}
