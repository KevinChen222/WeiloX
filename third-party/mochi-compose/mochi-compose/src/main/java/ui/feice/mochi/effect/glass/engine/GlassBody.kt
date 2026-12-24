// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:multiple-emitters-check")

package ui.feice.mochi.effect.glass.engine

import android.graphics.BlendMode as AndroidBlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.effect
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import ui.feice.mochi.effect.glass.GlassDrawSuppression
import ui.feice.mochi.effect.glass.LocalMochiGlassDark
import ui.feice.mochi.effect.glass.LocalMochiGlassShadow
import ui.feice.mochi.effect.glass.LocalMochiGlassTuning
import ui.feice.mochi.effect.glass.MochiGlassContent
import ui.feice.mochi.effect.glass.MochiGlassTuning
import ui.feice.mochi.effect.glass.SolidColorBackdrop
import ui.feice.mochi.effect.glass.resolveSourceGeneration
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiGlassStyle
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.smoothstep

/** Maximum number of partner shapes merged with a primary glass shape. */
internal const val GlassMergeMax: Int = 11

/** Shared identity callback for zero-allocation default transforms. */
internal val DefaultGlassUnit: () -> Float = { 1f }

/** Shared zero callback for zero-allocation default translations. */
internal val DefaultGlassZero: () -> Float = { 0f }

/** Partner rounded rectangle participating in a multi-shape glass union. */
@Immutable
internal data class GlassMergePartner(val rect: Rect, val radius: Float, val smooth: Float)

/** Multi-shape glass geometry payload in local pixel coordinates. */
@Stable
internal data class GlassMerge(val shape: Rect, val partners: List<GlassMergePartner>) {
    constructor(shape: Rect, partner: Rect, partnerRadius: Float, smooth: Float) :
        this(shape, listOf(GlassMergePartner(partner, partnerRadius, smooth)))
}

/** Reusable zero-allocation buffer for multi-shape glass geometry in local pixel coordinates. */
internal class GlassMergeBuffer {
    var mainLeft: Float = 0f
    var mainTop: Float = 0f
    var mainRight: Float = 0f
    var mainBottom: Float = 0f
    var mainRadius: Float = 0f
    var partnerCount: Int = 0
    val pLeft: FloatArray = FloatArray(GlassMergeMax)
    val pTop: FloatArray = FloatArray(GlassMergeMax)
    val pRight: FloatArray = FloatArray(GlassMergeMax)
    val pBottom: FloatArray = FloatArray(GlassMergeMax)
    val pRadius: FloatArray = FloatArray(GlassMergeMax)
    val pSmooth: FloatArray = FloatArray(GlassMergeMax)

    fun setMain(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        mainLeft = left
        mainTop = top
        mainRight = right
        mainBottom = bottom
        mainRadius = radius
        partnerCount = 0
    }

    fun addPartner(left: Float, top: Float, right: Float, bottom: Float, radius: Float, smooth: Float) {
        val i = partnerCount
        if (i >= GlassMergeMax) return
        pLeft[i] = left
        pTop[i] = top
        pRight[i] = right
        pBottom[i] = bottom
        pRadius[i] = radius
        pSmooth[i] = smooth
        partnerCount = i + 1
    }
}

/**
 * Clean-room Apache-2.0 optical glass renderer built on `io.github.kyant0:backdrop:1.0.6`.
 *
 * - On Android 13+ (API 33+) with [MochiGraphicsLevel.High] and [MochiGraphics.shaders], renders
 *   live backdrop vibrancy, hardware Gaussian blur, size-clamped edge lens refraction (for
 *   single rounded/capsule shapes), directional specular rim highlight, ambient elevation shadow,
 *   translucent surface tinting, and press/drag radial luminance bloom driven by [LocalMochiGlassTuning].
 * - On Android 12 (API 31–32) with [MochiGraphics.blur], degrades cleanly to hardware blur +
 *   translucent veil + specular hairline without invoking any `RuntimeShader`.
 * - On Android 10–11 (API 29–30), [MochiGraphicsLevel.Mid]/[MochiGraphicsLevel.Low], or
 *   [SolidColorBackdrop] fast paths, renders a crisp translucent/frosted fallback with zero
 *   offscreen RenderEffect allocation.
 */
@Composable
internal fun GlassBody(
    backdrop: Backdrop,
    glass: MochiGlass,
    modifier: Modifier = Modifier,
    scaleX: () -> Float = DefaultGlassUnit,
    scaleY: () -> Float = DefaultGlassUnit,
    translationX: () -> Float = DefaultGlassZero,
    translationY: () -> Float = DefaultGlassZero,
    @Suppress("UNUSED_PARAMETER") faceBackdrop: Backdrop = backdrop,
    alpha: () -> Float = DefaultGlassUnit,
    cornerRadius: Dp? = null,
    glow: GlassGlowState? = null,
    cornerRadiusPx: (() -> Float)? = null,
    merge: (() -> GlassMerge?)? = null,
    dark: (() -> Boolean)? = null,
    hold: (() -> Rect?)? = null,
    @Suppress("UNUSED_PARAMETER") recipeSide: (() -> Float?)? = null,
    recipeThick: (() -> Float)? = null,
    shadowScale: () -> Float = DefaultGlassUnit,
    freezeBackdrop: (() -> Boolean)? = null,
    fillMerge: ((GlassMergeBuffer) -> Boolean)? = null,
    liveRect: (() -> Rect)? = null,
    liveDroplet: (() -> Rect?)? = null,
    liveDropletRadiusPx: (() -> Float)? = null,
    liveSmoothPx: (() -> Float)? = null,
    backdropEpoch: (() -> Long)? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val themeDark = MochiTheme.colorScheme.isDark
    val density = LocalDensity.current.density
    val tuning = LocalMochiGlassTuning.current
    val globalShadow = LocalMochiGlassShadow.current
    val baseShape = remember(cornerRadius) { cornerRadius?.let { MochiRoundedRectangle(it) } ?: MochiCapsule }
    val radiusShapeCache = remember { QuantizedRoundedShapeCache() }
    val rimCache = remember { GlassSpecularRimCache() }
    val varBlurShaderCache = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) MochiVarBlurShaderCache() else null
    }
    val faceEffectCache = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) MochiGlasmioFaceEffectCache() else null
    }
    val hasMerge = merge != null || fillMerge != null
    val mergeBuf = if (hasMerge) remember { GlassMergeBuffer() } else null
    val mergeOutlineCache = if (hasMerge) remember { GlassMergeOutlineCache() } else null
    val isSolidBackdrop = backdrop is SolidColorBackdrop

    val resolvedDark = dark?.invoke() ?: themeDark
    val contentColor = if (glass.tint == null) MochiGlassContent.label(resolvedDark) else LocalContentColor.current

    // Power-saving tier, solid-color backdrop fast path, or API 29-30 static frosted fallback.
    val useStaticFallback = MochiGraphics.level < MochiGraphicsLevel.High ||
        isSolidBackdrop ||
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (!MochiGraphics.shaders && !MochiGraphics.blur)

    if (useStaticFallback) {
        StaticFrostedGlassBody(
            glass = glass,
            isDark = resolvedDark,
            baseShape = baseShape,
            radiusShapeCache = radiusShapeCache,
            rimCache = rimCache,
            density = density,
            tuning = tuning,
            modifier = modifier,
            scaleX = scaleX,
            scaleY = scaleY,
            translationX = translationX,
            translationY = translationY,
            alpha = alpha,
            cornerRadius = cornerRadius,
            cornerRadiusPx = cornerRadiusPx,
            glow = glow,
            merge = merge,
            fillMerge = fillMerge,
            mergeBuf = mergeBuf,
            mergeOutlineCache = mergeOutlineCache,
            liveRect = liveRect,
            contentColor = contentColor,
            content = content,
        )
        return
    }

    val isApi33Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && MochiGraphics.shaders
    val tintVeilColor = resolveGlassSurfaceVeil(glass, resolvedDark, tuning)

    val isTransformAnimated = scaleX !== DefaultGlassUnit ||
        scaleY !== DefaultGlassUnit ||
        translationX !== DefaultGlassZero ||
        translationY !== DefaultGlassZero
    if (shouldUseLiveScreenSpaceGlass(
            hasLiveRect = liveRect != null,
            hasFreezeBackdrop = freezeBackdrop != null,
            hasMerge = hasMerge,
            hasGlow = glow != null,
            hasDynamicThickness = recipeThick != null,
            isTransformAnimated = isTransformAnimated,
        )
    ) {
        LiveScreenSpaceGlassBody(
            backdrop = backdrop,
            backdropEpoch = backdropEpoch,
            glass = glass,
            isDark = resolvedDark,
            isApi33Plus = isApi33Plus,
            tintVeilColor = tintVeilColor,
            cornerRadius = cornerRadius,
            cornerRadiusPx = cornerRadiusPx,
            liveRect = liveRect,
            liveDroplet = liveDroplet,
            liveDropletRadiusPx = liveDropletRadiusPx,
            liveSmoothPx = liveSmoothPx,
            freezeBackdrop = freezeBackdrop,
            hold = hold,
            scaleX = scaleX,
            scaleY = scaleY,
            translationX = translationX,
            translationY = translationY,
            alpha = alpha,
            shadowScale = shadowScale,
            globalShadow = globalShadow,
            tuning = tuning,
            rimCache = rimCache,
            modifier = modifier,
            contentColor = contentColor,
            content = content,
        )
        return
    }

    val glassModifier = modifier.drawBackdrop(
        backdrop = backdrop,
        shape = {
            val mergeOutline = if (mergeBuf != null && mergeOutlineCache != null) {
                mergeOutlineCache.resolve(
                    dens = density,
                    cornerRadius = cornerRadius,
                    cornerRadiusPx = cornerRadiusPx,
                    sx = scaleX(),
                    sy = scaleY(),
                    merge = merge,
                    fillMerge = fillMerge,
                    mergeBuf = mergeBuf,
                )
            } else {
                null
            }
            when {
                mergeOutline != null -> mergeOutlineCache!!.fixedShape(mergeOutline)
                cornerRadiusPx != null -> radiusShapeCache.get(cornerRadiusPx() / density)
                else -> baseShape
            }
        },
        effects = {
            val minDim = min(size.width, size.height)
            if (minDim.isFinite() && minDim >= MinBackdropEffectPx) {
                val thickFactor = (recipeThick?.invoke() ?: 1f).coerceIn(0f, 1f)
                val blurDp = resolveGlassBlurDp(glass.style, thickFactor, tuning)
                val blurPx = blurDp.toPx() * MochiGraphics.blurScale
                val useVariableBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    isApi33Plus &&
                    MochiGraphics.blur &&
                    blurPx > 0.5f &&
                    glass.style != MochiGlassStyle.Frosted &&
                    !hasMerge &&
                    varBlurShaderCache != null
                if (useVariableBlur && varBlurShaderCache != null) {
                    val radiusPx = cornerRadiusPx?.invoke()
                        ?: cornerRadius?.toPx()
                        ?: (minDim * 0.5f)
                    val clampedRadiusPx = if (radiusPx.isFinite()) {
                        radiusPx.coerceIn(0f, minDim * 0.5f)
                    } else {
                        minDim * 0.5f
                    }
                    val edgeClearPx = resolveMochiEdgeClearRimPx(minDim, density)
                    val edgeFadeEndPx = resolveMochiEdgeFadeEndPx(minDim, density, edgeClearPx)
                    val varBlurEffect = if (blurPx > 0.05f) {
                        runCatching {
                            buildMochiVariableBlurEffect(
                                cache = requireNotNull(varBlurShaderCache),
                                panelWidthPx = size.width,
                                panelHeightPx = size.height,
                                panelOffsetXPx = 0f,
                                panelOffsetYPx = 0f,
                                cornerRadiusPx = clampedRadiusPx,
                                layerW = size.width.roundToInt().coerceAtLeast(1),
                                layerH = size.height.roundToInt().coerceAtLeast(1),
                                fullBlurPx = blurPx,
                                edgeClearPx = edgeClearPx,
                                edgeFadeEndPx = edgeFadeEndPx,
                            )
                        }.getOrNull()
                    } else {
                        null
                    }
                    if (varBlurEffect != null) {
                        effect(varBlurEffect)
                    } else {
                        blur(blurPx)
                    }
                } else if (MochiGraphics.blur && blurPx > 0.5f) {
                    blur(blurPx)
                }
                if (isApi33Plus && glass.style != MochiGlassStyle.Frosted && !hasMerge) {
                    val refrHeightDp = if (glass.style == MochiGlassStyle.Thick) {
                        tuning.thickRefractionHeight
                    } else {
                        tuning.refractionHeight
                    }
                    val refrAmountDp = if (glass.style == MochiGlassStyle.Thick) {
                        tuning.thickRefractionAmount
                    } else {
                        tuning.refractionAmount
                    }
                    computeClampedLensParams(
                        widthPx = size.width,
                        heightPx = size.height,
                        desiredRefractionHeightPx = refrHeightDp.toPx(),
                        desiredRefractionAmountPx = refrAmountDp.toPx(),
                    )?.let { clamped ->
                        lens(
                            refractionHeight = clamped.refractionHeightPx,
                            refractionAmount = clamped.refractionAmountPx,
                            depthEffect = tuning.depthEffect,
                            chromaticAberration = tuning.chromaticAberration,
                        )
                    }
                }
                if (isApi33Plus && tuning.vibrancy && glass.style != MochiGlassStyle.Frosted) {
                    applyGlasmioFaceTransfer(
                        cache = faceEffectCache,
                        isDark = resolvedDark,
                        isThick = glass.style == MochiGlassStyle.Thick,
                        tuning = tuning,
                    )
                }
            }
        },
        // Specular bevel is drawn continuously inline in onDrawFront (zero offscreen HighlightNode
        // allocation and zero post-settle BlendMode.Plus flash when morph settles).
        highlight = { null },
        shadow = {
            val s = (globalShadow() * shadowScale() * alpha()).coerceIn(0f, 1f)
            if (s <= 0.01f || tuning.shadowRadius <= 0.dp) {
                null
            } else {
                val shadowAlpha = if (resolvedDark) tuning.shadowAlphaDark else tuning.shadowAlphaLight
                Shadow(
                    radius = tuning.shadowRadius,
                    offset = DpOffset(0.dp, tuning.shadowOffsetY),
                    color = Color.Black.copy(alpha = shadowAlpha.coerceIn(0f, 1f)),
                    alpha = s,
                )
            }
        },
        layerBlock = {
            val usingMerge = fillMerge != null || merge?.invoke() != null
            this.scaleX = if (usingMerge) 1f else scaleX()
            this.scaleY = if (usingMerge) 1f else scaleY()
            this.translationX = if (usingMerge) 0f else translationX()
            this.translationY = if (usingMerge) 0f else translationY()
            val a = alpha()
            this.alpha = if (a >= 0.999f) 1f else a.coerceIn(0f, 1f)
        },
        onDrawBackdrop = { drawBg ->
            if (shouldDrawGlassBackdrop(alpha(), GlassDrawSuppression.depth, size.width, size.height)) {
                drawBg()
            }
        },
        onDrawSurface = {
            if (size.width >= 1f && size.height >= 1f) {
                if (tintVeilColor.alpha > 0.001f) {
                    drawRect(tintVeilColor)
                }
                if (glow != null && glow.progress > 0.001f) {
                    drawGlassPressBloom(glow, resolvedDark, tuning, rimCache)
                }
            }
        },
        onDrawFront = {
            if (size.width >= 1f && size.height >= 1f) {
                if (hasMerge && mergeBuf != null && mergeOutlineCache != null) {
                    val mergeOutline = mergeOutlineCache.resolve(
                        dens = density,
                        cornerRadius = cornerRadius,
                        cornerRadiusPx = cornerRadiusPx,
                        sx = scaleX(),
                        sy = scaleY(),
                        merge = merge,
                        fillMerge = fillMerge,
                        mergeBuf = mergeBuf,
                    )
                    if (mergeOutline != null) {
                        drawGlassSpecularRimOutline(
                            outline = mergeOutline,
                            isDark = resolvedDark,
                            pressBoost = glow?.surfaceLift ?: 0f,
                            tuning = tuning,
                            cache = rimCache,
                        )
                    }
                } else {
                    val currentShape = if (cornerRadiusPx != null) {
                        radiusShapeCache.get(cornerRadiusPx() / density)
                    } else {
                        baseShape
                    }
                    drawGlassSpecularRim(
                        shape = currentShape,
                        isDark = resolvedDark,
                        pressBoost = glow?.surfaceLift ?: 0f,
                        tuning = tuning,
                        cache = rimCache,
                    )
                }
            }
        },
    )

    CompositionLocalProvider(
        LocalMochiGlassDark provides resolvedDark,
        LocalContentColor provides contentColor,
    ) {
        Box(glassModifier, content = content)
    }
}

