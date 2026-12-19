package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Computes weighted WCAG contrast-preference brightness (`0f..1f`), raw perceptual luminance,
 * interquartile spread, and content richness from a 2D ARGB pixel buffer in `O(N)` time using
 * fixed 32-bin histograms.
 *
 * - [sampleRegions]: normalized `[0f, 1f]` text/icon ROIs weighted directly over where bottom-bar
 *   text and icons render (empty or zero-weight fallback uses uniform pixel weights).
 * - [surfaceVeil]: candidate glass tint veils composited behind dark ink (`overBright`) and light
 *   ink (`overDark`) so [BackdropLuminanceSample.effectiveBrightness] reflects real WCAG contrast
 *   preference `CR_dark / (CR_dark + CR_light)` (`0.50` = equal legibility; `> 0.50` prefers dark
 *   ink; `< 0.50` prefers light ink).
 */
fun analyzeBackdropPixels(
    argbPixels: IntArray,
    width: Int,
    height: Int,
    sampleRegions: List<BackdropSampleRegion> = emptyList(),
    surfaceVeil: BackdropSurfaceVeil = BackdropSurfaceVeil.None,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): BackdropLuminanceSample? {
    if (argbPixels.isEmpty() || width <= 0 || height <= 0) return null
    val pixelLimit = min(argbPixels.size, width * height)
    if (pixelLimit <= 0) return null

    val hasRegions = sampleRegions.isNotEmpty()
    val rawHist = FloatArray(LUMA_HISTOGRAM_BINS)
    val brightHist = FloatArray(LUMA_HISTOGRAM_BINS)
    val sameVeil = surfaceVeil.overBright == surfaceVeil.overDark
    val darkHist = if (sameVeil) brightHist else FloatArray(LUMA_HISTOGRAM_BINS)

    val vbAlpha = surfaceVeil.overBright.alpha.coerceIn(0f, 1f)
    val vbR = surfaceVeil.overBright.red
    val vbG = surfaceVeil.overBright.green
    val vbB = surfaceVeil.overBright.blue
    val vdAlpha = surfaceVeil.overDark.alpha.coerceIn(0f, 1f)
    val vdR = surfaceVeil.overDark.red
    val vdG = surfaceVeil.overDark.green
    val vdB = surfaceVeil.overDark.blue

    var totalWeight = 0f
    var sumRawLStar = 0f
    var sumBrightLStar = 0f
    var sumDarkLStar = 0f
    var sumSat = 0f
    var sumR = 0f
    var sumG = 0f
    var sumB = 0f

    fun accumulatePass(useRegions: Boolean) {
        totalWeight = 0f
        sumRawLStar = 0f
        sumBrightLStar = 0f
        sumDarkLStar = 0f
        sumSat = 0f
        sumR = 0f
        sumG = 0f
        sumB = 0f
        rawHist.fill(0f)
        brightHist.fill(0f)
        if (!sameVeil) darkHist.fill(0f)

        val invW = 1f / width.toFloat()
        val invH = 1f / height.toFloat()
        val maxBin = LUMA_HISTOGRAM_BINS - 1

        for (idx in 0 until pixelLimit) {
            val pixel = argbPixels[idx]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha < 16) continue

            val weight = if (useRegions) {
                val x = idx % width
                val y = idx / width
                val u = (x + 0.5f) * invW
                val v = (y + 0.5f) * invH
                var w = 0f
                for (i in sampleRegions.indices) {
                    val region = sampleRegions[i]
                    if (region.contains(u, v)) {
                        w += region.weight
                    }
                }
                if (w <= 0f) continue
                w
            } else {
                1f
            }

            val rByte = (pixel ushr 16) and 0xFF
            val gByte = (pixel ushr 8) and 0xFF
            val bByte = pixel and 0xFF
            val r = SRGB_BYTE_TO_FLOAT_LUT[rByte]
            val g = SRGB_BYTE_TO_FLOAT_LUT[gByte]
            val b = SRGB_BYTE_TO_FLOAT_LUT[bByte]
            val cMax = max(r, max(g, b))
            val cMin = min(r, min(g, b))
            val sat = (cMax - cMin).coerceIn(0f, 1f)

            val rawLinear = (
                0.2126f * SRGB_BYTE_TO_LINEAR_LUT[rByte] +
                    0.7152f * SRGB_BYTE_TO_LINEAR_LUT[gByte] +
                    0.0722f * SRGB_BYTE_TO_LINEAR_LUT[bByte]
                ).coerceIn(0f, 1f)
            val rawLStar = linearLuminanceToCieLStar01(rawLinear)

            val brightLStar = if (vbAlpha <= 0.001f) {
                rawLStar
            } else {
                val invA = 1f - vbAlpha
                val cr = r * invA + vbR * vbAlpha
                val cg = g * invA + vbG * vbAlpha
                val cb = b * invA + vbB * vbAlpha
                linearLuminanceToCieLStar01(srgbToLinearLuminance(cr, cg, cb))
            }

            val darkLStar = if (sameVeil) {
                brightLStar
            } else if (vdAlpha <= 0.001f) {
                rawLStar
            } else {
                val invA = 1f - vdAlpha
                val cr = r * invA + vdR * vdAlpha
                val cg = g * invA + vdG * vdAlpha
                val cb = b * invA + vdB * vdAlpha
                linearLuminanceToCieLStar01(srgbToLinearLuminance(cr, cg, cb))
            }

            rawHist[(rawLStar * maxBin).roundToInt().coerceIn(0, maxBin)] += weight
            brightHist[(brightLStar * maxBin).roundToInt().coerceIn(0, maxBin)] += weight
            if (!sameVeil) {
                darkHist[(darkLStar * maxBin).roundToInt().coerceIn(0, maxBin)] += weight
            }

            sumRawLStar += rawLStar * weight
            sumBrightLStar += brightLStar * weight
            sumDarkLStar += darkLStar * weight
            sumSat += sat * weight
            sumR += r * weight
            sumG += g * weight
            sumB += b * weight
            totalWeight += weight
        }
    }

    accumulatePass(useRegions = hasRegions)
    if (totalWeight <= 1e-5f && hasRegions) {
        accumulatePass(useRegions = false)
    }
    if (totalWeight <= 1e-5f) return null

    val invWeight = 1f / totalWeight
    val meanRawLuma = (sumRawLStar * invWeight).coerceIn(0f, 1f)
    val meanSat = (sumSat * invWeight).coerceIn(0f, 1f)

    val lowerQuartileLuma = weightedHistogramPercentile(rawHist, totalWeight, 0.25f)
    val upperQuartileLuma = weightedHistogramPercentile(rawHist, totalWeight, 0.75f)

    val meanBrightLStar = (sumBrightLStar * invWeight).coerceIn(0f, 1f)
    val medianBrightLStar = weightedHistogramPercentile(brightHist, totalWeight, 0.50f)
    val effBrightLStar = (meanBrightLStar * 0.65f + medianBrightLStar * 0.35f).coerceIn(0f, 1f)

    val effDarkLStar = if (sameVeil) {
        effBrightLStar
    } else {
        val meanDarkLStar = (sumDarkLStar * invWeight).coerceIn(0f, 1f)
        val medianDarkLStar = weightedHistogramPercentile(darkHist, totalWeight, 0.50f)
        (meanDarkLStar * 0.65f + medianDarkLStar * 0.35f).coerceIn(0f, 1f)
    }

    val effBrightLinear = cieLStar01ToLinearLuminance(effBrightLStar)
    val effDarkLinear = cieLStar01ToLinearLuminance(effDarkLStar)
    val crDark = wcagContrastRatio(effBrightLinear, DARK_INK_LINEAR_LUMA)
    val crLight = wcagContrastRatio(LIGHT_INK_LINEAR_LUMA, effDarkLinear)
    val contrastPreference = (crDark / (crDark + crLight)).coerceIn(0f, 1f)
    // Preserve optional caller-configured overrides when explicitly customized away from 0f defaults.
    val effectiveBrightness = if (config.lowerQuartileWeight > 0f || config.saturationDarknessPenalty > 0f) {
        val qWeight = config.lowerQuartileWeight.coerceIn(0f, 0.7f)
        val satPenalty = config.saturationDarknessPenalty.coerceIn(0f, 0.5f)
        (contrastPreference * (1f - qWeight) + lowerQuartileLuma * qWeight - meanSat * satPenalty)
            .coerceIn(0f, 1f)
    } else {
        contrastPreference
    }

    val contentRichness = computeBackdropContentRichness(
        lowerQuartileLuma = lowerQuartileLuma,
        upperQuartileLuma = upperQuartileLuma,
        meanSaturation = meanSat,
    )
    return BackdropLuminanceSample(
        meanLuma = meanRawLuma,
        lowerQuartileLuma = lowerQuartileLuma,
        meanSaturation = meanSat,
        effectiveBrightness = effectiveBrightness,
        averageColor = Color(
            red = (sumR * invWeight).coerceIn(0f, 1f),
            green = (sumG * invWeight).coerceIn(0f, 1f),
            blue = (sumB * invWeight).coerceIn(0f, 1f),
            alpha = 1f,
        ),
        contentRichness = contentRichness,
    )
}

