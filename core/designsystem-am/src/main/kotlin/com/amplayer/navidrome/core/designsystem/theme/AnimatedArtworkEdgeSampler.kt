package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Effective non-letterboxed pixel rectangle `[left, right)` × `[top, bottom)` inside a frame. */
@Immutable
data class ArtworkContentBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

/**
 * Seam-adjacent edge colors extracted from an artwork frame after stripping transparent or
 * letterbox margins and rejecting luminance outliers.
 */
@Immutable
data class AnimatedArtworkEdgeSample(
    val contentBounds: ArtworkContentBounds,
    val topEdgeColor: Color,
    val bottomEdgeColor: Color,
    val bottomLeftColor: Color,
    val bottomRightColor: Color,
    val leftEdgeColor: Color,
    val rightEdgeColor: Color,
    val overallMoodColor: Color,
    val hasHorizontalHueSplit: Boolean,
    val isAchromatic: Boolean,
    val bottomLuminance: Float,
    val topLuminance: Float = HctColorMath.relativeLuminance(topEdgeColor).toFloat(),
)

/** A normalized vertical gradient stop (`fraction ∈ [0, 1]`) and RGBA color. */
@Immutable
data class MeltGradientStop(
    val fraction: Float,
    val color: Color,
)

/**
 * Album Detail animated melt profile calibrated to Issue #12 F000:
 * - `0%..35%`: full artwork clarity (no veil over title logo or upper subject),
 * - `35%..63%`: smooth rapid melt across the subject's lower edge and title/action area,
 * - `63%..100%`: solid hue-preserving backdrop (`~#292929` on achromatic covers) behind description & tracklist.
 */
@Immutable
data class AlbumDetailMeltGradientSpec(
    val centerStops: List<MeltGradientStop>,
    val leftSideStops: List<MeltGradientStop>,
    val rightSideStops: List<MeltGradientStop>,
    val stableBackdropColor: Color,
    val isLightBackdrop: Boolean,
    val primaryInk: Color,
    val secondaryInk: Color,
    val hasHorizontalHueSplit: Boolean,
)

/**
 * Full-screen Now Playing animated melt profile calibrated to Issue #12 F340:
 * - `0%..16%`: soft top-edge darkening behind status bar & sheet drag handle,
 * - `18%..38%`: bright clear hero preserving artwork lighting and foot shadow,
 * - `42%..100%`: continuous full-screen melt extending all the way behind title, scrubber,
 *   transport controls, volume bar, and bottom dock (no extra card box or hard cutoff).
 */
@Immutable
data class NowPlayingMeltGradientSpec(
    val topScrimStops: List<MeltGradientStop>,
    val centerStops: List<MeltGradientStop>,
    val leftSideStops: List<MeltGradientStop>,
    val rightSideStops: List<MeltGradientStop>,
    val bottomAnchorColor: Color,
    val titleInk: Color,
    val subtitleInk: Color,
    val topHandleInk: Color,
    val hasHorizontalHueSplit: Boolean,
    val midBridgeColor: Color = bottomAnchorColor,
    val leftBottomColor: Color = bottomAnchorColor,
    val rightBottomColor: Color = bottomAnchorColor,
)

/**
 * Pure-Kotlin seam-aware edge sampler and melt-gradient builder (0 Media3 dependencies).
 *
 * Unlike whole-image averaging (which creates muddy gray rings around white-background / dark-subject
 * covers), sampling trimmed-mean seam strips inside detected content bounds preserves background
 * purity, protects horizontal split-tone hues, and builds distinct F000 vs F340 page profiles.
 */
object AnimatedArtworkEdgeSampler {
    const val FEATHER_BOTTOM_FRACTION: Float = 0.26f
    private const val TOP_SCRIM_BASE_PEAK_ALPHA: Float = 0.28f
    private const val TOP_SCRIM_WHITE_PEAK_ALPHA: Float = 0.36f
    private const val MAX_MARGIN_TRIM_FRACTION: Float = 0.22f
    private const val MARGIN_PIXEL_RATIO_THRESHOLD: Float = 0.92f
    private const val BLACK_BAR_CHANNEL_MAX: Int = 12
    private const val BLACK_BAR_INTERIOR_LUMINANCE_DELTA: Double = 0.04
    private const val ACHROMATIC_CHROMA_MAX: Double = 10.0
    private const val HORIZONTAL_SPLIT_HUE_MIN_DEG: Double = 24.0
    private const val HORIZONTAL_SPLIT_CHROMA_MIN: Double = 14.0