internal fun shouldDrawGlassBackdrop(
    alpha: Float,
    suppressionDepth: Int,
    widthPx: Float,
    heightPx: Float,
): Boolean = suppressionDepth == 0 &&
    alpha.isFinite() &&
    alpha > 0.001f &&
    widthPx.isFinite() &&
    heightPx.isFinite() &&
    widthPx >= 1f &&
    heightPx >= 1f

/**
 * Pure gate deciding whether [GlassBody] routes to [LiveScreenSpaceGlassBody]:
 * - Stage 1 caches the untransformed 1:1 screen-space blurred (+ Glasmio face-transferred) backdrop
 *   strictly over the compact grow-only sweep ROI (zero per-frame Gaussian blur during 120Hz morph).
 * - Stage 2 shades live-rect exterior `erfc` shadow, UV-clamped SDF edge lens refraction, native
 *   1.0x rounded-rect clip, translucent veil, and 1:1 specular rim in true screen coordinates so
 *   background content never zooms or scales with the expanding/collapsing menu.
 */
internal fun shouldUseLiveScreenSpaceGlass(
    hasLiveRect: Boolean,
    hasFreezeBackdrop: Boolean,
    hasMerge: Boolean,
    hasGlow: Boolean,
    hasDynamicThickness: Boolean,
    isTransformAnimated: Boolean,
): Boolean = !hasMerge && !hasGlow && !hasDynamicThickness && (hasLiveRect || (hasFreezeBackdrop && isTransformAnimated))

/**
 * Nyquist-lossless backdrop sampling scale for Stage-1 ROI blur caching: uses `0.5x` whenever
 * Gaussian blur radius is `>= 8px` without chromatic aberration (4x fewer shaded pixels), else `1.0x`.
 */
internal fun resolveLiveGlassSamplingScale(
    blurPx: Float,
    chromaticAberration: Boolean,
    allowHalfRes: Boolean = true,
): Float = if (allowHalfRes && !chromaticAberration && blurPx.isFinite() && blurPx >= 8f) 0.5f else 1f

/** Pixel band where the variable blur stays fully clear before ramping to full sigma. */
internal data class MochiEdgeClearBlurBand(val clearRimPx: Float, val fadeEndPx: Float)

/**
 * Resolves the edge-clear SDF variable-blur band for a glass silhouette: a hairline optically clear
 * rim (1.25–2.0dp) that ramps up to the full Gaussian sigma by 8–22dp inward.
 */
private fun resolveMochiEdgeClearRimPx(minDimensionPx: Float, density: Float): Float {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val minDimDp = if (minDimensionPx.isFinite() && minDimensionPx > 0f) {
        minDimensionPx / safeDensity
    } else {
        0f
    }
    val clearRimDp = (minDimDp * 0.045f).coerceIn(1.25f, 2.0f)
    return (clearRimDp * safeDensity).coerceAtLeast(1f)
}

private fun resolveMochiEdgeFadeEndPx(minDimensionPx: Float, density: Float, clearRimPx: Float): Float {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val minDimDp = if (minDimensionPx.isFinite() && minDimensionPx > 0f) {
        minDimensionPx / safeDensity
    } else {
        0f
    }
    val fadeEndDp = (minDimDp * 0.25f).coerceIn(8.0f, 22.0f)
    return maxOf(fadeEndDp * safeDensity, clearRimPx + 2f)
}

internal fun resolveMochiEdgeClearBlurBand(
    minDimensionPx: Float,
    density: Float,
): MochiEdgeClearBlurBand {
    val clearRimPx = resolveMochiEdgeClearRimPx(minDimensionPx, density)
    val fadeEndPx = resolveMochiEdgeFadeEndPx(minDimensionPx, density, clearRimPx)
    return MochiEdgeClearBlurBand(clearRimPx = clearRimPx, fadeEndPx = fadeEndPx)
}

/** Fraction of the full blur radius reserved for the mid pyramid level. */
internal const val MOCHI_PYRAMID_MID_BLUR_RATIO: Float = 0.28f

/** Unit-sum blend weights for the 3-level hardware mipmap blur pyramid. */
internal data class MochiPyramidBlurWeights(val w0: Float, val w1: Float, val w2: Float)

/**
 * Resolves the sharp/mid/deep pyramid blend weights for a `0..1` edge fade: the sharp level fades
 * out across `0..0.5`, the mid level peaks at `0.5`, and the deep level fades in across `0.5..1`.
 * Weights always sum to `1`, and the sharp and deep levels never overlap.
 */
internal fun computeMochiPyramidBlurWeights(fade: Float): MochiPyramidBlurWeights {
    val t = if (fade.isFinite()) fade.coerceIn(0f, 1f) else 1f
    val u01 = smoothstep(0f, 0.5f, t)
    val u12 = smoothstep(0.5f, 1f, t)
    return MochiPyramidBlurWeights(w0 = 1f - u01, w1 = u01 - u12, w2 = u12)
}

/** Mid pyramid blur radius for a requested full blur radius in px. */
internal fun resolveMochiPyramidMidBlurPx(fullBlurPx: Float): Float =
    if (fullBlurPx.isFinite() && fullBlurPx > 0.05f) {
        (fullBlurPx * MOCHI_PYRAMID_MID_BLUR_RATIO).coerceAtLeast(0.5f)
    } else {
        0f
    }

/**
 * Single-tap SDF-faded level mask AGSL shader for the 3-level hardware mipmap pyramid. [uLevel]
 * selects the sharp (`0`), mid (`1`), or deep (`2`) weight, returning transparent black whenever
 * the selected weight is negligible so idle levels cost zero blend work.
 */
internal const val MOCHI_PYRAMID_MASK_AGSL: String = """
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
    float w = uLevel < 0.5 ? (1.0 - u01) : (uLevel < 1.5 ? (u01 - u12) : u12);
    if (w <= 0.0005) {
        return half4(0.0);
    }
    return content.eval(clamp(coord, float2(0.0), uLayerBounds)) * half(w);
}
"""

/**
 * Per-composition lazy holder for the 3-level pyramid masks. Each level owns a distinct
 * [RuntimeShader] so a single shader is never bound to two pyramid passes at once.
 */
private class MochiVarBlurShaderCache {
    private var maskL1: RuntimeShader? = null
    private var maskL2: RuntimeShader? = null

    private var cachedBlurKeyForFilters: Int = -1
    private var cachedMidBlurFilter: AndroidRenderEffect? = null
    private var cachedDeepBlurFilter: AndroidRenderEffect? = null

    private var cachedEffectValid: Boolean = false
    private var cachedEffect: AndroidRenderEffect? = null
    private var cachedWKey: Int = 0
    private var cachedHKey: Int = 0
    private var cachedOxKey: Int = 0
    private var cachedOyKey: Int = 0
    private var cachedRKey: Int = 0
    private var cachedLayerW: Int = 0
    private var cachedLayerH: Int = 0
    private var cachedBlurKey: Int = 0
    private var cachedClearKey: Int = 0
    private var cachedFadeKey: Int = 0

    fun obtain(level: Int): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val cached = when (level) {
            1 -> maskL1
            else -> maskL2
        }
        if (cached != null) return cached
        val created = runCatching { RuntimeShader(MOCHI_PYRAMID_MASK_AGSL) }.getOrNull() ?: return null
        when (level) {
            1 -> maskL1 = created
            else -> maskL2 = created
        }
        return created
    }

    fun obtainBlurFilters(
        blurKey: Int,
        midBlurPx: Float,
        fullBlurPx: Float,
    ): Pair<AndroidRenderEffect, AndroidRenderEffect> {
        val existingMid = cachedMidBlurFilter
        val existingDeep = cachedDeepBlurFilter
        if (blurKey == cachedBlurKeyForFilters && existingMid != null && existingDeep != null) {
            return existingMid to existingDeep
        }
        val mid = AndroidRenderEffect.createBlurEffect(midBlurPx, midBlurPx, Shader.TileMode.CLAMP)
        val deep = AndroidRenderEffect.createBlurEffect(fullBlurPx, fullBlurPx, Shader.TileMode.CLAMP)
        cachedBlurKeyForFilters = blurKey
        cachedMidBlurFilter = mid
        cachedDeepBlurFilter = deep
        return mid to deep
    }

    fun getCachedEffectIfMatch(
        wKey: Int,
        hKey: Int,
        oxKey: Int,
        oyKey: Int,
        rKey: Int,
        layerW: Int,
        layerH: Int,
        blurKey: Int,
        clearKey: Int,
        fadeKey: Int,
    ): AndroidRenderEffect? {
        if (
            cachedEffectValid &&
            cachedWKey == wKey &&
            cachedHKey == hKey &&
            cachedOxKey == oxKey &&
            cachedOyKey == oyKey &&
            cachedRKey == rKey &&
            cachedLayerW == layerW &&
            cachedLayerH == layerH &&
            cachedBlurKey == blurKey &&
            cachedClearKey == clearKey &&
            cachedFadeKey == fadeKey
        ) {
            return cachedEffect
        }
        return null
    }

    fun storeEffect(
        wKey: Int,
        hKey: Int,
        oxKey: Int,
        oyKey: Int,
        rKey: Int,
        layerW: Int,
        layerH: Int,
        blurKey: Int,
        clearKey: Int,
        fadeKey: Int,
        effect: AndroidRenderEffect,
    ): AndroidRenderEffect {
        cachedEffect = effect
        cachedEffectValid = true
        cachedWKey = wKey
        cachedHKey = hKey
        cachedOxKey = oxKey
        cachedOyKey = oyKey
        cachedRKey = rKey
        cachedLayerW = layerW
        cachedLayerH = layerH
        cachedBlurKey = blurKey
        cachedClearKey = clearKey
        cachedFadeKey = fadeKey
        return effect
    }
}

private fun configureMochiPyramidMaskShader(
    shader: RuntimeShader,
    panelWidthPx: Float,
    panelHeightPx: Float,
    panelOffsetXPx: Float,
    panelOffsetYPx: Float,
    cornerRadiusPx: Float,
    layerW: Int,
    layerH: Int,
    edgeClearPx: Float,
    edgeFadeEndPx: Float,
    level: Int,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    shader.setFloatUniform("uSize", panelWidthPx, panelHeightPx)
    shader.setFloatUniform("uOffset", -panelOffsetXPx, -panelOffsetYPx)
    shader.setFloatUniform("uCornerRadii", cornerRadiusPx, cornerRadiusPx, cornerRadiusPx, cornerRadiusPx)
    shader.setFloatUniform("uLayerBounds", (layerW - 1).toFloat(), (layerH - 1).toFloat())
    shader.setFloatUniform("uEdgeClearPx", edgeClearPx)
    shader.setFloatUniform("uEdgeFadeEndPx", edgeFadeEndPx)
    shader.setFloatUniform("uLevel", level.toFloat())
}

/**
 * Builds the 3-level Skia hardware mipmap blur pyramid for a menu rounded rect: sharp `L0`, mid
 * `L1` clamped blur, and full `L2` clamped blur, each weighted by an SDF-faded mask and accumulated
 * with `BlendMode.PLUS`.
 */
private fun buildMochiVariableBlurEffect(
    cache: MochiVarBlurShaderCache,
    panelWidthPx: Float,
    panelHeightPx: Float,
    panelOffsetXPx: Float,
    panelOffsetYPx: Float,
    cornerRadiusPx: Float,
    layerW: Int,
    layerH: Int,
    fullBlurPx: Float,
    edgeClearPx: Float,
    edgeFadeEndPx: Float,
): AndroidRenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    if (panelWidthPx <= 2f || panelHeightPx <= 2f || fullBlurPx <= 0.05f) return null
    val midBlurPx = resolveMochiPyramidMidBlurPx(fullBlurPx)
    if (midBlurPx <= 0f) return null
    val wKey = (panelWidthPx * 4f).roundToInt()
    val hKey = (panelHeightPx * 4f).roundToInt()
    val oxKey = (panelOffsetXPx * 4f).roundToInt()
    val oyKey = (panelOffsetYPx * 4f).roundToInt()
    val rKey = (cornerRadiusPx * 4f).roundToInt()
    val blurKey = (fullBlurPx * 4f).roundToInt()
    val clearKey = (edgeClearPx * 4f).roundToInt()
    val fadeKey = (edgeFadeEndPx * 4f).roundToInt()
    cache.getCachedEffectIfMatch(
        wKey = wKey,
        hKey = hKey,
        oxKey = oxKey,
        oyKey = oyKey,
        rKey = rKey,
        layerW = layerW,
        layerH = layerH,
        blurKey = blurKey,
        clearKey = clearKey,
        fadeKey = fadeKey,
    )?.let { return it }

    val maskL1 = cache.obtain(level = 1) ?: return null
    val maskL2 = cache.obtain(level = 2) ?: return null
    configureMochiPyramidMaskShader(
        shader = maskL1,
        panelWidthPx = panelWidthPx,
        panelHeightPx = panelHeightPx,
        panelOffsetXPx = panelOffsetXPx,
        panelOffsetYPx = panelOffsetYPx,
        cornerRadiusPx = cornerRadiusPx,
        layerW = layerW,
        layerH = layerH,
        edgeClearPx = edgeClearPx,
        edgeFadeEndPx = edgeFadeEndPx,
        level = 1,
    )
    configureMochiPyramidMaskShader(
        shader = maskL2,
        panelWidthPx = panelWidthPx,
        panelHeightPx = panelHeightPx,
        panelOffsetXPx = panelOffsetXPx,
        panelOffsetYPx = panelOffsetYPx,
        cornerRadiusPx = cornerRadiusPx,
        layerW = layerW,
        layerH = layerH,
        edgeClearPx = edgeClearPx,
        edgeFadeEndPx = edgeFadeEndPx,
        level = 2,
    )
    val (midBlur, deepBlur) = cache.obtainBlurFilters(
        blurKey = blurKey,
        midBlurPx = midBlurPx,
        fullBlurPx = fullBlurPx,
    )
    val mid = AndroidRenderEffect.createChainEffect(
        AndroidRenderEffect.createRuntimeShaderEffect(maskL1, "content"),
        midBlur,
    )
    val deep = AndroidRenderEffect.createChainEffect(
        AndroidRenderEffect.createRuntimeShaderEffect(maskL2, "content"),
        deepBlur,
    )
    // SrcOver(I0, PLUS(w1 * I1, w2 * I2)) == w0 * I0 + w1 * I1 + w2 * I2 without a mask0 pass.
    val overlay = AndroidRenderEffect.createBlendModeEffect(mid, deep, AndroidBlendMode.PLUS)
    val identity = AndroidRenderEffect.createOffsetEffect(0f, 0f)
    val effect = AndroidRenderEffect.createBlendModeEffect(identity, overlay, AndroidBlendMode.SRC_OVER)
    return cache.storeEffect(
        wKey = wKey,
        hKey = hKey,
        oxKey = oxKey,
        oyKey = oyKey,
        rKey = rKey,
        layerW = layerW,
        layerH = layerH,
        blurKey = blurKey,
        clearKey = clearKey,
        fadeKey = fadeKey,
        effect = effect,
    )
}

/**
 * Pure grow-only ROI solver in container-local pixels. Reuses [prevRoi] unchanged whenever it
 * already encloses `liveRect.inflate(effectPadPx)` clamped to `[0..containerW, 0..containerH]`,
 * otherwise expands (union with [hintRect] and [prevRoi]), snaps outward to [stepPx], and clamps.
 */
internal fun computeScreenSpaceGlassRoi(
    liveRect: Rect,
    hintRect: Rect?,
    prevRoi: Rect?,
    containerW: Float,
    containerH: Float,
    effectPadPx: Float,
    stepPx: Float = 32f,
): Rect {
    val safeW = if (containerW.isFinite()) containerW.coerceAtLeast(1f) else 1f
    val safeH = if (containerH.isFinite()) containerH.coerceAtLeast(1f) else 1f
    val pad = if (effectPadPx.isFinite()) effectPadPx.coerceAtLeast(0f) else 0f
    val step = if (stepPx.isFinite() && stepPx >= 1f) stepPx else 32f

    fun clampRect(r: Rect): Rect {
        val l = (if (r.left.isFinite()) r.left else 0f).coerceIn(0f, max(0f, safeW - 1f))
        val t = (if (r.top.isFinite()) r.top else 0f).coerceIn(0f, max(0f, safeH - 1f))
        val ri = (if (r.right.isFinite()) r.right else safeW).coerceIn(l + 1f, safeW)
        val b = (if (r.bottom.isFinite()) r.bottom else safeH).coerceIn(t + 1f, safeH)
        return Rect(l, t, ri, b)
    }

    val required = clampRect(liveRect.inflate(pad))
    if (prevRoi != null &&
        prevRoi.left <= required.left + 0.5f &&
        prevRoi.top <= required.top + 0.5f &&
        prevRoi.right >= required.right - 0.5f &&
        prevRoi.bottom >= required.bottom - 0.5f
    ) {
        return prevRoi
    }

    var union = required
    if (hintRect != null &&
        hintRect.left.isFinite() &&
        hintRect.top.isFinite() &&
        hintRect.right.isFinite() &&
        hintRect.bottom.isFinite() &&
        hintRect.width > 0f &&
        hintRect.height > 0f
    ) {
        val clampedHint = clampRect(hintRect.inflate(pad))
        union = Rect(
            left = min(union.left, clampedHint.left),
            top = min(union.top, clampedHint.top),
            right = max(union.right, clampedHint.right),
            bottom = max(union.bottom, clampedHint.bottom),
        )
    }
    if (prevRoi != null) {
        union = Rect(
            left = min(union.left, prevRoi.left),
            top = min(union.top, prevRoi.top),
            right = max(union.right, prevRoi.right),
            bottom = max(union.bottom, prevRoi.bottom),
        )
    }
    val snapped = Rect(
        left = floor(union.left / step) * step,
        top = floor(union.top / step) * step,
        right = ceil(union.right / step) * step,
        bottom = ceil(union.bottom / step) * step,
    )
    return clampRect(snapped)
}

