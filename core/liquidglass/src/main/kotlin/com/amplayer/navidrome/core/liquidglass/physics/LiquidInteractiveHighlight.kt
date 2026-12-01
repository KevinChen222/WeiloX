package com.amplayer.navidrome.core.liquidglass.physics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val ReusableHighlightClipPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
}

/**
 * Draws the zero-lag fingertip radial specular glow + directional edge highlight inside [shape].
 *
 * All highlight alphas are driven by [tuning] (including [LiquidPressHighlightTuning.masterBrightnessScale])
 * so interactive press brightness can be calibrated globally in one place. Strokes the true
 * [shape] outline rather than hardcoding pill corner radii, and reuses a thread-local clip [Path]
 * to avoid per-frame allocations.
 */
fun DrawScope.drawLiquidInteractiveHighlight(
    deformation: LiquidDeformation,
    shape: Shape,
    highlightColor: Color = Color.White,
    isLightSurface: Boolean = false,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val intensity = deformation.highlightIntensity
    if (intensity <= 0.005f) return

    val outline = shape.createOutline(size, layoutDirection, this)
    val center = Offset(
        x = deformation.highlightCenterX.coerceIn(0f, size.width),
        y = deformation.highlightCenterY.coerceIn(0f, size.height),
    )
    val radialRadius = (size.minDimension * 1.65f).coerceAtLeast(56f)

    // 0. Unclipped outer liquid-light bloom halo radiating past the fingertip
    val outerHaloRadius = (size.maxDimension * 0.92f).coerceAtLeast(48f)
    val haloCoreAlpha = tuning.scaledAlpha(
        (if (isLightSurface) tuning.outerHaloCoreAlphaLight else tuning.outerHaloCoreAlphaDark) * intensity,
    )
    val haloMidAlpha = tuning.scaledAlpha(
        (if (isLightSurface) tuning.outerHaloMidAlphaLight else tuning.outerHaloMidAlphaDark) * intensity,
    )
    if (haloCoreAlpha > 0.001f) {
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to highlightColor.copy(alpha = haloCoreAlpha),
                0.55f to highlightColor.copy(alpha = haloMidAlpha),
                1.0f to Color.Transparent,
                center = center,
                radius = outerHaloRadius,
            ),
            radius = outerHaloRadius,
            center = center,
            blendMode = BlendMode.Plus,
        )
    }

    fun DrawScope.drawClippedLayers() {
        // 1. Luminous glass lift on press
        val liftAlpha = tuning.scaledAlpha(
            (if (isLightSurface) tuning.surfaceLiftAlphaLight else tuning.surfaceLiftAlphaDark) * intensity,
        )
        if (liftAlpha > 0.001f) {
            drawRect(
                color = highlightColor.copy(alpha = liftAlpha),
                blendMode = BlendMode.Plus,
            )
        }

        // 2. Expanded fingertip radial specular pool locked under compensated touch coordinates
        if (isLightSurface) {
            val coreAlpha = tuning.scaledAlpha(tuning.lightPoolCoreAlpha * intensity)
            val midAlpha = tuning.scaledAlpha(tuning.lightPoolMidAlpha * intensity)
            val outerAlpha = tuning.scaledAlpha(tuning.lightPoolOuterAlpha * intensity)
            if (coreAlpha > 0.001f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.White.copy(alpha = coreAlpha),
                        0.42f to Color(0xFFD8ECFF).copy(alpha = midAlpha),
                        0.78f to Color(0xFF9AC8FF).copy(alpha = outerAlpha),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radialRadius,
                    ),
                    radius = radialRadius,
                    center = center,
                    blendMode = BlendMode.SrcOver,
                )
            }
            val plusCore = tuning.scaledAlpha(tuning.lightPoolPlusCoreAlpha * intensity)
            val plusMid = tuning.scaledAlpha(tuning.lightPoolPlusMidAlpha * intensity)
            if (plusCore > 0.001f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.White.copy(alpha = plusCore),
                        0.52f to Color.White.copy(alpha = plusMid),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radialRadius * 0.80f,
                    ),
                    radius = radialRadius * 0.80f,
                    center = center,
                    blendMode = BlendMode.Plus,
                )
            }
        } else {
            val coreAlpha = tuning.scaledAlpha(tuning.darkPoolCoreAlpha * intensity)
            val midAlpha = tuning.scaledAlpha(tuning.darkPoolMidAlpha * intensity)
            val outerAlpha = tuning.scaledAlpha(tuning.darkPoolOuterAlpha * intensity)
            if (coreAlpha > 0.001f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to highlightColor.copy(alpha = coreAlpha),
                        0.40f to highlightColor.copy(alpha = midAlpha),
                        0.78f to highlightColor.copy(alpha = outerAlpha),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radialRadius,
                    ),
                    radius = radialRadius,
                    center = center,
                    blendMode = BlendMode.Plus,
                )
            }
        }

        // 3. Directional edge specular rim oriented toward drag/touch vector (honoring actual shape outline)
        val angleRad = deformation.highlightAngleDeg * (PI / 180.0)
        val dx = cos(angleRad).toFloat()
        val dy = sin(angleRad).toFloat()
        val halfW = size.width * 0.5f
        val halfH = size.height * 0.5f
        val edgeStart = Offset(halfW + dx * halfW, halfH + dy * halfH)
        val edgeEnd = Offset(halfW - dx * halfW, halfH - dy * halfH)

        val boost = deformation.edgeBoost
        val rimPeakAlpha = tuning.scaledAlpha(
            lerp(
                if (isLightSurface) tuning.rimBaseAlphaLight else tuning.rimBaseAlphaDark,
                if (isLightSurface) tuning.rimPeakAlphaLight else tuning.rimPeakAlphaDark,
                boost,
            ) * intensity,
        )
        if (rimPeakAlpha > 0.001f) {
            val rimMidAlpha = rimPeakAlpha * 0.40f
            drawOutline(
                outline = outline,
                brush = Brush.linearGradient(
                    0.0f to highlightColor.copy(alpha = rimPeakAlpha),
                    0.42f to highlightColor.copy(alpha = rimMidAlpha),
                    1.0f to Color.Transparent,
                    start = edgeStart,
                    end = edgeEnd,
                ),
                style = Stroke(width = lerp(1.0.dp.toPx(), 1.9.dp.toPx(), boost)),
                blendMode = BlendMode.Plus,
            )
        }
    }

    when (outline) {
        is Outline.Rectangle -> {
            clipRect(
                left = outline.rect.left,
                top = outline.rect.top,
                right = outline.rect.right,
                bottom = outline.rect.bottom,
            ) {
                drawClippedLayers()
            }
        }

        else -> {
            val path = (ReusableHighlightClipPath.get() ?: Path()).apply {
                rewind()
                addOutline(outline)
            }
            clipPath(path) {
                drawClippedLayers()
            }
        }
    }
}

