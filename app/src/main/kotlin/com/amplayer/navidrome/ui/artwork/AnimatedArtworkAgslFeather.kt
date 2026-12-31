package com.amplayer.navidrome.ui.artwork

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler

/**
 * Pure-Kotlin piecewise-linear mirror of [PROGRESSIVE_BOTTOM_BLUR_AND_FEATHER_AGSL]'s 8-stop
 * bottom feather curve matching [AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS] and
 * [AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS] (`u ∈ [0, 1]`, short-circuiting to `0f` at `u >= 0.95`).
 */
internal fun evalCombinedAgslFeatherAlpha(u: Float): Float {
    if (!u.isFinite() || u <= 0f) return 1f
    if (u >= 0.95f) return 0f
    return when {
        u < 0.16f -> 1.000f + (0.949f - 1.000f) * (u / 0.16f)
        u < 0.34f -> 0.949f + (0.820f - 0.949f) * ((u - 0.16f) / 0.18f)
        u < 0.52f -> 0.820f + (0.600f - 0.820f) * ((u - 0.34f) / 0.18f)
        u < 0.70f -> 0.600f + (0.322f - 0.600f) * ((u - 0.52f) / 0.18f)
        u < 0.85f -> 0.322f + (0.102f - 0.322f) * ((u - 0.70f) / 0.15f)
        else -> 0.102f + (0.000f - 0.102f) * ((u - 0.85f) / 0.10f)
    }.coerceIn(0f, 1f)
}

/**
 * View-level anti-blank safety invariant: `TextureView` may hide (`alpha = 0f`) ONLY when
 * [AnimatedArtworkFrozenOverlayView] actually holds a valid, non-recycled bitmap to cover it.
 */
internal fun resolveEffectiveLiveTextureVisible(
    requestedLiveVisible: Boolean,
    hasValidFrozenBitmap: Boolean,
): Boolean = requestedLiveVisible || !hasValidFrozenBitmap

/**
 * Single-pass API 33+ AGSL `RuntimeShader` combining progressive bottom blur AND the exact 8-stop
 * `DST_IN` bottom feather alpha multiplication over premultiplied RGBA, eliminating the duplicate
 * full-stage `canvas.saveLayer` offscreen FBO in [FeatheredAnimatedArtworkView.dispatchDraw] while
 * preserving BUG-07 single-feather invariance across live `TextureView` and frozen overlay.
 */
internal val PROGRESSIVE_BOTTOM_BLUR_AND_FEATHER_AGSL: String = """
    uniform shader content;
    uniform float2 resolution;
    uniform float featherStartY;
    uniform float blurStartY;
    uniform float maxRadius;

    float evalFeatherAlpha(float u) {
        if (u <= 0.0) return 1.0;
        if (u >= 0.95) return 0.0;
        if (u < 0.16) return mix(1.000, 0.949, u / 0.16);
        if (u < 0.34) return mix(0.949, 0.820, (u - 0.16) / 0.18);
        if (u < 0.52) return mix(0.820, 0.600, (u - 0.34) / 0.18);
        if (u < 0.70) return mix(0.600, 0.322, (u - 0.52) / 0.18);
        if (u < 0.85) return mix(0.322, 0.102, (u - 0.70) / 0.15);
        return mix(0.102, 0.000, (u - 0.85) / 0.10);
    }

    half4 main(float2 coord) {
        if (coord.y <= featherStartY) {
            return content.eval(coord);
        }
        float fSpan = max(resolution.y - featherStartY, 1.0);
        float u = clamp((coord.y - featherStartY) / fSpan, 0.0, 1.0);
        if (u >= 0.95) {
            return half4(0.0);
        }
        half featherA = half(evalFeatherAlpha(u));
        if (coord.y <= blurStartY) {
            return content.eval(coord) * featherA;
        }
        float bSpan = max(resolution.y - blurStartY, 1.0);
        float t = clamp((coord.y - blurStartY) / bSpan, 0.0, 1.0);
        float r = t * t * maxRadius;
        if (r < 0.5) {
            return content.eval(coord) * featherA;
        }
        float2 limit = resolution - float2(1.0);
        half4 sum = content.eval(coord) * 0.20;
        sum += content.eval(clamp(coord + float2(r, 0.0), float2(0.0), limit)) * 0.12;
        sum += content.eval(clamp(coord + float2(-r, 0.0), float2(0.0), limit)) * 0.12;
        sum += content.eval(clamp(coord + float2(0.0, r), float2(0.0), limit)) * 0.12;
        sum += content.eval(clamp(coord + float2(0.0, -r), float2(0.0), limit)) * 0.12;
        float d = r * 0.7071;
        sum += content.eval(clamp(coord + float2(d, d), float2(0.0), limit)) * 0.08;
        sum += content.eval(clamp(coord + float2(-d, d), float2(0.0), limit)) * 0.08;
        sum += content.eval(clamp(coord + float2(d, -d), float2(0.0), limit)) * 0.08;
        sum += content.eval(clamp(coord + float2(-d, -d), float2(0.0), limit)) * 0.08;
        return sum * featherA;
    }
""".trimIndent()

internal fun buildCombinedBottomBlurAndFeatherEffect(
    viewWidth: Int,
    viewHeight: Int,
    featherBottomFraction: Float,
    blurBandFraction: Float,
    density: Float,
): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    if (viewWidth <= 1 || viewHeight <= 1 || featherBottomFraction <= 0.005f) return null
    val safeFeather = featherBottomFraction.coerceIn(0f, 0.45f)
    val safeBlur = blurBandFraction.coerceIn(0f, safeFeather)
    return runCatching {
        val shader = RuntimeShader(PROGRESSIVE_BOTTOM_BLUR_AND_FEATHER_AGSL)
        shader.setFloatUniform("resolution", viewWidth.toFloat(), viewHeight.toFloat())
        shader.setFloatUniform("featherStartY", viewHeight.toFloat() * (1f - safeFeather))
        shader.setFloatUniform("blurStartY", viewHeight.toFloat() * (1f - safeBlur))
        val maxRadiusPx = (16f * density).coerceIn(10f, 44f)
        shader.setFloatUniform("maxRadius", maxRadiusPx)
        RenderEffect.createRuntimeShaderEffect(shader, "content")
    }.getOrNull()
}