/**
 * Pure Stage-1 re-bake gate for [LiveScreenSpaceGlassNode]:
 * - Returns `false` when [backdropEpoch] is `0L` so lazy/cold backdrops never lock in a blank bake.
 * - Returns `true` on initial valid bake (`!hasBaked`) or whenever ROI/geometry/style changes.
 * - While settled (`!isActivelyMorphing`), refreshes whenever a live [backdropEpoch] advances
 *   (e.g. Now Playing fluid background), while staying at 0 redraws on static pages.
 * - Mid-morph (`isActivelyMorphing`), suppresses redundant epoch-only re-bakes once a valid ROI
 *   bake exists so 120Hz menu expansion incurs zero per-frame Gaussian blur passes.
 */
internal fun shouldRebakeScreenSpaceGlassBackdrop(
    hasBaked: Boolean,
    backdropEpoch: Long,
    lastBakedEpoch: Long,
    isActivelyMorphing: Boolean,
    geometryOrStyleChanged: Boolean,
    freezeBackdrop: Boolean = false,
): Boolean {
    if (backdropEpoch == 0L) return false
    if (!hasBaked || geometryOrStyleChanged) return true
    if (freezeBackdrop) return false
    return backdropEpoch > 0L && backdropEpoch != lastBakedEpoch && !isActivelyMorphing
}

/**
 * Pure gate for moving the SDF variable blur + face transfer off the frame-0 static bake layer and
 * onto the live [LiveScreenSpaceGlassNode] lens layer.
 *
 * Always returns `false`: [LiveScreenSpaceGlassNode] chains `MOCHI_LIVE_LENS_AGSL` refraction after
 * Stage 1, so a pre-refraction variable blur evaluates `d_sampled = d + |disp(d)|`
 * non-monotonically, bypassing `L0` and creating a `10-20dp` blur valley discontinuity. A uniform
 * Stage-1 Gaussian blur + face transfer instead produces a seamless backdrop at 1/3 of the
 * offscreen blur cost.
 */
internal fun shouldUseLiveScreenSpaceVariableBlur(
    sdkInt: Int,
    isApi33Plus: Boolean,
    blurEnabled: Boolean,
    scaledBlurPx: Float,
    isFrosted: Boolean,
    hasLensParams: Boolean,
): Boolean = false

/**
 * Derives the live screen-space rounded-rect bounds inside an untransformed container of size
 * `[containerW] x [containerH]` for callers that animate via centered `scaleX/Y` + `translationX/Y`
 * (such as `MochiRadialMenu`).
 */
internal fun computeLiveGlassRectFromTransform(
    containerW: Float,
    containerH: Float,
    scaleX: Float,
    scaleY: Float,
    translationX: Float,
    translationY: Float,
): Rect {
    val safeW = if (containerW.isFinite()) containerW.coerceAtLeast(0f) else 0f
    val safeH = if (containerH.isFinite()) containerH.coerceAtLeast(0f) else 0f
    val sx = if (scaleX.isFinite()) scaleX.coerceAtLeast(0f) else 1f
    val sy = if (scaleY.isFinite()) scaleY.coerceAtLeast(0f) else 1f
    val tx = if (translationX.isFinite()) translationX else 0f
    val ty = if (translationY.isFinite()) translationY else 0f
    val liveW = safeW * sx
    val liveH = safeH * sy
    val cx = safeW * 0.5f + tx
    val cy = safeH * 0.5f + ty
    return Rect(
        left = cx - liveW * 0.5f,
        top = cy - liveH * 0.5f,
        right = cx + liveW * 0.5f,
        bottom = cy + liveH * 0.5f,
    )
}

/**
 * Two-stage 1:1 screen-space live Liquid Glass surface for animated menus, popovers, and radial
 * overlays (`MochiAnchoredMenuOverlay`, `DropdownOverlay`, `MochiPopover`, `MenuSubmenu`,
 * `MochiRadialMenu`).
 *
 * Eliminates pre-rendered scaled-backdrop artifacts by keeping the cached blurred ROI locked in
 * true screen coordinates while shading the live moving silhouette, UV-clamped SDF lens refraction,
 * translucent veil, 1:1 specular bevel, and analytical `erfc` exterior shadow at 120Hz.
 */
@Composable
private fun LiveScreenSpaceGlassBody(
    backdrop: Backdrop,
    backdropEpoch: (() -> Long)?,
    glass: MochiGlass,
    isDark: Boolean,
    isApi33Plus: Boolean,
    tintVeilColor: Color,
    cornerRadius: Dp?,
    cornerRadiusPx: (() -> Float)?,
    liveRect: (() -> Rect)?,
    liveDroplet: (() -> Rect?)? = null,
    liveDropletRadiusPx: (() -> Float)? = null,
    liveSmoothPx: (() -> Float)? = null,
    freezeBackdrop: (() -> Boolean)? = null,
    hold: (() -> Rect?)?,
    scaleX: () -> Float,
    scaleY: () -> Float,
    translationX: () -> Float,
    translationY: () -> Float,
    alpha: () -> Float,
    shadowScale: () -> Float,
    globalShadow: () -> Float,
    tuning: MochiGlassTuning,
    rimCache: GlassSpecularRimCache,
    modifier: Modifier,
    contentColor: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    val hasExplicitLiveRect = liveRect != null
    val liveGlassModifier = modifier.then(
        LiveScreenSpaceGlassElement(
            backdrop = backdrop,
            backdropEpoch = backdropEpoch,
            glass = glass,
            isDark = isDark,
            isApi33Plus = isApi33Plus,
            tintVeilColor = tintVeilColor,
            cornerRadius = cornerRadius,
            cornerRadiusPx = cornerRadiusPx,
            liveRect = liveRect,
            liveDroplet = liveDroplet,
            liveDropletRadiusPx = liveDropletRadiusPx,
            liveSmoothPx = liveSmoothPx,
            freezeBackdrop = freezeBackdrop,
            hold = hold,
            scaleX = scaleX,
            scaleY = scaleY,
            translationX = translationX,
            translationY = translationY,
            alpha = alpha,
            shadowScale = shadowScale,
            globalShadow = globalShadow,
            tuning = tuning,
            rimCache = rimCache,
        ),
    )

    CompositionLocalProvider(
        LocalMochiGlassDark provides isDark,
        LocalContentColor provides contentColor,
    ) {
        if (hasExplicitLiveRect) {
            Box(liveGlassModifier, content = content)
        } else {
            Box(liveGlassModifier) {
                Box(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            this.scaleX = scaleX()
                            this.scaleY = scaleY()
                            this.translationX = translationX()
                            this.translationY = translationY()
                            val a = alpha()
                            this.alpha = if (a >= 0.999f) 1f else a.coerceIn(0f, 1f)
                        },
                    content = content,
                )
            }
        }
    }
}

private class LiveScreenSpaceGlassElement(
    val backdrop: Backdrop,
    val backdropEpoch: (() -> Long)?,
    val glass: MochiGlass,
    val isDark: Boolean,
    val isApi33Plus: Boolean,
    val tintVeilColor: Color,
    val cornerRadius: Dp?,
    val cornerRadiusPx: (() -> Float)?,
    val liveRect: (() -> Rect)?,
    val liveDroplet: (() -> Rect?)? = null,
    val liveDropletRadiusPx: (() -> Float)? = null,
    val liveSmoothPx: (() -> Float)? = null,
    val freezeBackdrop: (() -> Boolean)? = null,
    val hold: (() -> Rect?)?,
    val scaleX: () -> Float,
    val scaleY: () -> Float,
    val translationX: () -> Float,
    val translationY: () -> Float,
    val alpha: () -> Float,
    val shadowScale: () -> Float,
    val globalShadow: () -> Float,
    val tuning: MochiGlassTuning,
    val rimCache: GlassSpecularRimCache,
) : ModifierNodeElement<LiveScreenSpaceGlassNode>() {
    override fun create(): LiveScreenSpaceGlassNode = LiveScreenSpaceGlassNode(
        backdrop = backdrop,
        backdropEpoch = backdropEpoch,
        glass = glass,
        isDark = isDark,
        isApi33Plus = isApi33Plus,
        tintVeilColor = tintVeilColor,
        cornerRadius = cornerRadius,
        cornerRadiusPx = cornerRadiusPx,
        liveRect = liveRect,
        liveDroplet = liveDroplet,
        liveDropletRadiusPx = liveDropletRadiusPx,
        liveSmoothPx = liveSmoothPx,
        freezeBackdrop = freezeBackdrop,
        hold = hold,
        scaleX = scaleX,
        scaleY = scaleY,
        translationX = translationX,
        translationY = translationY,
        alpha = alpha,
        shadowScale = shadowScale,
        globalShadow = globalShadow,
        tuning = tuning,
        rimCache = rimCache,
    )

    override fun update(node: LiveScreenSpaceGlassNode) {
        val bakeInputsChanged = node.backdrop !== backdrop ||
            node.glass != glass ||
            node.isDark != isDark ||
            node.isApi33Plus != isApi33Plus ||
            node.tuning != tuning
        val dropletInputsChanged = node.liveDroplet !== liveDroplet ||
            node.liveDropletRadiusPx !== liveDropletRadiusPx ||
            node.liveSmoothPx !== liveSmoothPx ||
            node.freezeBackdrop !== freezeBackdrop
        node.backdrop = backdrop
        node.backdropEpoch = backdropEpoch
        node.glass = glass
        node.isDark = isDark
        node.isApi33Plus = isApi33Plus
        node.tintVeilColor = tintVeilColor
        node.cornerRadius = cornerRadius
        node.cornerRadiusPx = cornerRadiusPx
        node.liveRect = liveRect
        node.liveDroplet = liveDroplet
        node.liveDropletRadiusPx = liveDropletRadiusPx
        node.liveSmoothPx = liveSmoothPx
        node.freezeBackdrop = freezeBackdrop
        node.hold = hold
        node.scaleX = scaleX
        node.scaleY = scaleY
        node.translationX = translationX
        node.translationY = translationY
        node.alpha = alpha
        node.shadowScale = shadowScale
        node.globalShadow = globalShadow
        node.tuning = tuning
        node.rimCache = rimCache
        if (bakeInputsChanged) {
            node.invalidateBake()
            node.invalidateDraw()
        } else if (dropletInputsChanged) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liveScreenSpaceGlass"
        properties["isDark"] = isDark
        properties["isApi33Plus"] = isApi33Plus
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiveScreenSpaceGlassElement) return false
        return backdrop === other.backdrop &&
            backdropEpoch === other.backdropEpoch &&
            glass == other.glass &&
            isDark == other.isDark &&
            isApi33Plus == other.isApi33Plus &&
            tintVeilColor == other.tintVeilColor &&
            cornerRadius == other.cornerRadius &&
            cornerRadiusPx === other.cornerRadiusPx &&
            liveRect === other.liveRect &&
            liveDroplet === other.liveDroplet &&
            liveDropletRadiusPx === other.liveDropletRadiusPx &&
            liveSmoothPx === other.liveSmoothPx &&
            freezeBackdrop === other.freezeBackdrop &&
            hold === other.hold &&
            scaleX === other.scaleX &&
            scaleY === other.scaleY &&
            translationX === other.translationX &&
            translationY === other.translationY &&
            alpha === other.alpha &&
            shadowScale === other.shadowScale &&
            globalShadow === other.globalShadow &&
            tuning == other.tuning &&
            rimCache === other.rimCache
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + glass.hashCode()
        result = 31 * result + isDark.hashCode()
        result = 31 * result + isApi33Plus.hashCode()
        result = 31 * result + tintVeilColor.hashCode()
        result = 31 * result + (cornerRadius?.hashCode() ?: 0)
        result = 31 * result + System.identityHashCode(liveDroplet)
        result = 31 * result + System.identityHashCode(liveDropletRadiusPx)
        result = 31 * result + System.identityHashCode(liveSmoothPx)
        result = 31 * result + System.identityHashCode(freezeBackdrop)
        result = 31 * result + tuning.hashCode()
        return result
    }
}

private const val LIVE_LENS_METABALL_PARAM_COUNT: Int = 17