    fun detectContentBounds(pixels: IntArray, width: Int, height: Int): ArtworkContentBounds {
        if (pixels.isEmpty() || width <= 0 || height <= 0 || pixels.size < width * height) {
            return ArtworkContentBounds(0, 0, max(width, 1), max(height, 1))
        }
        val maxTrimY = (height * MAX_MARGIN_TRIM_FRACTION).toInt().coerceAtMost((height - 4).coerceAtLeast(0) / 2)
        val maxTrimX = (width * MAX_MARGIN_TRIM_FRACTION).toInt().coerceAtMost((width - 4).coerceAtLeast(0) / 2)

        val interiorLum = sampleMeanLuminance(
            pixels, width,
            left = maxTrimX, top = maxTrimY,
            right = (width - maxTrimX).coerceAtLeast(maxTrimX + 1),
            bottom = (height - maxTrimY).coerceAtLeast(maxTrimY + 1),
        )
        val allowBlackBarTrim = interiorLum >= BLACK_BAR_INTERIOR_LUMINANCE_DELTA

        var top = 0
        while (top < maxTrimY && isMarginRow(pixels, width, top, allowBlackBarTrim)) top++

        var bottom = height
        while (height - bottom < maxTrimY && bottom > top + 4 && isMarginRow(pixels, width, bottom - 1, allowBlackBarTrim)) {
            bottom--
        }

        var left = 0
        while (left < maxTrimX && isMarginCol(pixels, width, left, top, bottom, allowBlackBarTrim)) left++

        var right = width
        while (width - right < maxTrimX && right > left + 4 && isMarginCol(pixels, width, right - 1, top, bottom, allowBlackBarTrim)) {
            right--
        }

        return ArtworkContentBounds(left = left, top = top, right = right, bottom = bottom)
    }

    fun sampleEdges(pixels: IntArray, width: Int, height: Int): AnimatedArtworkEdgeSample {
        if (pixels.isEmpty() || width <= 0 || height <= 0 || pixels.size < width * height) {
            return defaultSample()
        }
        val bounds = detectContentBounds(pixels, width, height)
        val bw = bounds.width
        val bh = bounds.height

        val topStripH = max(1, (bh * 0.08f).toInt())
        val bottomStripH = max(1, (bh * 0.12f).toInt())
        val sideStripW = max(1, (bw * 0.08f).toInt())
        val sideTop = bounds.top + (bh * 0.15f).toInt()
        val sideBottom = (bounds.bottom - (bh * 0.15f).toInt()).coerceAtLeast(sideTop + 1)
        val bottomTop = (bounds.bottom - bottomStripH).coerceAtLeast(bounds.top)
        val thirdW = max(1, bw / 3)

        val topColor = sampleTrimmedStripColor(pixels, width, bounds.left, bounds.top, bounds.right, bounds.top + topStripH)
        val bottomColor = sampleTrimmedStripColor(pixels, width, bounds.left, bottomTop, bounds.right, bounds.bottom)
        val bottomLeft = sampleTrimmedStripColor(pixels, width, bounds.left, bottomTop, (bounds.left + thirdW).coerceAtMost(bounds.right), bounds.bottom)
        val bottomRight = sampleTrimmedStripColor(pixels, width, (bounds.right - thirdW).coerceAtLeast(bounds.left), bottomTop, bounds.right, bounds.bottom)
        val leftColor = sampleTrimmedStripColor(pixels, width, bounds.left, sideTop, (bounds.left + sideStripW).coerceAtMost(bounds.right), sideBottom)
        val rightColor = sampleTrimmedStripColor(pixels, width, (bounds.right - sideStripW).coerceAtLeast(bounds.left), sideTop, bounds.right, sideBottom)
        val overallColor = sampleTrimmedStripColor(pixels, width, bounds.left, bounds.top, bounds.right, bounds.bottom, stride = max(1, min(bw, bh) / 24))

        val leftHct = HctColorMath.argbToHct(leftColor.toArgb())
        val rightHct = HctColorMath.argbToHct(rightColor.toArgb())
        val bottomHct = HctColorMath.argbToHct(bottomColor.toArgb())
        val overallHct = HctColorMath.argbToHct(overallColor.toArgb())

        val maxEdgeChroma = max(max(leftHct.chroma, rightHct.chroma), max(bottomHct.chroma, overallHct.chroma))
        val isAchromatic = maxEdgeChroma < ACHROMATIC_CHROMA_MAX
        val hasSplit = !isAchromatic &&
            max(leftHct.chroma, rightHct.chroma) >= HORIZONTAL_SPLIT_CHROMA_MIN &&
            HctColorMath.hueDistance(leftHct.hue, rightHct.hue) >= HORIZONTAL_SPLIT_HUE_MIN_DEG

        return AnimatedArtworkEdgeSample(
            contentBounds = bounds,
            topEdgeColor = topColor,
            bottomEdgeColor = bottomColor,
            bottomLeftColor = bottomLeft,
            bottomRightColor = bottomRight,
            leftEdgeColor = leftColor,
            rightEdgeColor = rightColor,
            overallMoodColor = overallColor,
            hasHorizontalHueSplit = hasSplit,
            isAchromatic = isAchromatic,
            bottomLuminance = HctColorMath.relativeLuminance(bottomColor).toFloat(),
            topLuminance = HctColorMath.relativeLuminance(topColor).toFloat(),
        )
    }

