package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.anim.mochiReduceMotion

/** Volume threshold below which the speaker is treated as muted (`Volume.ca` contract). */
internal const val AM_VOLUME_MUTE_THRESHOLD: Float = 0.001f

/** Normalized `Volume.ca` wave activation ramp boundaries. */
internal const val AM_VOLUME_LOW_WAVE_START: Float = 0.01f
internal const val AM_VOLUME_LOW_WAVE_END: Float = 0.25f
internal const val AM_VOLUME_MID_WAVE_START: Float = 0.25f
internal const val AM_VOLUME_MID_WAVE_END: Float = 0.60f
internal const val AM_VOLUME_HIGH_WAVE_START: Float = 0.60f
internal const val AM_VOLUME_HIGH_WAVE_END: Float = 0.92f

/** Minimum wave opacity floor so the high-volume speaker stays unmistakably distinct at all volumes. */
internal const val AM_VOLUME_WAVE_ALPHA_FLOOR: Float = 0.34f

/** Subtle radial breathing range applied to each concentric wave arc. */
internal const val AM_VOLUME_WAVE_SCALE_MIN: Float = 0.92f
internal const val AM_VOLUME_WAVE_SCALE_MAX: Float = 1.0f

/** Tight-cropped viewports sharing an identical 18-unit height so low and high speakers match 1:1. */
internal const val AM_VOLUME_VIEWPORT_HEIGHT: Float = 18f
internal const val AM_VOLUME_LOW_VIEWPORT_WIDTH: Float = 14f
internal const val AM_VOLUME_HIGH_VIEWPORT_WIDTH: Float = 24f

internal const val AM_VOLUME_LOW_SPEAKER_ORIGIN_X: Float = 1.9f
internal const val AM_VOLUME_HIGH_SPEAKER_ORIGIN_X: Float = 0.8f
internal const val AM_VOLUME_SPEAKER_WIDTH: Float = 10.2f
internal const val AM_VOLUME_SPEAKER_TOP_Y: Float = 2.7f
internal const val AM_VOLUME_SPEAKER_BOTTOM_Y: Float = 15.3f
private const val SPEAKER_CENTER_Y: Float = 9.0f

private const val MUTE_STRIKE_WIDTH: Float = 1.95f
private const val MUTE_STRIKE_HALF_LENGTH: Float = 6.4f
private const val MUTE_STRIKE_ANGLE_DEG: Float = 45f
private const val MUTE_STRIKE_CENTER_X: Float = 7.0f
private const val MUTE_STRIKE_CENTER_Y: Float = SPEAKER_CENTER_Y

internal const val AM_VOLUME_WAVE_CENTER_X: Float = 11.8f
private const val WAVE_CENTER_Y: Float = SPEAKER_CENTER_Y
internal const val AM_VOLUME_WAVE_STROKE_WIDTH: Float = 1.95f
private const val WAVE_SWEEP_DEG: Float = 88f
internal val AM_VOLUME_WAVE_RADII: FloatArray = floatArrayOf(2.85f, 5.45f, 8.05f)
private val WAVE_STROKE: Stroke = Stroke(width = AM_VOLUME_WAVE_STROKE_WIDTH, cap = StrokeCap.Round)

@Immutable
internal data class AmVolumeGlyphTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
)

/**
 * Computes uniform aspect-preserving glyph placement inside a [canvasWidth] × [canvasHeight] box
 * for a [viewportWidth] × [viewportHeight] speaker glyph so low and high icons render with equal
 * optical height and crisp centering.
 */
internal fun computeAmVolumeGlyphTransform(
    canvasWidth: Float,
    canvasHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float = AM_VOLUME_VIEWPORT_HEIGHT,
): AmVolumeGlyphTransform {
    val safeW = if (canvasWidth.isFinite() && canvasWidth > 0f) canvasWidth else 0f
    val safeH = if (canvasHeight.isFinite() && canvasHeight > 0f) canvasHeight else 0f
    val safeVw = if (viewportWidth.isFinite() && viewportWidth > 0f) viewportWidth else 1f
    val safeVh = if (viewportHeight.isFinite() && viewportHeight > 0f) viewportHeight else 1f
    val scale = minOf(safeW / safeVw, safeH / safeVh)
    val offsetX = (safeW - safeVw * scale) * 0.5f
    val offsetY = (safeH - safeVh * scale) * 0.5f
    return AmVolumeGlyphTransform(scale = scale, offsetX = offsetX, offsetY = offsetY)
}

/**
 * Pure draw-state snapshot for the Apple speaker icon's progressive sound waves.
 *
 * Alphas follow `Volume.ca`'s `low-wave`, `mid-wave`, and `high-wave` opacity tracks:
 * `low` ramps across `0.01..0.25`, `mid` across `0.25..0.60`, and `high` across `0.60..0.92`.
 * [muteStrikeProgress] flips to `1f` at/below [AM_VOLUME_MUTE_THRESHOLD] (and for non-finite
 * input) so the strike draws fully across the speaker cone.
 */
