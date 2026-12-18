package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi

internal data class EdgeClearBlurBand(
    val clearRimPx: Float,
    val fadeEndPx: Float,
)

internal fun resolveEdgeClearBlurBand(minDimensionPx: Float, density: Float): EdgeClearBlurBand {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val minDimDp = if (minDimensionPx.isFinite() && minDimensionPx > 0f) (minDimensionPx / safeDensity) else 0f
    val clearRimDp = (minDimDp * 0.045f).coerceIn(1.25f, 2.0f)
    val fadeEndDp = (minDimDp * 0.25f).coerceIn(8.0f, 22.0f)
    val clearRimPx = (clearRimDp * safeDensity).coerceAtLeast(1f)
    val fadeEndPx = maxOf(fadeEndDp * safeDensity, clearRimPx + 2f)
    return EdgeClearBlurBand(clearRimPx = clearRimPx, fadeEndPx = fadeEndPx)
}

internal const val PYRAMID_MID_BLUR_RATIO: Float = 0.28f

internal data class PyramidBlurWeights(val w0: Float, val w1: Float, val w2: Float)

/**
 * Splits the full edge-fade range into three overlapping pyramid weights so level 0 covers the
 * clear rim (sharp), level 1 the mid-radius transition, and level 2 the fully blurred interior.
 */
internal fun computePyramidBlurWeights(fade: Float): PyramidBlurWeights {
    val t = if (fade.isFinite()) fade.coerceIn(0f, 1f) else 0f
    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val s = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return s * s * (3f - 2f * s)
    }
    val u01 = smoothstep(0f, 0.5f, t)
    val u12 = smoothstep(0.5f, 1f, t)
    return PyramidBlurWeights(w0 = 1f - u01, w1 = u01 - u12, w2 = u12)
}

internal fun resolvePyramidMidBlurPx(fullBlurPx: Float): Float =
    if (fullBlurPx.isFinite() && fullBlurPx > 0.05f) {
        (fullBlurPx * PYRAMID_MID_BLUR_RATIO).coerceAtLeast(0.5f)
    } else {
        0f
    }

/**
 * Resolves the Nyquist-lossless resolution scale for the blurred interior pyramid levels (`L1` mid
 * blur and `L2` full blur) while keeping `L0` (the sharp edge-clear rim) at native `1.0x`:
 * - When [fullBlurPx] >= [HALF_RES_BACKDROP_MIN_BLUR_PX] (e.g. Clear `6dp` = `22.5px` or Tinted
 *   `14dp` = `52.5px` at 600dpi) and [chromaticAberration] is off, both `L1` and `L2` are low-pass
 *   band-limited Gaussian textures whose `0.5x` Nyquist frequency is attenuated by >10^-9, cutting
 *   Gaussian blur, pyramid mask, and blend GPU fill-rate by 4x with zero visible softness on `L0`.
 * - Below `8px` blur or when chromatic aberration is enabled, keeps `1.0f`.
 */
internal fun resolvePyramidBlurLayerScale(
    fullBlurPx: Float,
    chromaticAberration: Boolean = false,
): Float {
    if (chromaticAberration) return 1f
    if (!fullBlurPx.isFinite() || fullBlurPx < HALF_RES_BACKDROP_MIN_BLUR_PX) return 1f
    return 0.5f
}

internal const val LIQUID_GLASS_PLANAR_FACE_AGSL: String = """
uniform shader content;
uniform float4 uFaceParams;
uniform float4 uFaceFill;

half4 main(float2 coord) {
    half4 sampled = content.eval(coord);
    if (sampled.a <= half(0.004)) {
        return half4(0.0);
    }
    half3 c = clamp(sampled.rgb / sampled.a, half3(0.0), half3(1.0));
    half3 lumaW = half3(0.2126, 0.7152, 0.0722);
    half Y = dot(c, lumaW);
    half4 fp = half4(uFaceParams);
    half4 ff = half4(uFaceFill);
    if (fp.w > half(0.0001)) {
        half scale = half(1.0) / (half(1.0) + Y * fp.w * half(2.2));
        half compressedY = Y * scale;
        c = c * scale;
        half chromaDamp = clamp(half(1.0) - Y * fp.w * half(0.25), half(0.70), half(1.0));
        c = mix(half3(compressedY), c, chromaDamp);
        Y = compressedY;
    }
    half mappedY = Y * (fp.z - fp.y) + fp.y;
    c = half3(mappedY) + (c - half3(Y)) * fp.x;
    half maxC = max(c.r, max(c.g, c.b));
    if (maxC > half(1.0)) {
        c = c / maxC;
    }
    c = max(c, half3(0.0));
    c = mix(c, ff.rgb, ff.a);
    c = clamp(c, half3(0.0), half3(1.0));
    return half4(c * sampled.a, sampled.a);
}
"""

