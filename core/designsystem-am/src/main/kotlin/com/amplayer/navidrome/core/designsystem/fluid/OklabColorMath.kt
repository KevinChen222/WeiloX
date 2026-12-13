package com.amplayer.navidrome.core.designsystem.fluid

import androidx.compose.ui.graphics.Color
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.pow

/**
 * Perceptual color math in the Oklab color space (Björn Ottosson, 2020).
 *
 * Used for crossfading fluid artwork anchors and shader layers so complementary hues blend
 * through a bright, clean perceptual midpoint instead of collapsing into muddy sRGB grey.
 */
internal object OklabColorMath {

    /** IEC 61966-2-1 sRGB -> linear-sRGB transfer function, clamped to `[0f, 1f]`. */
    fun srgbToLinear(c: Float): Float {
        val v = if (c.isFinite()) c.coerceIn(0f, 1f) else 0f
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    /** IEC 61966-2-1 linear-sRGB -> sRGB transfer function, clamped to `[0f, 1f]`. */
    fun linearToSrgb(c: Float): Float {
        val v = if (c.isFinite()) c.coerceIn(0f, 1f) else 0f
        return if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f
    }

    /**
     * Converts linear-sRGB `[0, 1]` components to Oklab `[L, a, b]` using the exact Ottosson
     * linear-sRGB -> LMS matrices followed by cbrt -> LMS' -> Oklab linear combination.
     */
    fun linearSrgbToOklab(r: Float, g: Float, b: Float): FloatArray {
        val l = 0.412166f * r + 0.536275f * g + 0.051458f * b
        val m = 0.211859f * r + 0.680719f * g + 0.107407f * b
        val s = 0.088310f * r + 0.281847f * g + 0.630261f * b
        val lc = cbrtSafe(l)
        val mc = cbrtSafe(m)
        val sc = cbrtSafe(s)
        val labL = 0.2104542553f * lc + 0.7936177850f * mc - 0.0040720468f * sc
        val labA = 1.9779984951f * lc - 2.4285922050f * mc + 0.4505937099f * sc
        val labB = 0.0259040371f * lc + 0.7827717662f * mc - 0.8086757660f * sc
        return floatArrayOf(labL, labA, labB)
    }

    /**
     * Converts Oklab `[L, a, b]` back to linear-sRGB `[r, g, b]` (may exceed `[0, 1]` before
     * gamut clipping; callers clamp when encoding to sRGB).
     */
    fun oklabToLinearSrgb(labL: Float, labA: Float, labB: Float): FloatArray {
        val lc = labL + 0.3963377774f * labA + 0.2158037573f * labB
        val mc = labL - 0.1055613458f * labA - 0.0638541728f * labB
        val sc = labL - 0.0894841775f * labA - 1.2914855480f * labB
        val l = lc * lc * lc
        val m = mc * mc * mc
        val s = sc * sc * sc
        val r = +4.076725f * l - 3.307217f * m + 0.230759f * s
        val g = -1.268144f * l + 2.609332f * m - 0.341134f * s
        val b = -0.004112f * l - 0.703476f * m + 1.706863f * s
        return floatArrayOf(r, g, b)
    }

    /** Converts gamma-encoded sRGB components `[0, 1]` to Oklab `[L, a, b]`. */
    fun srgbToOklab(r: Float, g: Float, b: Float): FloatArray =
        linearSrgbToOklab(srgbToLinear(r), srgbToLinear(g), srgbToLinear(b))

    /** Converts Oklab `[L, a, b]` to gamma-encoded sRGB components `[0, 1]`. */
    fun oklabToSrgb(labL: Float, labA: Float, labB: Float): FloatArray {
        val linear = oklabToLinearSrgb(labL, labA, labB)
        return floatArrayOf(
            linearToSrgb(linear[0]),
            linearToSrgb(linear[1]),
            linearToSrgb(linear[2]),
        )
    }

    /**
     * Interpolates [a] -> [b] at [t] by converting both colors to Oklab, lerping the perceptual
     * components, converting back to sRGB, and blending alpha linearly. Exact endpoint fast paths
     * (`NaN -> b`, `t <= 0 -> a`, `t >= 1 -> b`) keep crossfade boundaries snap-free.
     *
     * Computed with scalar locals so per-frame draw paths incur zero heap allocations.
     */
    fun lerpSrgbViaOklab(a: Color, b: Color, t: Float): Color {
        if (!t.isFinite()) return b
        if (t <= 0f) return a
        if (t >= 1f) return b

        val ar = srgbToLinear(a.red)
        val ag = srgbToLinear(a.green)
        val ab = srgbToLinear(a.blue)
        val alc = cbrtSafe(0.412166f * ar + 0.536275f * ag + 0.051458f * ab)
        val amc = cbrtSafe(0.211859f * ar + 0.680719f * ag + 0.107407f * ab)
        val asc = cbrtSafe(0.088310f * ar + 0.281847f * ag + 0.630261f * ab)
        val aL = 0.2104542553f * alc + 0.7936177850f * amc - 0.0040720468f * asc
        val aA = 1.9779984951f * alc - 2.4285922050f * amc + 0.4505937099f * asc
        val aB = 0.0259040371f * alc + 0.7827717662f * amc - 0.8086757660f * asc

        val br = srgbToLinear(b.red)
        val bg = srgbToLinear(b.green)
        val bb = srgbToLinear(b.blue)
        val blc = cbrtSafe(0.412166f * br + 0.536275f * bg + 0.051458f * bb)
        val bmc = cbrtSafe(0.211859f * br + 0.680719f * bg + 0.107407f * bb)
        val bsc = cbrtSafe(0.088310f * br + 0.281847f * bg + 0.630261f * bb)
        val bL = 0.2104542553f * blc + 0.7936177850f * bmc - 0.0040720468f * bsc
        val bA = 1.9779984951f * blc - 2.4285922050f * bmc + 0.4505937099f * bsc
        val bB = 0.0259040371f * blc + 0.7827717662f * bmc - 0.8086757660f * bsc

        val labL = aL + (bL - aL) * t
        val labA = aA + (bA - aA) * t
        val labB = aB + (bB - aB) * t

        val lc = labL + 0.3963377774f * labA + 0.2158037573f * labB
        val mc = labL - 0.1055613458f * labA - 0.0638541728f * labB
        val sc = labL - 0.0894841775f * labA - 1.2914855480f * labB
        val l = lc * lc * lc
        val m = mc * mc * mc
        val s = sc * sc * sc

        val linR = +4.076725f * l - 3.307217f * m + 0.230759f * s
        val linG = -1.268144f * l + 2.609332f * m - 0.341134f * s
        val linB = -0.004112f * l - 0.703476f * m + 1.706863f * s

        val alpha = (a.alpha + (b.alpha - a.alpha) * t).coerceIn(0f, 1f)
        return Color(
            red = linearToSrgb(linR).coerceIn(0f, 1f),
            green = linearToSrgb(linG).coerceIn(0f, 1f),
            blue = linearToSrgb(linB).coerceIn(0f, 1f),
            alpha = alpha,
        )
    }

    private fun cbrtSafe(x: Float): Float = cbrt(max(x, 0f).toDouble()).toFloat()
}