@Immutable
data class AmVolumeWaveState(
    val lowWaveAlpha: Float,
    val midWaveAlpha: Float,
    val highWaveAlpha: Float,
    val muteStrikeProgress: Float,
)

private val MUTED_VOLUME_WAVE_STATE = AmVolumeWaveState(
    lowWaveAlpha = 0f,
    midWaveAlpha = 0f,
    highWaveAlpha = 0f,
    muteStrikeProgress = 1f,
)

/** Resolves the wave alphas and mute strike progress for a normalized [volumeLevel]. */
fun resolveAmVolumeWaveState(volumeLevel: Float): AmVolumeWaveState {
    if (!volumeLevel.isFinite() || volumeLevel <= AM_VOLUME_MUTE_THRESHOLD) {
        return MUTED_VOLUME_WAVE_STATE
    }
    val clamped = volumeLevel.coerceIn(0f, 1f)
    return AmVolumeWaveState(
        lowWaveAlpha = waveRamp(clamped, AM_VOLUME_LOW_WAVE_START, AM_VOLUME_LOW_WAVE_END),
        midWaveAlpha = waveRamp(clamped, AM_VOLUME_MID_WAVE_START, AM_VOLUME_MID_WAVE_END),
        highWaveAlpha = waveRamp(clamped, AM_VOLUME_HIGH_WAVE_START, AM_VOLUME_HIGH_WAVE_END),
        muteStrikeProgress = 0f,
    )
}

private fun waveRamp(volume: Float, start: Float, end: Float): Float {
    if (end <= start) return if (volume >= end) 1f else 0f
    return ((volume - start) / (end - start)).coerceIn(0f, 1f)
}

/**
 * Clean Apple speaker cone with an animated 130-degree mute strike.
 *
 * The strike's spring progress is driven from the threshold flip only, while [volumeProvider]
 * is sampled exclusively inside [Canvas] so slider drags trigger **0** recompositions.
 */
