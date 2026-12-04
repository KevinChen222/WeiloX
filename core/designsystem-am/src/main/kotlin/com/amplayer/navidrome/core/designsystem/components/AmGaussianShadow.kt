package com.amplayer.navidrome.core.designsystem.components

import android.graphics.BlurMaskFilter
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.roundToInt

/**
 * Reusable, zero-per-frame-allocation continuous Gaussian rounded-rectangle drop shadow painter:
 * - **API 33+**: single-pass analytical AGSL `RuntimeShader` evaluating the smooth `erfc()`
 *   Gaussian falloff of a rounded-rectangle SDF (zero discrete step banding, zero offscreen
 *   `VkImage` allocation, 120Hz safe).
 * - **API 29–32**: smooth hardware/software `BlurMaskFilter(NORMAL)` rounded-rectangle shadow
 *   caching the filter by quantized radius (zero banding, zero per-frame filter churn).
 *
 * Shared by [AmNowPlayingArtwork] and `UnifiedMiniPlayerHost` so the flying cover's growing shadow
 * hands off pixel-identically to the settled hero cover shadow with zero flash.
 */
class AmGaussianShadowPainter {
    private val agslShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(GAUSSIAN_ROUNDED_SHADOW_AGSL) }.getOrNull()
    } else {
        null
    }
    private val paint: AndroidPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }
    private var cachedBlurKeyPx: Int = -1
    private var cachedBlurFilter: BlurMaskFilter? = null

    fun draw(
        drawScope: DrawScope,
        rect: Rect,
        cornerRadiusPx: Float,
        blurRadiusPx: Float,
        offsetYPx: Float,
        alpha: Float,
    ) {
        val safeAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0f
        val safeBlur = if (blurRadiusPx.isFinite()) blurRadiusPx.coerceAtLeast(0f) else 0f
        if (safeAlpha <= 0.002f || safeBlur <= 0.5f || rect.width <= 2f || rect.height <= 2f) {
            return
        }
        val safeOffsetY = if (offsetYPx.isFinite()) offsetYPx else 0f
        val maxCorner = minOf(rect.width, rect.height) * 0.5f
        val safeCorner = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxCorner) else 0f

        val shader = agslShader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            val sigma = (safeBlur * 0.55f).coerceAtLeast(1f)
            val pad = (sigma * 3.2f).coerceAtLeast(safeBlur * 1.8f)
            val drawLeft = rect.left - pad
            val drawTop = rect.top + safeOffsetY - pad
            val drawRight = rect.right + pad
            val drawBottom = rect.bottom + safeOffsetY + pad

            shader.setFloatUniform("uRectCenter", rect.center.x, rect.center.y + safeOffsetY)
            shader.setFloatUniform("uHalfSize", rect.width * 0.5f, rect.height * 0.5f)
            shader.setFloatUniform("uCornerRadius", safeCorner)
            shader.setFloatUniform("uSigma", sigma)
            shader.setFloatUniform("uShadowAlpha", safeAlpha)

            // Re-bind shader so Android 13-16 HWUI re-snapshots mutated RuntimeShader uniforms.
            paint.shader = null
            paint.shader = shader
            paint.maskFilter = null
            paint.alpha = 255

            drawScope.drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawRect(drawLeft, drawTop, drawRight, drawBottom, paint)
            }
            return
        }

        // API 29-32 smooth continuous BlurMaskFilter fallback (cached by quantized 1px radius)
        val quantizedBlur = safeBlur.roundToInt().coerceIn(1, 160)
        if (quantizedBlur != cachedBlurKeyPx || cachedBlurFilter == null) {
            cachedBlurKeyPx = quantizedBlur
            cachedBlurFilter = BlurMaskFilter(quantizedBlur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        }
        paint.shader = null
        paint.maskFilter = cachedBlurFilter
        paint.color = AndroidColor.argb((safeAlpha * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0)
        drawScope.drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRoundRect(
                rect.left,
                rect.top + safeOffsetY,
                rect.right,
                rect.bottom + safeOffsetY,
                safeCorner,
                safeCorner,
                paint,
            )
        }
    }
}

/**
 * Single-pass analytical Gaussian rounded-rectangle drop shadow AGSL shader using Abramowitz &
 * Stegun's smooth `erf()` approximation on the signed distance to the rounded box.
 * Produces a C-infinity continuous soft drop shadow with zero step banding and zero offscreen FBOs.
 */
private const val GAUSSIAN_ROUNDED_SHADOW_AGSL: String = """
uniform float2 uRectCenter;
uniform float2 uHalfSize;
uniform float uCornerRadius;
uniform float uSigma;
uniform float uShadowAlpha;

float roundedBoxSdf(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - max(halfSize - float2(r), float2(0.0));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float erfApprox(float x) {
    float s = sign(x);
    float a = abs(x);
    float t = 1.0 / (1.0 + 0.3275911 * a);
    float poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t;
    return s * (1.0 - poly * exp(-a * a));
}

half4 main(float2 coord) {
    float r = min(uCornerRadius, min(uHalfSize.x, uHalfSize.y));
    float sdf = roundedBoxSdf(coord - uRectCenter, uHalfSize, r);
    float s = max(uSigma, 1.0);
    // Smooth complementary error function: 1.0 deep inside, 0.5 at edge, true Gaussian tail outside
    float falloff = 0.5 * (1.0 - erfApprox(sdf / (s * 1.41421356)));
    float a = clamp(uShadowAlpha * falloff, 0.0, 1.0);
    return half4(0.0, 0.0, 0.0, a);
}
"""
