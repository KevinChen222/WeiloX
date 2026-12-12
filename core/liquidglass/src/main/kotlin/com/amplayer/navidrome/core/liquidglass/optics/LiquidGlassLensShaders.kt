package com.amplayer.navidrome.core.liquidglass.optics

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal const val LIQUID_GLASS_PLANAR_FACE_AGSL: String = """
uniform shader content;
uniform float4 uFaceParams;
uniform float4 uFaceFill;

half4 main(float2 coord) {
    half4 sampled = content.eval(coord);
    float a = max(float(sampled.a), 0.0001);
    float3 c = float3(sampled.rgb) / a;
    float Y = dot(c, float3(0.2126, 0.7152, 0.0722));
    if (uFaceParams.w > 0.0001) {
        float gain = clamp(1.0 - Y * uFaceParams.w, 0.0, 1.0);
        c = mix(float3(Y * gain), c * gain, 1.0 + 0.3 * (1.0 - gain));
        Y = dot(c, float3(0.2126, 0.7152, 0.0722));
    }
    c = (Y * (uFaceParams.z - uFaceParams.y) + uFaceParams.y) + (c - float3(Y)) * uFaceParams.x;
    c = mix(c, uFaceFill.rgb, uFaceFill.a);
    c = clamp(c, float3(0.0), float3(1.0));
    return half4(half3(c * float(sampled.a)), sampled.a);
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
    float2 q = abs(p) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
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
    float a = max(float(sampled.a), 0.0001);
    float3 c = float3(sampled.rgb) / a;
    float Y = dot(c, float3(0.2126, 0.7152, 0.0722));
    if (faceParams.w > 0.0001) {
        float gain = clamp(1.0 - Y * faceParams.w, 0.0, 1.0);
        c = mix(float3(Y * gain), c * gain, 1.0 + 0.3 * (1.0 - gain));
        Y = dot(c, float3(0.2126, 0.7152, 0.0722));
    }
    c = (Y * (faceParams.z - faceParams.y) + faceParams.y) + (c - float3(Y)) * faceParams.x;
    c = mix(c, faceFill.rgb, faceFill.a);
    c = clamp(c, float3(0.0), float3(1.0));
    return half4(half3(c * float(sampled.a)), sampled.a);
}

half4 main(float2 coord) {
    float2 local = coord + uOffset;
    float2 halfSize = uSize * 0.5;
    float2 centered = local - halfSize;
    float r = centered.x < 0.0
        ? (centered.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (centered.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    r = min(r, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    float2 sampleCoord = coord;
    float2 grad = float2(0.0);
    bool hasGrad = false;
    if (sd < 0.0 && -sd < uRefractionHeight) {
        float h = max(uRefractionHeight, 1.0);
        float circleH = h + sd;
        float d = (1.0 - sqrt(max(0.0, 1.0 - (circleH * circleH) / (h * h)))) * uRefractionAmount;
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
