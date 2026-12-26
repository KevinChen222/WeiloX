package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Normalized top/bottom uniform-margin trim fractions (`[0f, 0.18f]` each) detected from video frames. */
@Immutable
data class VideoEdgeMargins(
    val trimTopFraction: Float = 0f,
    val trimBottomFraction: Float = 0f,
) {
    val sanitizedTop: Float
        get() = if (trimTopFraction.isFinite()) trimTopFraction.coerceIn(0f, AnimatedArtworkTopBorderDetector.MAX_TRIM_FRACTION) else 0f

    val sanitizedBottom: Float
        get() = if (trimBottomFraction.isFinite()) trimBottomFraction.coerceIn(0f, AnimatedArtworkTopBorderDetector.MAX_TRIM_FRACTION) else 0f

    val hasTrim: Boolean
        get() = sanitizedTop > 0.0005f || sanitizedBottom > 0.0005f
}

/** Aspect-preserving center-crop transform: `setScale(scaleX, scaleY, W/2, H/2)` + `postTranslate(0, translateYPx)`. */
@Immutable
data class TrimmedCenterCropTransform(val scaleX: Float, val scaleY: Float, val translateYPx: Float)

/**
 * Pure-Kotlin detector for baked-in uniform horizontal margin strips (Polaroid/letterbox bars) and
 * exact aspect-preserving overscan math shared by live `TextureView` and frozen/poster frames.
 */
object AnimatedArtworkTopBorderDetector {
    const val MAX_TRIM_FRACTION: Float = 0.18f
    const val AA_BLEED_FRACTION: Float = 0.006f
    const val SHARP_RGB_STEP_THRESHOLD: Float = 36f
    private const val MIN_BORDER_FRACTION: Float = 0.008f
    private const val MAX_ROW_MAD: Float = 10f
    private const val MAX_ANCHOR_DRIFT: Float = 14f
    private const val HORIZONTAL_INSET_FRACTION: Float = 0.08f

    /**
     * Detects uniform low-variance horizontal strips at top/bottom separated from the interior by
     * a sharp RGB step (`>= 36`), capped `<= 0.18f` per side (+ `0.006f` AA bleed). Smooth
     * gradients, skies, solid-color covers, and textured photographs cleanly return `0f`.
     */
    fun detectUniformVideoEdgeMargins(pixels: IntArray, width: Int, height: Int): VideoEdgeMargins {
        if (width < 8 || height < 8 || pixels.size < width * height) return VideoEdgeMargins()
        val xStart = (width * HORIZONTAL_INSET_FRACTION).toInt().coerceIn(0, width - 2)
        val xEnd = (width - xStart).coerceAtLeast(xStart + 1)
        val xStep = max(1, (xEnd - xStart) / 64)
        return VideoEdgeMargins(
            trimTopFraction = detectEdgeStrip(pixels, width, height, xStart, xEnd, xStep, fromTop = true),
            trimBottomFraction = detectEdgeStrip(pixels, width, height, xStart, xEnd, xStep, fromTop = false),
        )
    }