    /**
     * Peak alpha for the top protective status-bar gradient scrim (`0.28f` baseline -> `0.36f`
     * on pure-white covers) so white system icons stay legible without dulling dark/colorful art.
     */
    fun computeTopStatusBarScrimPeakAlpha(topLuminance: Float): Float {
        val lum = topLuminance.coerceIn(0f, 1f)
        if (lum <= 0.70f) return TOP_SCRIM_BASE_PEAK_ALPHA
        val boost = ((lum - 0.70f) / 0.30f).coerceIn(0f, 1f)
        return TOP_SCRIM_BASE_PEAK_ALPHA + (TOP_SCRIM_WHITE_PEAK_ALPHA - TOP_SCRIM_BASE_PEAK_ALPHA) * boost
    }

    /**
     * Computes the aspect-preserving top video stage height fraction of the viewport so 1:1 square
     * and 3:4 tall animated covers never distort vertically before feathering into the lower melt.
     */
    fun computeVideoStageHeightFraction(
        videoAspectRatio: Float?,
        viewportAspectRatio: Float,
        isNowPlaying: Boolean,
    ): Float {
        val safeVideoRatio = (videoAspectRatio ?: 1f).takeIf { it.isFinite() && it > 0f }?.coerceIn(0.45f, 1.80f) ?: 1f
        val safeViewportRatio = viewportAspectRatio.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.30f, 1.50f) ?: 0.45f
        val naturalFraction = safeViewportRatio / safeVideoRatio
        return if (isNowPlaying) {
            val minSquareHero = (safeViewportRatio * 1.12f).coerceAtMost(0.56f)
            naturalFraction.coerceIn(minSquareHero, 0.68f)
        } else {
            naturalFraction.coerceIn(safeViewportRatio, 0.60f)
        }
    }

    /** Builds the Issue #12 F000 Album Detail melt spec from an [AnimatedArtworkEdgeSample]. */
    fun buildAlbumDetailMeltSpec(sample: AnimatedArtworkEdgeSample): AlbumDetailMeltGradientSpec {
        val baseColor = deriveDeepMeltColor(sample.bottomEdgeColor, sample.overallMoodColor, sample.isAchromatic, 17.5, 26.0)
        val leftBase = if (sample.hasHorizontalHueSplit) deriveDeepMeltColor(sample.bottomLeftColor, sample.leftEdgeColor, false, 17.5, 28.0) else baseColor
        val rightBase = if (sample.hasHorizontalHueSplit) deriveDeepMeltColor(sample.bottomRightColor, sample.rightEdgeColor, false, 17.5, 28.0) else baseColor
        val centerStops = buildAlbumStops(baseColor)
        val leftStops = if (sample.hasHorizontalHueSplit) buildAlbumStops(leftBase) else centerStops
        val rightStops = if (sample.hasHorizontalHueSplit) buildAlbumStops(rightBase) else centerStops

        // Album Detail animated melt always resolves to a deep rich dark backdrop (`tone ~17.5`)
        // behind the white album title, actions, and tracklist (Issue #12 F000).
        return AlbumDetailMeltGradientSpec(
            centerStops = centerStops, leftSideStops = leftStops, rightSideStops = rightStops,
            stableBackdropColor = baseColor, isLightBackdrop = false,
            primaryInk = Color.White, secondaryInk = Color.White.copy(alpha = 0.72f),
            hasHorizontalHueSplit = sample.hasHorizontalHueSplit,
        )
    }

    /** Builds the Issue #12 F340 full-screen Now Playing melt spec from an [AnimatedArtworkEdgeSample]. */
    fun buildNowPlayingMeltSpec(sample: AnimatedArtworkEdgeSample): NowPlayingMeltGradientSpec {
        // F340 bottom anchor stays visibly brighter than F000 (gray ~85 vs ~39 on Fleetwood Mac)
        // while preserving hue and maintaining WCAG contrast for white controls/title.
        val bottomAnchor = deriveDeepMeltColor(sample.bottomEdgeColor, sample.overallMoodColor, sample.isAchromatic, 33.0, 30.0)
        val midBridge = deriveDeepMeltColor(sample.bottomEdgeColor, sample.overallMoodColor, sample.isAchromatic, 46.0, 26.0)
        val topTint = deriveDeepMeltColor(sample.topEdgeColor, sample.overallMoodColor, sample.isAchromatic, 22.0, 20.0)
        val leftBottom = if (sample.hasHorizontalHueSplit) deriveDeepMeltColor(sample.bottomLeftColor, sample.leftEdgeColor, false, 33.0, 32.0) else bottomAnchor
        val rightBottom = if (sample.hasHorizontalHueSplit) deriveDeepMeltColor(sample.bottomRightColor, sample.rightEdgeColor, false, 33.0, 32.0) else bottomAnchor
        val leftMid = if (sample.hasHorizontalHueSplit) deriveDeepMeltColor(sample.bottomLeftColor, sample.leftEdgeColor, false, 46.0, 28.0) else midBridge
        val rightMid = if (sample.hasHorizontalHueSplit) deriveDeepMeltColor(sample.bottomRightColor, sample.rightEdgeColor, false, 46.0, 28.0) else midBridge

        val topScrimStops = listOf(
            MeltGradientStop(0.00f, topTint.copy(alpha = 0.40f)),
            MeltGradientStop(0.08f, topTint.copy(alpha = 0.16f)),
            MeltGradientStop(0.18f, topTint.copy(alpha = 0.00f)),
        )
        val centerStops = buildNowPlayingStops(midBridge, bottomAnchor)
        val leftStops = if (sample.hasHorizontalHueSplit) buildNowPlayingStops(leftMid, leftBottom) else centerStops
        val rightStops = if (sample.hasHorizontalHueSplit) buildNowPlayingStops(rightMid, rightBottom) else centerStops

        return NowPlayingMeltGradientSpec(
            topScrimStops = topScrimStops, centerStops = centerStops,
            leftSideStops = leftStops, rightSideStops = rightStops,
            bottomAnchorColor = bottomAnchor,
            titleInk = Color.White, subtitleInk = Color.White.copy(alpha = 0.78f),
            topHandleInk = Color.White.copy(alpha = 0.46f),
            hasHorizontalHueSplit = sample.hasHorizontalHueSplit,
            midBridgeColor = midBridge,
            leftBottomColor = leftBottom,
            rightBottomColor = rightBottom,
        )
    }

    private fun buildAlbumStops(base: Color): List<MeltGradientStop> = listOf(
        MeltGradientStop(0.00f, base.copy(alpha = 0.00f)),
        MeltGradientStop(0.35f, base.copy(alpha = 0.00f)),
        MeltGradientStop(0.40f, base.copy(alpha = 0.16f)),
        MeltGradientStop(0.45f, base.copy(alpha = 0.46f)),
        MeltGradientStop(0.50f, base.copy(alpha = 0.74f)),
        MeltGradientStop(0.59f, base.copy(alpha = 0.94f)),
        MeltGradientStop(0.65f, base.copy(alpha = 1.00f)),
        MeltGradientStop(1.00f, base.copy(alpha = 1.00f)),
    )

    private fun buildNowPlayingStops(mid: Color, bottom: Color): List<MeltGradientStop> = listOf(
        MeltGradientStop(0.00f, mid.copy(alpha = 0.00f)),
        MeltGradientStop(0.38f, mid.copy(alpha = 0.00f)),
        MeltGradientStop(0.45f, mid.copy(alpha = 0.12f)),
        MeltGradientStop(0.50f, mid.copy(alpha = 0.22f)),
        MeltGradientStop(0.59f, lerp(mid, bottom, 0.25f).copy(alpha = 0.42f)),
        MeltGradientStop(0.65f, lerp(mid, bottom, 0.42f).copy(alpha = 0.56f)),
        MeltGradientStop(0.77f, lerp(mid, bottom, 0.70f).copy(alpha = 0.78f)),
        MeltGradientStop(0.88f, lerp(mid, bottom, 0.88f).copy(alpha = 0.92f)),
        MeltGradientStop(1.00f, bottom.copy(alpha = 1.00f)),
    )

    private fun deriveDeepMeltColor(
        edgeColor: Color,
        moodColor: Color,
        isAchromatic: Boolean,
        targetTone: Double,
        maxChroma: Double,
    ): Color {
        if (isAchromatic) {
            return HctColorMath.hctToColor(hue = 0.0, chroma = 0.0, tone = targetTone)
        }
        val edgeHct = HctColorMath.argbToHct(edgeColor.toArgb())
        val moodHct = HctColorMath.argbToHct(moodColor.toArgb())
        val effectiveHue = if (edgeHct.chroma >= ACHROMATIC_CHROMA_MAX) edgeHct.hue else moodHct.hue
        val sourceChroma = if (edgeHct.chroma >= ACHROMATIC_CHROMA_MAX) edgeHct.chroma else moodHct.chroma * 0.75
        val clampedChroma = sourceChroma.coerceIn(0.0, maxChroma)
        return HctColorMath.hctToColor(hue = effectiveHue, chroma = clampedChroma, tone = targetTone)
    }

    private fun isMarginRow(pixels: IntArray, width: Int, y: Int, allowBlackBar: Boolean): Boolean {
        val rowOffset = y * width
        var marginCount = 0
        for (x in 0 until width) {
            if (isMarginPixel(pixels[rowOffset + x], allowBlackBar)) marginCount++
        }
        return marginCount.toFloat() / width.toFloat() >= MARGIN_PIXEL_RATIO_THRESHOLD
    }

    private fun isMarginCol(pixels: IntArray, width: Int, x: Int, top: Int, bottom: Int, allowBlackBar: Boolean): Boolean {
        val count = (bottom - top).coerceAtLeast(1)
        var marginCount = 0
        for (y in top until bottom) {
            if (isMarginPixel(pixels[y * width + x], allowBlackBar)) marginCount++
        }
        return marginCount.toFloat() / count.toFloat() >= MARGIN_PIXEL_RATIO_THRESHOLD
    }

    private fun isMarginPixel(argb: Int, allowBlackBar: Boolean): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 128) return true
        if (!allowBlackBar) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return r <= BLACK_BAR_CHANNEL_MAX && g <= BLACK_BAR_CHANNEL_MAX && b <= BLACK_BAR_CHANNEL_MAX
    }

    private fun sampleMeanLuminance(pixels: IntArray, width: Int, left: Int, top: Int, right: Int, bottom: Int): Double {
        var sum = 0.0
        var count = 0
        val stepY = max(1, (bottom - top) / 16)
        val stepX = max(1, (right - left) / 16)
        var y = top
        while (y < bottom) {
            val rowOffset = y * width
            var x = left
            while (x < right) {
                val argb = pixels[rowOffset + x]
                if (((argb ushr 24) and 0xFF) >= 128) {
                    sum += HctColorMath.relativeLuminance(argb)
                    count++
                }
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 0.0 else sum / count
    }

    /**
     * Computes a luminance-trimmed mean color inside `[left, right) × [top, bottom)`.
     * Discards the darkest 15% and brightest 15% pixels so small specular highlights or dark
     * subject contours intruding into a light seam do not taint the strip color.
     */
    private fun sampleTrimmedStripColor(
        pixels: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        stride: Int = 1,
    ): Color {
        val safeStride = max(1, stride)
        val collected = ArrayList<Long>()
        var y = top
        while (y < bottom) {
            val rowOffset = y * width
            var x = left
            while (x < right) {
                val argb = pixels[rowOffset + x]
                if (((argb ushr 24) and 0xFF) >= 128) {
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    val lumaKey = (r * 2126 + g * 7152 + b * 722).toLong()
                    collected.add((lumaKey shl 32) or (argb.toLong() and 0xFFFFFFFFL))
                }
                x += safeStride
            }
            y += safeStride
        }
        if (collected.isEmpty()) return Color(0xFF292929)
        collected.sort()
        val trim = (collected.size * 0.15f).toInt()
        val start = trim.coerceAtMost(collected.size - 1)
        val end = (collected.size - trim).coerceAtLeast(start + 1)
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var n = 0L
        for (i in start until end) {
            val argb = (collected[i] and 0xFFFFFFFFL).toInt()
            sumR += (argb ushr 16) and 0xFF
            sumG += (argb ushr 8) and 0xFF
            sumB += argb and 0xFF
            n++
        }
        if (n == 0L) return Color(0xFF292929)
        return Color(
            red = (sumR / n).toInt().coerceIn(0, 255),
            green = (sumG / n).toInt().coerceIn(0, 255),
            blue = (sumB / n).toInt().coerceIn(0, 255),
        )
    }

    private fun defaultSample(): AnimatedArtworkEdgeSample = AnimatedArtworkEdgeSample(
        contentBounds = ArtworkContentBounds(0, 0, 1, 1),
        topEdgeColor = Color(0xFF292929),
        bottomEdgeColor = Color(0xFF292929),
        bottomLeftColor = Color(0xFF292929),
        bottomRightColor = Color(0xFF292929),
        leftEdgeColor = Color(0xFF292929),
        rightEdgeColor = Color(0xFF292929),
        overallMoodColor = Color(0xFF292929),
        hasHorizontalHueSplit = false,
        isAchromatic = true,
        bottomLuminance = 0.022f,
    )
}

/**
 * Temporal stabilizer filtering single-frame transient highlight spikes while smoothly tracking
 * sustained scene tone shifts across an animated cover loop (Issue #12 §5.4).
 */
class EdgeToneTemporalSmoother(
    private val sustainedFramesRequired: Int = 3,
    private val followStepFraction: Float = 0.25f,
    private val spikeToneDeltaThreshold: Double = 14.0,
) {
    private var settledColor: Color? = null
    private var pendingShiftFrames: Int = 0

    fun reset() {
        settledColor = null
        pendingShiftFrames = 0
    }

    fun update(sampleColor: Color): Color {
        val current = settledColor
        if (current == null) {
            settledColor = sampleColor
            pendingShiftFrames = 0
            return sampleColor
        }
        val currentHct = HctColorMath.argbToHct(current.toArgb())
        val nextHct = HctColorMath.argbToHct(sampleColor.toArgb())
        val toneDelta = abs(nextHct.tone - currentHct.tone)
        val hueDelta = if (nextHct.chroma >= 10.0 && currentHct.chroma >= 10.0) {
            HctColorMath.hueDistance(currentHct.hue, nextHct.hue)
        } else {
            0.0
        }

        val isLargeJump = toneDelta >= spikeToneDeltaThreshold || hueDelta >= 28.0
        if (isLargeJump) {
            pendingShiftFrames++
            if (pendingShiftFrames < sustainedFramesRequired) {
                return current
            }
        } else {
            pendingShiftFrames = 0
        }

        val blended = lerp(current, sampleColor, followStepFraction.coerceIn(0.05f, 1f))
        settledColor = blended
        return blended
    }
}
