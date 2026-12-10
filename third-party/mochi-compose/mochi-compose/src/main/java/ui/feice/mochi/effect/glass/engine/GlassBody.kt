// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:multiple-emitters-check")

package ui.feice.mochi.effect.glass.engine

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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.Shadow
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
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiGlassStyle
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.MochiTheme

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
    @Suppress("UNUSED_PARAMETER") hold: (() -> Rect?)? = null,
    @Suppress("UNUSED_PARAMETER") recipeSide: (() -> Float?)? = null,
    recipeThick: (() -> Float)? = null,
    shadowScale: () -> Float = DefaultGlassUnit,
    @Suppress("UNUSED_PARAMETER") freezeBackdrop: (() -> Boolean)? = null,
    fillMerge: ((GlassMergeBuffer) -> Boolean)? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val themeDark = MochiTheme.colorScheme.isDark
    val density = LocalDensity.current.density
    val tuning = LocalMochiGlassTuning.current
    val globalShadow = LocalMochiGlassShadow.current
    val baseShape = remember(cornerRadius) { cornerRadius?.let { MochiRoundedRectangle(it) } ?: MochiCapsule }
    val radiusShapeCache = remember { QuantizedRoundedShapeCache() }
    val hasMerge = merge != null || fillMerge != null
    val mergeBuf = if (hasMerge) remember { GlassMergeBuffer() } else null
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
            contentColor = contentColor,
            content = content,
        )
        return
    }

    val isApi33Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && MochiGraphics.shaders
    val tintVeilColor = resolveGlassSurfaceVeil(glass, resolvedDark, tuning)

    val glassModifier = modifier.drawBackdrop(
        backdrop = backdrop,
        shape = {
            val mergeOutline = if (mergeBuf != null) {
                buildMergeFallbackOutline(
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
                mergeOutline != null -> FixedOutlineShape(mergeOutline)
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
                if (isApi33Plus && tuning.vibrancy && glass.style != MochiGlassStyle.Frosted) {
                    vibrancy()
                }
                if (MochiGraphics.blur && blurPx > 0.5f) {
                    blur(blurPx)
                }
                if (isApi33Plus && glass.style != MochiGlassStyle.Frosted && !hasMerge) {
                    val maxLens = minDim * MaxLensDimensionFraction
                    val refrHeightPx = min(tuning.refractionHeight.toPx(), maxLens)
                    val refrAmountPx = min(tuning.refractionAmount.toPx(), maxLens)
                    if (refrHeightPx >= 1f && refrAmountPx >= 1f) {
                        lens(
                            refractionHeight = refrHeightPx,
                            refractionAmount = refrAmountPx,
                            depthEffect = tuning.depthEffect,
                            chromaticAberration = tuning.chromaticAberration,
                        )
                    }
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
            if (GlassDrawSuppression.depth == 0 && size.width >= 1f && size.height >= 1f) {
                drawBg()
            }
        },
        onDrawSurface = {
            if (tintVeilColor.alpha > 0.001f) {
                drawRect(tintVeilColor)
            }
            if (glow != null && glow.progress > 0.001f) {
                drawGlassPressBloom(glow, resolvedDark, tuning)
            }
        },
        onDrawFront = {
            if (hasMerge && mergeBuf != null) {
                val mergeOutline = buildMergeFallbackOutline(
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
                )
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

@Composable
private fun StaticFrostedGlassBody(
    glass: MochiGlass,
    isDark: Boolean,
    baseShape: Shape,
    radiusShapeCache: QuantizedRoundedShapeCache,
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
    contentColor: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    val fallbackColor = resolveStaticFrostedColor(glass, isDark)
    val hasMerge = merge != null || fillMerge != null
    val resolvedModifier = if (hasMerge && mergeBuf != null) {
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
                val mergeOutline = buildMergeFallbackOutline(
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
                    s.createOutline(size, layoutDirection, this)
                }
                drawOutline(out, fallbackColor)
                drawGlassSpecularRimOutline(
                    outline = out,
                    isDark = isDark,
                    pressBoost = glow?.surfaceLift ?: 0f,
                    tuning = tuning,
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
                val shape = radiusShapeCache.get(cornerRadiusPx() / density)
                val out = shape.createOutline(size, layoutDirection, this)
                drawOutline(out, fallbackColor)
                drawGlassSpecularRimOutline(
                    outline = out,
                    isDark = isDark,
                    pressBoost = glow?.surfaceLift ?: 0f,
                    tuning = tuning,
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
                        drawGlassPressBloom(glow, isDark, tuning)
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
    val baseColor = if (isDark) Color(0xFF1C1C1E) else Color(0xFFF7F7FA)
    return baseColor.copy(alpha = veilAlpha.coerceIn(0f, 0.92f))
}

private fun resolveStaticFrostedColor(glass: MochiGlass, isDark: Boolean): Color {
    val explicitTint = glass.tint
    if (explicitTint != null) {
        return explicitTint.copy(alpha = explicitTint.alpha.coerceIn(0.28f, 0.90f))
    }
    return glass.fallbackColor(isDark)
}

private fun DrawScope.drawGlassPressBloom(
    glow: GlassGlowState,
    isDark: Boolean,
    tuning: MochiGlassTuning,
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
            brush = Brush.radialGradient(
                0f to Color.White.copy(alpha = spotAlpha),
                0.55f to Color.White.copy(alpha = spotAlpha * 0.38f),
                1f to Color.Transparent,
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
            blendMode = if (isDark) BlendMode.Plus else BlendMode.SrcOver,
        )
    }
}

private fun DrawScope.drawGlassSpecularRim(
    shape: Shape,
    isDark: Boolean,
    pressBoost: Float,
    tuning: MochiGlassTuning,
) {
    val outline = shape.createOutline(size, layoutDirection, this)
    drawGlassSpecularRimOutline(
        outline = outline,
        isDark = isDark,
        pressBoost = pressBoost,
        tuning = tuning,
    )
}

private fun DrawScope.drawGlassSpecularRimOutline(
    outline: Outline,
    isDark: Boolean,
    pressBoost: Float,
    tuning: MochiGlassTuning,
) {
    val scale = tuning.pressHighlightScale.coerceIn(0f, 1.5f)
    val contactStrokePx = 0.5.dp.toPx()
    // Subtle outer contact hairline for crisp separation on light and OLED backgrounds.
    val contactAlpha = (if (isDark) 0.16f else 0.08f) * scale
    if (contactAlpha > 0.002f) {
        drawOutline(
            outline = outline,
            color = Color.Black.copy(alpha = contactAlpha.coerceIn(0f, 0.22f)),
            style = Stroke(width = contactStrokePx),
        )
    }
    // Continuous diagonal/top-lit white specular bevel (no offscreen HighlightNode or BlendMode.Plus flash).
    val highlightWeight = (tuning.highlightAlpha * 2.2f).coerceIn(0f, 1.2f)
    val colorAlpha = if (isDark) tuning.highlightColorAlphaDark else tuning.highlightColorAlphaLight
    val topBase = (if (isDark) 0.26f else 0.44f) * colorAlpha.coerceIn(0.2f, 1f) * highlightWeight
    val topPeak = (if (isDark) 0.42f else 0.62f) * colorAlpha.coerceIn(0.2f, 1f) * highlightWeight
    val midBase = topBase * 0.28f
    val bottomBase = (if (isDark) 0.10f else 0.18f) * colorAlpha.coerceIn(0.2f, 1f) * highlightWeight
    val bottomPeak = (if (isDark) 0.20f else 0.30f) * colorAlpha.coerceIn(0.2f, 1f) * highlightWeight
    val clampedBoost = pressBoost.coerceIn(0f, 1f)
    val topAlpha = ((topBase + (topPeak - topBase) * clampedBoost) * scale).coerceIn(0f, 0.55f)
    val midAlpha = (midBase * scale).coerceIn(0f, 0.18f)
    val bottomAlpha = ((bottomBase + (bottomPeak - bottomBase) * clampedBoost) * scale).coerceIn(0f, 0.32f)
    if (topAlpha > 0.002f) {
        val rimStrokePx = tuning.highlightWidth.toPx().coerceAtLeast(contactStrokePx)
        drawOutline(
            outline = outline,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = topAlpha),
                    Color.White.copy(alpha = midAlpha),
                    Color.White.copy(alpha = bottomAlpha),
                ),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
            style = Stroke(width = rimStrokePx),
        )
    }
}

private class QuantizedRoundedShapeCache {
    private var lastKey: Int = Int.MIN_VALUE
    private var cached: Shape = MochiRoundedRectangle(20.dp)

    fun get(radiusDp: Float): Shape {
        val safe = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(1f) else 20f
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

private class FixedOutlineShape(private val fixedOutline: Outline) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = fixedOutline

    override fun equals(other: Any?): Boolean = other is FixedOutlineShape && fixedOutline == other.fixedOutline

    override fun hashCode(): Int = fixedOutline.hashCode()
}

/**
 * Computes an exact clipped outline for multi-shape glass containers (`MochiGlassGroup` /
 * `MochiGlassBlobs` / morphing menus) so the glass stays bound to active shapes instead of
 * filling the entire container.
 */
private fun buildMergeFallbackOutline(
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
            return Outline.Rectangle(Rect.Zero)
        }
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
                val r = mergeBuf.pRadius[i].coerceIn(0f, min(pw, ph) * 0.5f)
                addRoundRect(RoundRect(pl, pt, pr, pb, CornerRadius(r, r)))
            }
        }
        return Outline.Generic(path)
    }
    val m = merge?.invoke() ?: return null
    val s = m.shape
    val mw = max(0f, s.width)
    val mh = max(0f, s.height)
    val mcx = (s.left + s.right) * 0.5f
    val mcy = (s.top + s.bottom) * 0.5f
    val mhw = mw * sx * 0.5f
    val mhh = mh * sy * 0.5f
    val halfMin = min(mw, mh) * 0.5f
    val baseR = (cornerRadiusPx?.invoke() ?: cornerRadius?.let { it.value * dens } ?: halfMin).coerceIn(0f, halfMin)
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
            val r = p.radius.coerceIn(0f, min(pw, ph) * 0.5f)
            addRoundRect(RoundRect(pr.left, pr.top, pr.right, pr.bottom, CornerRadius(r, r)))
        }
    }
    return Outline.Generic(path)
}
