// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:multiple-emitters-check")

package ui.feice.mochi.effect.glass.engine

import android.graphics.RenderEffect as AndroidRenderEffect
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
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
    freezeBackdrop: (() -> Boolean)? = null,
    fillMerge: ((GlassMergeBuffer) -> Boolean)? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val themeDark = MochiTheme.colorScheme.isDark
    val density = LocalDensity.current.density
    val tuning = LocalMochiGlassTuning.current
    val globalShadow = LocalMochiGlassShadow.current
    val baseShape = remember(cornerRadius) { cornerRadius?.let { MochiRoundedRectangle(it) } ?: MochiCapsule }
    val radiusShapeCache = remember { QuantizedRoundedShapeCache() }
    val rimCache = remember { GlassSpecularRimCache() }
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
    if (shouldUseFrozenGlassCache(
            hasFreezeBackdrop = freezeBackdrop != null,
            hasMerge = hasMerge,
            hasGlow = glow != null,
            hasDynamicThickness = recipeThick != null,
            isTransformAnimated = isTransformAnimated,
        ) && freezeBackdrop?.invoke() == true
    ) {
        CachedFrozenGlassBody(
            backdrop = backdrop,
            glass = glass,
            isDark = resolvedDark,
            isApi33Plus = isApi33Plus,
            tintVeilColor = tintVeilColor,
            baseShape = baseShape,
            rimCache = rimCache,
            tuning = tuning,
            globalShadow = globalShadow,
            modifier = modifier,
            scaleX = scaleX,
            scaleY = scaleY,
            translationX = translationX,
            translationY = translationY,
            alpha = alpha,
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
                if (MochiGraphics.blur && blurPx > 0.5f) {
                    blur(blurPx)
                }
                if (isApi33Plus && glass.style != MochiGlassStyle.Frosted && !hasMerge) {
                    computeClampedLensParams(
                        widthPx = size.width,
                        heightPx = size.height,
                        desiredRefractionHeightPx = tuning.refractionHeight.toPx(),
                        desiredRefractionAmountPx = tuning.refractionAmount.toPx(),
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
            if (GlassDrawSuppression.depth == 0 && size.width >= 1f && size.height >= 1f) {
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

/**
 * Pure gate deciding whether [GlassBody] may bake its resting optical glass pass (`vibrancy`,
 * `blur`, `lens`, `Shadow`, specular rim) once into a shadow-padded hardware `Offscreen` layer
 * and drive open/close morph transforms strictly via outer GPU `graphicsLayer` properties.
 */
internal fun shouldUseFrozenGlassCache(
    hasFreezeBackdrop: Boolean,
    hasMerge: Boolean,
    hasGlow: Boolean,
    hasDynamicThickness: Boolean,
    isTransformAnimated: Boolean,
): Boolean = hasFreezeBackdrop && !hasMerge && !hasGlow && !hasDynamicThickness && isTransformAnimated

private class UntransformedCoordinatesBackdrop(
    private val delegate: Backdrop,
    private val coordinatesProvider: () -> LayoutCoordinates?,
) : Backdrop {
    override val isCoordinatesDependent: Boolean = delegate.isCoordinatesDependent

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val untransformed = coordinatesProvider()?.takeIf { it.isAttached } ?: coordinates
        with(delegate) {
            drawBackdrop(density, untransformed, null)
        }
    }
}

/**
 * Single-bake frozen glass surface for animated overlays (`MochiAnchoredMenuOverlay`, popovers,
 * submenus): records the full-quality resting optical glass + outer shadow once at untransformed
 * resting coordinates into an `Offscreen` `VkImage`, then scales/translates/fades that cached
 * layer at 120Hz with zero per-frame blur, lens, or shadow re-rasterization.
 */
@Composable
private fun CachedFrozenGlassBody(
    backdrop: Backdrop,
    glass: MochiGlass,
    isDark: Boolean,
    isApi33Plus: Boolean,
    tintVeilColor: Color,
    baseShape: Shape,
    rimCache: GlassSpecularRimCache,
    tuning: MochiGlassTuning,
    globalShadow: () -> Float,
    modifier: Modifier,
    scaleX: () -> Float,
    scaleY: () -> Float,
    translationX: () -> Float,
    translationY: () -> Float,
    alpha: () -> Float,
    contentColor: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val shadowPadDp = if (tuning.shadowRadius > 0.dp) tuning.shadowRadius * 2f + tuning.shadowOffsetY else 0.dp
    val shadowPadPx = with(density) { shadowPadDp.roundToPx() }

    var outerCoordsRef by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var lastOuterPos by remember { mutableStateOf(Offset.Unspecified) }
    var lastOuterSize by remember { mutableStateOf(IntSize.Zero) }
    var coordsEpoch by remember { mutableIntStateOf(0) }

    val frozenBackdrop = remember(backdrop) {
        UntransformedCoordinatesBackdrop(
            delegate = backdrop,
            coordinatesProvider = { outerCoordsRef },
        )
    }

    val staticGlassModifier = Modifier
        .fillMaxSize()
        .layout { measurable, constraints ->
            val pad = shadowPadPx
            val expanded = if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
                Constraints.fixed(
                    width = (constraints.maxWidth + pad * 2).coerceAtLeast(1),
                    height = (constraints.maxHeight + pad * 2).coerceAtLeast(1),
                )
            } else {
                constraints
            }
            val placeable = measurable.measure(expanded)
            val layoutW = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                (placeable.width - pad * 2).coerceAtLeast(0)
            }
            val layoutH = if (constraints.hasBoundedHeight) {
                constraints.maxHeight
            } else {
                (placeable.height - pad * 2).coerceAtLeast(0)
            }
            layout(layoutW, layoutH) {
                placeable.place(-pad, -pad)
            }
        }
        .graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
        }
        .padding(shadowPadDp)
        .drawBackdrop(
            backdrop = frozenBackdrop,
            shape = { baseShape },
            effects = {
                val minDim = min(size.width, size.height)
                if (minDim.isFinite() && minDim >= MinBackdropEffectPx) {
                    val blurDp = resolveGlassBlurDp(glass.style, 1f, tuning)
                    val blurPx = blurDp.toPx() * MochiGraphics.blurScale
                    if (MochiGraphics.blur && blurPx > 0.5f) {
                        blur(blurPx)
                    }
                    if (isApi33Plus && glass.style != MochiGlassStyle.Frosted) {
                        computeClampedLensParams(
                            widthPx = size.width,
                            heightPx = size.height,
                            desiredRefractionHeightPx = tuning.refractionHeight.toPx(),
                            desiredRefractionAmountPx = tuning.refractionAmount.toPx(),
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
                            isDark = isDark,
                            isThick = glass.style == MochiGlassStyle.Thick,
                            tuning = tuning,
                        )
                    }
                }
            },
            highlight = { null },
            shadow = {
                val s = globalShadow().coerceIn(0f, 1f)
                if (s <= 0.01f || tuning.shadowRadius <= 0.dp) {
                    null
                } else {
                    val shadowAlpha = if (isDark) tuning.shadowAlphaDark else tuning.shadowAlphaLight
                    Shadow(
                        radius = tuning.shadowRadius,
                        offset = DpOffset(0.dp, tuning.shadowOffsetY),
                        color = Color.Black.copy(alpha = shadowAlpha.coerceIn(0f, 1f)),
                        alpha = s,
                    )
                }
            },
            layerBlock = null,
            onDrawBackdrop = { drawBg ->
                val activeEpoch = coordsEpoch
                if (activeEpoch > 0 && GlassDrawSuppression.depth == 0 && size.width >= 1f && size.height >= 1f) {
                    drawBg()
                }
            },
            onDrawSurface = {
                if (size.width >= 1f && size.height >= 1f && tintVeilColor.alpha > 0.001f) {
                    drawRect(tintVeilColor)
                }
            },
            onDrawFront = {
                if (size.width >= 1f && size.height >= 1f) {
                    drawGlassSpecularRim(
                        shape = baseShape,
                        isDark = isDark,
                        pressBoost = 0f,
                        tuning = tuning,
                        cache = rimCache,
                    )
                }
            },
        )

    CompositionLocalProvider(
        LocalMochiGlassDark provides isDark,
        LocalContentColor provides contentColor,
    ) {
        Box(
            modifier = modifier.onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    outerCoordsRef = coords
                    val pos = coords.positionInWindow()
                    val sz = coords.size
                    if (pos != lastOuterPos || sz != lastOuterSize) {
                        lastOuterPos = pos
                        lastOuterSize = sz
                        coordsEpoch += 1
                    }
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        this.scaleX = scaleX()
                        this.scaleY = scaleY()
                        this.translationX = translationX()
                        this.translationY = translationY()
                        val a = alpha()
                        this.alpha = if (a >= 0.999f) 1f else a.coerceIn(0f, 1f)
                    },
            ) {
                Box(staticGlassModifier)
                Box(Modifier.matchParentSize(), content = content)
            }
        }
    }
}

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
    contentColor: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    val fallbackColor = resolveStaticFrostedColor(glass, isDark)
    val hasMerge = merge != null || fillMerge != null
    val resolvedModifier = if (hasMerge && mergeBuf != null && mergeOutlineCache != null) {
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
    val baseColor = if (isDark) Color(0xFF1C1C1E) else Color(0xFFF7F7FA)
    return baseColor.copy(alpha = veilAlpha.coerceIn(0f, 0.92f))
}