internal const val LIQUID_GLASS_ROUNDED_REFRACTION_AGSL: String = """
uniform shader content;
uniform float2 uSize;
uniform float2 uOffset;
uniform float4 uCornerRadii;
uniform float uRefractionHeight;
uniform float uRefractionAmount;
uniform float uDepthEffect;
uniform float uVibrancy;
uniform float4 uOuterLens;
uniform float4 uFaceParams;
uniform float4 uFaceFill;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - max(b - float2(r), float2(0.0));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float2 gradSdRoundedRect(float2 p, float2 b, float r) {
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    float2 q = abs(p) - b + r;
    if (q.x > 0.0 || q.y > 0.0) {
        float2 mq = max(q, 0.0);
        float l = length(mq);
        return s * (l > 0.0001 ? mq / l : float2(0.0));
    }
    return q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y);
}

half4 applyGlasmioFace(half4 sampled, float4 faceParams, float4 faceFill) {
    if (sampled.a <= half(0.004)) {
        return half4(0.0);
    }
    half3 c = clamp(sampled.rgb / sampled.a, half3(0.0), half3(1.0));
    half3 lumaW = half3(0.2126, 0.7152, 0.0722);
    half Y = dot(c, lumaW);
    half4 fp = half4(faceParams);
    half4 ff = half4(faceFill);
    if (fp.w > half(0.0001)) {
        half scale = half(1.0) / (half(1.0) + Y * fp.w * half(2.2));
        half compressedY = Y * scale;
        c = c * scale;
        half chromaDamp = clamp(half(1.0) - Y * fp.w * half(0.25), half(0.70), half(1.0));
        c = mix(half3(compressedY), c, chromaDamp);
        Y = compressedY;
    }
    half mappedY = Y * (fp.z - fp.y) + fp.y;
    c = half3(mappedY) + (c - half3(Y)) * fp.x;
    half maxC = max(c.r, max(c.g, c.b));
    if (maxC > half(1.0)) {
        c = c / maxC;
    }
    c = max(c, half3(0.0));
    c = mix(c, ff.rgb, ff.a);
    c = clamp(c, half3(0.0), half3(1.0));
    return half4(c * sampled.a, sampled.a);
}

half4 main(float2 coord) {
    float2 local = coord + uOffset;
    if (local.x < -4.0 || local.y < -4.0 || local.x > uSize.x + 4.0 || local.y > uSize.y + 4.0) {
        return half4(0.0);
    }
    float2 halfSize = uSize * 0.5;
    float2 centered = local - halfSize;
    float r = centered.x < 0.0
        ? (centered.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (centered.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    r = min(r, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    if (sd > 4.0) {
        return half4(0.0);
    }
    float2 sampleCoord = coord;
    float2 grad = float2(0.0);
    bool hasGrad = false;
    if (sd < 0.0 && -sd < uRefractionHeight) {
        float h = max(uRefractionHeight, 1.0);
        float t = (h + sd) / h;
        float d = (1.0 - sqrt(max(0.0, 1.0 - t * t))) * uRefractionAmount;
        grad = gradSdRoundedRect(centered, halfSize, r);
        hasGrad = true;
        float cLen = length(centered);
        float2 depthDir = cLen > 0.0001 ? (centered / cLen) : float2(0.0);
        float2 dir = grad + uDepthEffect * depthDir;
        float dirLen = length(dir);
        float2 unitDir = dirLen > 0.0001 ? (dir / dirLen) : float2(0.0);
        sampleCoord = coord + d * unitDir;
    }
    half4 sampled = content.eval(sampleCoord);
    float outerBand = max(uOuterLens.w, 0.5);
    if (uOuterLens.z > 0.001 && uOuterLens.x > 0.5 && uOuterLens.y > 0.5 && sd < 0.0 && sd > -outerBand) {
        float ow = uOuterLens.z * clamp((sd + outerBand) / outerBand, 0.0, 1.0);
        if (ow > 0.001) {
            if (!hasGrad) {
                grad = gradSdRoundedRect(centered, halfSize, r);
            }
            float ou = clamp(-sd / max(uOuterLens.x, 1.0), 0.0, 1.0);
            float od = uOuterLens.y * (1.0 - clamp(sqrt(ou * (2.0 - ou)), 0.0, 1.0));
            float gLen = length(grad);
            float2 oUnit = gLen > 0.0001 ? (grad / gLen) : float2(0.0);
            half4 outerSample = content.eval(coord + od * oUnit);
            sampled = mix(sampled, outerSample, half(ow));
        }
    }
    if (uVibrancy > 0.5) {
        sampled = applyGlasmioFace(sampled, uFaceParams, uFaceFill);
    }
    return sampled;
}
"""