/**
 * Legacy 1D overload delegating to the 2D WCAG analyzer with uniform pixel weights and no veil.
 */
fun analyzeBackdropPixels(
    argbPixels: IntArray,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): BackdropLuminanceSample? = analyzeBackdropPixels(
    argbPixels = argbPixels,
    width = argbPixels.size,
    height = 1,
    sampleRegions = emptyList(),
    surfaceVeil = BackdropSurfaceVeil.None,
    config = config,
)

/**
 * Evaluates a single solid backdrop [color] through the exact same veil-composited WCAG analyzer
 * as [analyzeBackdropPixels] with zero GPU readbacks, keeping route/zoom transition previews
 * 100% consistent with settled hardware captures.
 */
fun analyzeSolidBackdropColor(
    color: Color,
    surfaceVeil: BackdropSurfaceVeil = BackdropSurfaceVeil.None,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): BackdropLuminanceSample? {
    val pixel = color.toArgb()
    val alpha = (pixel ushr 24) and 0xFF
    if (alpha < 16) return null

    val rByte = (pixel ushr 16) and 0xFF
    val gByte = (pixel ushr 8) and 0xFF
    val bByte = pixel and 0xFF
    val r = SRGB_BYTE_TO_FLOAT_LUT[rByte]
    val g = SRGB_BYTE_TO_FLOAT_LUT[gByte]
    val b = SRGB_BYTE_TO_FLOAT_LUT[bByte]
    val cMax = max(r, max(g, b))
    val cMin = min(r, min(g, b))
    val sat = (cMax - cMin).coerceIn(0f, 1f)

    val rawLinear = (
        0.2126f * SRGB_BYTE_TO_LINEAR_LUT[rByte] +
            0.7152f * SRGB_BYTE_TO_LINEAR_LUT[gByte] +
            0.0722f * SRGB_BYTE_TO_LINEAR_LUT[bByte]
        ).coerceIn(0f, 1f)
    val rawLStar = linearLuminanceToCieLStar01(rawLinear)

    val sameVeil = surfaceVeil.overBright == surfaceVeil.overDark
    val vbAlpha = surfaceVeil.overBright.alpha.coerceIn(0f, 1f)
    val brightLStar = if (vbAlpha <= 0.001f) {
        rawLStar
    } else {
        val invA = 1f - vbAlpha
        val cr = r * invA + surfaceVeil.overBright.red * vbAlpha
        val cg = g * invA + surfaceVeil.overBright.green * vbAlpha
        val cb = b * invA + surfaceVeil.overBright.blue * vbAlpha
        linearLuminanceToCieLStar01(srgbToLinearLuminance(cr, cg, cb))
    }

    val vdAlpha = surfaceVeil.overDark.alpha.coerceIn(0f, 1f)
    val darkLStar = if (sameVeil) {
        brightLStar
    } else if (vdAlpha <= 0.001f) {
        rawLStar
    } else {
        val invA = 1f - vdAlpha
        val cr = r * invA + surfaceVeil.overDark.red * vdAlpha
        val cg = g * invA + surfaceVeil.overDark.green * vdAlpha
        val cb = b * invA + surfaceVeil.overDark.blue * vdAlpha
        linearLuminanceToCieLStar01(srgbToLinearLuminance(cr, cg, cb))
    }

    val maxBin = LUMA_HISTOGRAM_BINS - 1
    val maxBinF = maxBin.toFloat()
    val meanRawLuma = rawLStar.coerceIn(0f, 1f)
    val meanSat = sat.coerceIn(0f, 1f)
    val rawQuantized = (rawLStar * maxBin).roundToInt().coerceIn(0, maxBin).toFloat() / maxBinF
    val lowerQuartileLuma = rawQuantized
    val upperQuartileLuma = rawQuantized

    val meanBrightLStar = brightLStar.coerceIn(0f, 1f)
    val medianBrightLStar = (brightLStar * maxBin).roundToInt().coerceIn(0, maxBin).toFloat() / maxBinF
    val effBrightLStar = (meanBrightLStar * 0.65f + medianBrightLStar * 0.35f).coerceIn(0f, 1f)

    val effDarkLStar = if (sameVeil) {
        effBrightLStar
    } else {
        val meanDarkLStar = darkLStar.coerceIn(0f, 1f)
        val medianDarkLStar = (darkLStar * maxBin).roundToInt().coerceIn(0, maxBin).toFloat() / maxBinF
        (meanDarkLStar * 0.65f + medianDarkLStar * 0.35f).coerceIn(0f, 1f)
    }

    val effBrightLinear = cieLStar01ToLinearLuminance(effBrightLStar)
    val effDarkLinear = cieLStar01ToLinearLuminance(effDarkLStar)
    val crDark = wcagContrastRatio(effBrightLinear, DARK_INK_LINEAR_LUMA)
    val crLight = wcagContrastRatio(LIGHT_INK_LINEAR_LUMA, effDarkLinear)
    val contrastPreference = (crDark / (crDark + crLight)).coerceIn(0f, 1f)
    val effectiveBrightness = if (config.lowerQuartileWeight > 0f || config.saturationDarknessPenalty > 0f) {
        val qWeight = config.lowerQuartileWeight.coerceIn(0f, 0.7f)
        val satPenalty = config.saturationDarknessPenalty.coerceIn(0f, 0.5f)
        (contrastPreference * (1f - qWeight) + lowerQuartileLuma * qWeight - meanSat * satPenalty)
            .coerceIn(0f, 1f)
    } else {
        contrastPreference
    }

    val contentRichness = computeBackdropContentRichness(
        lowerQuartileLuma = lowerQuartileLuma,
        upperQuartileLuma = upperQuartileLuma,
        meanSaturation = meanSat,
    )
    return BackdropLuminanceSample(
        meanLuma = meanRawLuma,
        lowerQuartileLuma = lowerQuartileLuma,
        meanSaturation = meanSat,
        effectiveBrightness = effectiveBrightness,
        averageColor = Color(
            red = r.coerceIn(0f, 1f),
            green = g.coerceIn(0f, 1f),
            blue = b.coerceIn(0f, 1f),
            alpha = 1f,
        ),
        contentRichness = contentRichness,
    )
}