private class LiveScreenSpaceGlassNode(
    var backdrop: Backdrop,
    var backdropEpoch: (() -> Long)?,
    var glass: MochiGlass,
    var isDark: Boolean,
    var isApi33Plus: Boolean,
    var tintVeilColor: Color,
    var cornerRadius: Dp?,
    var cornerRadiusPx: (() -> Float)?,
    var liveRect: (() -> Rect)?,
    var liveDroplet: (() -> Rect?)? = null,
    var liveDropletRadiusPx: (() -> Float)? = null,
    var liveSmoothPx: (() -> Float)? = null,
    var freezeBackdrop: (() -> Boolean)? = null,
    var hold: (() -> Rect?)?,
    var scaleX: () -> Float,
    var scaleY: () -> Float,
    var translationX: () -> Float,
    var translationY: () -> Float,
    var alpha: () -> Float,
    var shadowScale: () -> Float,
    var globalShadow: () -> Float,
    var tuning: MochiGlassTuning,
    var rimCache: GlassSpecularRimCache,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var blurSourceLayer: GraphicsLayer? = null
    private var cachedBlurredLayer: GraphicsLayer? = null
    private var lensLayer: GraphicsLayer? = null
    private var hostCoords: LayoutCoordinates? = null
    private var hostPosInWindow: Offset = Offset.Unspecified

    private var hasBaked: Boolean = false
    private var heldRoi: Rect? = null
    private var lastBakedRoi: Rect = Rect.Zero
    private var lastBakedSize: IntSize = IntSize.Zero
    private var lastBakedSamplingScale: Float = 1f
    private var lastBakedHostPos: Offset = Offset.Unspecified
    private var lastBakedBlurKey: Int = -1
    private var lastBakedIsDark: Boolean = false
    private var lastBakedStyleOrdinal: Int = -1
    private var lastBakedFaceHash: Int = -1
    private var lastBakedEpoch: Long = Long.MIN_VALUE
    private var lastBakedForLiveVarBlur: Boolean = false

    private var lastDrawnLiveRect: Rect = Rect.Zero
    private var lastDrawnLiveRadius: Float = -1f
    private var hasDrawnFrame: Boolean = false

    private var faceShader: RuntimeShader? = null
    private var cachedFaceEffect: AndroidRenderEffect? = null
    private var cachedFaceSatBits: Int = 0
    private var cachedFaceBlackBits: Int = 0
    private var cachedFaceWhiteBits: Int = 0
    private var cachedFaceRollOffBits: Int = 0
    private var cachedFaceFillAlphaBits: Int = 0
    private var maskL0: RuntimeShader? = null
    private var maskL1: RuntimeShader? = null
    private var maskL2: RuntimeShader? = null
    private var cachedVarMidBlurEffect: AndroidRenderEffect? = null
    private var cachedVarMidBlurBits: Int = 0
    private var cachedVarDeepBlurEffect: AndroidRenderEffect? = null
    private var cachedVarDeepBlurBits: Int = 0
    private var cachedBlurEffect: RenderEffect? = null
    private var cachedBlurEffectKey: Int = -1
    private var cachedBlurEffectFaceHash: Int = -1
    private var cachedBlurEffectValid: Boolean = false

    private var lensShader: RuntimeShader? = null
    private var cachedLensEffect: RenderEffect? = null
    private var cachedLensValid: Boolean = false
    private var cachedLensSizeXKey: Int = -1
    private var cachedLensSizeYKey: Int = -1
    private var cachedLensOffsetXKey: Int = -1
    private var cachedLensOffsetYKey: Int = -1
    private var cachedLensTexWKey: Int = -1
    private var cachedLensTexHKey: Int = -1
    private var cachedLensRadiusKey: Int = -1
    private var cachedLensRefrHKey: Int = -1
    private var cachedLensRefrAmtKey: Int = -1
    private var cachedLensDepth: Boolean = false
    private var cachedLensMetaball: Boolean = false
    private val cachedLensMetaballParams: IntArray = IntArray(LIVE_LENS_METABALL_PARAM_COUNT)
    private val scratchLensMetaballParams: IntArray = IntArray(LIVE_LENS_METABALL_PARAM_COUNT)
    private var cachedLensVarBlur: Boolean = false
    private var cachedLensBlurKey: Int = -1
    private var cachedLensFaceHash: Int = -1
    private var cachedLensLayerW: Int = -1
    private var cachedLensLayerH: Int = -1
    private var cachedLensEdgeClearKey: Int = -1
    private var cachedLensEdgeFadeKey: Int = -1
    private var cachedLensVeilColorArgb: Int = 0
    private var cachedLensVeilFadeKey: Int = -1

    private var shadowShader: RuntimeShader? = null
    private var shadowUniformsValid: Boolean = false
    private var cachedShadowCxBits: Int = 0
    private var cachedShadowCyBits: Int = 0
    private var cachedShadowHwBits: Int = 0
    private var cachedShadowHhBits: Int = 0
    private var cachedShadowRadiusBits: Int = 0
    private var cachedShadowOffsetYBits: Int = 0
    private var cachedShadowSigmaBits: Int = 0
    private var cachedShadowAlphaBits: Int = 0
    private val shadowPaint: AndroidPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }
    private var cachedBlurMaskKey: Int = -1
    private var cachedBlurMaskFilter: BlurMaskFilter? = null

    private val clipPathBuf: Path = Path()
    private var cachedClipPathValid: Boolean = false
    private var cachedClipLeftBits: Int = 0
    private var cachedClipTopBits: Int = 0
    private var cachedClipRightBits: Int = 0
    private var cachedClipBottomBits: Int = 0
    private var cachedClipRadiusBits: Int = 0

    internal fun invalidateBake() {
        hasBaked = false
        cachedBlurEffectValid = false
    }

    override fun onAttach() {
        allocateLayers()
        hasBaked = false
        heldRoi = null
        hasDrawnFrame = false
        cachedBlurEffectValid = false
        cachedLensValid = false
        lastBakedForLiveVarBlur = false
    }

    override fun onDetach() {
        releaseLayers()
        hostCoords = null
        hostPosInWindow = Offset.Unspecified
        hasBaked = false
        heldRoi = null
        lastBakedSize = IntSize.Zero
        lastBakedHostPos = Offset.Unspecified
        lastBakedEpoch = Long.MIN_VALUE
        lastBakedForLiveVarBlur = false
        hasDrawnFrame = false
        faceShader = null
        cachedFaceEffect = null
        maskL0 = null
        maskL1 = null
        maskL2 = null
        cachedVarMidBlurEffect = null
        cachedVarDeepBlurEffect = null
        cachedBlurEffect = null
        cachedBlurEffectValid = false
        lensShader = null
        cachedLensEffect = null
        cachedLensValid = false
        cachedLensMetaball = false
        cachedLensMetaballParams.fill(0)
        cachedLensVarBlur = false
        cachedLensBlurKey = -1
        cachedLensFaceHash = -1
        cachedLensLayerW = -1
        cachedLensLayerH = -1
        cachedLensEdgeClearKey = -1
        cachedLensEdgeFadeKey = -1
        cachedLensVeilColorArgb = 0
        cachedLensVeilFadeKey = -1
        shadowShader = null
        shadowUniformsValid = false
        shadowPaint.shader = null
        cachedBlurMaskFilter = null
        cachedBlurMaskKey = -1
        cachedClipPathValid = false
        clipPathBuf.rewind()
    }

    private fun allocateLayers() {
        val ctx = requireGraphicsContext()
        blurSourceLayer = ctx.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }
        cachedBlurredLayer = ctx.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Offscreen
        }
        lensLayer = ctx.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }
    }

    private fun releaseLayers() {
        val ctx = if (isAttached) requireGraphicsContext() else null
        lensLayer?.let { ctx?.releaseGraphicsLayer(it) }
        cachedBlurredLayer?.let { ctx?.releaseGraphicsLayer(it) }
        blurSourceLayer?.let { ctx?.releaseGraphicsLayer(it) }
        lensLayer = null
        cachedBlurredLayer = null
        blurSourceLayer = null
    }

    private fun reallocateLayersForResize() {
        releaseLayers()
        if (isAttached) {
            allocateLayers()
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            hostCoords = null
            return
        }
        hostCoords = coordinates
        val pos = coordinates.positionInWindow()
        if (pos != hostPosInWindow) {
            hostPosInWindow = pos
            hasBaked = false
            invalidateDraw()
        } else if (!hasBaked) {
            invalidateDraw()
        }
    }

    private fun readBackdropEpoch(): Long {
        val external = backdropEpoch?.invoke()
        if (external != null) return external
        val gen = backdrop.resolveSourceGeneration(hostCoords)
        return if (gen >= 0) gen.toLong() else -1L
    }

    private fun computeFaceHash(isFrosted: Boolean): Int {
        if (!isApi33Plus || !tuning.vibrancy || isFrosted) return 0
        val isThick = glass.style == MochiGlassStyle.Thick
        val sat = if (isDark) {
            if (isThick) tuning.faceSaturationDarkThick else tuning.faceSaturationDark
        } else {
            tuning.faceSaturationLight
        }
        val black = if (isDark) {
            if (isThick) tuning.faceBlackDarkThick else tuning.faceBlackDark
        } else {
            tuning.faceBlackLight
        }
        val white = if (isDark) {
            if (isThick) tuning.faceWhiteDarkThick else tuning.faceWhiteDark
        } else {
            tuning.faceWhiteLight
        }
        val rollOff = if (isDark) {
            if (isThick) {
                tuning.faceLumaRollOffDarkThick
            } else {
                tuning.faceLumaRollOffDarkRegular
            }
        } else {
            0f
        }
        val fillAlpha = if (isDark) 0f else tuning.faceWhiteFillLight.coerceIn(0f, 1f)
        var h = 17
        h = 31 * h + (sat * 200f).roundToInt()
        h = 31 * h + (black * 200f).roundToInt()
        h = 31 * h + (white * 200f).roundToInt()
        h = 31 * h + (rollOff * 200f).roundToInt()
        h = 31 * h + (fillAlpha * 200f).roundToInt()
        return h
    }

    override fun ContentDrawScope.draw() {
        val currentAlpha = alpha().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        if (currentAlpha <= 0.001f || size.width < 1f || size.height < 1f) {
            drawContent()
            return
        }

        val rect = liveRect?.invoke() ?: computeLiveGlassRectFromTransform(
            containerW = size.width,
            containerH = size.height,
            scaleX = scaleX(),
            scaleY = scaleY(),
            translationX = translationX(),
            translationY = translationY(),
        )
        if (!rect.left.isFinite() ||
            !rect.top.isFinite() ||
            !rect.width.isFinite() ||
            !rect.height.isFinite() ||
            rect.width < 1f ||
            rect.height < 1f
        ) {
            drawContent()
            return
        }

        val maxRadius = min(rect.width, rect.height) * 0.5f
        val rawRadius = cornerRadiusPx?.invoke()
            ?: cornerRadius?.toPx()
            ?: maxRadius
        val liveRadius = if (rawRadius.isFinite()) rawRadius.coerceIn(0f, maxRadius) else maxRadius
        val isFrosted = glass.style == MochiGlassStyle.Frosted
        val droplet = liveDroplet?.invoke()
        val rawSmooth = liveSmoothPx?.invoke() ?: 0f
        val rawDropR = liveDropletRadiusPx?.invoke() ?: 0f
        val isMetaballActive = isApi33Plus &&
            !isFrosted &&
            droplet != null &&
            droplet.width >= 1f &&
            droplet.height >= 1f &&
            rawSmooth.isFinite() &&
            rawSmooth >= 0f
        val metaballDroplet = droplet.takeIf { isMetaballActive }

        val isActivelyMorphing = hasDrawnFrame && (
            abs(rect.left - lastDrawnLiveRect.left) > 0.5f ||
                abs(rect.top - lastDrawnLiveRect.top) > 0.5f ||
                abs(rect.width - lastDrawnLiveRect.width) > 0.5f ||
                abs(rect.height - lastDrawnLiveRect.height) > 0.5f ||
                abs(liveRadius - lastDrawnLiveRadius) > 0.5f
            )
        lastDrawnLiveRect = rect
        lastDrawnLiveRadius = liveRadius
        hasDrawnFrame = true

        // 1. Tightly scoped analytical exterior drop shadow strictly over rect.inflate(shadowPad).
        val effectiveShadowAlpha = (globalShadow() * shadowScale() * currentAlpha).let {
            if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
        }
        if (effectiveShadowAlpha > 0.005f && tuning.shadowRadius > 0.dp) {
            drawExteriorShadow(
                rect = rect,
                cornerRadiusPx = liveRadius,
                shadowAlphaMultiplier = effectiveShadowAlpha,
            )
        }

        // 2. Stage-1 1:1 screen-space blurred ROI cache + Stage-2 live-rect lens & full-res clip.
        val coords = hostCoords
        val blurDp = resolveGlassBlurDp(glass.style, 1f, tuning)
        val blurPx = if (MochiGraphics.blur) (blurDp.toPx() * MochiGraphics.blurScale).coerceAtLeast(0f) else 0f
        val refrHeightPx = if (glass.style == MochiGlassStyle.Thick) {
            tuning.thickRefractionHeight.toPx()
        } else {
            tuning.refractionHeight.toPx()
        }
        val refrAmountPx = if (glass.style == MochiGlassStyle.Thick) {
            tuning.thickRefractionAmount.toPx()
        } else {
            tuning.refractionAmount.toPx()
        }
        val lensParams = if (isApi33Plus && !isFrosted) {
            computeClampedLensParams(
                widthPx = rect.width,
                heightPx = rect.height,
                desiredRefractionHeightPx = refrHeightPx,
                desiredRefractionAmountPx = refrAmountPx,
            )
        } else {
            null
        }
        val refrPadPx = if (isApi33Plus && !isFrosted) refrAmountPx.coerceAtLeast(0f) else 0f
        val effectPadPx = ceil(blurPx + refrPadPx + 4f)
        val roiSource = if (metaballDroplet != null) {
            Rect(
                min(rect.left, metaballDroplet.left),
                min(rect.top, metaballDroplet.top),
                max(rect.right, metaballDroplet.right),
                max(rect.bottom, metaballDroplet.bottom),
            )
        } else {
            rect
        }
        val roi = computeScreenSpaceGlassRoi(
            liveRect = roiSource,
            hintRect = hold?.invoke(),
            prevRoi = heldRoi,
            containerW = size.width,
            containerH = size.height,
            effectPadPx = effectPadPx,
        )
        heldRoi = roi

        // Uniform Stage-1 Gaussian blur is Nyquist-lossless at 0.5x for blurPx >= 8px (4x fewer
        // Stage-1 blur and Stage-2 lens pixels); keep 1.0x when metaball draws its own AA rim.
        val samplingScale = resolveLiveGlassSamplingScale(
            blurPx = blurPx,
            chromaticAberration = tuning.chromaticAberration,
            allowHalfRes = isFrosted || !isMetaballActive,
        )
        val scaledW = ceil(roi.width * samplingScale).toInt().coerceAtLeast(1)
        val scaledH = ceil(roi.height * samplingScale).toInt().coerceAtLeast(1)
        val layerSize = IntSize(scaledW, scaledH)
        val scaledBlur = blurPx * samplingScale
        val useLiveVariableBlur = shouldUseLiveScreenSpaceVariableBlur(
            sdkInt = Build.VERSION.SDK_INT,
            isApi33Plus = isApi33Plus,
            blurEnabled = MochiGraphics.blur,
            scaledBlurPx = scaledBlur,
            isFrosted = isFrosted,
            hasLensParams = lensParams != null,
        )
        val blurKey = (scaledBlur * 4f).roundToInt()
        val faceHash = computeFaceHash(isFrosted)
        val styleOrdinal = glass.style.ordinal
        val currentEpoch = readBackdropEpoch()
        val geometryOrStyleChanged = roi != lastBakedRoi ||
            layerSize != lastBakedSize ||
            hostPosInWindow != lastBakedHostPos ||
            blurKey != lastBakedBlurKey ||
            isDark != lastBakedIsDark ||
            styleOrdinal != lastBakedStyleOrdinal ||
            faceHash != lastBakedFaceHash ||
            lastBakedForLiveVarBlur != useLiveVariableBlur

        val canBake = GlassDrawSuppression.depth == 0 &&
            coords != null &&
            coords.isAttached &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        if (canBake && shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = hasBaked,
                backdropEpoch = currentEpoch,
                lastBakedEpoch = lastBakedEpoch,
                isActivelyMorphing = isActivelyMorphing,
                geometryOrStyleChanged = geometryOrStyleChanged,
                freezeBackdrop = freezeBackdrop?.invoke() == true,
            )
        ) {
            if (hasBaked && layerSize != lastBakedSize) {
                reallocateLayersForResize()
            }
            val blurSrc = blurSourceLayer
            val cachedBlurred = cachedBlurredLayer
            val lens = lensLayer
            if (blurSrc != null && !blurSrc.isReleased &&
                cachedBlurred != null && !cachedBlurred.isReleased &&
                lens != null && !lens.isReleased
            ) {
                // Live SDF variable blur bakes a pristine raw backdrop ROI and defers both the blur
                // and the vibrancy face transfer to the live lens layer, so zero-blur interiors,
                // morphing live rects, and epoch refreshes never replay a frame-0 static blur bake.
                val blurEffect = if (useLiveVariableBlur) {
                    null
                } else {
                    obtainBlurFaceEffect(
                        scaledBlur = scaledBlur,
                        blurKey = blurKey,
                        faceHash = faceHash,
                        isFrosted = isFrosted,
                    )
                }
                if (blurSrc.renderEffect !== blurEffect) {
                    blurSrc.renderEffect = blurEffect
                }
                if (cachedBlurred.renderEffect != null) {
                    cachedBlurred.renderEffect = null
                }

                blurSrc.record(size = layerSize) {
                    withTransform({
                        scale(scaleX = samplingScale, scaleY = samplingScale, pivot = Offset.Zero)
                        translate(left = -roi.left, top = -roi.top)
                    }) {
                        with(backdrop) {
                            drawBackdrop(
                                density = this@draw,
                                coordinates = coords,
                                layerBlock = null,
                            )
                        }
                    }
                }
                cachedBlurred.record(size = layerSize) {
                    drawLayer(blurSrc)
                }
                lens.record(size = layerSize) {
                    drawLayer(cachedBlurred)
                }

                hasBaked = true
                lastBakedRoi = roi
                lastBakedSize = layerSize
                lastBakedSamplingScale = samplingScale
                lastBakedHostPos = hostPosInWindow
                lastBakedBlurKey = blurKey
                lastBakedIsDark = isDark
                lastBakedStyleOrdinal = styleOrdinal
                lastBakedFaceHash = faceHash
                lastBakedEpoch = currentEpoch
                lastBakedForLiveVarBlur = useLiveVariableBlur
            }
        }

        val bakedScale = lastBakedSamplingScale
        val contactStrokePx = 0.53.dp.toPx()
        val veilFadeEndPx = 0f
        val matchedTopAlpha = resolveMochiSpecularRimAlphas(
            isDark = isDark,
            pressBoost = 0f,
            tuning = tuning,
        ).topAlpha
        val lensEffect = if (lensParams != null) {
            obtainLiveLensEffect(
                sizeX = rect.width * bakedScale,
                sizeY = rect.height * bakedScale,
                offsetX = -(rect.left - lastBakedRoi.left) * bakedScale,
                offsetY = -(rect.top - lastBakedRoi.top) * bakedScale,
                texMaxX = max(lastBakedSize.width - 0.5f, 0.5f),
                texMaxY = max(lastBakedSize.height - 0.5f, 0.5f),
                cornerRadiusScaled = liveRadius * bakedScale,
                useVariableBlur = lastBakedForLiveVarBlur && useLiveVariableBlur,
                scaledBlur = blurPx * bakedScale,
                blurKey = ((blurPx * bakedScale) * 4f).roundToInt(),
                faceHash = faceHash,
                isFrosted = isFrosted,
                layerW = lastBakedSize.width,
                layerH = lastBakedSize.height,
                density = density,
                refrHeightScaled = lensParams.refractionHeightPx * bakedScale,
                refrAmountSignedScaled = -lensParams.refractionAmountPx * bakedScale,
                depthEffect = tuning.depthEffect,
                isMetaballActive = isMetaballActive,
                panelCenterX = if (metaballDroplet != null) {
                    (rect.center.x - lastBakedRoi.left) * bakedScale
                } else {
                    0f
                },
                panelCenterY = if (metaballDroplet != null) {
                    (rect.center.y - lastBakedRoi.top) * bakedScale
                } else {
                    0f
                },
                panelHalfX = if (metaballDroplet != null) rect.width * 0.5f * bakedScale else 0f,
                panelHalfY = if (metaballDroplet != null) rect.height * 0.5f * bakedScale else 0f,
                panelRadius = if (metaballDroplet != null) liveRadius * bakedScale else 0f,
                dropCenterX = if (metaballDroplet != null) {
                    (metaballDroplet.center.x - lastBakedRoi.left) * bakedScale
                } else {
                    0f
                },
                dropCenterY = if (metaballDroplet != null) {
                    (metaballDroplet.center.y - lastBakedRoi.top) * bakedScale
                } else {
                    0f
                },
                dropHalfX = if (metaballDroplet != null) metaballDroplet.width * 0.5f * bakedScale else 0f,
                dropHalfY = if (metaballDroplet != null) metaballDroplet.height * 0.5f * bakedScale else 0f,
                dropRadius = if (metaballDroplet != null) {
                    min(rawDropR, min(metaballDroplet.width, metaballDroplet.height) * 0.5f) * bakedScale
                } else {
                    0f
                },
                smoothK = if (metaballDroplet != null) rawSmooth * bakedScale else 0f,
                veilColor = tintVeilColor,
                veilFadeEndPx = veilFadeEndPx,
                rimWidth = if (metaballDroplet != null) {
                    tuning.highlightWidth.toPx().coerceAtLeast(contactStrokePx) * bakedScale
                } else {
                    0f
                },
                rimAlpha = if (metaballDroplet != null) {
                    matchedTopAlpha
                } else {
                    0f
                },
            )
        } else {
            null
        }

        fun DrawScope.drawLensLayer() {
            val lens = lensLayer
            if (hasBaked && lens != null && !lens.isReleased && GlassDrawSuppression.depth == 0) {
                if (lens.renderEffect !== lensEffect) {
                    lens.renderEffect = lensEffect
                }
                lens.alpha = currentAlpha
                val invScale = 1f / bakedScale
                withTransform({
                    translate(left = lastBakedRoi.left, top = lastBakedRoi.top)
                    scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
                }) {
                    drawLayer(lens)
                }
            } else {
                // Soft fallback fill only during a cold 1-frame wait for lazy backdrop capture.
                val coldColor = resolveStaticFrostedColor(glass, isDark)
                drawRect(
                    color = coldColor.copy(alpha = coldColor.alpha * currentAlpha),
                    topLeft = rect.topLeft,
                    size = rect.size,
                )
            }
        }

        if (metaballDroplet != null && lensEffect != null) {
            // The AGSL shader shades the exact AA metaball silhouette, veil, edge lens
            // refraction, and directional specular rim across both shapes and the neck.
            val unionRect = Rect(
                min(rect.left, metaballDroplet.left),
                min(rect.top, metaballDroplet.top),
                max(rect.right, metaballDroplet.right),
                max(rect.bottom, metaballDroplet.bottom),
            ).inflate(rawSmooth * 0.35f + 4f)
            clipRect(unionRect.left, unionRect.top, unionRect.right, unionRect.bottom) {
                drawLensLayer()
            }
        } else {
            // Clip strictly to the live 1.0x rounded rect so neither lens nor veil ever shades outside.
            val clipLeftBits = rect.left.toRawBits()
            val clipTopBits = rect.top.toRawBits()
            val clipRightBits = rect.right.toRawBits()
            val clipBottomBits = rect.bottom.toRawBits()
            val clipRadiusBits = liveRadius.toRawBits()
            if (!cachedClipPathValid ||
                cachedClipLeftBits != clipLeftBits ||
                cachedClipTopBits != clipTopBits ||
                cachedClipRightBits != clipRightBits ||
                cachedClipBottomBits != clipBottomBits ||
                cachedClipRadiusBits != clipRadiusBits
            ) {
                clipPathBuf.rewind()
                clipPathBuf.addRoundRect(RoundRect(rect, CornerRadius(liveRadius, liveRadius)))
                cachedClipLeftBits = clipLeftBits
                cachedClipTopBits = clipTopBits
                cachedClipRightBits = clipRightBits
                cachedClipBottomBits = clipBottomBits
                cachedClipRadiusBits = clipRadiusBits
                cachedClipPathValid = true
            }
            clipPath(clipPathBuf) {
                drawLensLayer()

                val liveLensLayerDrawn = lensEffect != null &&
                    hasBaked &&
                    lensLayer?.isReleased == false &&
                    GlassDrawSuppression.depth == 0
                if (!liveLensLayerDrawn && tintVeilColor.alpha > 0.001f) {
                    drawRect(
                        color = tintVeilColor.copy(alpha = tintVeilColor.alpha * currentAlpha),
                        topLeft = rect.topLeft,
                        size = rect.size,
                    )
                }
            }

            // 3. 1:1 native-stroke specular rim & contact hairline on the live silhouette.
            drawLiveRectSpecularRim(
                rect = rect,
                cornerRadiusPx = liveRadius,
                alphaMultiplier = currentAlpha,
            )
        }

        drawContent()
    }

    private fun DrawScope.drawExteriorShadow(
        rect: Rect,
        cornerRadiusPx: Float,
        shadowAlphaMultiplier: Float,
    ) {
        val baseShadowAlpha = if (isDark) tuning.shadowAlphaDark else tuning.shadowAlphaLight
        val effectiveAlpha = (baseShadowAlpha * shadowAlphaMultiplier).coerceIn(0f, 1f)
        val radiusPx = tuning.shadowRadius.toPx()
        if (effectiveAlpha <= 0.002f || !radiusPx.isFinite() || radiusPx <= 0.5f) return

        val offsetYPx = tuning.shadowOffsetY.toPx().let { if (it.isFinite()) it else 0f }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && MochiGraphics.shaders) {
            val shader = shadowShader ?: runCatching {
                RuntimeShader(MOCHI_EXTERIOR_SHADOW_AGSL)
            }.getOrNull()?.also { shadowShader = it }
            if (shader != null) {
                val sigma = (radiusPx * 0.57735f + 0.5f).coerceAtLeast(1f)
                val pad = (sigma * 3.0f).coerceAtLeast(radiusPx * 1.75f)
                val extraTop = max(0f, -offsetYPx)
                val extraBottom = max(0f, offsetYPx)
                val cx = rect.left + rect.width * 0.5f
                val cy = rect.top + rect.height * 0.5f
                val hw = rect.width * 0.5f
                val hh = rect.height * 0.5f
                val cxBits = cx.toRawBits()
                val cyBits = cy.toRawBits()
                val hwBits = hw.toRawBits()
                val hhBits = hh.toRawBits()
                val radiusBits = cornerRadiusPx.toRawBits()
                val offsetYBits = offsetYPx.toRawBits()
                val sigmaBits = sigma.toRawBits()
                val alphaBits = effectiveAlpha.toRawBits()
                if (!shadowUniformsValid ||
                    shadowPaint.shader !== shader ||
                    cachedShadowCxBits != cxBits ||
                    cachedShadowCyBits != cyBits ||
                    cachedShadowHwBits != hwBits ||
                    cachedShadowHhBits != hhBits ||
                    cachedShadowRadiusBits != radiusBits ||
                    cachedShadowOffsetYBits != offsetYBits ||
                    cachedShadowSigmaBits != sigmaBits ||
                    cachedShadowAlphaBits != alphaBits
                ) {
                    shader.setFloatUniform("uRectCenter", cx, cy)
                    shader.setFloatUniform("uHalfSize", hw, hh)
                    shader.setFloatUniform("uCornerRadius", cornerRadiusPx)
                    shader.setFloatUniform("uOffset", 0f, offsetYPx)
                    shader.setFloatUniform("uSigma", sigma)
                    shader.setFloatUniform("uShadowAlpha", effectiveAlpha)
                    shadowPaint.shader = null
                    shadowPaint.shader = shader
                    cachedShadowCxBits = cxBits
                    cachedShadowCyBits = cyBits
                    cachedShadowHwBits = hwBits
                    cachedShadowHhBits = hhBits
                    cachedShadowRadiusBits = radiusBits
                    cachedShadowOffsetYBits = offsetYBits
                    cachedShadowSigmaBits = sigmaBits
                    cachedShadowAlphaBits = alphaBits
                    shadowUniformsValid = true
                }
                shadowPaint.maskFilter = null
                shadowPaint.alpha = 255
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawRect(
                        rect.left - pad,
                        rect.top - pad - extraTop,
                        rect.right + pad,
                        rect.bottom + pad + extraBottom,
                        shadowPaint,
                    )
                }
                return
            }
        }

        val quantizedBlur = radiusPx.roundToInt().coerceIn(1, 160)
        if (quantizedBlur != cachedBlurMaskKey || cachedBlurMaskFilter == null) {
            cachedBlurMaskKey = quantizedBlur
            cachedBlurMaskFilter = BlurMaskFilter(quantizedBlur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        }
        shadowUniformsValid = false
        shadowPaint.shader = null
        shadowPaint.maskFilter = cachedBlurMaskFilter
        shadowPaint.color = AndroidColor.argb((effectiveAlpha * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRoundRect(
                rect.left,
                rect.top + offsetYPx,
                rect.right,
                rect.bottom + offsetYPx,
                cornerRadiusPx,
                cornerRadiusPx,
                shadowPaint,
            )
        }
    }

    private fun DrawScope.drawLiveRectSpecularRim(
        rect: Rect,
        cornerRadiusPx: Float,
        alphaMultiplier: Float,
    ) {
        if (alphaMultiplier <= 0.002f || rect.width < 1f || rect.height < 1f) return
        val corner = CornerRadius(cornerRadiusPx, cornerRadiusPx)
        val alphas = resolveMochiSpecularRimAlphas(
            isDark = isDark,
            pressBoost = 0f,
            tuning = tuning,
        )
        val contactStrokePx = 0.53.dp.toPx()
        val contactAlpha = alphas.contactAlpha * alphaMultiplier
        if (contactAlpha > 0.002f) {
            drawRoundRect(
                color = Color.Black.copy(alpha = contactAlpha),
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = corner,
                style = rimCache.contactStrokeFor(contactStrokePx),
            )
        }
        val topAlpha = alphas.topAlpha * alphaMultiplier
        val midAlpha = alphas.midAlpha * alphaMultiplier
        val bottomAlpha = alphas.bottomAlpha * alphaMultiplier
        if (topAlpha > 0.002f) {
            val rimStrokePx = tuning.highlightWidth.toPx().coerceAtLeast(contactStrokePx)
            translate(left = rect.left, top = rect.top) {
                drawRoundRect(
                    brush = rimCache.rimBrushFor(
                        width = rect.width,
                        height = rect.height,
                        topAlpha = topAlpha,
                        midAlpha = midAlpha,
                        bottomAlpha = bottomAlpha,
                    ),
                    topLeft = Offset.Zero,
                    size = rect.size,
                    cornerRadius = corner,
                    style = rimCache.rimStrokeFor(rimStrokePx),
                )
            }
        }
    }

    private fun obtainPyramidMaskShader(level: Int): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val existing = when (level) {
            0 -> maskL0
            1 -> maskL1
            else -> maskL2
        }
        if (existing != null) return existing
        val created = runCatching { RuntimeShader(MOCHI_PYRAMID_MASK_AGSL) }.getOrNull() ?: return null
        when (level) {
            0 -> maskL0 = created
            1 -> maskL1 = created
            else -> maskL2 = created
        }
        return created
    }

    private fun obtainBlurFaceEffect(
        scaledBlur: Float,
        blurKey: Int,
        faceHash: Int,
        isFrosted: Boolean,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        if (cachedBlurEffectValid &&
            cachedBlurEffectKey == blurKey &&
            cachedBlurEffectFaceHash == faceHash
        ) {
            return cachedBlurEffect
        }
        val blurEffect = if (MochiGraphics.blur && scaledBlur > 0.5f) {
            AndroidRenderEffect.createBlurEffect(scaledBlur, scaledBlur, Shader.TileMode.CLAMP)
        } else {
            null
        }
        val faceEffect = obtainFaceTransferEffect(isFrosted)
        val chained = when {
            blurEffect != null && faceEffect != null ->
                AndroidRenderEffect.createChainEffect(faceEffect, blurEffect)
            blurEffect != null -> blurEffect
            faceEffect != null -> faceEffect
            else -> null
        }
        val composed = chained?.asComposeRenderEffect()
        cachedBlurEffect = composed
        cachedBlurEffectKey = blurKey
        cachedBlurEffectFaceHash = faceHash
        cachedBlurEffectValid = true
        return composed
    }

    /** Shared glasmio vibrancy face transfer: saturation, luma roll-off, and white fill. */
    private fun obtainFaceTransferEffect(isFrosted: Boolean): AndroidRenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            !isApi33Plus ||
            !tuning.vibrancy ||
            isFrosted
        ) {
            return null
        }
        val isThick = glass.style == MochiGlassStyle.Thick
        val sat = if (isDark) {
            if (isThick) tuning.faceSaturationDarkThick else tuning.faceSaturationDark
        } else {
            tuning.faceSaturationLight
        }
        val black = if (isDark) {
            if (isThick) tuning.faceBlackDarkThick else tuning.faceBlackDark
        } else {
            tuning.faceBlackLight
        }
        val white = if (isDark) {
            if (isThick) tuning.faceWhiteDarkThick else tuning.faceWhiteDark
        } else {
            tuning.faceWhiteLight
        }
        val rollOff = if (isDark) {
            if (isThick) {
                tuning.faceLumaRollOffDarkThick
            } else {
                tuning.faceLumaRollOffDarkRegular
            }
        } else {
            0f
        }
        val fillAlpha = if (isDark) 0f else tuning.faceWhiteFillLight.coerceIn(0f, 1f)
        val satBits = sat.toRawBits()
        val blackBits = black.toRawBits()
        val whiteBits = white.toRawBits()
        val rollOffBits = rollOff.toRawBits()
        val fillAlphaBits = fillAlpha.toRawBits()
        val existing = cachedFaceEffect
        if (existing != null &&
            cachedFaceSatBits == satBits &&
            cachedFaceBlackBits == blackBits &&
            cachedFaceWhiteBits == whiteBits &&
            cachedFaceRollOffBits == rollOffBits &&
            cachedFaceFillAlphaBits == fillAlphaBits
        ) {
            return existing
        }
        val shader = faceShader ?: runCatching {
            RuntimeShader(MOCHI_GLASMIO_FACE_AGSL)
        }.getOrNull()?.also { faceShader = it } ?: return null
        shader.setFloatUniform("uFaceParams", sat, black, white, rollOff)
        shader.setFloatUniform("uFaceFill", 1f, 1f, 1f, fillAlpha)
        return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").also { created ->
            cachedFaceEffect = created
            cachedFaceSatBits = satBits
            cachedFaceBlackBits = blackBits
            cachedFaceWhiteBits = whiteBits
            cachedFaceRollOffBits = rollOffBits
            cachedFaceFillAlphaBits = fillAlphaBits
        }
    }

    private fun obtainVarMidBlurEffect(midBlurPx: Float): AndroidRenderEffect {
        val bits = midBlurPx.toRawBits()
        val existing = cachedVarMidBlurEffect
        if (existing != null && cachedVarMidBlurBits == bits) {
            return existing
        }
        return AndroidRenderEffect.createBlurEffect(midBlurPx, midBlurPx, Shader.TileMode.CLAMP).also {
            cachedVarMidBlurEffect = it
            cachedVarMidBlurBits = bits
        }
    }

    private fun obtainVarDeepBlurEffect(scaledBlur: Float): AndroidRenderEffect {
        val bits = scaledBlur.toRawBits()
        val existing = cachedVarDeepBlurEffect
        if (existing != null && cachedVarDeepBlurBits == bits) {
            return existing
        }
        return AndroidRenderEffect.createBlurEffect(scaledBlur, scaledBlur, Shader.TileMode.CLAMP).also {
            cachedVarDeepBlurEffect = it
            cachedVarDeepBlurBits = bits
        }
    }

    private fun obtainLiveLensEffect(
        sizeX: Float,
        sizeY: Float,
        offsetX: Float,
        offsetY: Float,
        texMaxX: Float,
        texMaxY: Float,
        cornerRadiusScaled: Float,
        useVariableBlur: Boolean,
        scaledBlur: Float,
        blurKey: Int,
        faceHash: Int,
        isFrosted: Boolean,
        layerW: Int,
        layerH: Int,
        density: Float,
        refrHeightScaled: Float,
        refrAmountSignedScaled: Float,
        depthEffect: Boolean,
        isMetaballActive: Boolean = false,
        panelCenterX: Float = 0f,
        panelCenterY: Float = 0f,
        panelHalfX: Float = 0f,
        panelHalfY: Float = 0f,
        panelRadius: Float = 0f,
        dropCenterX: Float = 0f,
        dropCenterY: Float = 0f,
        dropHalfX: Float = 0f,
        dropHalfY: Float = 0f,
        dropRadius: Float = 0f,
        smoothK: Float = 0f,
        veilColor: Color = Color.Transparent,
        veilFadeEndPx: Float = 0f,
        rimWidth: Float = 0f,
        rimAlpha: Float = 0f,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        if (refrHeightScaled <= 0.25f || abs(refrAmountSignedScaled) <= 0.05f) return null

        val sxKey = (sizeX * 4f).roundToInt()
        val syKey = (sizeY * 4f).roundToInt()
        val oxKey = (offsetX * 4f).roundToInt()
        val oyKey = (offsetY * 4f).roundToInt()
        val twKey = (texMaxX * 4f).roundToInt()
        val thKey = (texMaxY * 4f).roundToInt()
        val rKey = (cornerRadiusScaled * 4f).roundToInt()
        val rhKey = (refrHeightScaled * 4f).roundToInt()
        val raKey = (refrAmountSignedScaled * 4f).roundToInt()
        val useVarBlur = useVariableBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val midBlurPx = if (useVarBlur) resolveMochiPyramidMidBlurPx(scaledBlur) else 0f
        val minSizePx = min(sizeX, sizeY)
        val edgeClearPx = if (useVarBlur) resolveMochiEdgeClearRimPx(minSizePx, density) else 0f
        val edgeFadeEndPx = if (useVarBlur) resolveMochiEdgeFadeEndPx(minSizePx, density, edgeClearPx) else 0f
        val edgeClearKey = if (useVarBlur) (edgeClearPx * 4f).roundToInt() else -1
        val edgeFadeKey = if (useVarBlur) (edgeFadeEndPx * 4f).roundToInt() else -1
        val veilColorArgb = veilColor.toArgb()
        val veilFadeEndKey = (veilFadeEndPx * 4f).roundToInt()
        if (isMetaballActive) {
            val buf = scratchLensMetaballParams
            buf[0] = (panelCenterX * 4f).roundToInt()
            buf[1] = (panelCenterY * 4f).roundToInt()
            buf[2] = (panelHalfX * 4f).roundToInt()
            buf[3] = (panelHalfY * 4f).roundToInt()
            buf[4] = (panelRadius * 4f).roundToInt()
            buf[5] = (dropCenterX * 4f).roundToInt()
            buf[6] = (dropCenterY * 4f).roundToInt()
            buf[7] = (dropHalfX * 4f).roundToInt()
            buf[8] = (dropHalfY * 4f).roundToInt()
            buf[9] = (dropRadius * 4f).roundToInt()
            buf[10] = (smoothK * 4f).roundToInt()
            buf[11] = (veilColor.red * 255f).roundToInt()
            buf[12] = (veilColor.green * 255f).roundToInt()
            buf[13] = (veilColor.blue * 255f).roundToInt()
            buf[14] = (veilColor.alpha * 255f).roundToInt()
            buf[15] = (rimWidth * 4f).roundToInt()
            buf[16] = (rimAlpha * 255f).roundToInt()
        }
        if (cachedLensValid &&
            cachedLensSizeXKey == sxKey &&
            cachedLensSizeYKey == syKey &&
            cachedLensOffsetXKey == oxKey &&
            cachedLensOffsetYKey == oyKey &&
            cachedLensTexWKey == twKey &&
            cachedLensTexHKey == thKey &&
            cachedLensRadiusKey == rKey &&
            cachedLensRefrHKey == rhKey &&
            cachedLensRefrAmtKey == raKey &&
            cachedLensDepth == depthEffect &&
            cachedLensMetaball == isMetaballActive &&
            (!isMetaballActive || cachedLensMetaballParams.contentEquals(scratchLensMetaballParams)) &&
            cachedLensVarBlur == useVarBlur &&
            cachedLensBlurKey == blurKey &&
            cachedLensFaceHash == faceHash &&
            cachedLensLayerW == layerW &&
            cachedLensLayerH == layerH &&
            cachedLensEdgeClearKey == edgeClearKey &&
            cachedLensEdgeFadeKey == edgeFadeKey &&
            cachedLensVeilColorArgb == veilColorArgb &&
            cachedLensVeilFadeKey == veilFadeEndKey
        ) {
            return cachedLensEffect
        }

        val shader = lensShader ?: runCatching {
            RuntimeShader(MOCHI_LIVE_LENS_AGSL)
        }.getOrNull()?.also { lensShader = it } ?: return null

        shader.setFloatUniform("uSize", sizeX, sizeY)
        shader.setFloatUniform("uOffset", offsetX, offsetY)
        shader.setFloatUniform("uTexBounds", texMaxX, texMaxY)
        shader.setFloatUniform("uCornerRadius", cornerRadiusScaled)
        shader.setFloatUniform("uRefractionHeight", refrHeightScaled)
        shader.setFloatUniform("uRefractionAmount", refrAmountSignedScaled)
        shader.setFloatUniform("uDepthEffect", if (depthEffect) 1f else 0f)
        shader.setFloatUniform("uMetaballMode", if (isMetaballActive) 1f else 0f)
        shader.setFloatUniform("uPanelCenter", panelCenterX, panelCenterY)
        shader.setFloatUniform("uPanelHalf", panelHalfX, panelHalfY)
        shader.setFloatUniform("uPanelRadius", panelRadius)
        shader.setFloatUniform("uDropCenter", dropCenterX, dropCenterY)
        shader.setFloatUniform("uDropHalf", dropHalfX, dropHalfY)
        shader.setFloatUniform("uDropRadius", dropRadius)
        shader.setFloatUniform("uSmoothK", smoothK)
        shader.setFloatUniform("uVeilColor", veilColor.red, veilColor.green, veilColor.blue, veilColor.alpha)
        shader.setFloatUniform("uVeilFadeEndPx", veilFadeEndPx)
        shader.setFloatUniform("uRimWidth", rimWidth)
        shader.setFloatUniform("uRimAlpha", rimAlpha)

        // Live SDF variable blur + face transfer over the pristine raw backdrop ROI, then the live
        // lens refraction on top so zero-blur interiors and frame-0 bakes never freeze a static blur.
        val varBlurEffect: AndroidRenderEffect? = if (useVarBlur) {
            val varBlur = runCatching {
                val maskL0 = obtainPyramidMaskShader(level = 0)
                val maskL1 = obtainPyramidMaskShader(level = 1)
                val maskL2 = obtainPyramidMaskShader(level = 2)
                if (maskL0 == null || maskL1 == null || maskL2 == null || midBlurPx <= 0f) {
                    null
                } else {
                    configureMochiPyramidMaskShader(
                        shader = maskL0,
                        panelWidthPx = sizeX,
                        panelHeightPx = sizeY,
                        panelOffsetXPx = -offsetX,
                        panelOffsetYPx = -offsetY,
                        cornerRadiusPx = cornerRadiusScaled,
                        layerW = layerW,
                        layerH = layerH,
                        edgeClearPx = edgeClearPx,
                        edgeFadeEndPx = edgeFadeEndPx,
                        level = 0,
                    )
                    configureMochiPyramidMaskShader(
                        shader = maskL1,
                        panelWidthPx = sizeX,
                        panelHeightPx = sizeY,
                        panelOffsetXPx = -offsetX,
                        panelOffsetYPx = -offsetY,
                        cornerRadiusPx = cornerRadiusScaled,
                        layerW = layerW,
                        layerH = layerH,
                        edgeClearPx = edgeClearPx,
                        edgeFadeEndPx = edgeFadeEndPx,
                        level = 1,
                    )
                    configureMochiPyramidMaskShader(
                        shader = maskL2,
                        panelWidthPx = sizeX,
                        panelHeightPx = sizeY,
                        panelOffsetXPx = -offsetX,
                        panelOffsetYPx = -offsetY,
                        cornerRadiusPx = cornerRadiusScaled,
                        layerW = layerW,
                        layerH = layerH,
                        edgeClearPx = edgeClearPx,
                        edgeFadeEndPx = edgeFadeEndPx,
                        level = 2,
                    )
                    val sharp = AndroidRenderEffect.createRuntimeShaderEffect(maskL0, "content")
                    val midBlur = obtainVarMidBlurEffect(midBlurPx)
                    val mid = AndroidRenderEffect.createChainEffect(
                        AndroidRenderEffect.createRuntimeShaderEffect(maskL1, "content"),
                        midBlur,
                    )
                    val deepBlur = obtainVarDeepBlurEffect(scaledBlur)
                    val deep = AndroidRenderEffect.createChainEffect(
                        AndroidRenderEffect.createRuntimeShaderEffect(maskL2, "content"),
                        deepBlur,
                    )
                    AndroidRenderEffect.createBlendModeEffect(
                        AndroidRenderEffect.createBlendModeEffect(sharp, mid, AndroidBlendMode.PLUS),
                        deep,
                        AndroidBlendMode.PLUS,
                    )
                }
            }.getOrNull()
            varBlur ?: obtainVarDeepBlurEffect(scaledBlur)
        } else {
            null
        }
        val faceEffect = if (useVarBlur) obtainFaceTransferEffect(isFrosted) else null
        val baseEffect = when {
            varBlurEffect != null && faceEffect != null ->
                AndroidRenderEffect.createChainEffect(faceEffect, varBlurEffect)
            else -> varBlurEffect ?: faceEffect
        }
        val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        val composedEffect = if (baseEffect != null) {
            AndroidRenderEffect.createChainEffect(lensEffect, baseEffect)
        } else {
            lensEffect
        }
        val composed = composedEffect.asComposeRenderEffect()
        cachedLensEffect = composed
        cachedLensValid = true
        cachedLensSizeXKey = sxKey
        cachedLensSizeYKey = syKey
        cachedLensOffsetXKey = oxKey
        cachedLensOffsetYKey = oyKey
        cachedLensTexWKey = twKey
        cachedLensTexHKey = thKey
        cachedLensRadiusKey = rKey
        cachedLensRefrHKey = rhKey
        cachedLensRefrAmtKey = raKey
        cachedLensDepth = depthEffect
        cachedLensMetaball = isMetaballActive
        if (isMetaballActive) {
            scratchLensMetaballParams.copyInto(cachedLensMetaballParams)
        }
        cachedLensVarBlur = useVarBlur
        cachedLensBlurKey = blurKey
        cachedLensFaceHash = faceHash
        cachedLensLayerW = layerW
        cachedLensLayerH = layerH
        cachedLensEdgeClearKey = edgeClearKey
        cachedLensEdgeFadeKey = edgeFadeKey
        cachedLensVeilColorArgb = veilColorArgb
        cachedLensVeilFadeKey = veilFadeEndKey
        return composed
    }
}