internal const val LIQUID_GLASS_EXTERIOR_SHADOW_AGSL: String = """
uniform float2 uRectCenter;
uniform float2 uHalfSize;
uniform float4 uCornerRadii;
uniform float2 uOffset;
uniform float uSigma;
uniform float4 uShadowColor;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - max(b - float2(r), float2(0.0));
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
    float2 p = coord - uRectCenter;
    float r = p.x < 0.0
        ? (p.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (p.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    r = min(r, min(uHalfSize.x, uHalfSize.y));
    float sdf = sdRoundedRect(p, uHalfSize, r);
    if (sdf <= -0.75) {
        return half4(0.0);
    }
    float2 ps = p - uOffset;
    float rs = ps.x < 0.0
        ? (ps.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (ps.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    rs = min(rs, min(uHalfSize.x, uHalfSize.y));
    float shadowSdf = sdRoundedRect(ps, uHalfSize, rs);
    float s = max(uSigma, 1.0);
    float falloff = 0.5 * (1.0 - erfApprox(shadowSdf / (s * 1.41421356)));
    float exterior = smoothstep(-0.75, 0.5, sdf);
    float a = clamp(uShadowColor.a * falloff * exterior, 0.0, 1.0);
    return half4(uShadowColor.rgb * a, a);
}
"""

/**
 * Masks layer N of the 3-level Skia mipmap pyramid: the output is the backdrop evaluated at
 * [uLayerBounds] multiplied by this level's smooth-fade weight, keeping the glass rim sharp while
 * letting HWUI blur only the interior band at the matching pyramid radius.
 */
internal const val LIQUID_GLASS_PYRAMID_MASK_AGSL: String = """
uniform shader content;
uniform float2 uSize;
uniform float2 uOffset;
uniform float4 uCornerRadii;
uniform float2 uLayerBounds;
uniform float uEdgeClearPx;
uniform float uEdgeFadeEndPx;
uniform float uLevel;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - max(b - float2(r), float2(0.0));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 coord) {
    float2 local = coord + uOffset;
    if (uLevel >= 0.5 && (local.x < 0.0 || local.y < 0.0 || local.x > uSize.x || local.y > uSize.y)) {
        return half4(0.0);
    }
    float2 halfSize = uSize * 0.5;
    float2 centered = local - halfSize;
    float r = centered.x < 0.0
        ? (centered.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (centered.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    r = min(r, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    float d = max(0.0, -sd);
    float fade = smoothstep(uEdgeClearPx, max(uEdgeFadeEndPx, uEdgeClearPx + 1.0), d);
    float u01 = smoothstep(0.0, 0.5, fade);
    float u12 = smoothstep(0.5, 1.0, fade);
    // Levels: 0 = sharp (1 - u01), 1 = mid (u01 - u12), 2 = full (u12), 3 = cumulative mid (u01) for SrcOver.
    float w = uLevel < 0.5 ? (1.0 - u01) : (uLevel < 1.5 ? (u01 - u12) : (uLevel < 2.5 ? u12 : u01));
    if (w <= 0.0005) {
        return half4(0.0);
    }
    return content.eval(clamp(coord, float2(0.0), uLayerBounds)) * half(w);
}
"""

/**
 * Multi-capsule variant of the pyramid mask used by the shared dock strip. The constant
 * four-iteration loop keeps the shader AGSL ES2 compliant while [uCount] bounds active capsules.
 */