@Composable
fun AmVolumeLowIcon(
    volumeProvider: () -> Float,
    tint: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val providerState = rememberUpdatedState(volumeProvider)
    val reduceMotion = mochiReduceMotion()
    val strikeProgress = remember {
        val initialVolume = volumeProvider()
        val initialMuted = !initialVolume.isFinite() || initialVolume <= AM_VOLUME_MUTE_THRESHOLD
        Animatable(if (initialMuted) 1f else 0f)
    }

    LaunchedEffect(reduceMotion) {
        snapshotFlow {
            val volume = providerState.value()
            !volume.isFinite() || volume <= AM_VOLUME_MUTE_THRESHOLD
        }
            .distinctUntilChanged()
            .collect { muted ->
                val target = if (muted) 1f else 0f
                if (strikeProgress.value != target) {
                    strikeProgress.animateTo(
                        targetValue = target,
                        animationSpec = if (reduceMotion) snap() else AmMotion.AppleSnapInSpring,
                    )
                }
            }
    }

    val speakerPath = remember { appleSpeakerPath(AM_VOLUME_LOW_SPEAKER_ORIGIN_X) }
    Canvas(modifier = modifier.volumeIconSemantics(contentDescription)) {
        val transform = computeAmVolumeGlyphTransform(
            canvasWidth = size.width,
            canvasHeight = size.height,
            viewportWidth = AM_VOLUME_LOW_VIEWPORT_WIDTH,
        )
        withTransform({
            translate(left = transform.offsetX, top = transform.offsetY)
            scale(scaleX = transform.scale, scaleY = transform.scale, pivot = Offset.Zero)
        }) {
            drawPath(path = speakerPath, color = tint)

            val progress = strikeProgress.value.coerceIn(0f, 1f)
            if (progress > 0.001f) {
                val radians = (MUTE_STRIKE_ANGLE_DEG * PI / 180.0).toFloat()
                val dirX = cos(radians)
                val dirY = sin(radians)
                val center = Offset(MUTE_STRIKE_CENTER_X, MUTE_STRIKE_CENTER_Y)
                val start = center - Offset(dirX, dirY) * MUTE_STRIKE_HALF_LENGTH
                val end = start + Offset(dirX, dirY) * (MUTE_STRIKE_HALF_LENGTH * 2f) * progress
                drawLine(
                    color = tint,
                    start = start,
                    end = end,
                    strokeWidth = MUTE_STRIKE_WIDTH,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/**
 * Clean Apple speaker cone with 3 concentric rounded-cap waves whose alpha and radial scale
 * breathe with [volumeProvider], read strictly in the draw phase.
 */
@Composable
fun AmVolumeHighIcon(
    volumeProvider: () -> Float,
    tint: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val speakerPath = remember { appleSpeakerPath(AM_VOLUME_HIGH_SPEAKER_ORIGIN_X) }
    Canvas(modifier = modifier.volumeIconSemantics(contentDescription)) {
        val rawVolume = volumeProvider()
        val isMuted = !rawVolume.isFinite() || rawVolume <= AM_VOLUME_MUTE_THRESHOLD
        val clamped = if (isMuted) 0f else rawVolume.coerceIn(0f, 1f)
        val lowAlpha = if (isMuted) 0f else waveRamp(clamped, AM_VOLUME_LOW_WAVE_START, AM_VOLUME_LOW_WAVE_END)
        val midAlpha = if (isMuted) 0f else waveRamp(clamped, AM_VOLUME_MID_WAVE_START, AM_VOLUME_MID_WAVE_END)
        val highAlpha = if (isMuted) 0f else waveRamp(clamped, AM_VOLUME_HIGH_WAVE_START, AM_VOLUME_HIGH_WAVE_END)
        val transform = computeAmVolumeGlyphTransform(
            canvasWidth = size.width,
            canvasHeight = size.height,
            viewportWidth = AM_VOLUME_HIGH_VIEWPORT_WIDTH,
        )
        withTransform({
            translate(left = transform.offsetX, top = transform.offsetY)
            scale(scaleX = transform.scale, scaleY = transform.scale, pivot = Offset.Zero)
        }) {
            drawPath(path = speakerPath, color = tint)
            drawVolumeWave(radiusIndex = 0, waveAlpha = lowAlpha, tint = tint)
            drawVolumeWave(radiusIndex = 1, waveAlpha = midAlpha, tint = tint)
            drawVolumeWave(radiusIndex = 2, waveAlpha = highAlpha, tint = tint)
        }
    }
}

private fun DrawScope.drawVolumeWave(radiusIndex: Int, waveAlpha: Float, tint: Color) {
    val alpha = AM_VOLUME_WAVE_ALPHA_FLOOR +
        (1f - AM_VOLUME_WAVE_ALPHA_FLOOR) * waveAlpha.coerceIn(0f, 1f)
    val scale = AM_VOLUME_WAVE_SCALE_MIN +
        (AM_VOLUME_WAVE_SCALE_MAX - AM_VOLUME_WAVE_SCALE_MIN) * waveAlpha.coerceIn(0f, 1f)
    val radius = AM_VOLUME_WAVE_RADII[radiusIndex] * scale
    drawArc(
        color = tint.copy(alpha = tint.alpha * alpha),
        startAngle = -WAVE_SWEEP_DEG * 0.5f,
        sweepAngle = WAVE_SWEEP_DEG,
        useCenter = false,
        topLeft = Offset(AM_VOLUME_WAVE_CENTER_X - radius, WAVE_CENTER_Y - radius),
        size = Size(radius * 2f, radius * 2f),
        style = WAVE_STROKE,
    )
}

/**
 * Tight-cropped filled Apple speaker cone silhouette (`width = 10.2`, `height = 12.6`, centered at
 * `y = 9.0` inside the 18-unit viewport) shared 1:1 by [AmVolumeLowIcon] and [AmVolumeHighIcon].
 */
private fun appleSpeakerPath(originX: Float): Path = Path().apply {
    val cornerR = 1.55f
    val bodyTop = 6.25f
    val bodyBottom = 11.75f
    val bodyRight = originX + 4.05f
    val coneRight = originX + AM_VOLUME_SPEAKER_WIDTH
    moveTo(originX + cornerR, bodyTop)
    lineTo(bodyRight, bodyTop)
    lineTo(originX + 8.45f, AM_VOLUME_SPEAKER_TOP_Y + 0.15f)
    cubicTo(
        originX + 9.25f,
        AM_VOLUME_SPEAKER_TOP_Y - 0.35f,
        coneRight,
        AM_VOLUME_SPEAKER_TOP_Y + 0.18f,
        coneRight,
        AM_VOLUME_SPEAKER_TOP_Y + 1.15f,
    )
    lineTo(coneRight, AM_VOLUME_SPEAKER_BOTTOM_Y - 1.15f)
    cubicTo(
        coneRight,
        AM_VOLUME_SPEAKER_BOTTOM_Y - 0.18f,
        originX + 9.25f,
        AM_VOLUME_SPEAKER_BOTTOM_Y + 0.35f,
        originX + 8.45f,
        AM_VOLUME_SPEAKER_BOTTOM_Y - 0.15f,
    )
    lineTo(bodyRight, bodyBottom)
    lineTo(originX + cornerR, bodyBottom)
    arcTo(
        rect = Rect(
            left = originX,
            top = bodyBottom - cornerR * 2f,
            right = originX + cornerR * 2f,
            bottom = bodyBottom,
        ),
        startAngleDegrees = 90f,
        sweepAngleDegrees = 90f,
        forceMoveTo = false,
    )
    lineTo(originX, bodyTop + cornerR)
    arcTo(
        rect = Rect(
            left = originX,
            top = bodyTop,
            right = originX + cornerR * 2f,
            bottom = bodyTop + cornerR * 2f,
        ),
        startAngleDegrees = 180f,
        sweepAngleDegrees = 90f,
        forceMoveTo = false,
    )
    close()
}

private fun Modifier.volumeIconSemantics(contentDescription: String?): Modifier =
    if (contentDescription == null) {
        this
    } else {
        semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        }
    }