internal const val MOCHI_LIVE_LENS_AGSL: String = """
uniform shader content;
uniform float2 uSize;
uniform float2 uOffset;
uniform float2 uTexBounds;
uniform float uCornerRadius;
uniform float uRefractionHeight;
uniform float uRefractionAmount;
uniform float uDepthEffect;
uniform float uMetaballMode;
uniform float2 uPanelCenter;
uniform float2 uPanelHalf;
uniform float uPanelRadius;
uniform float2 uDropCenter;
uniform float2 uDropHalf;
uniform float uDropRadius;
uniform float uSmoothK;
uniform float4 uVeilColor;
uniform float uVeilFadeEndPx;
uniform float uRimWidth;
uniform float uRimAlpha;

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
        return s * (l > 0.0001 ? mq / max(l, 0.0001) : float2(0.0));
    }
    return q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y);
}

float computeVeilScale(float sd, float fadeEndPx) {
    if (fadeEndPx <= 0.5) {
        return 1.0;
    }
    float d = max(-sd, 0.0);
    return mix(0.25, 1.0, smoothstep(0.0, fadeEndPx, d));
}

half4 metaballLens(float2 coord) {
    float2 panelP = coord - uPanelCenter;
    float2 dropP = coord - uDropCenter;
    float panelR = min(uPanelRadius, min(uPanelHalf.x, uPanelHalf.y));
    float dropR = min(uDropRadius, min(uDropHalf.x, uDropHalf.y));
    float sdP = sdRoundedRect(panelP, uPanelHalf, panelR);
    float sdD = sdRoundedRect(dropP, uDropHalf, dropR);
    float k = max(uSmoothK, 0.001);
    float h = clamp(0.5 + 0.5 * (sdD - sdP) / k, 0.0, 1.0);
    float sd = mix(sdD, sdP, h) - k * h * (1.0 - h);
    if (sd > 1.0) {
        return half4(0.0);
    }

    float2 gP = gradSdRoundedRect(panelP, uPanelHalf, panelR);
    float2 gD = gradSdRoundedRect(dropP, uDropHalf, dropR);
    float2 grad = mix(gD, gP, h);
    float2 sampleCoord = coord;
    if (sd < 0.0 && -sd < uRefractionHeight) {
        float refrH = max(uRefractionHeight, 1.0);
        float circleH = refrH + sd;
        float disp = (1.0 - sqrt(max(0.0, 1.0 - (circleH * circleH) / (refrH * refrH)))) * uRefractionAmount;
        float2 centered = coord - mix(uDropCenter, uPanelCenter, h);
        float cLen = length(centered);
        float2 depthDir = cLen > 0.0001 ? (centered / max(cLen, 0.0001)) : float2(0.0);
        float2 dir = grad + uDepthEffect * depthDir;
        float dirLen = length(dir);
        float2 unitDir = dirLen > 0.0001 ? (dir / max(dirLen, 0.0001)) : float2(0.0);
        sampleCoord = coord + disp * unitDir;
    }

    half4 bg = content.eval(clamp(sampleCoord, float2(0.5), uTexBounds));
    float bgA = clamp(float(bg.a), 0.0, 1.0);
    float veilA = clamp(uVeilColor.a * computeVeilScale(sd, uVeilFadeEndPx), 0.0, 1.0);
    float outA = veilA + bgA * (1.0 - veilA);
    float3 rgb = uVeilColor.rgb * veilA + float3(bg.rgb) * (1.0 - veilA);

    float gradLen = length(grad);
    float2 unitGrad = gradLen > 0.0001 ? (grad / max(gradLen, 0.0001)) : float2(0.0, -1.0);
    float rimBand = 1.0 - smoothstep(0.0, max(uRimWidth, 0.5), max(-sd, 0.0));
    float2 lightDir = normalize(float2(-0.35, -1.0));
    float dirDot = clamp(0.5 + 0.5 * dot(unitGrad, lightDir), 0.0, 1.0);
    float directional = mix(0.32, 1.0, dirDot * dirDot);
    float rim = clamp(uRimAlpha, 0.0, 0.65) * rimBand * directional;
    float contactBand = 1.0 - smoothstep(0.0, max(uRimWidth * 0.6, 0.35), max(-sd, 0.0));
    rgb *= (1.0 - 0.12 * contactBand);
    rgb = rgb * (1.0 - rim) + float3(rim);
    outA = rim + outA * (1.0 - rim);
    rgb = clamp(rgb, float3(0.0), float3(outA));

    float mask = 1.0 - smoothstep(-0.45, 0.45, sd);
    return half4(half3(rgb * mask), half(outA * mask));
}

half4 main(float2 coord) {
    float2 local = coord + uOffset;
    if (uMetaballMode > 0.5) {
        return metaballLens(coord);
    }
    if (local.x < -4.0 || local.y < -4.0 || local.x > uSize.x + 4.0 || local.y > uSize.y + 4.0) {
        return half4(0.0);
    }
    float2 halfSize = uSize * 0.5;
    float2 centered = local - halfSize;
    float r = min(uCornerRadius, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    if (sd > 4.0) {
        return half4(0.0);
    }
    float2 sampleCoord = coord;
    if (sd < 0.0 && -sd < uRefractionHeight) {
        float h = max(uRefractionHeight, 1.0);
        float circleH = h + sd;
        float d = (1.0 - sqrt(max(0.0, 1.0 - (circleH * circleH) / (h * h)))) * uRefractionAmount;
        float2 grad = gradSdRoundedRect(centered, halfSize, r);
        float cLen = length(centered);
        float2 depthDir = cLen > 0.0001 ? (centered / max(cLen, 0.0001)) : float2(0.0);
        float2 dir = grad + uDepthEffect * depthDir;
        float dirLen = length(dir);
        float2 unitDir = dirLen > 0.0001 ? (dir / max(dirLen, 0.0001)) : float2(0.0);
        sampleCoord = coord + d * unitDir;
    }
    float2 clamped = clamp(sampleCoord, float2(0.5), uTexBounds);
    half4 outColor = content.eval(clamped);
    if (uVeilColor.a > 0.001) {
        float veilA = clamp(uVeilColor.a * computeVeilScale(sd, uVeilFadeEndPx), 0.0, 1.0);
        float3 rgb = uVeilColor.rgb * veilA + float3(outColor.rgb) * (1.0 - veilA);
        float outA = veilA + clamp(float(outColor.a), 0.0, 1.0) * (1.0 - veilA);
        return half4(half3(rgb), half(outA));
    }
    return outColor;
}
"""