internal const val LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL: String = """
uniform shader content;
uniform float uCount;
uniform float4 uRect0;
uniform float4 uRect1;
uniform float4 uRect2;
uniform float4 uRect3;
uniform float4 uRadii0;
uniform float4 uRadii1;
uniform float4 uRadii2;
uniform float4 uRadii3;
uniform float2 uEdge0;
uniform float2 uEdge1;
uniform float2 uEdge2;
uniform float2 uEdge3;
uniform float2 uLayerBounds;
uniform float uLevel;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - max(b - float2(r), float2(0.0));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 coord) {
    float maxFade = 0.0;
    for (int i = 0; i < 4; i++) {
        if (float(i) < uCount) {
            float4 rect = uRect0;
            float4 radii = uRadii0;
            float2 edge = uEdge0;
            if (i == 1) {
                rect = uRect1;
                radii = uRadii1;
                edge = uEdge1;
            } else if (i == 2) {
                rect = uRect2;
                radii = uRadii2;
                edge = uEdge2;
            } else if (i == 3) {
                rect = uRect3;
                radii = uRadii3;
                edge = uEdge3;
            }
            if (
                rect.z > 1.0 && rect.w > 1.0 &&
                coord.x >= rect.x && coord.x <= rect.x + rect.z &&
                coord.y >= rect.y && coord.y <= rect.y + rect.w
            ) {
                float2 halfSize = rect.zw * 0.5;
                float2 centered = coord - (rect.xy + halfSize);
                float r = centered.x < 0.0
                    ? (centered.y < 0.0 ? radii.x : radii.w)
                    : (centered.y < 0.0 ? radii.y : radii.z);
                r = min(r, min(halfSize.x, halfSize.y));
                float sd = sdRoundedRect(centered, halfSize, r);
                float d = max(0.0, -sd);
                maxFade = max(maxFade, smoothstep(edge.x, max(edge.y, edge.x + 1.0), d));
            }
        }
    }
    if (maxFade <= 0.0005 && uLevel >= 0.5) {
        return half4(0.0);
    }
    float u01 = smoothstep(0.0, 0.5, maxFade);
    float u12 = smoothstep(0.5, 1.0, maxFade);
    float w = uLevel < 0.5 ? (1.0 - u01) : (uLevel < 1.5 ? (u01 - u12) : u12);
    if (w <= 0.0005) {
        return half4(0.0);
    }
    return content.eval(clamp(coord, float2(0.0), uLayerBounds)) * half(w);
}
"""

/**
 * Builds the `L1 + L2` premultiplied blurred overlay (`w1 * I1 + w2 * I2`, with alpha
 * `w1 + w2 = u01 = 1 - w0`). Compositing this overlay over sharp native-resolution `I0` with
 * standard `BlendMode.SrcOver` produces the exact 3-level partition-of-unity pyramid
 * `w0 * I0 + w1 * I1 + w2 * I2` while eliminating the `mask0` shader pass completely and allowing
 * `L1`/`L2` to execute on a `0.5x` Nyquist-safe layer (4x fewer pixels).
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun buildLiquidPyramidBlurOverlayEffect(
    mask1: RuntimeShader,
    mask2: RuntimeShader,
    fullBlurPx: Float,
    cachedMidBlur: RenderEffect? = null,
    cachedFullBlur: RenderEffect? = null,
): RenderEffect {
    val clampedFull = fullBlurPx.coerceAtLeast(0.5f)
    val midBlur = resolvePyramidMidBlurPx(clampedFull)
    val l1 = cachedMidBlur ?: RenderEffect.createBlurEffect(midBlur, midBlur, Shader.TileMode.CLAMP)
    val m1 = RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(mask1, "content"), l1)
    val l2 = cachedFullBlur ?: RenderEffect.createBlurEffect(clampedFull, clampedFull, Shader.TileMode.CLAMP)
    val m2 = RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(mask2, "content"), l2)
    return RenderEffect.createBlendModeEffect(m1, m2, android.graphics.BlendMode.PLUS)
}

/**
 * Single-DAG 3-level pyramid blur (`SrcOver(I0, PLUS(w1 * I1, w2 * I2))`) used when `fullBlurPx`
 * is below the half-res threshold (`< 8px`): avoids the `mask0` RuntimeShader pass entirely by
 * feeding the identity pass-through `createOffsetEffect(0, 0)` directly into `BlendMode.SRC_OVER`.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun buildLiquidPyramidBlurEffect(
    mask1: RuntimeShader,
    mask2: RuntimeShader,
    fullBlurPx: Float,
    cachedMidBlur: RenderEffect? = null,
    cachedFullBlur: RenderEffect? = null,
): RenderEffect {
    val overlay = buildLiquidPyramidBlurOverlayEffect(
        mask1 = mask1,
        mask2 = mask2,
        fullBlurPx = fullBlurPx,
        cachedMidBlur = cachedMidBlur,
        cachedFullBlur = cachedFullBlur,
    )
    val identity = RenderEffect.createOffsetEffect(0f, 0f)
    return RenderEffect.createBlendModeEffect(identity, overlay, android.graphics.BlendMode.SRC_OVER)
}
