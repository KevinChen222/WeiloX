package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Perceptual HCT (Hue, Chroma, CIE L* Tone) representation used by [ArtworkPaletteExtractor].
 */
@Immutable
data class HctColor(
    val hue: Double,
    val chroma: Double,
    val tone: Double,
)

/**
 * Pure Kotlin perceptual color math (CIE L*a*b* / L*Ch / HCT Tone-preserving gamut solver) and
 * WCAG 2.1 contrast utilities with zero external heavy dependencies.
 */
object HctColorMath {
    private const val D65_X = 0.95047
    private const val D65_Y = 1.00000
    private const val D65_Z = 1.08883
    private const val LAB_EPSILON = 216.0 / 24389.0
    private const val LAB_KAPPA = 24389.0 / 27.0
    private const val GAMUT_EPSILON = 1e-5

    private val SRGB_8BIT_TO_LINEAR: DoubleArray = DoubleArray(256) { i ->
        srgbToLinear(i / 255.0)
    }

    internal data class LabTriple(
        val lStar: Double,
        val aStar: Double,
        val bStar: Double,
    )

    internal fun rgbToLab(r255: Double, g255: Double, b255: Double): LabTriple {
        val r = srgbToLinear((r255 / 255.0).coerceIn(0.0, 1.0))
        val g = srgbToLinear((g255 / 255.0).coerceIn(0.0, 1.0))
        val b = srgbToLinear((b255 / 255.0).coerceIn(0.0, 1.0))
        return linearRgbToLab(r, g, b)
    }

    private fun linearRgbToLab(r: Double, g: Double, b: Double): LabTriple {
        val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b

        val fx = labF(x / D65_X)
        val fy = labF(y / D65_Y)
        val fz = labF(z / D65_Z)

        val lStar = (116.0 * fy - 16.0).coerceIn(0.0, 100.0)
        val aStar = 500.0 * (fx - fy)
        val bStar = 200.0 * (fy - fz)
        return LabTriple(lStar = lStar, aStar = aStar, bStar = bStar)
    }

    fun argbToHct(argb: Int): HctColor {
        val lab = linearRgbToLab(
            r = SRGB_8BIT_TO_LINEAR[(argb ushr 16) and 0xFF],
            g = SRGB_8BIT_TO_LINEAR[(argb ushr 8) and 0xFF],
            b = SRGB_8BIT_TO_LINEAR[argb and 0xFF],
        )
        val chroma = sqrt(lab.aStar * lab.aStar + lab.bStar * lab.bStar)
        val rawHue = Math.toDegrees(atan2(lab.bStar, lab.aStar))
        val hue = normalizeHue(rawHue)
        return HctColor(hue = hue, chroma = chroma, tone = lab.lStar)
    }

    /**
     * Solves an sRGB ARGB color for exact CIE L* [tone] and [hue], clamping [chroma] into the
     * maximum in-gamut sRGB value via binary search so WCAG contrast targets are strictly honored.
     */
    fun hctToArgb(hue: Double, chroma: Double, tone: Double): Int {
        val clampedTone = tone.coerceIn(0.0, 100.0)
        if (clampedTone <= 0.05) return 0xFF000000.toInt()
        if (clampedTone >= 99.95) return 0xFFFFFFFF.toInt()

        val clampedChroma = chroma.coerceAtLeast(0.0)
        val normalizedHue = normalizeHue(hue)
        val hueRad = Math.toRadians(normalizedHue)
        val cosH = cos(hueRad)
        val sinH = sin(hueRad)
        val fy = (clampedTone + 16.0) / 116.0
        val yLum = toneToLuminance(clampedTone)
        val y = D65_Y * yLum

        var bestR = yLum
        var bestG = yLum
        var bestB = yLum

        fun trySolveChroma(candidateChroma: Double): Boolean {
            val aStar = candidateChroma * cosH
            val bStar = candidateChroma * sinH
            val fx = aStar / 500.0 + fy
            val fz = fy - bStar / 200.0
            val x = D65_X * labFInverse(fx)
            val z = D65_Z * labFInverse(fz)

            val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
            val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
            val b = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
            if (
                r < -GAMUT_EPSILON || r > 1.0 + GAMUT_EPSILON ||
                g < -GAMUT_EPSILON || g > 1.0 + GAMUT_EPSILON ||
                b < -GAMUT_EPSILON || b > 1.0 + GAMUT_EPSILON
            ) {
                return false
            }
            bestR = r.coerceIn(0.0, 1.0)
            bestG = g.coerceIn(0.0, 1.0)
            bestB = b.coerceIn(0.0, 1.0)
            return true
        }

        if (!trySolveChroma(clampedChroma)) {
            var lo = 0.0
            var hi = clampedChroma
            trySolveChroma(0.0)
            repeat(18) {
                val mid = (lo + hi) * 0.5
                if (trySolveChroma(mid)) {
                    lo = mid
                } else {
                    hi = mid
                }
            }
        }

        val r = (linearToSrgb(bestR).coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        val g = (linearToSrgb(bestG).coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        val b = (linearToSrgb(bestB).coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun hctToColor(hue: Double, chroma: Double, tone: Double): Color =
        Color(hctToArgb(hue = hue, chroma = chroma, tone = tone))

    fun relativeLuminance(argb: Int): Double {
        val r = SRGB_8BIT_TO_LINEAR[(argb ushr 16) and 0xFF]
        val g = SRGB_8BIT_TO_LINEAR[(argb ushr 8) and 0xFF]
        val b = SRGB_8BIT_TO_LINEAR[argb and 0xFF]
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun relativeLuminance(color: Color): Double = relativeLuminance(color.toArgb())

    /**
     * Computes WCAG 2.1 contrast ratio in `[1.0, 21.0]`.
     */
    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun contrastRatio(foreground: Color, background: Color): Double =
        contrastRatio(foreground.toArgb(), background.toArgb())

    fun normalizeHue(hue: Double): Double {
        val mod = hue % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    fun hueDistance(h1: Double, h2: Double): Double {
        val diff = abs(normalizeHue(h1) - normalizeHue(h2))
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /**
     * Interpolates along the shorter angular arc from [h1] toward [h2] by [fraction] in `[0, 1]`.
     */
    fun lerpHue(h1: Double, h2: Double, fraction: Double): Double {
        val a = normalizeHue(h1)
        val b = normalizeHue(h2)
        var delta = b - a
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        return normalizeHue(a + delta * fraction)
    }

    private fun toneToLuminance(tone: Double): Double =
        if (tone > 8.0) ((tone + 16.0) / 116.0).pow(3.0) else tone / LAB_KAPPA

    private fun labF(t: Double): Double =
        if (t > LAB_EPSILON) cbrt(t) else (LAB_KAPPA * t + 16.0) / 116.0

    private fun labFInverse(f: Double): Double {
        val f3 = f * f * f
        return if (f3 > LAB_EPSILON) f3 else (116.0 * f - 16.0) / LAB_KAPPA
    }

    private fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun linearToSrgb(c: Double): Double =
        if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055
}