internal const val MOCHI_EXTERIOR_SHADOW_AGSL: String = """
uniform float2 uRectCenter;
uniform float2 uHalfSize;
uniform float uCornerRadius;
uniform float2 uOffset;
uniform float uSigma;
uniform float uShadowAlpha;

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
    float r = min(uCornerRadius, min(uHalfSize.x, uHalfSize.y));
    float sdf = sdRoundedRect(p, uHalfSize, r);
    if (sdf <= -0.75) {
        return half4(0.0);
    }
    float2 ps = p - uOffset;
    float shadowSdf = sdRoundedRect(ps, uHalfSize, r);
    float s = max(uSigma, 1.0);
    float falloff = 0.5 * (1.0 - erfApprox(shadowSdf / (s * 1.41421356)));
    float exterior = smoothstep(-0.75, 0.5, sdf);
    float a = clamp(uShadowAlpha * falloff * exterior, 0.0, 1.0);
    return half4(0.0, 0.0, 0.0, a);
}
"""

@Composable
private fun StaticFrostedGlassBody(
    glass: MochiGlass,
    isDark: Boolean,
    baseShape: Shape,
    radiusShapeCache: QuantizedRoundedShapeCache,
    rimCache: GlassSpecularRimCache,
    density: Float,
    tuning: MochiGlassTuning,
    modifier: Modifier,
    scaleX: () -> Float,
    scaleY: () -> Float,
    translationX: () -> Float,
    translationY: () -> Float,
    alpha: () -> Float,
    cornerRadius: Dp?,
    cornerRadiusPx: (() -> Float)?,
    glow: GlassGlowState?,
    merge: (() -> GlassMerge?)?,
    fillMerge: ((GlassMergeBuffer) -> Boolean)?,
    mergeBuf: GlassMergeBuffer?,
    mergeOutlineCache: GlassMergeOutlineCache?,
    liveRect: (() -> Rect)?,
    contentColor: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    val fallbackColor = resolveStaticFrostedColor(glass, isDark)
    val hasMerge = merge != null || fillMerge != null
    val resolvedModifier = if (liveRect != null && !hasMerge) {
        modifier.drawBehind {
            val a = alpha().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            if (a <= 0.001f || size.width < 1f || size.height < 1f) return@drawBehind
            val rect = liveRect()
            if (!rect.left.isFinite() ||
                !rect.top.isFinite() ||
                !rect.width.isFinite() ||
                !rect.height.isFinite() ||
                rect.width < 1f ||
                rect.height < 1f
            ) {
                return@drawBehind
            }
            val maxR = min(rect.width, rect.height) * 0.5f
            val rawR = cornerRadiusPx?.invoke() ?: cornerRadius?.toPx() ?: maxR
            val r = if (rawR.isFinite()) rawR.coerceIn(0f, maxR) else maxR
            val corner = CornerRadius(r, r)
            drawRoundRect(
                color = fallbackColor.copy(alpha = fallbackColor.alpha * a),
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = corner,
            )
            val rimScale = tuning.pressHighlightScale.coerceIn(0f, 1.5f)
            val contactStrokePx = 0.53.dp.toPx()
            val contactAlpha = ((if (isDark) 0.16f else 0.08f) * rimScale).coerceIn(0f, 0.22f) * a
            if (contactAlpha > 0.002f) {
                drawRoundRect(
                    color = Color.Black.copy(alpha = contactAlpha),
                    topLeft = rect.topLeft,
                    size = rect.size,
                    cornerRadius = corner,
                    style = rimCache.contactStrokeFor(contactStrokePx),
                )
            }
            val highlightWeight = (tuning.highlightAlpha * 2.2f).coerceIn(0f, 1.2f)
            val colorAlpha = if (isDark) tuning.highlightColorAlphaDark else tuning.highlightColorAlphaLight
            val topBase = (if (isDark) 0.26f else 0.44f) * colorAlpha.coerceIn(0.2f, 1f) * highlightWeight
            val midBase = topBase * 0.28f
            val bottomBase = (if (isDark) 0.10f else 0.18f) * colorAlpha.coerceIn(0.2f, 1f) * highlightWeight
            val topAlpha = (topBase * rimScale).coerceIn(0f, 0.55f) * a
            val midAlpha = (midBase * rimScale).coerceIn(0f, 0.18f) * a
            val bottomAlpha = (bottomBase * rimScale).coerceIn(0f, 0.32f) * a
            if (topAlpha > 0.002f) {
                val rimStrokePx = tuning.highlightWidth.toPx().coerceAtLeast(contactStrokePx)
                translate(left = rect.left, top = rect.top) {
                    drawRoundRect(
                        brush = rimCache.rimBrushFor(
                            width = rect.width,
                            height = rect.height,
                            topAlpha = topAlpha,
                            midAlpha = midAlpha,
                            bottomAlpha = bottomAlpha,
                        ),
                        topLeft = Offset.Zero,
                        size = rect.size,
                        cornerRadius = corner,
                        style = rimCache.rimStrokeFor(rimStrokePx),
                    )
                }
            }
        }
    } else if (hasMerge && mergeBuf != null && mergeOutlineCache != null) {
        modifier
            .graphicsLayer {
                val usingMerge = fillMerge != null || merge?.invoke() != null
                this.scaleX = if (usingMerge) 1f else scaleX()
                this.scaleY = if (usingMerge) 1f else scaleY()
                this.translationX = if (usingMerge) 0f else translationX()
                this.translationY = if (usingMerge) 0f else translationY()
                val a = alpha()
                this.alpha = if (a >= 0.999f) 1f else a.coerceIn(0f, 1f)
            }
            .drawBehind {
                if (size.width < 1f || size.height < 1f) return@drawBehind
                val mergeOutline = mergeOutlineCache.resolve(
                    dens = density,
                    cornerRadius = cornerRadius,
                    cornerRadiusPx = cornerRadiusPx,
                    sx = scaleX(),
                    sy = scaleY(),
                    merge = merge,
                    fillMerge = fillMerge,
                    mergeBuf = mergeBuf,
                )
                val out = mergeOutline ?: run {
                    val s = if (cornerRadiusPx != null) {
                        radiusShapeCache.get(cornerRadiusPx() / density)
                    } else {
                        baseShape
                    }
                    rimCache.outlineFor(s, size, layoutDirection, this)
                }
                drawOutline(out, fallbackColor)
                drawGlassSpecularRimOutline(
                    outline = out,
                    isDark = isDark,
                    pressBoost = glow?.surfaceLift ?: 0f,
                    tuning = tuning,
                    cache = rimCache,
                )
            }
    } else {
        val rimBrush = remember(isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = if (isDark) 0.22f else 0.45f),
                    Color.White.copy(alpha = if (isDark) 0.06f else 0.14f),
                ),
            )
        }
        val hasTransform = scaleX !== DefaultGlassUnit ||
            scaleY !== DefaultGlassUnit ||
            translationX !== DefaultGlassZero ||
            translationY !== DefaultGlassZero ||
            alpha !== DefaultGlassUnit
        val baseMod = if (!hasTransform) {
            modifier
        } else {
            modifier.graphicsLayer {
                this.scaleX = scaleX()
                this.scaleY = scaleY()
                this.translationX = translationX()
                this.translationY = translationY()
                val a = alpha()
                this.alpha = if (a >= 0.999f) 1f else a.coerceIn(0f, 1f)
            }
        }
        val effectiveMod = if (cornerRadiusPx != null) {
            baseMod.drawBehind {
                if (size.width < 1f || size.height < 1f) return@drawBehind
                val shape = radiusShapeCache.get(cornerRadiusPx() / density)
                val out = rimCache.outlineFor(shape, size, layoutDirection, this)
                drawOutline(out, fallbackColor)
                drawGlassSpecularRimOutline(
                    outline = out,
                    isDark = isDark,
                    pressBoost = glow?.surfaceLift ?: 0f,
                    tuning = tuning,
                    cache = rimCache,
                )
            }
        } else {
            baseMod
                .background(fallbackColor, baseShape)
                .border(width = 0.5.dp, brush = rimBrush, shape = baseShape)
        }
        effectiveMod.let { mod ->
            if (glow != null) {
                mod.drawWithContent {
                    drawContent()
                    if (glow.progress > 0.001f) {
                        drawGlassPressBloom(glow, isDark, tuning, rimCache)
                    }
                }
            } else {
                mod
            }
        }
    }

    CompositionLocalProvider(
        LocalMochiGlassDark provides isDark,
        LocalContentColor provides contentColor,
    ) {
        Box(resolvedModifier, content = content)
    }
}