    /**
     * Computes exact aspect-preserving `(scaleX, scaleY, translateYPx)` proving:
     * `scaleX / scaleY == videoRatio / viewRatio`, `scaleX >= 1f`, `y'(trimTop) <= 0f`, and
     * `y'(1 - trimBottom) >= viewHeight`.
     */
    fun computeTrimmedCenterCropTransform(
        viewWidth: Int,
        viewHeight: Int,
        videoAspectRatio: Float?,
        margins: VideoEdgeMargins = VideoEdgeMargins(),
    ): TrimmedCenterCropTransform {
        if (viewWidth <= 0 || viewHeight <= 0) return TrimmedCenterCropTransform(1f, 1f, 0f)
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        val videoRatio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f } ?: viewRatio
        val trimTop = margins.sanitizedTop
        val trimBottom = margins.sanitizedBottom
        val visibleFraction = (1f - trimTop - trimBottom).coerceAtLeast(0.50f)
        if (!margins.hasTrim && abs(videoRatio - viewRatio) < 0.005f) return TrimmedCenterCropTransform(1f, 1f, 0f)
        val ratioFactor = videoRatio / viewRatio
        val sy = max(1f / visibleFraction, 1f / ratioFactor)
        val sx = sy * ratioFactor
        val translateY = -viewHeight.toFloat() * ((trimTop - trimBottom) * 0.5f) * sy
        return TrimmedCenterCropTransform(sx, sy, if (abs(translateY) < 0.001f) 0f else translateY)
    }

    private fun detectEdgeStrip(
        pixels: IntArray, width: Int, height: Int, xStart: Int, xEnd: Int, xStep: Int, fromTop: Boolean,
    ): Float {
        val maxScanRows = ceil(height * MAX_TRIM_FRACTION).toInt().coerceIn(1, height / 3)
        val anchor = measureRow(pixels, width, if (fromTop) 0 else height - 1, xStart, xEnd, xStep)
        if (anchor.mad > MAX_ROW_MAD) return 0f
        var stripRows = 1; var lastRow = anchor
        while (stripRows < maxScanRows) {
            val stats = measureRow(pixels, width, if (fromTop) stripRows else height - 1 - stripRows, xStart, xEnd, xStep)
            if (stats.mad > MAX_ROW_MAD || rgbDistance(stats, anchor) > MAX_ANCHOR_DRIFT) break
            lastRow = stats; stripRows++
        }
        val minRows = if (height >= 64) max(2, (height * MIN_BORDER_FRACTION).toInt()) else 1
        if (stripRows < minRows) return 0f
        if (stripRows >= maxScanRows) {
            val beyondY = if (fromTop) stripRows else height - 1 - stripRows
            if (beyondY in 0 until height) {
                val beyond = measureRow(pixels, width, beyondY, xStart, xEnd, xStep)
                if (beyond.mad <= MAX_ROW_MAD && rgbDistance(beyond, anchor) <= MAX_ANCHOR_DRIFT) return 0f
            }
        }
        val probeStart = stripRows + if (height >= 120) 1 else 0; val probeRows = (height / 40).coerceIn(2, 8)
        if (measureBandStep(pixels, width, height, xStart, xEnd, xStep, probeStart, probeRows, fromTop, anchor) < SHARP_RGB_STEP_THRESHOLD ||
            measureBandStep(pixels, width, height, xStart, xEnd, xStep, probeStart, probeRows, fromTop, lastRow) < SHARP_RGB_STEP_THRESHOLD
        ) return 0f
        val rawFraction = stripRows.toFloat() / height.toFloat()
        return if (rawFraction < MIN_BORDER_FRACTION) 0f else (rawFraction + AA_BLEED_FRACTION).coerceIn(0f, MAX_TRIM_FRACTION)
    }

    private data class RowStats(val r: Float, val g: Float, val b: Float, val mad: Float)

    private fun measureRow(pixels: IntArray, width: Int, y: Int, xStart: Int, xEnd: Int, xStep: Int): RowStats {
        val rowOffset = y * width
        var sumR = 0f; var sumG = 0f; var sumB = 0f; var count = 0
        var x = xStart
        while (x < xEnd) {
            val argb = pixels[rowOffset + x]
            sumR += ((argb ushr 16) and 0xFF); sumG += ((argb ushr 8) and 0xFF); sumB += (argb and 0xFF)
            count++; x += xStep
        }
        if (count == 0) return RowStats(0f, 0f, 0f, 255f)
        val meanR = sumR / count; val meanG = sumG / count; val meanB = sumB / count
        var devSum = 0f; x = xStart
        while (x < xEnd) {
            val argb = pixels[rowOffset + x]
            devSum += (abs(((argb ushr 16) and 0xFF) - meanR) + abs(((argb ushr 8) and 0xFF) - meanG) + abs((argb and 0xFF) - meanB)) / 3f
            x += xStep
        }
        return RowStats(meanR, meanG, meanB, devSum / count)
    }

    private fun measureBandStep(
        pixels: IntArray, width: Int, height: Int, xStart: Int, xEnd: Int, xStep: Int,
        startOffset: Int, count: Int, fromTop: Boolean, ref: RowStats,
    ): Float {
        var sumDist = 0f; var n = 0
        val limit = min(startOffset + count, height)
        for (offset in startOffset until limit) {
            val y = if (fromTop) offset else height - 1 - offset
            if (y !in 0 until height) break
            val rowOffset = y * width; var x = xStart
            while (x < xEnd) {
                val argb = pixels[rowOffset + x]
                val dr = ((argb ushr 16) and 0xFF) - ref.r
                val dg = ((argb ushr 8) and 0xFF) - ref.g
                val db = (argb and 0xFF) - ref.b
                sumDist += sqrt(dr * dr + dg * dg + db * db)
                n++; x += xStep
            }
        }
        return if (n == 0) 0f else sumDist / n
    }

    private fun rgbDistance(a: RowStats, b: RowStats): Float =
        sqrt((a.r - b.r) * (a.r - b.r) + (a.g - b.g) * (a.g - b.g) + (a.b - b.b) * (a.b - b.b))
}