private fun resolveStaticFrostedColor(glass: MochiGlass, isDark: Boolean): Color {
    val explicitTint = glass.tint
    if (explicitTint != null) {
        return explicitTint.copy(alpha = explicitTint.alpha.coerceIn(0.28f, 0.90f))
    }
    return if (isDark) {
        Color(0xFF1C1C1E).copy(alpha = 0.54f)
    } else {
        Color(0xFFF8F8FA).copy(alpha = 0.64f)
    }
}

private fun BackdropEffectScope.applyGlasmioFaceTransfer(
    isDark: Boolean,
    isThick: Boolean,
    tuning: MochiGlassTuning,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val sat = if (isDark) tuning.faceSaturationDark else tuning.faceSaturationLight
    val black = if (isDark) tuning.faceBlackDark else tuning.faceBlackLight
    val white = if (isDark) tuning.faceWhiteDark else tuning.faceWhiteLight
    val rollOff = if (isDark) {
        if (isThick) tuning.faceLumaRollOffDarkThick else tuning.faceLumaRollOffDarkRegular
    } else {
        0f
    }
    val fillAlpha = if (isDark) 0f else tuning.faceWhiteFillLight.coerceIn(0f, 1f)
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
) {
    if (!size.width.isFinite() || !size.height.isFinite() || size.width < 1f || size.height < 1f) return
    val scale = tuning.pressHighlightScale.coerceIn(0f, 1.5f)
    val contactStrokePx = 0.53.dp.toPx()
    // Subtle 0.53dp outer contact hairline for crisp separation on light and OLED backgrounds.
    val contactAlpha = (if (isDark) 0.16f else 0.08f) * scale
    if (contactAlpha > 0.002f) {
        drawOutline(
            outline = outline,
            color = Color.Black.copy(alpha = contactAlpha.coerceIn(0f, 0.22f)),
            style = cache.contactStrokeFor(contactStrokePx),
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