private fun resolveGlassBlurDp(
    style: MochiGlassStyle,
    thickFactor: Float,
    tuning: MochiGlassTuning,
): Dp = when (style) {
    MochiGlassStyle.Regular -> tuning.regularBlurRadius
    MochiGlassStyle.Thick -> {
        val base = tuning.regularBlurRadius.value
        val target = tuning.thickBlurRadius.value
        (base + (target - base) * thickFactor).dp
    }
    MochiGlassStyle.Frosted -> tuning.frostedBlurRadius
}

private fun resolveGlassSurfaceVeil(
    glass: MochiGlass,
    isDark: Boolean,
    tuning: MochiGlassTuning,
): Color {
    val explicitTint = glass.tint
    if (explicitTint != null) {
        val baseAlpha = if (explicitTint.alpha >= 0.99f) 0.26f else explicitTint.alpha
        return explicitTint.copy(alpha = baseAlpha.coerceIn(0f, 0.85f))
    }
    val veilAlpha = when (glass.style) {
        MochiGlassStyle.Regular -> if (isDark) tuning.regularTintAlphaDark else tuning.regularTintAlphaLight
        MochiGlassStyle.Thick -> if (isDark) tuning.thickTintAlphaDark else tuning.thickTintAlphaLight
        MochiGlassStyle.Frosted -> if (isDark) tuning.frostedTintAlphaDark else tuning.frostedTintAlphaLight
    }
    val baseColor = if (isDark) Color(0xFF0B0B10) else Color(0xFFF7F7FA)
    return baseColor.copy(alpha = veilAlpha.coerceIn(0f, 0.92f))
}

private fun resolveStaticFrostedColor(glass: MochiGlass, isDark: Boolean): Color {
    val explicitTint = glass.tint
    if (explicitTint != null) {
        return explicitTint.copy(alpha = explicitTint.alpha.coerceIn(0.28f, 0.90f))
    }
    return if (isDark) {
        Color(0xFF0B0B10).copy(alpha = 0.60f)
    } else {
        Color(0xFFF8F8FA).copy(alpha = 0.64f)
    }
}

private class MochiGlasmioFaceEffectCache {
    private var shader: RuntimeShader? = null
    private var shaderFailed: Boolean = false
    private var cachedEffect: AndroidRenderEffect? = null
    private var cachedSatBits: Int = 0
    private var cachedBlackBits: Int = 0
    private var cachedWhiteBits: Int = 0
    private var cachedRollOffBits: Int = 0
    private var cachedFillAlphaBits: Int = 0

    fun obtain(
        sat: Float,
        black: Float,
        white: Float,
        rollOff: Float,
        fillAlpha: Float,
    ): AndroidRenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || shaderFailed) return null
        val satBits = sat.toRawBits()
        val blackBits = black.toRawBits()
        val whiteBits = white.toRawBits()
        val rollOffBits = rollOff.toRawBits()
        val fillAlphaBits = fillAlpha.toRawBits()
        val existing = cachedEffect
        if (existing != null &&
            cachedSatBits == satBits &&
            cachedBlackBits == blackBits &&
            cachedWhiteBits == whiteBits &&
            cachedRollOffBits == rollOffBits &&
            cachedFillAlphaBits == fillAlphaBits
        ) {
            return existing
        }
        val runtimeShader = shader ?: runCatching {
            RuntimeShader(MOCHI_GLASMIO_FACE_AGSL)
        }.getOrNull()?.also { shader = it } ?: run {
            shaderFailed = true
            return null
        }
        runtimeShader.setFloatUniform("uFaceParams", sat, black, white, rollOff)
        runtimeShader.setFloatUniform("uFaceFill", 1f, 1f, 1f, fillAlpha)
        return runCatching {
            AndroidRenderEffect.createRuntimeShaderEffect(runtimeShader, "content")
        }.getOrNull()?.also { created ->
            cachedEffect = created
            cachedSatBits = satBits
            cachedBlackBits = blackBits
            cachedWhiteBits = whiteBits
            cachedRollOffBits = rollOffBits
            cachedFillAlphaBits = fillAlphaBits
        }
    }
}

private fun BackdropEffectScope.applyGlasmioFaceTransfer(
    cache: MochiGlasmioFaceEffectCache?,
    isDark: Boolean,
    isThick: Boolean,
    tuning: MochiGlassTuning,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val sat = if (isDark) {
        if (isThick) tuning.faceSaturationDarkThick else tuning.faceSaturationDark
    } else {
        tuning.faceSaturationLight
    }
    val black = if (isDark) {
        if (isThick) tuning.faceBlackDarkThick else tuning.faceBlackDark
    } else {
        tuning.faceBlackLight
    }
    val white = if (isDark) {
        if (isThick) tuning.faceWhiteDarkThick else tuning.faceWhiteDark
    } else {
        tuning.faceWhiteLight
    }
    val rollOff = if (isDark) {
        if (isThick) tuning.faceLumaRollOffDarkThick else tuning.faceLumaRollOffDarkRegular
    } else {
        0f
    }
    val fillAlpha = if (isDark) 0f else tuning.faceWhiteFillLight.coerceIn(0f, 1f)
    if (cache != null) {
        cache.obtain(sat, black, white, rollOff, fillAlpha)?.let { effect(it) }
        return
    }
    runCatching {
        val shader = obtainRuntimeShader("Mochi.GlasmioFace", MOCHI_GLASMIO_FACE_AGSL)
        shader.setFloatUniform("uFaceParams", sat, black, white, rollOff)
        shader.setFloatUniform("uFaceFill", 1f, 1f, 1f, fillAlpha)
        effect(AndroidRenderEffect.createRuntimeShaderEffect(shader, "content"))
    }
}