/**
 * Draws a dual-contrast adaptive contour (subtle outer dark edge + luminous top-lit inner
 * specular rim) along [shape]'s true outline so glass buttons remain crisp over both bright white
 * and pitch-black backgrounds.
 */
fun DrawScope.drawDualContrastGlassContour(
    shape: Shape,
    isLightSurface: Boolean,
    edgeBoost: Float,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val outline = shape.createOutline(size, layoutDirection, this)
    val clampedBoost = edgeBoost.coerceIn(0f, 1f)

    val darkStrokeAlpha = if (isLightSurface) tuning.contourDarkAlphaLight else tuning.contourDarkAlphaDark
    drawOutline(
        outline = outline,
        color = Color.Black.copy(alpha = darkStrokeAlpha.coerceIn(0f, 1f)),
        style = Stroke(width = 0.75.dp.toPx()),
    )

    val topWhiteAlpha = tuning.scaledAlpha(
        lerp(
            if (isLightSurface) tuning.contourWhiteTopBaseLight else tuning.contourWhiteTopBaseDark,
            if (isLightSurface) tuning.contourWhiteTopPeakLight else tuning.contourWhiteTopPeakDark,
            clampedBoost,
        ),
    )
    val bottomWhiteAlpha = tuning.scaledAlpha(
        lerp(
            if (isLightSurface) tuning.contourWhiteBottomBaseLight else tuning.contourWhiteBottomBaseDark,
            if (isLightSurface) tuning.contourWhiteBottomPeakLight else tuning.contourWhiteBottomPeakDark,
            clampedBoost,
        ),
    )
    if (topWhiteAlpha > 0.001f || bottomWhiteAlpha > 0.001f) {
        drawOutline(
            outline = outline,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = topWhiteAlpha),
                    Color.White.copy(alpha = bottomWhiteAlpha),
                ),
            ),
            style = Stroke(width = lerp(0.55.dp.toPx(), 0.85.dp.toPx(), clampedBoost)),
        )
    }
}