private fun srgbChannelToLinear(c: Float): Float {
    val clamped = c.coerceIn(0f, 1f)
    return if (clamped <= 0.04045f) {
        clamped / 12.92f
    } else {
        ((clamped + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
}

private val SRGB_BYTE_TO_FLOAT_LUT: FloatArray = FloatArray(256) { i -> i / 255f }

private val SRGB_BYTE_TO_LINEAR_LUT: FloatArray = FloatArray(256) { i ->
    srgbChannelToLinear(i / 255f)
}

private fun srgbToLinearLuminance(r: Float, g: Float, b: Float): Float =
    (0.2126f * srgbChannelToLinear(r) + 0.7152f * srgbChannelToLinear(g) + 0.0722f * srgbChannelToLinear(b))
        .coerceIn(0f, 1f)

private fun linearLuminanceToCieLStar01(linearL: Float): Float {
    val y = linearL.coerceIn(0f, 1f)
    val lStar = if (y <= 0.008856f) {
        903.3f * y
    } else {
        116f * cbrt(y.toDouble()).toFloat() - 16f
    }
    return (lStar / 100f).coerceIn(0f, 1f)
}

private fun cieLStar01ToLinearLuminance(lStar01: Float): Float {
    val lStar = lStar01.coerceIn(0f, 1f) * 100f
    return if (lStar <= 8f) {
        (lStar / 903.3f).coerceIn(0f, 1f)
    } else {
        val f = (lStar + 16f) / 116f
        (f * f * f).coerceIn(0f, 1f)
    }
}

private fun wcagContrastRatio(l1: Float, l2: Float): Float {
    val lighter = max(l1, l2).coerceIn(0f, 1f)
    val darker = min(l1, l2).coerceIn(0f, 1f)
    return (lighter + 0.05f) / (darker + 0.05f)
}

private fun weightedHistogramPercentile(
    hist: FloatArray,
    totalWeight: Float,
    fraction: Float,
): Float {
    val target = (totalWeight * fraction.coerceIn(0f, 1f)).coerceAtLeast(1e-6f)
    var cumulative = 0f
    for (bin in hist.indices) {
        cumulative += hist[bin]
        if (cumulative >= target) {
            return bin.toFloat() / (hist.size - 1).toFloat()
        }
    }
    return 1f
}

/**
 * Computes `[0f, 1f]` visual content richness behind the dock from luma interquartile dispersion
 * (`upperQuartileLuma - lowerQuartileLuma`) and chroma saturation (`meanSaturation`):
 * - Flat solid white/black canvas -> `0f` (clearer resting glass).
 * - Rich/high-contrast album artwork contacting the dock -> smoothly approaches `1f` (full frosted material).
 */
fun computeBackdropContentRichness(
    lowerQuartileLuma: Float,
    upperQuartileLuma: Float,
    meanSaturation: Float,
): Float {
    val safeLow = if (lowerQuartileLuma.isFinite()) lowerQuartileLuma.coerceIn(0f, 1f) else 0f
    val safeHigh = if (upperQuartileLuma.isFinite()) upperQuartileLuma.coerceIn(safeLow, 1f) else safeLow
    val safeSat = if (meanSaturation.isFinite()) meanSaturation.coerceIn(0f, 1f) else 0f
    val lumaSpread = (safeHigh - safeLow).coerceIn(0f, 1f)
    return (lumaSpread * 1.45f + safeSat * 0.95f).coerceIn(0f, 1f)
}

/**
 * Combines mean luminance, lower-quartile luminance, and chroma saturation into a single
 * `[0f, 1f]` perceptual brightness score where dark or richly colored imagery scores low and
 * bright white/light neutral pages score high.
 */
fun computeEffectiveBackdropBrightness(
    meanLuma: Float,
    lowerQuartileLuma: Float = meanLuma,
    meanSaturation: Float = 0f,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): Float {
    val safeMean = if (meanLuma.isFinite()) meanLuma.coerceIn(0f, 1f) else 0.5f
    val safeQ25 = if (lowerQuartileLuma.isFinite()) lowerQuartileLuma.coerceIn(0f, 1f) else safeMean
    val safeSat = if (meanSaturation.isFinite()) meanSaturation.coerceIn(0f, 1f) else 0f
    val qWeight = config.lowerQuartileWeight.coerceIn(0f, 0.7f)
    val satPenalty = config.saturationDarknessPenalty.coerceIn(0f, 0.5f)
    val weightedLuma = safeMean * (1f - qWeight) + safeQ25 * qWeight
    return (weightedLuma - safeSat * satPenalty).coerceIn(0f, 1f)
}

/**
 * Pure Schmitt-trigger hysteresis classifier preventing flicker between [AdaptiveBackdropTone.LIGHT_BACKDROP]
 * and [AdaptiveBackdropTone.DARK_BACKDROP] across the deadband `[enterDarkThreshold, enterLightThreshold]`.
 */
fun classifyBackdropTone(
    effectiveBrightness: Float,
    currentTone: AdaptiveBackdropTone,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): AdaptiveBackdropTone {
    if (!effectiveBrightness.isFinite()) return currentTone
    val enterDark = config.enterDarkThreshold.coerceIn(0.05f, 0.90f)
    val enterLight = config.enterLightThreshold.coerceIn(enterDark + 0.02f, 0.98f)
    return when (currentTone) {
        AdaptiveBackdropTone.LIGHT_BACKDROP ->
            if (effectiveBrightness <= enterDark) AdaptiveBackdropTone.DARK_BACKDROP else AdaptiveBackdropTone.LIGHT_BACKDROP
        AdaptiveBackdropTone.DARK_BACKDROP ->
            if (effectiveBrightness >= enterLight) AdaptiveBackdropTone.LIGHT_BACKDROP else AdaptiveBackdropTone.DARK_BACKDROP
    }
}

private const val DARK_INK_LINEAR_LUMA: Float = 0.00310f // #0A0A0C
private const val LIGHT_INK_LINEAR_LUMA: Float = 0.93172f // #F7F7FA
private const val LUMA_HISTOGRAM_BINS: Int = 32