internal const val MOCHI_GLASMIO_FACE_AGSL: String = """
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

private fun DrawScope.drawGlassPressBloom(
    glow: GlassGlowState,
    isDark: Boolean,
    tuning: MochiGlassTuning,
    cache: GlassSpecularRimCache,
) {
    val scale = tuning.pressHighlightScale.coerceIn(0f, 1.5f)
    if (scale <= 0.001f) return
    val liftAlpha = (glow.surfaceLift * (if (isDark) 0.14f else 0.16f) * scale).coerceIn(0f, 0.35f)
    if (liftAlpha > 0.001f) {
        drawRect(
            color = Color.White.copy(alpha = liftAlpha),
            blendMode = if (isDark) BlendMode.Plus else BlendMode.SrcOver,
        )
    }
    val spotAlpha = (glow.spotAlpha * (if (isDark) 0.36f else 0.32f) * scale).coerceIn(0f, 0.55f)
    if (spotAlpha > 0.001f) {
        val minDim = min(size.width, size.height).coerceAtLeast(1f)
        val radius = (minDim * 0.72f * glow.spotScale).coerceAtLeast(16f)
        val center = if (glow.center == Offset.Zero) {
            Offset(size.width * 0.5f, size.height * 0.5f)
        } else {
            glow.center
        }
        drawCircle(
            brush = cache.bloomBrushFor(center, radius, spotAlpha),
            radius = radius,
            center = center,
            blendMode = if (isDark) BlendMode.Plus else BlendMode.SrcOver,
        )
    }
}

/** Resolved per-band alpha weights for the crisp continuous glass specular rim. */
internal data class MochiSpecularRimAlphas(
    val contactAlpha: Float,
    val topAlpha: Float,
    val midAlpha: Float,
    val bottomAlpha: Float,
)

/**
 * Pure specular rim resolver shared by the live lens, live rect, and outline rim paths so every
 * surface keeps one crisp contact hairline and a consistent top-lit bevel across polarities.
 */
internal fun resolveMochiSpecularRimAlphas(
    isDark: Boolean,
    pressBoost: Float,
    tuning: MochiGlassTuning,
): MochiSpecularRimAlphas {
    val highlightWeight = (tuning.highlightAlpha / 0.30f).coerceIn(0f, 1.5f)
    val pressScale = tuning.pressHighlightScale.coerceIn(0f, 1.5f)
    val boost = if (pressBoost.isFinite()) pressBoost.coerceIn(0f, 1f) else 0f
    val contactAlpha = if (isDark) 0.24f else 0.10f
    val topBase = (if (isDark) 0.28f else 0.42f) * highlightWeight
    val topPeak = (if (isDark) 0.40f else 0.56f) * highlightWeight
    val topAlpha = (topBase + (topPeak - topBase) * boost * pressScale).coerceIn(0f, 0.60f)
    val midAlpha = (topAlpha * 0.30f).coerceIn(0f, 0.22f)
    val bottomBase = (if (isDark) 0.14f else 0.20f) * highlightWeight
    val bottomPeak = (if (isDark) 0.22f else 0.30f) * highlightWeight
    val bottomAlpha = (bottomBase + (bottomPeak - bottomBase) * boost * pressScale).coerceIn(0f, 0.36f)
    return MochiSpecularRimAlphas(
        contactAlpha = contactAlpha,
        topAlpha = topAlpha,
        midAlpha = midAlpha,
        bottomAlpha = bottomAlpha,
    )
}

private fun DrawScope.drawGlassSpecularRim(
    shape: Shape,
    isDark: Boolean,
    pressBoost: Float,
    tuning: MochiGlassTuning,
    cache: GlassSpecularRimCache,
) {
    val outline = cache.outlineFor(shape, size, layoutDirection, this)
    drawGlassSpecularRimOutline(
        outline = outline,
        isDark = isDark,
        pressBoost = pressBoost,
        tuning = tuning,
        cache = cache,
    )
}

private fun DrawScope.drawGlassSpecularRimOutline(
    outline: Outline,
    isDark: Boolean,
    pressBoost: Float,
    tuning: MochiGlassTuning,
    cache: GlassSpecularRimCache,
    alphaMultiplier: Float = 1f,
) {
    if (!size.width.isFinite() || !size.height.isFinite() || size.width < 1f || size.height < 1f) return
    val a = if (alphaMultiplier.isFinite()) alphaMultiplier.coerceIn(0f, 1f) else 1f
    if (a <= 0.002f) return
    val contactStrokePx = 0.53.dp.toPx()
    // Subtle 0.53dp outer contact hairline for crisp separation on light and OLED backgrounds.
    val alphas = resolveMochiSpecularRimAlphas(
        isDark = isDark,
        pressBoost = pressBoost,
        tuning = tuning,
    )
    val contactAlpha = alphas.contactAlpha * a
    if (contactAlpha > 0.002f) {
        drawOutline(
            outline = outline,
            color = Color.Black.copy(alpha = contactAlpha),
            style = cache.contactStrokeFor(contactStrokePx),
        )
    }
    // Continuous diagonal/top-lit white specular bevel (no offscreen HighlightNode or BlendMode.Plus flash).
    val topAlpha = alphas.topAlpha * a
    val midAlpha = alphas.midAlpha * a
    val bottomAlpha = alphas.bottomAlpha * a
    if (topAlpha > 0.002f) {
        val rimStrokePx = tuning.highlightWidth.toPx().coerceAtLeast(contactStrokePx)
        drawOutline(
            outline = outline,
            brush = cache.rimBrushFor(
                width = size.width,
                height = size.height,
                topAlpha = topAlpha,
                midAlpha = midAlpha,
                bottomAlpha = bottomAlpha,
            ),
            style = cache.rimStrokeFor(rimStrokePx),
        )
    }
}

/**
 * Per-surface draw-phase cache eliminating per-frame `Outline` (G2 Path), `LinearGradient` /
 * `RadialGradient` shader, and `Stroke` heap allocations during 120Hz menu morphs and glass redraws.
 */
private class GlassSpecularRimCache {
    private var lastShape: Shape? = null
    private var lastOutlineSize: Size = Size.Unspecified
    private var lastLayoutDir: LayoutDirection? = null
    private var lastDensity: Float = Float.NaN
    private var cachedOutline: Outline? = null

    private var lastContactStrokePx: Float = Float.NaN
    private var cachedContactStroke: Stroke? = null

    private var lastRimStrokePx: Float = Float.NaN
    private var cachedRimStroke: Stroke? = null

    private var lastRimW: Float = Float.NaN
    private var lastRimH: Float = Float.NaN
    private var lastTopAlpha: Float = Float.NaN
    private var lastMidAlpha: Float = Float.NaN
    private var lastBottomAlpha: Float = Float.NaN
    private var cachedRimBrush: Brush? = null

    private var lastBloomCenter: Offset = Offset.Unspecified
    private var lastBloomRadius: Float = Float.NaN
    private var lastSpotAlpha: Float = Float.NaN
    private var cachedBloomBrush: Brush? = null

    fun outlineFor(shape: Shape, size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val prev = cachedOutline
        if (prev != null &&
            shape == lastShape &&
            size == lastOutlineSize &&
            layoutDirection == lastLayoutDir &&
            density.density == lastDensity
        ) {
            return prev
        }
        return shape.createOutline(size, layoutDirection, density).also {
            lastShape = shape
            lastOutlineSize = size
            lastLayoutDir = layoutDirection
            lastDensity = density.density
            cachedOutline = it
        }
    }

    fun contactStrokeFor(widthPx: Float): Stroke {
        val prev = cachedContactStroke
        if (prev != null && widthPx == lastContactStrokePx) return prev
        return Stroke(width = widthPx).also {
            lastContactStrokePx = widthPx
            cachedContactStroke = it
        }
    }

    fun rimStrokeFor(widthPx: Float): Stroke {
        val prev = cachedRimStroke
        if (prev != null && widthPx == lastRimStrokePx) return prev
        return Stroke(width = widthPx).also {
            lastRimStrokePx = widthPx
            cachedRimStroke = it
        }
    }

    fun rimBrushFor(
        width: Float,
        height: Float,
        topAlpha: Float,
        midAlpha: Float,
        bottomAlpha: Float,
    ): Brush {
        val prev = cachedRimBrush
        if (prev != null &&
            width == lastRimW &&
            height == lastRimH &&
            topAlpha == lastTopAlpha &&
            midAlpha == lastMidAlpha &&
            bottomAlpha == lastBottomAlpha
        ) {
            return prev
        }
        return Brush.linearGradient(
            0.00f to Color.White.copy(alpha = topAlpha),
            0.26f to Color.White.copy(alpha = midAlpha),
            0.74f to Color.White.copy(alpha = midAlpha),
            1.00f to Color.White.copy(alpha = bottomAlpha),
            start = Offset(0f, 0f),
            end = Offset(0f, height),
        ).also {
            lastRimW = width
            lastRimH = height
            lastTopAlpha = topAlpha
            lastMidAlpha = midAlpha
            lastBottomAlpha = bottomAlpha
            cachedRimBrush = it
        }
    }

    fun bloomBrushFor(center: Offset, radius: Float, spotAlpha: Float): Brush {
        val prev = cachedBloomBrush
        if (prev != null &&
            center == lastBloomCenter &&
            radius == lastBloomRadius &&
            spotAlpha == lastSpotAlpha
        ) {
            return prev
        }
        return Brush.radialGradient(
            0f to Color.White.copy(alpha = spotAlpha),
            0.55f to Color.White.copy(alpha = spotAlpha * 0.38f),
            1f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            lastBloomCenter = center
            lastBloomRadius = radius
            lastSpotAlpha = spotAlpha
            cachedBloomBrush = it
        }
    }
}

/**
 * Single-slot per-frame cache sharing multi-shape merge `Outline` between `drawBackdrop.shape`
 * and `onDrawFront` so merged glass panels never allocate and build two `Path`s on the same frame.
 */
private class GlassMergeOutlineCache {
    private var lastStamp: Long = Long.MIN_VALUE
    private var lastMergeRef: GlassMerge? = null
    private var cachedOutline: Outline? = null
    private var hasCachedResult: Boolean = false
    private var lastShapeOutline: Outline? = null
    private var cachedFixedShape: FixedOutlineShape? = null

    fun fixedShape(outline: Outline): FixedOutlineShape {
        val prev = cachedFixedShape
        if (prev != null && outline === lastShapeOutline) return prev
        return FixedOutlineShape(outline).also {
            lastShapeOutline = outline
            cachedFixedShape = it
        }
    }

    fun resolve(
        dens: Float,
        cornerRadius: Dp?,
        cornerRadiusPx: (() -> Float)?,
        sx: Float,
        sy: Float,
        merge: (() -> GlassMerge?)?,
        fillMerge: ((GlassMergeBuffer) -> Boolean)?,
        mergeBuf: GlassMergeBuffer,
    ): Outline? {
        if (fillMerge != null) {
            if (!fillMerge(mergeBuf)) {
                val empty = Outline.Rectangle(Rect.Zero)
                hasCachedResult = true
                lastMergeRef = null
                lastStamp = 0L
                cachedOutline = empty
                return empty
            }
            var h = 17L
            h = h * 31L + sx.toRawBits()
            h = h * 31L + sy.toRawBits()
            h = h * 31L + mergeBuf.mainLeft.toRawBits()
            h = h * 31L + mergeBuf.mainTop.toRawBits()
            h = h * 31L + mergeBuf.mainRight.toRawBits()
            h = h * 31L + mergeBuf.mainBottom.toRawBits()
            h = h * 31L + mergeBuf.mainRadius.toRawBits()
            val pCount = min(mergeBuf.partnerCount, GlassMergeMax)
            h = h * 31L + pCount
            for (i in 0 until pCount) {
                h = h * 31L + mergeBuf.pLeft[i].toRawBits()
                h = h * 31L + mergeBuf.pTop[i].toRawBits()
                h = h * 31L + mergeBuf.pRight[i].toRawBits()
                h = h * 31L + mergeBuf.pBottom[i].toRawBits()
                h = h * 31L + mergeBuf.pRadius[i].toRawBits()
            }
            if (hasCachedResult && lastMergeRef == null && h == lastStamp) {
                return cachedOutline
            }
            return buildMergeOutlineFromBuffer(sx, sy, mergeBuf).also {
                lastMergeRef = null
                lastStamp = h
                cachedOutline = it
                hasCachedResult = true
            }
        }
        val m = merge?.invoke()
        if (m == null) {
            lastMergeRef = null
            cachedOutline = null
            hasCachedResult = false
            return null
        }
        val rawBaseR = cornerRadiusPx?.invoke() ?: cornerRadius?.let { it.value * dens } ?: Float.NaN
        var h = 31L
        h = h * 31L + sx.toRawBits()
        h = h * 31L + sy.toRawBits()
        h = h * 31L + rawBaseR.toRawBits()
        if (hasCachedResult && m === lastMergeRef && h == lastStamp) {
            return cachedOutline
        }
        return buildMergeOutlineFromPayload(m, rawBaseR, sx, sy).also {
            lastMergeRef = m
            lastStamp = h
            cachedOutline = it
            hasCachedResult = true
        }
    }
}

internal class QuantizedRoundedShapeCache {
    private var lastKey: Int = Int.MIN_VALUE
    private var cached: Shape = MochiRoundedRectangle(20.dp)

    fun get(radiusDp: Float): Shape {
        val safe = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 20f
        val key = (safe * 4f).roundToInt()
        if (key != lastKey) {
            lastKey = key
            cached = MochiRoundedRectangle((key * 0.25f).dp)
        }
        return cached
    }
}

/**
 * Exterior shadow reach of a glass surface in dp, used by blur/fade transitions so outer shadows
 * are not clipped to a hard rectangle.
 */
internal fun MochiGlass.outlineReach(
    @Suppress("UNUSED_PARAMETER") dark: Boolean,
    @Suppress("UNUSED_PARAMETER") shortSide: Float = 44f,
): Dp = when (style) {
    MochiGlassStyle.Thick -> 20.dp
    MochiGlassStyle.Regular -> 16.dp
    MochiGlassStyle.Frosted -> 12.dp
}

private const val MinBackdropEffectPx: Float = 8f
private const val MaxLensDimensionFraction: Float = 0.45f

/** Clamped refraction lens dimensions (px), or `null` when surface bounds are too small for lens optics. */
internal data class ClampedLensParams(
    val refractionHeightPx: Float,
    val refractionAmountPx: Float,
)

internal fun computeClampedLensParams(
    widthPx: Float,
    heightPx: Float,
    desiredRefractionHeightPx: Float,
    desiredRefractionAmountPx: Float,
): ClampedLensParams? {
    if (!widthPx.isFinite() || !heightPx.isFinite()) return null
    val minDim = min(widthPx, heightPx)
    if (minDim < MinBackdropEffectPx) return null
    if (!desiredRefractionHeightPx.isFinite() || !desiredRefractionAmountPx.isFinite()) return null
    val maxLens = minDim * MaxLensDimensionFraction
    val refrHeightPx = min(desiredRefractionHeightPx, maxLens)
    val refrAmountPx = min(desiredRefractionAmountPx, maxLens)
    if (refrHeightPx < 1f || refrAmountPx < 1f) return null
    return ClampedLensParams(refrHeightPx, refrAmountPx)
}

private class FixedOutlineShape(private val fixedOutline: Outline) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = fixedOutline

    override fun equals(other: Any?): Boolean = other is FixedOutlineShape && fixedOutline == other.fixedOutline

    override fun hashCode(): Int = fixedOutline.hashCode()
}

private fun buildMergeOutlineFromBuffer(
    sx: Float,
    sy: Float,
    mergeBuf: GlassMergeBuffer,
): Outline {
    val mw = max(0f, mergeBuf.mainRight - mergeBuf.mainLeft)
    val mh = max(0f, mergeBuf.mainBottom - mergeBuf.mainTop)
    val mcx = (mergeBuf.mainLeft + mergeBuf.mainRight) * 0.5f
    val mcy = (mergeBuf.mainTop + mergeBuf.mainBottom) * 0.5f
    val mhw = mw * sx * 0.5f
    val mhh = mh * sy * 0.5f
    val mr = min(mergeBuf.mainRadius * min(sx, sy), min(mhw, mhh)).coerceAtLeast(0f)
    val mainRR = RoundRect(mcx - mhw, mcy - mhh, mcx + mhw, mcy + mhh, CornerRadius(mr, mr))
    val pCount = min(mergeBuf.partnerCount, GlassMergeMax)
    if (pCount <= 0) {
        return Outline.Rounded(mainRR)
    }
    val path = Path().apply {
        addRoundRect(mainRR)
        for (i in 0 until pCount) {
            val pl = mergeBuf.pLeft[i]
            val pt = mergeBuf.pTop[i]
            val pr = mergeBuf.pRight[i]
            val pb = mergeBuf.pBottom[i]
            val pw = max(0f, pr - pl)
            val ph = max(0f, pb - pt)
            if (pw <= 0f || ph <= 0f) continue
            val pMaxR = (min(pw, ph) * 0.5f).coerceAtLeast(0f)
            val rawPR = mergeBuf.pRadius[i]
            val r = if (rawPR.isFinite()) rawPR.coerceIn(0f, pMaxR) else 0f
            addRoundRect(RoundRect(pl, pt, pr, pb, CornerRadius(r, r)))
        }
    }
    return Outline.Generic(path)
}

private fun buildMergeOutlineFromPayload(
    m: GlassMerge,
    rawBaseR: Float,
    sx: Float,
    sy: Float,
): Outline {
    val s = m.shape
    val mw = max(0f, s.width)
    val mh = max(0f, s.height)
    val mcx = (s.left + s.right) * 0.5f
    val mcy = (s.top + s.bottom) * 0.5f
    val mhw = mw * sx * 0.5f
    val mhh = mh * sy * 0.5f
    val halfMin = (min(mw, mh) * 0.5f).coerceAtLeast(0f)
    val baseR = if (rawBaseR.isFinite()) rawBaseR.coerceIn(0f, halfMin) else halfMin
    val mr = min(baseR * min(sx, sy), min(mhw, mhh)).coerceAtLeast(0f)
    val mainRR = RoundRect(mcx - mhw, mcy - mhh, mcx + mhw, mcy + mhh, CornerRadius(mr, mr))
    if (m.partners.isEmpty()) {
        return Outline.Rounded(mainRR)
    }
    val path = Path().apply {
        addRoundRect(mainRR)
        val limit = min(m.partners.size, GlassMergeMax)
        for (i in 0 until limit) {
            val p = m.partners[i]
            val pr = p.rect
            val pw = max(0f, pr.width)
            val ph = max(0f, pr.height)
            if (pw <= 0f || ph <= 0f) continue
            val pMaxR = (min(pw, ph) * 0.5f).coerceAtLeast(0f)
            val r = if (p.radius.isFinite()) p.radius.coerceIn(0f, pMaxR) else 0f
            addRoundRect(RoundRect(pr.left, pr.top, pr.right, pr.bottom, CornerRadius(r, r)))
        }
    }
    return Outline.Generic(path)
}
