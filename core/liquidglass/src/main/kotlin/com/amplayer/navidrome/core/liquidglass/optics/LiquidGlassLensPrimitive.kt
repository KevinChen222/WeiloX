package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.BlurMaskFilter
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.effect
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-frame optical effect recipe evaluated inside [Modifier.liquidBackdropSurface].
 */
@Immutable
data class LiquidBackdropEffects(
    val blurRadiusPx: Float = 0f,
    val refractionHeightPx: Float = 0f,
    val refractionAmountPx: Float = 0f,
    val depthEffect: Boolean = true,
    val chromaticAberration: Boolean = false,
    val applyVibrancy: Boolean = true,
    val enabled: Boolean = true,
    val outerRefractionHeightPx: Float = 0f,
    val outerRefractionAmountPx: Float = 0f,
    val outerRefractionOpacity: Float = 0f,
    val faceRecipe: LiquidGlassFaceRecipe? = null,
) {
    companion object {
        val Disabled: LiquidBackdropEffects = LiquidBackdropEffects(enabled = false)
    }
}

/**
 * Specular edge highlight parameters for a Liquid Glass backdrop surface.
 */
@Immutable
data class LiquidBackdropHighlight(
    val width: Dp = 0.65.dp,
    val blurRadius: Dp = 0.6.dp,
    val alpha: Float = 0.34f,
    val color: Color = Color.White.copy(alpha = 0.48f),
    val angle: Float = 45f,
    val falloff: Float = 1.2f,
)

/**
 * Outer elevation shadow parameters for a Liquid Glass backdrop surface.
 */
@Immutable
data class LiquidBackdropShadow(
    val radius: Dp,
    val color: Color,
    val alpha: Float = 1f,
    val offsetY: Dp = 8.dp,
)

/**
 * Inner refraction shadow parameters for a Liquid Glass backdrop surface.
 */
@Immutable
data class LiquidBackdropInnerShadow(
    val radius: Dp,
    val alpha: Float,
)

/**
 * Unified, crash-safe optical Liquid Glass primitive owning the API 33+ backdrop pipeline for the
 * entire application:
 * - Resolves API 33+ hardware backdrop availability via [resolveGlassEngine].
 * - Enforces [computeSafeLiquidGlassEffects] dimension & shape clamps every frame.
 * - Guards against recursive RenderNode sampling via [LiquidBackdropRecordingGuard].
 * - When [allowHalfResBackdrop] is `true` (and no `kyant0:backdrop` `highlight`/`shadow`/`innerShadow`/
 *   `layerBlock` overrides are supplied), routes to [HalfResLiquidBackdropElement] which runs
 *   Nyquist-lossless `0.5x` vibrancy + blur + SDF lens on FHD+/QHD+ displays (`blurRadiusPx >= 8px`)
 *   with cached `RenderEffect` and hardware RRect clipping.
 * - Routes cleanly to [fallback] (or a translucent clipped `drawWithContent` path) on API 29-32
 *   or when no [LiquidBackdrop] is attached.
 */
@Composable
fun Modifier.liquidBackdropSurface(
    shape: () -> Shape,
    effects: Density.(Size) -> LiquidBackdropEffects,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    blurEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    highlight: (() -> LiquidBackdropHighlight?)? = null,
    shadow: (() -> LiquidBackdropShadow?)? = null,
    innerShadow: (() -> LiquidBackdropInnerShadow?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    canSampleBackdrop: (DrawScope.() -> Boolean)? = null,
    backdropAlpha: (DrawScope.() -> Float)? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null,
    allowHalfResBackdrop: Boolean = false,
    fallback: (@Composable Modifier.() -> Modifier)? = null,
): Modifier {
    val env = LocalLiquidGlassEnvironment.current
    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )

    if (engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP && backdrop != null) {
        if (
            allowHalfResBackdrop &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            highlight == null &&
            shadow == null &&
            innerShadow == null &&
            layerBlock == null
        ) {
            val sharedBlurredBackdrop = LocalSharedBlurredBackdrop.current
            return this.then(
                HalfResLiquidBackdropElement(
                    backdrop = backdrop,
                    sharedBlurredBackdrop = sharedBlurredBackdrop,
                    shape = shape,
                    effects = effects,
                    defaultIsDark = env.isDark,
                    defaultIsOled = env.isOled,
                    canSampleBackdrop = canSampleBackdrop,
                    backdropAlpha = backdropAlpha,
                    onDrawBehind = onDrawBehind,
                    onDrawSurface = onDrawSurface,
                    onDrawFront = onDrawFront,
                ),
            )
        }

        val drawBackdropEffects: com.kyant.backdrop.BackdropEffectScope.() -> Unit = {
            val fx = effects(this, size)
            if (fx.enabled) {
                val safe = computeSafeLiquidGlassEffects(
                    widthPx = size.width,
                    heightPx = size.height,
                    blurRadiusPx = fx.blurRadiusPx,
                    refractionHeightPx = fx.refractionHeightPx,
                    refractionAmountPx = fx.refractionAmountPx,
                    shapeSupportedForLens = isLiquidGlassLensSupportedShape(shape()),
                )
                if (!safe.skipAllEffects) {
                    if (safe.blurRadiusPx > 0f) {
                        blur(safe.blurRadiusPx)
                    }
                    if (safe.applyLens) {
                        lens(
                            refractionHeight = safe.refractionHeightPx,
                            refractionAmount = safe.refractionAmountPx,
                            depthEffect = fx.depthEffect,
                            chromaticAberration = fx.chromaticAberration,
                        )
                    }
                    if (fx.applyVibrancy && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val isLargeFace = (size.minDimension / density) > LiquidGlassFaceRecipe.LARGE_FACE_MIN_DIM_DP
                        val resolvedFace = fx.faceRecipe ?: LiquidGlassFaceRecipe.resolve(
                            isDark = env.isDark,
                            isOled = env.isOled,
                            isLarge = isLargeFace,
                        )
                        if (resolvedFace.enabled) {
                            runCatching {
                                val shader = obtainRuntimeShader(
                                    "WeiloX.GlasmioPlanarFace",
                                    LIQUID_GLASS_PLANAR_FACE_AGSL,
                                )
                                shader.setFloatUniform(
                                    "uFaceParams",
                                    resolvedFace.saturation,
                                    resolvedFace.black,
                                    resolvedFace.white,
                                    resolvedFace.lumaRollOff,
                                )
                                shader.setFloatUniform(
                                    "uFaceFill",
                                    resolvedFace.faceFillRed,
                                    resolvedFace.faceFillGreen,
                                    resolvedFace.faceFillBlue,
                                    resolvedFace.faceFillAlpha,
                                )
                                effect(AndroidRenderEffect.createRuntimeShaderEffect(shader, "content"))
                            }
                        }
                    }
                }
            }
        }
        val drawBackdropGuard: DrawScope.(DrawScope.() -> Unit) -> Unit = { drawBg ->
            val safeToSample = !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
                size.width.isFinite() &&
                size.height.isFinite() &&
                size.minDimension >= LIQUID_GLASS_MIN_DIMENSION_PX &&
                (canSampleBackdrop?.invoke(this) ?: true)
            if (safeToSample) {
                val alpha = (backdropAlpha?.invoke(this) ?: 1f).let {
                    if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
                }
                if (alpha >= 0.999f) {
                    drawBg()
                } else if (alpha > 0.001f) {
                    val paint = ReusableBackdropAlphaPaint.get() ?: Paint().also {
                        ReusableBackdropAlphaPaint.set(it)
                    }
                    paint.alpha = alpha
                    drawContext.canvas.saveLayer(
                        bounds = Rect(Offset.Zero, size),
                        paint = paint,
                    )
                    try {
                        drawBg()
                    } finally {
                        drawContext.canvas.restore()
                    }
                }
            }
        }

        if (highlight == null && shadow == null && innerShadow == null) {
            return this.drawPlainBackdrop(
                backdrop = backdrop.raw,
                shape = shape,
                effects = drawBackdropEffects,
                layerBlock = layerBlock,
                onDrawBehind = onDrawBehind,
                onDrawBackdrop = drawBackdropGuard,
                onDrawSurface = onDrawSurface,
                onDrawFront = onDrawFront,
            )
        }

        return this.drawBackdrop(
            backdrop = backdrop.raw,
            shape = shape,
            effects = drawBackdropEffects,
            highlight = highlight?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || !isLiquidGlassLensSupportedShape(shape()) || spec.alpha <= 0.001f) {
                        null
                    } else {
                        Highlight(
                            width = spec.width,
                            blurRadius = spec.blurRadius,
                            alpha = spec.alpha.coerceIn(0f, 1f),
                            style = HighlightStyle.Default(
                                color = spec.color,
                                angle = spec.angle,
                                falloff = spec.falloff,
                            ),
                        )
                    }
                }
            } ?: { null },
            shadow = shadow?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                        null
                    } else {
                        Shadow(
                            radius = spec.radius,
                            offset = DpOffset(0.dp, spec.offsetY),
                            color = spec.color,
                            alpha = spec.alpha.coerceIn(0f, 1f),
                        )
                    }
                }
            } ?: { null },
            innerShadow = innerShadow?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                        null
                    } else {
                        InnerShadow(
                            radius = spec.radius,
                            alpha = spec.alpha.coerceIn(0f, 1f),
                        )
                    }
                }
            } ?: { null },
            layerBlock = layerBlock,
            onDrawBehind = onDrawBehind,
            onDrawBackdrop = drawBackdropGuard,
            onDrawSurface = onDrawSurface,
            onDrawFront = onDrawFront,
        )
    }

    if (fallback != null) {
        return this.fallback()
    }

    val withLayer = if (layerBlock != null) {
        this.graphicsLayer { layerBlock() }
    } else {
        this
    }
    return withLayer
        .clip(shape())
        .drawWithContent {
            onDrawBehind?.invoke(this)
            onDrawSurface?.invoke(this)
            drawContent()
            onDrawFront?.invoke(this)
        }
}

/**
 * Per-frame optical geometry evaluated during the draw phase of [Modifier.liquidMorphVesselBackdrop]
 * so morphing glass containers (such as `:core:miniplayer`'s unified vessel) render exact curved
 * AGSL edge refraction with zero Compose recomposition and zero per-frame Gaussian blur passes.
 */
@Immutable
data class LiquidMorphVesselLensFrame(
    val rect: Rect,
    val cornerRadiusPx: Float,
    val lensWeight: Float,
)

internal const val MORPH_VESSEL_LENS_ACTIVE_MIN_WEIGHT: Float = 0.002f

/**
 * Pure decision gate returning `true` when [LiquidMorphVesselBackdropNode] must re-record its
 * cached `0.5x` blurred + vibranced [GraphicsLayer] from Layer 0 (initial mount, viewport resize,
 * blur/vibrancy recipe change, or new Layer-0 draw epoch). Staying `false` across pure spring
 * frames guarantees zero per-frame Gaussian blur passes and zero `VkImage` reallocations.
 */
internal fun shouldRebakeMorphVesselBlur(
    hasBakedBlur: Boolean,
    layerWidth: Int,
    layerHeight: Int,
    lastLayerWidth: Int,
    lastLayerHeight: Int,
    blurKey: Int,
    lastBlurKey: Int,
    applyVibrancy: Boolean,
    lastApplyVibrancy: Boolean,
    layer0DrawEpoch: Long,
    lastBakedLayer0DrawEpoch: Long,
    faceRecipeKey: Int = 0,
    lastFaceRecipeKey: Int = 0,
): Boolean =
    !hasBakedBlur ||
        layerWidth != lastLayerWidth ||
        layerHeight != lastLayerHeight ||
        blurKey != lastBlurKey ||
        applyVibrancy != lastApplyVibrancy ||
        faceRecipeKey != lastFaceRecipeKey ||
        layer0DrawEpoch != lastBakedLayer0DrawEpoch

/**
 * Resolved scaled AGSL lens shader uniforms for a single morph frame. When [active] is `false`
 * (e.g. `lensWeight <= 0.002f` for `p >= 0.50f` or tiny/invalid rect), the node bypasses the lens
 * layer and blits the cached blurred layer directly at zero shader cost.
 */
@Immutable
internal data class MorphVesselLensUniforms(
    val active: Boolean,
    val uSizeX: Float = 0f,
    val uSizeY: Float = 0f,
    val uOffsetX: Float = 0f,
    val uOffsetY: Float = 0f,
    val cornerRadiusScaled: Float = 0f,
    val refractionHeightScaled: Float = 0f,
    val refractionAmountSignedScaled: Float = 0f,
    val depthEffect: Boolean = false,
)

/**
 * Pure uniform solver mapping a morph vessel's live full-resolution [rect], [cornerRadiusPx], and
 * [lensWeight] (`0f..1f`) into [samplingScale]-space uniforms for [LIQUID_GLASS_ROUNDED_REFRACTION_AGSL].
 *
 * At `lensWeight = 1f` (`p = 0f`), produces bit-identical edge refraction parameters to
 * [SharedBlurredBackdropNode] / [HalfResLiquidBackdropNode] so resting capsule handoff has zero
 * rim refraction pop. As `lensWeight -> 0f`, scales displacement linearly to `0px` before
 * bypassing the shader below [MORPH_VESSEL_LENS_ACTIVE_MIN_WEIGHT].
 */
internal fun computeMorphVesselLensUniforms(
    rect: Rect,
    cornerRadiusPx: Float,
    lensWeight: Float,
    samplingScale: Float,
    blurRadiusPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    depthEffect: Boolean,
): MorphVesselLensUniforms {
    if (
        !lensWeight.isFinite() ||
        lensWeight <= MORPH_VESSEL_LENS_ACTIVE_MIN_WEIGHT ||
        !samplingScale.isFinite() ||
        samplingScale <= 0f ||
        !rect.left.isFinite() ||
        !rect.top.isFinite() ||
        !rect.width.isFinite() ||
        !rect.height.isFinite()
    ) {
        return MorphVesselLensUniforms(active = false)
    }
    val clampedWeight = lensWeight.coerceIn(0f, 1f)
    val safe = computeSafeLiquidGlassEffects(
        widthPx = rect.width,
        heightPx = rect.height,
        blurRadiusPx = blurRadiusPx,
        refractionHeightPx = refractionHeightPx,
        refractionAmountPx = refractionAmountPx,
        shapeSupportedForLens = true,
    )
    if (safe.skipAllEffects || !safe.applyLens) {
        return MorphVesselLensUniforms(active = false)
    }
    val maxR = min(rect.width, rect.height) * 0.5f
    val safeCorner = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxR) else 0f
    val scaledRefrH = safe.refractionHeightPx * samplingScale
    val scaledRefrAmtSigned = -safe.refractionAmountPx * samplingScale * clampedWeight
    if (scaledRefrH <= 0.25f || abs(scaledRefrAmtSigned) <= 0.01f) {
        return MorphVesselLensUniforms(active = false)
    }
    return MorphVesselLensUniforms(
        active = true,
        uSizeX = rect.width * samplingScale,
        uSizeY = rect.height * samplingScale,
        uOffsetX = -rect.left * samplingScale,
        uOffsetY = -rect.top * samplingScale,
        cornerRadiusScaled = safeCorner * samplingScale,
        refractionHeightScaled = scaledRefrH,
        refractionAmountSignedScaled = scaledRefrAmtSigned,
        depthEffect = depthEffect,
    )
}

/**
 * Zero-reblur cached `0.5x` backdrop + live-rect AGSL edge refraction modifier for full-viewport
 * morphing Liquid Glass vessels on API 33+.
 *
 * - Records `blur -> 1.5x vibrancy` into an offscreen cached `GraphicsLayer` **once** per mount
 *   (or only when viewport size, blur recipe, or Layer-0 draw epoch changes), eliminating per-frame
 *   Gaussian blur and `VkImage` reallocation across 120Hz morph flights.
 * - While [LiquidMorphVesselLensFrame.lensWeight] > `0.002f`, applies
 *   [LIQUID_GLASS_ROUNDED_REFRACTION_AGSL] on top of the cached blurred texture so `p = 0f` matches
 *   resting `MiniPlayerBar` bit-for-bit and dissolves smoothly to `0px` displacement as `lensWeight -> 0f`.
 * - For `lensWeight <= 0.002f`, bypasses the lens layer and blits the cached blurred layer directly.
 * - Falls back cleanly to [fallback] on API 29-32, disabled blur, or when no [backdrop] is present.
 */
@Composable
fun Modifier.liquidMorphVesselBackdrop(
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    blurRadiusPx: Float,
    refractionHeightPx: Float,
    refractionAmountPx: Float,
    depthEffect: Boolean = true,
    applyVibrancy: Boolean = true,
    blurEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    faceRecipe: LiquidGlassFaceRecipe? = null,
    faceRecipeProvider: (() -> LiquidGlassFaceRecipe)? = null,
    lensFrameProvider: () -> LiquidMorphVesselLensFrame?,
    fallback: (@Composable Modifier.() -> Modifier)? = null,
): Modifier {
    val env = LocalLiquidGlassEnvironment.current
    val resolvedFace = faceRecipe ?: if (applyVibrancy) {
        LiquidGlassFaceRecipe.resolve(
            isDark = env.isDark,
            isOled = env.isOled,
            isLarge = false,
        )
    } else {
        LiquidGlassFaceRecipe.Disabled
    }
    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    if (
        engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP &&
        backdrop != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    ) {
        return this.then(
            LiquidMorphVesselBackdropElement(
                backdrop = backdrop,
                blurRadiusPx = blurRadiusPx,
                refractionHeightPx = refractionHeightPx,
                refractionAmountPx = refractionAmountPx,
                depthEffect = depthEffect,
                applyVibrancy = applyVibrancy,
                faceRecipe = resolvedFace,
                faceRecipeProvider = faceRecipeProvider,
                lensFrameProvider = lensFrameProvider,
            ),
        )
    }
    return if (fallback != null) this.fallback() else this
}

private class LiquidMorphVesselBackdropElement(
    val backdrop: LiquidBackdrop,
    val blurRadiusPx: Float,
    val refractionHeightPx: Float,
    val refractionAmountPx: Float,
    val depthEffect: Boolean,
    val applyVibrancy: Boolean,
    val faceRecipe: LiquidGlassFaceRecipe,
    val faceRecipeProvider: (() -> LiquidGlassFaceRecipe)?,
    val lensFrameProvider: () -> LiquidMorphVesselLensFrame?,
) : ModifierNodeElement<LiquidMorphVesselBackdropNode>() {
    override fun create(): LiquidMorphVesselBackdropNode = LiquidMorphVesselBackdropNode(
        backdrop = backdrop,
        blurRadiusPx = blurRadiusPx,
        refractionHeightPx = refractionHeightPx,
        refractionAmountPx = refractionAmountPx,
        depthEffect = depthEffect,
        applyVibrancy = applyVibrancy,
        faceRecipe = faceRecipe,
        faceRecipeProvider = faceRecipeProvider,
        lensFrameProvider = lensFrameProvider,
    )

    override fun update(node: LiquidMorphVesselBackdropNode) {
        val backdropChanged = node.backdrop !== backdrop
        val dynamicFaceModeChanged = (node.faceRecipeProvider != null) != (faceRecipeProvider != null)
        val blurChanged = node.blurRadiusPx != blurRadiusPx ||
            node.applyVibrancy != applyVibrancy ||
            node.faceRecipe != faceRecipe ||
            dynamicFaceModeChanged
        node.backdrop = backdrop
        node.blurRadiusPx = blurRadiusPx
        node.refractionHeightPx = refractionHeightPx
        node.refractionAmountPx = refractionAmountPx
        node.depthEffect = depthEffect
        node.applyVibrancy = applyVibrancy
        node.faceRecipe = faceRecipe
        node.faceRecipeProvider = faceRecipeProvider
        node.lensFrameProvider = lensFrameProvider
        if (backdropChanged || dynamicFaceModeChanged) {
            node.invalidateBakedBlur()
        }
        if (backdropChanged || blurChanged) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidMorphVesselBackdrop"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidMorphVesselBackdropElement) return false
        return backdrop === other.backdrop &&
            blurRadiusPx == other.blurRadiusPx &&
            refractionHeightPx == other.refractionHeightPx &&
            refractionAmountPx == other.refractionAmountPx &&
            depthEffect == other.depthEffect &&
            applyVibrancy == other.applyVibrancy &&
            faceRecipe == other.faceRecipe &&
            faceRecipeProvider == other.faceRecipeProvider &&
            lensFrameProvider == other.lensFrameProvider
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + blurRadiusPx.hashCode()
        result = 31 * result + refractionHeightPx.hashCode()
        result = 31 * result + refractionAmountPx.hashCode()
        result = 31 * result + depthEffect.hashCode()
        result = 31 * result + applyVibrancy.hashCode()
        result = 31 * result + faceRecipe.hashCode()
        result = 31 * result + (faceRecipeProvider?.hashCode() ?: 0)
        result = 31 * result + lensFrameProvider.hashCode()
        return result
    }
}

private class LiquidMorphVesselBackdropNode(
    var backdrop: LiquidBackdrop,
    var blurRadiusPx: Float,
    var refractionHeightPx: Float,
    var refractionAmountPx: Float,
    var depthEffect: Boolean,
    var applyVibrancy: Boolean,
    var faceRecipe: LiquidGlassFaceRecipe,
    var faceRecipeProvider: (() -> LiquidGlassFaceRecipe)?,
    var lensFrameProvider: () -> LiquidMorphVesselLensFrame?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var blurSourceLayer: GraphicsLayer? = null
    private var cachedBlurredLayer: GraphicsLayer? = null
    private var lensLayer: GraphicsLayer? = null
    private var targetCoordinates: LayoutCoordinates? = null

    private var hasBakedBlur: Boolean = false
    private var lastLayerWidth: Int = -1
    private var lastLayerHeight: Int = -1
    private var lastBlurKey: Int = -1
    private var lastApplyVibrancy: Boolean = false
    private var lastFaceRecipeKey: Int = -1
    private var lastBakedLayer0DrawEpoch: Long = -1L

    private var planarFaceShader: RuntimeShader? = null
    private var cachedBlurEffect: RenderEffect? = null
    private var cachedBlurEffectKey: Int = -1
    private var cachedBlurEffectVibrancy: Boolean = false
    private var cachedBlurEffectFaceKey: Int = -1
    private var cachedBlurEffectValid: Boolean = false
    private var cachedPlanarFaceEffect: RenderEffect? = null
    private var cachedPlanarFaceKey: Int = -1
    private var cachedPlanarFaceValid: Boolean = false

    private var lensShader: RuntimeShader? = null
    private var cachedLensEffect: RenderEffect? = null
    private var cachedLensEffectValid: Boolean = false
    private var cachedLensSizeXKey: Int = -1
    private var cachedLensSizeYKey: Int = -1
    private var cachedLensOffsetXKey: Int = -1
    private var cachedLensOffsetYKey: Int = -1
    private var cachedLensCornerKey: Int = -1
    private var cachedLensRefrHKey: Int = -1
    private var cachedLensRefrAmtKey: Int = -1
    private var cachedLensDepth: Boolean = false
    private var cachedLensFaceActive: Boolean = false
    private var cachedLensFaceKey: Int = -1

    internal fun invalidateBakedBlur() {
        hasBakedBlur = false
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        blurSourceLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }
        cachedBlurredLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Offscreen
        }
        lensLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }
        hasBakedBlur = false
        cachedBlurEffectValid = false
        cachedPlanarFaceValid = false
        cachedLensEffectValid = false
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        lensLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        cachedBlurredLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        blurSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        lensLayer = null
        cachedBlurredLayer = null
        blurSourceLayer = null
        targetCoordinates = null
        hasBakedBlur = false
        lastLayerWidth = -1
        lastLayerHeight = -1
        lastBlurKey = -1
        lastFaceRecipeKey = -1
        lastBakedLayer0DrawEpoch = -1L
        planarFaceShader = null
        cachedBlurEffect = null
        cachedBlurEffectValid = false
        cachedPlanarFaceEffect = null
        cachedPlanarFaceKey = -1
        cachedPlanarFaceValid = false
        lensShader = null
        cachedLensEffect = null
        cachedLensEffectValid = false
        cachedLensFaceActive = false
        cachedLensFaceKey = -1
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            targetCoordinates = null
            return
        }
        targetCoordinates = coordinates
        if (!hasBakedBlur) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val width = size.width
        val height = size.height
        val validBounds = width.isFinite() &&
            height.isFinite() &&
            min(width, height) >= LIQUID_GLASS_MIN_DIMENSION_PX
        val blurSrc = blurSourceLayer
        val cachedBlurred = cachedBlurredLayer
        val lens = lensLayer
        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        val canSample = validBounds &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            blurSrc != null &&
            !blurSrc.isReleased &&
            cachedBlurred != null &&
            !cachedBlurred.isReleased &&
            lens != null &&
            !lens.isReleased &&
            !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
            canSampleFreezableBackdrop(
                isSourceEnabled = rawBackdrop.isSourceEnabled,
                hasRecorded = rawBackdrop.hasRecorded,
                isReleased = rawBackdrop.graphicsLayer.isReleased,
            ) &&
            sourceCoords != null &&
            sourceCoords.isAttached &&
            targetCoords != null &&
            targetCoords.isAttached

        if (canSample) {
            val safeBlurPx = if (blurRadiusPx.isFinite() && blurRadiusPx > LIQUID_GLASS_MIN_BLUR_PX) {
                blurRadiusPx.coerceAtMost(min(width, height) * 0.65f)
            } else {
                0f
            }
            val samplingScale = resolveBackdropSamplingScale(
                blurRadiusPx = safeBlurPx,
                chromaticAberration = false,
                allowHalfRes = true,
            )
            val scaledW = ceil(width * samplingScale).toInt().coerceAtLeast(1)
            val scaledH = ceil(height * samplingScale).toInt().coerceAtLeast(1)
            val scaledBlur = safeBlurPx * samplingScale
            val blurKey = (scaledBlur * 4f).roundToInt()
            val dynamicFaceProvider = faceRecipeProvider
            val useDynamicFace = dynamicFaceProvider != null
            val bakeVibrancy = !useDynamicFace && applyVibrancy
            val bakeFaceRecipe = if (bakeVibrancy) faceRecipe else LiquidGlassFaceRecipe.Disabled
            val faceKey = if (bakeVibrancy && bakeFaceRecipe.enabled) bakeFaceRecipe.quantizedHashKey() else 0

            if (
                shouldRebakeMorphVesselBlur(
                    hasBakedBlur = hasBakedBlur,
                    layerWidth = scaledW,
                    layerHeight = scaledH,
                    lastLayerWidth = lastLayerWidth,
                    lastLayerHeight = lastLayerHeight,
                    blurKey = blurKey,
                    lastBlurKey = lastBlurKey,
                    applyVibrancy = bakeVibrancy,
                    lastApplyVibrancy = lastApplyVibrancy,
                    layer0DrawEpoch = rawBackdrop.layer0DrawEpoch,
                    lastBakedLayer0DrawEpoch = lastBakedLayer0DrawEpoch,
                    faceRecipeKey = faceKey,
                    lastFaceRecipeKey = lastFaceRecipeKey,
                )
            ) {
                val blurEffect = obtainCachedBlurVibrancyEffect(
                    scaledBlur = scaledBlur,
                    blurKey = blurKey,
                    vibrancy = bakeVibrancy,
                    recipe = bakeFaceRecipe,
                    faceKey = faceKey,
                )
                if (blurSrc.renderEffect !== blurEffect) {
                    blurSrc.renderEffect = blurEffect
                }
                if (cachedBlurred.renderEffect != null) {
                    cachedBlurred.renderEffect = null
                }

                val topLeft = try {
                    sourceCoords.localPositionOf(targetCoords, Offset.Zero)
                } catch (_: Exception) {
                    targetCoords.positionInWindow() - sourceCoords.positionInWindow()
                }
                val bottomRight = try {
                    sourceCoords.localPositionOf(targetCoords, Offset(width, height))
                } catch (_: Exception) {
                    topLeft + Offset(width, height)
                }
                val spanX = bottomRight.x - topLeft.x
                val spanY = bottomRight.y - topLeft.y
                val liveScaleX = if (spanX.isFinite() && abs(spanX) > 1f) spanX / width else 1f
                val liveScaleY = if (spanY.isFinite() && abs(spanY) > 1f) spanY / height else 1f

                val layerSize = IntSize(scaledW, scaledH)
                blurSrc.record(size = layerSize) {
                    val invSx = samplingScale / liveScaleX
                    val invSy = samplingScale / liveScaleY
                    withTransform({
                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                        translate(left = -topLeft.x, top = -topLeft.y)
                    }) {
                        drawLayer(rawBackdrop.graphicsLayer)
                    }
                }
                cachedBlurred.record(size = layerSize) {
                    drawLayer(blurSrc)
                }
                lens.record(size = layerSize) {
                    drawLayer(cachedBlurred)
                }

                hasBakedBlur = true
                lastLayerWidth = scaledW
                lastLayerHeight = scaledH
                lastBlurKey = blurKey
                lastApplyVibrancy = bakeVibrancy
                lastFaceRecipeKey = faceKey
                lastBakedLayer0DrawEpoch = rawBackdrop.layer0DrawEpoch
            }

            val liveDynamicFace = if (useDynamicFace && applyVibrancy) {
                dynamicFaceProvider.invoke()
            } else {
                LiquidGlassFaceRecipe.Disabled
            }
            val dynamicFaceActive = useDynamicFace && applyVibrancy && liveDynamicFace.enabled
            val lensFrame = lensFrameProvider()
            val uniforms = if (lensFrame != null) {
                computeMorphVesselLensUniforms(
                    rect = lensFrame.rect,
                    cornerRadiusPx = lensFrame.cornerRadiusPx,
                    lensWeight = lensFrame.lensWeight,
                    samplingScale = samplingScale,
                    blurRadiusPx = safeBlurPx,
                    refractionHeightPx = refractionHeightPx,
                    refractionAmountPx = refractionAmountPx,
                    depthEffect = depthEffect,
                )
            } else {
                MorphVesselLensUniforms(active = false)
            }

            val layerToDraw = if (uniforms.active) {
                if (cachedBlurred.renderEffect != null) {
                    cachedBlurred.renderEffect = null
                }
                val lensEffect = obtainCachedLensEffect(
                    uniforms = uniforms,
                    dynamicFace = liveDynamicFace,
                    dynamicFaceActive = dynamicFaceActive,
                )
                if (lensEffect != null) {
                    if (lens.renderEffect !== lensEffect) {
                        lens.renderEffect = lensEffect
                    }
                    lens
                } else {
                    if (dynamicFaceActive) {
                        val planarEffect = obtainCachedPlanarFaceEffect(liveDynamicFace)
                        if (cachedBlurred.renderEffect !== planarEffect) {
                            cachedBlurred.renderEffect = planarEffect
                        }
                    }
                    cachedBlurred
                }
            } else {
                val targetEffect = if (dynamicFaceActive) {
                    obtainCachedPlanarFaceEffect(liveDynamicFace)
                } else {
                    null
                }
                if (cachedBlurred.renderEffect !== targetEffect) {
                    cachedBlurred.renderEffect = targetEffect
                }
                cachedBlurred
            }

            val invScale = 1f / samplingScale
            withTransform({
                scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
            }) {
                drawLayer(layerToDraw)
            }
        }

        drawContent()
    }

    private fun obtainCachedBlurVibrancyEffect(
        scaledBlur: Float,
        blurKey: Int,
        vibrancy: Boolean,
        recipe: LiquidGlassFaceRecipe,
        faceKey: Int,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        if (
            cachedBlurEffectValid &&
            cachedBlurEffectKey == blurKey &&
            cachedBlurEffectVibrancy == vibrancy &&
            cachedBlurEffectFaceKey == faceKey
        ) {
            return cachedBlurEffect
        }
        val blurEffect = if (scaledBlur > LIQUID_GLASS_MIN_BLUR_PX) {
            AndroidRenderEffect.createBlurEffect(
                scaledBlur,
                scaledBlur,
                Shader.TileMode.CLAMP,
            )
        } else {
            null
        }
        val faceEffect = if (vibrancy && recipe.enabled) {
            val shader = planarFaceShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL)
            }.getOrNull()?.also { planarFaceShader = it }
            if (shader != null) {
                shader.setFloatUniform(
                    "uFaceParams",
                    recipe.saturation,
                    recipe.black,
                    recipe.white,
                    recipe.lumaRollOff,
                )
                shader.setFloatUniform(
                    "uFaceFill",
                    recipe.faceFillRed,
                    recipe.faceFillGreen,
                    recipe.faceFillBlue,
                    recipe.faceFillAlpha,
                )
                AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
            } else {
                null
            }
        } else {
            null
        }
        // Match SharedBlurredBackdropNode's exact blur -> Glasmio face transfer order.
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
        cachedBlurEffectVibrancy = vibrancy
        cachedBlurEffectFaceKey = faceKey
        cachedBlurEffectValid = true
        return composed
    }

    private fun obtainCachedPlanarFaceEffect(recipe: LiquidGlassFaceRecipe): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !recipe.enabled) return null
        val faceKey = recipe.quantizedHashKey()
        if (cachedPlanarFaceValid && cachedPlanarFaceKey == faceKey) {
            return cachedPlanarFaceEffect
        }
        val shader = planarFaceShader ?: runCatching {
            RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL)
        }.getOrNull()?.also { planarFaceShader = it } ?: return null
        shader.setFloatUniform(
            "uFaceParams",
            recipe.saturation,
            recipe.black,
            recipe.white,
            recipe.lumaRollOff,
        )
        shader.setFloatUniform(
            "uFaceFill",
            recipe.faceFillRed,
            recipe.faceFillGreen,
            recipe.faceFillBlue,
            recipe.faceFillAlpha,
        )
        val composed = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        cachedPlanarFaceEffect = composed
        cachedPlanarFaceKey = faceKey
        cachedPlanarFaceValid = true
        return composed
    }

    private fun obtainCachedLensEffect(
        uniforms: MorphVesselLensUniforms,
        dynamicFace: LiquidGlassFaceRecipe,
        dynamicFaceActive: Boolean,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val sizeXKey = (uniforms.uSizeX * 4f).roundToInt()
        val sizeYKey = (uniforms.uSizeY * 4f).roundToInt()
        val offsetXKey = (uniforms.uOffsetX * 4f).roundToInt()
        val offsetYKey = (uniforms.uOffsetY * 4f).roundToInt()
        val cornerKey = (uniforms.cornerRadiusScaled * 4f).roundToInt()
        val refrHKey = (uniforms.refractionHeightScaled * 4f).roundToInt()
        val refrAmtKey = (uniforms.refractionAmountSignedScaled * 4f).roundToInt()
        val faceKey = if (dynamicFaceActive) dynamicFace.quantizedHashKey() else 0

        if (
            cachedLensEffectValid &&
            cachedLensSizeXKey == sizeXKey &&
            cachedLensSizeYKey == sizeYKey &&
            cachedLensOffsetXKey == offsetXKey &&
            cachedLensOffsetYKey == offsetYKey &&
            cachedLensCornerKey == cornerKey &&
            cachedLensRefrHKey == refrHKey &&
            cachedLensRefrAmtKey == refrAmtKey &&
            cachedLensDepth == uniforms.depthEffect &&
            cachedLensFaceActive == dynamicFaceActive &&
            cachedLensFaceKey == faceKey
        ) {
            return cachedLensEffect
        }

        val shader = lensShader ?: runCatching {
            RuntimeShader(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL)
        }.getOrNull()?.also { lensShader = it } ?: return null

        shader.setFloatUniform("uSize", uniforms.uSizeX, uniforms.uSizeY)
        shader.setFloatUniform("uOffset", uniforms.uOffsetX, uniforms.uOffsetY)
        val r = uniforms.cornerRadiusScaled
        shader.setFloatUniform("uCornerRadii", r, r, r, r)
        shader.setFloatUniform("uRefractionHeight", uniforms.refractionHeightScaled)
        shader.setFloatUniform("uRefractionAmount", uniforms.refractionAmountSignedScaled)
        shader.setFloatUniform("uDepthEffect", if (uniforms.depthEffect) 1f else 0f)
        shader.setFloatUniform("uOuterLens", 0f, 0f, 0f, 1f)
        if (dynamicFaceActive) {
            shader.setFloatUniform(
                "uFaceParams",
                dynamicFace.saturation,
                dynamicFace.black,
                dynamicFace.white,
                dynamicFace.lumaRollOff,
            )
            shader.setFloatUniform(
                "uFaceFill",
                dynamicFace.faceFillRed,
                dynamicFace.faceFillGreen,
                dynamicFace.faceFillBlue,
                dynamicFace.faceFillAlpha,
            )
            shader.setFloatUniform("uVibrancy", 1f)
        } else {
            shader.setFloatUniform("uFaceParams", 1f, 0f, 1f, 0f)
            shader.setFloatUniform("uFaceFill", 0f, 0f, 0f, 0f)
            // Glasmio face transfer is already baked into cachedBlurredLayer when faceRecipeProvider is null.
            shader.setFloatUniform("uVibrancy", 0f)
        }

        // Create a fresh RenderEffect wrapper on quantized uniform changes so Android 13-16 HWUI snapshots uniforms.
        val effect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        cachedLensEffect = effect
        cachedLensEffectValid = true
        cachedLensSizeXKey = sizeXKey
        cachedLensSizeYKey = sizeYKey
        cachedLensOffsetXKey = offsetXKey
        cachedLensOffsetYKey = offsetYKey
        cachedLensCornerKey = cornerKey
        cachedLensRefrHKey = refrHKey
        cachedLensRefrAmtKey = refrAmtKey
        cachedLensDepth = uniforms.depthEffect
        cachedLensFaceActive = dynamicFaceActive
        cachedLensFaceKey = faceKey
        return effect
    }
}

private class HalfResLiquidBackdropElement(
    val backdrop: LiquidBackdrop,
    val sharedBlurredBackdrop: SharedBlurredBackdrop?,
    val shape: () -> Shape,
    val effects: Density.(Size) -> LiquidBackdropEffects,
    val defaultIsDark: Boolean,
    val defaultIsOled: Boolean,
    val canSampleBackdrop: (DrawScope.() -> Boolean)?,
    val backdropAlpha: (DrawScope.() -> Float)?,
    val onDrawBehind: (DrawScope.() -> Unit)?,
    val onDrawSurface: (DrawScope.() -> Unit)?,
    val onDrawFront: (DrawScope.() -> Unit)?,
) : ModifierNodeElement<HalfResLiquidBackdropNode>() {
    override fun create(): HalfResLiquidBackdropNode = HalfResLiquidBackdropNode(
        backdrop = backdrop,
        sharedBlurredBackdrop = sharedBlurredBackdrop,
        shape = shape,
        effects = effects,
        defaultIsDark = defaultIsDark,
        defaultIsOled = defaultIsOled,
        canSampleBackdrop = canSampleBackdrop,
        backdropAlpha = backdropAlpha,
        onDrawBehind = onDrawBehind,
        onDrawSurface = onDrawSurface,
        onDrawFront = onDrawFront,
    )

    override fun update(node: HalfResLiquidBackdropNode) {
        val backdropChanged = node.backdrop !== backdrop ||
            node.sharedBlurredBackdrop !== sharedBlurredBackdrop ||
            node.defaultIsDark != defaultIsDark ||
            node.defaultIsOled != defaultIsOled
        if (node.sharedBlurredBackdrop !== sharedBlurredBackdrop) {
            node.sharedBlurredBackdrop?.unregisterCapsule(node)
        }
        node.backdrop = backdrop
        node.sharedBlurredBackdrop = sharedBlurredBackdrop
        node.shape = shape
        node.effects = effects
        node.defaultIsDark = defaultIsDark
        node.defaultIsOled = defaultIsOled
        node.canSampleBackdrop = canSampleBackdrop
        node.backdropAlpha = backdropAlpha
        node.onDrawBehind = onDrawBehind
        node.onDrawSurface = onDrawSurface
        node.onDrawFront = onDrawFront
        if (backdropChanged) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "halfResLiquidBackdrop"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HalfResLiquidBackdropElement) return false
        return backdrop === other.backdrop &&
            sharedBlurredBackdrop === other.sharedBlurredBackdrop &&
            shape == other.shape &&
            effects == other.effects &&
            defaultIsDark == other.defaultIsDark &&
            defaultIsOled == other.defaultIsOled &&
            canSampleBackdrop == other.canSampleBackdrop &&
            backdropAlpha == other.backdropAlpha &&
            onDrawBehind == other.onDrawBehind &&
            onDrawSurface == other.onDrawSurface &&
            onDrawFront == other.onDrawFront
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + System.identityHashCode(sharedBlurredBackdrop)
        result = 31 * result + shape.hashCode()
        result = 31 * result + effects.hashCode()
        result = 31 * result + defaultIsDark.hashCode()
        result = 31 * result + defaultIsOled.hashCode()
        result = 31 * result + (canSampleBackdrop?.hashCode() ?: 0)
        result = 31 * result + (backdropAlpha?.hashCode() ?: 0)
        result = 31 * result + (onDrawBehind?.hashCode() ?: 0)
        result = 31 * result + (onDrawSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFront?.hashCode() ?: 0)
        return result
    }
}

private class HalfResLiquidBackdropNode(
    var backdrop: LiquidBackdrop,
    var sharedBlurredBackdrop: SharedBlurredBackdrop?,
    var shape: () -> Shape,
    var effects: Density.(Size) -> LiquidBackdropEffects,
    var defaultIsDark: Boolean,
    var defaultIsOled: Boolean,
    var canSampleBackdrop: (DrawScope.() -> Boolean)?,
    var backdropAlpha: (DrawScope.() -> Float)?,
    var onDrawBehind: (DrawScope.() -> Unit)?,
    var onDrawSurface: (DrawScope.() -> Unit)?,
    var onDrawFront: (DrawScope.() -> Unit)?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var backdropLayer: GraphicsLayer? = null
    private var targetCoordinates: LayoutCoordinates? = null
    private var lastPosInWindow: Offset = Offset.Unspecified
    private var lastCoordSize: IntSize = IntSize.Zero

    private val cornerRadiiBuf = FloatArray(4)
    private val clipPath = Path()
    private var cachedClipWidth: Float = Float.NaN
    private var cachedClipHeight: Float = Float.NaN
    private var cachedClipC0: Float = Float.NaN
    private var cachedClipC1: Float = Float.NaN
    private var cachedClipC2: Float = Float.NaN
    private var cachedClipC3: Float = Float.NaN

    private var lensShader: RuntimeShader? = null
    private var planarFaceShader: RuntimeShader? = null
    private var cachedEffect: RenderEffect? = null
    private var cachedEffectValid: Boolean = false
    private var cachedEffectScale: Float = Float.NaN
    private var cachedEffectScaledW: Int = -1
    private var cachedEffectScaledH: Int = -1
    private var cachedEffectPad: Int = -1
    private var cachedEffectBlurKey: Int = -1
    private var cachedEffectRefrHKey: Int = -1
    private var cachedEffectRefrAmtKey: Int = -1
    private var cachedEffectOuterHKey: Int = -1
    private var cachedEffectOuterAmtKey: Int = -1
    private var cachedEffectOuterOpacityKey: Int = -1
    private var cachedEffectOuterBandKey: Int = -1
    private var cachedEffectFaceKey: Int = -1
    private var cachedEffectDepth: Boolean = false
    private var cachedEffectVibrancy: Boolean = false
    private var cachedEffectApplyLens: Boolean = false
    private var cachedEffectC0Key: Int = -1
    private var cachedEffectC1Key: Int = -1
    private var cachedEffectC2Key: Int = -1
    private var cachedEffectC3Key: Int = -1

    override fun onAttach() {
        // Lazily allocate backdropLayer only if the direct SharedBlurredBackdrop blit cannot be used.
    }

    override fun onDetach() {
        sharedBlurredBackdrop?.unregisterCapsule(this)
        backdropLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        backdropLayer = null
        targetCoordinates = null
        lastPosInWindow = Offset.Unspecified
        lastCoordSize = IntSize.Zero
        cachedEffect = null
        cachedEffectValid = false
        lensShader = null
        planarFaceShader = null
    }

    private fun obtainOrCreateBackdropLayer(): GraphicsLayer? {
        val existing = backdropLayer
        if (existing != null && !existing.isReleased) return existing
        if (!isAttached) return null
        return requireGraphicsContext().createGraphicsLayer().also { backdropLayer = it }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            targetCoordinates = null
            return
        }
        targetCoordinates = coordinates
        val pos = coordinates.positionInWindow()
        val sz = coordinates.size
        if (pos != lastPosInWindow || sz != lastCoordSize) {
            lastPosInWindow = pos
            lastCoordSize = sz
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        onDrawBehind?.invoke(this)

        val width = size.width
        val height = size.height
        val validBounds = width.isFinite() &&
            height.isFinite() &&
            min(width, height) >= LIQUID_GLASS_MIN_DIMENSION_PX
        if (!validBounds) {
            sharedBlurredBackdrop?.unregisterCapsule(this)
            drawContent()
            onDrawFront?.invoke(this)
            return
        }

        val currentShape = shape()
        resolveCornerRadiiInto(currentShape, size, this, cornerRadiiBuf)
        updateHardwareClipPath(width, height, cornerRadiiBuf)

        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        val canSample = !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
            canSampleFreezableBackdrop(
                isSourceEnabled = rawBackdrop.isSourceEnabled,
                hasRecorded = rawBackdrop.hasRecorded,
                isReleased = rawBackdrop.graphicsLayer.isReleased,
            ) &&
            sourceCoords != null &&
            sourceCoords.isAttached &&
            targetCoords != null &&
            targetCoords.isAttached &&
            (canSampleBackdrop?.invoke(this) ?: true)

        val alpha = if (canSample) {
            (backdropAlpha?.invoke(this) ?: 1f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        } else {
            0f
        }

        clipPath(clipPath) {
            var registeredInSharedStrip = false
            if (canSample && alpha > 0.001f) {
                val safeSourceCoords = sourceCoords
                val safeTargetCoords = targetCoords
                val fx = effects(this, size)
                if (fx.enabled) {
                    val safe = computeSafeLiquidGlassEffects(
                        widthPx = width,
                        heightPx = height,
                        blurRadiusPx = fx.blurRadiusPx,
                        refractionHeightPx = fx.refractionHeightPx,
                        refractionAmountPx = fx.refractionAmountPx,
                        shapeSupportedForLens = isLiquidGlassLensSupportedShape(currentShape),
                    )
                    if (!safe.skipAllEffects) {
                        val isLargeFace = (min(width, height) / density) > LiquidGlassFaceRecipe.LARGE_FACE_MIN_DIM_DP
                        val resolvedFace = fx.faceRecipe ?: if (fx.applyVibrancy) {
                            LiquidGlassFaceRecipe.resolve(
                                isDark = defaultIsDark,
                                isOled = defaultIsOled,
                                isLarge = isLargeFace,
                            )
                        } else {
                            LiquidGlassFaceRecipe.Disabled
                        }
                        val safeOuterH = if (safe.applyLens && fx.outerRefractionHeightPx.isFinite()) {
                            fx.outerRefractionHeightPx.coerceAtLeast(0f)
                        } else {
                            0f
                        }
                        val safeOuterAmt = if (safe.applyLens && fx.outerRefractionAmountPx.isFinite()) {
                            fx.outerRefractionAmountPx.coerceAtLeast(0f)
                        } else {
                            0f
                        }
                        val safeOuterOpacity = if (safe.applyLens && fx.outerRefractionOpacity.isFinite()) {
                            fx.outerRefractionOpacity.coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val shared = sharedBlurredBackdrop
                        val sharedStripCoords = shared?.stripCoordinates
                        val sharedLayer = shared?.blurredLayer
                        var usedSharedStrip = false
                        if (
                            shared != null &&
                            sharedStripCoords != null &&
                            sharedStripCoords.isAttached &&
                            sharedLayer != null
                        ) {
                            val relTopLeft = try {
                                sharedStripCoords.localPositionOf(safeTargetCoords, Offset.Zero)
                            } catch (_: Exception) {
                                Offset(Float.NaN, Float.NaN)
                            }
                            val relBottomRight = try {
                                sharedStripCoords.localPositionOf(safeTargetCoords, Offset(width, height))
                            } catch (_: Exception) {
                                Offset(Float.NaN, Float.NaN)
                            }
                            val relLeft = min(relTopLeft.x, relBottomRight.x)
                            val relTop = min(relTopLeft.y, relBottomRight.y)
                            val relRight = kotlin.math.max(relTopLeft.x, relBottomRight.x)
                            val relBottom = kotlin.math.max(relTopLeft.y, relBottomRight.y)
                            val relSpanX = relBottomRight.x - relTopLeft.x
                            val relSpanY = relBottomRight.y - relTopLeft.y
                            val relScaleX = if (relSpanX.isFinite() && abs(relSpanX) > 1f) relSpanX / width else 1f
                            val relScaleY = if (relSpanY.isFinite() && abs(relSpanY) > 1f) relSpanY / height else 1f
                            if (
                                canUseSharedBlurredBackdrop(
                                    sameSource = shared.sourceBackdrop === backdrop,
                                    hasRecorded = shared.hasRecorded,
                                    isLayerReleased = sharedLayer.isReleased,
                                    requestedBlurPx = safe.blurRadiusPx,
                                    stripBlurPx = shared.blurRadiusPx,
                                    chromaticAberration = fx.chromaticAberration,
                                    relLeft = relLeft,
                                    relTop = relTop,
                                    relRight = relRight,
                                    relBottom = relBottom,
                                    stripWidth = shared.stripSize.width,
                                    stripHeight = shared.stripSize.height,
                                    extraMarginPx = shared.extraMarginPx,
                                ) &&
                                canBakeCapsuleIntoSharedStrip(
                                    relScaleX = relScaleX,
                                    relScaleY = relScaleY,
                                )
                            ) {
                                val samplingScale = shared.samplingScale
                                val uniformScale = (relScaleX + relScaleY) * 0.5f
                                val combinedScale = samplingScale * uniformScale
                                val slotLeft = shared.scaledPadPx + relLeft * samplingScale
                                val slotTop = shared.scaledPadPx + relTop * samplingScale
                                val slotW = (relRight - relLeft) * samplingScale
                                val slotH = (relBottom - relTop) * samplingScale
                                val refrH = if (safe.applyLens) safe.refractionHeightPx * combinedScale else 0f
                                val refrAmtSigned = if (safe.applyLens) -safe.refractionAmountPx * combinedScale else 0f
                                val outerH = safeOuterH * combinedScale
                                val outerAmt = safeOuterAmt * combinedScale
                                val outerBandPx = (1.dp.toPx() * combinedScale).coerceAtLeast(0.5f)
                                val registered = shared.registerOrUpdateCapsule(
                                    owner = this@HalfResLiquidBackdropNode,
                                    rectLeft = slotLeft,
                                    rectTop = slotTop,
                                    rectWidth = slotW,
                                    rectHeight = slotH,
                                    c0 = cornerRadiiBuf[0] * combinedScale,
                                    c1 = cornerRadiiBuf[1] * combinedScale,
                                    c2 = cornerRadiiBuf[2] * combinedScale,
                                    c3 = cornerRadiiBuf[3] * combinedScale,
                                    refrH = refrH,
                                    refrAmtSigned = refrAmtSigned,
                                    depthEffect = if (fx.depthEffect) 1f else 0f,
                                    applyVibrancy = if (fx.applyVibrancy) 1f else 0f,
                                    outerRefrH = outerH,
                                    outerRefrAmt = outerAmt,
                                    outerOpacity = safeOuterOpacity,
                                    outerBandPx = outerBandPx,
                                    faceRecipe = resolvedFace,
                                )
                                if (registered) {
                                    // Direct zero-layer blit from the shared pre-blurred + pre-refracted
                                    // VkImage onto the main canvas (zero per-capsule GraphicsLayer or RenderEffect).
                                    val drawScaleX = 1f / (samplingScale * relScaleX)
                                    val drawScaleY = 1f / (samplingScale * relScaleY)
                                    val shiftX = -(shared.scaledPadPx + relTopLeft.x * samplingScale)
                                    val shiftY = -(shared.scaledPadPx + relTopLeft.y * samplingScale)
                                    val drawBakedStrip: DrawScope.() -> Unit = {
                                        withTransform({
                                            scale(scaleX = drawScaleX, scaleY = drawScaleY, pivot = Offset.Zero)
                                            translate(left = shiftX, top = shiftY)
                                        }) {
                                            drawLayer(sharedLayer)
                                        }
                                    }
                                    if (alpha >= 0.999f) {
                                        drawBakedStrip()
                                    } else {
                                        val paint = ReusableBackdropAlphaPaint.get() ?: Paint().also {
                                            ReusableBackdropAlphaPaint.set(it)
                                        }
                                        paint.alpha = alpha
                                        drawContext.canvas.saveLayer(
                                            bounds = Rect(Offset.Zero, size),
                                            paint = paint,
                                        )
                                        try {
                                            drawBakedStrip()
                                        } finally {
                                            drawContext.canvas.restore()
                                        }
                                    }
                                    usedSharedStrip = true
                                    registeredInSharedStrip = true
                                }
                            }
                        }

                        if (!usedSharedStrip) {
                            val safeLayer = obtainOrCreateBackdropLayer()
                            if (safeLayer != null) {
                                val samplingScale = resolveBackdropSamplingScale(
                                    blurRadiusPx = safe.blurRadiusPx,
                                    chromaticAberration = fx.chromaticAberration,
                                    allowHalfRes = true,
                                )
                                val scaledW = ceil(width * samplingScale).toInt().coerceAtLeast(1)
                                val scaledH = ceil(height * samplingScale).toInt().coerceAtLeast(1)
                                val scaledBlur = safe.blurRadiusPx * samplingScale
                                val scaledPad = if (scaledBlur > 0f) ceil(scaledBlur).toInt().coerceAtLeast(1) else 0
                                val layerW = scaledW + scaledPad * 2
                                val layerH = scaledH + scaledPad * 2

                                val renderEffect = obtainCachedRenderEffect(
                                    samplingScale = samplingScale,
                                    scaledW = scaledW,
                                    scaledH = scaledH,
                                    scaledPad = scaledPad,
                                    scaledBlur = scaledBlur,
                                    scaledRefrH = safe.refractionHeightPx * samplingScale,
                                    scaledRefrAmt = safe.refractionAmountPx * samplingScale,
                                    scaledOuterH = safeOuterH * samplingScale,
                                    scaledOuterAmt = safeOuterAmt * samplingScale,
                                    outerOpacity = safeOuterOpacity,
                                    scaledOuterBand = (1.dp.toPx() * samplingScale).coerceAtLeast(0.5f),
                                    faceRecipe = resolvedFace,
                                    applyLens = safe.applyLens,
                                    depthEffect = fx.depthEffect,
                                    applyVibrancy = fx.applyVibrancy,
                                    radii = cornerRadiiBuf,
                                )
                                if (safeLayer.renderEffect !== renderEffect) {
                                    safeLayer.renderEffect = renderEffect
                                }
                                if (safeLayer.alpha != alpha) {
                                    safeLayer.alpha = alpha
                                }

                                val topLeft = try {
                                    safeSourceCoords.localPositionOf(safeTargetCoords, Offset.Zero)
                                } catch (_: Exception) {
                                    safeTargetCoords.positionInWindow() - safeSourceCoords.positionInWindow()
                                }
                                val bottomRight = try {
                                    safeSourceCoords.localPositionOf(safeTargetCoords, Offset(width, height))
                                } catch (_: Exception) {
                                    topLeft + Offset(width, height)
                                }
                                val spanX = bottomRight.x - topLeft.x
                                val spanY = bottomRight.y - topLeft.y
                                val liveScaleX = if (spanX.isFinite() && abs(spanX) > 1f) spanX / width else 1f
                                val liveScaleY = if (spanY.isFinite() && abs(spanY) > 1f) spanY / height else 1f

                                safeLayer.record(size = IntSize(layerW, layerH)) {
                                    val invSx = samplingScale / liveScaleX
                                    val invSy = samplingScale / liveScaleY
                                    withTransform({
                                        translate(left = scaledPad.toFloat(), top = scaledPad.toFloat())
                                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                                        translate(left = -topLeft.x, top = -topLeft.y)
                                    }) {
                                        drawLayer(rawBackdrop.graphicsLayer)
                                    }
                                }

                                val invScale = 1f / samplingScale
                                withTransform({
                                    scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
                                    translate(left = -scaledPad.toFloat(), top = -scaledPad.toFloat())
                                }) {
                                    drawLayer(safeLayer)
                                }
                            }
                        }
                    }
                }
            }
            val sharedStrip = sharedBlurredBackdrop
            if (
                sharedStrip != null &&
                shouldUnregisterCapsuleFromSharedStrip(
                    registeredInSharedStrip = registeredInSharedStrip,
                    isSourceEnabled = rawBackdrop.isSourceEnabled,
                    hasStripRecorded = sharedStrip.hasRecorded,
                )
            ) {
                sharedStrip.unregisterCapsule(this@HalfResLiquidBackdropNode)
            }
            onDrawSurface?.invoke(this)
        }

        drawContent()
        onDrawFront?.invoke(this)
    }

    private fun updateHardwareClipPath(width: Float, height: Float, radii: FloatArray) {
        if (
            cachedClipWidth == width &&
            cachedClipHeight == height &&
            cachedClipC0 == radii[0] &&
            cachedClipC1 == radii[1] &&
            cachedClipC2 == radii[2] &&
            cachedClipC3 == radii[3]
        ) {
            return
        }
        clipPath.rewind()
        clipPath.addRoundRect(
            RoundRect(
                left = 0f,
                top = 0f,
                right = width,
                bottom = height,
                topLeftCornerRadius = CornerRadius(radii[0], radii[0]),
                topRightCornerRadius = CornerRadius(radii[1], radii[1]),
                bottomRightCornerRadius = CornerRadius(radii[2], radii[2]),
                bottomLeftCornerRadius = CornerRadius(radii[3], radii[3]),
            ),
        )
        cachedClipWidth = width
        cachedClipHeight = height
        cachedClipC0 = radii[0]
        cachedClipC1 = radii[1]
        cachedClipC2 = radii[2]
        cachedClipC3 = radii[3]
    }

    private fun obtainCachedRenderEffect(
        samplingScale: Float,
        scaledW: Int,
        scaledH: Int,
        scaledPad: Int,
        scaledBlur: Float,
        scaledRefrH: Float,
        scaledRefrAmt: Float,
        scaledOuterH: Float,
        scaledOuterAmt: Float,
        outerOpacity: Float,
        scaledOuterBand: Float,
        faceRecipe: LiquidGlassFaceRecipe,
        applyLens: Boolean,
        depthEffect: Boolean,
        applyVibrancy: Boolean,
        radii: FloatArray,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val blurKey = (scaledBlur * 4f).roundToInt()
        val refrHKey = (scaledRefrH * 4f).roundToInt()
        val refrAmtKey = (scaledRefrAmt * 4f).roundToInt()
        val outerHKey = (scaledOuterH * 4f).roundToInt()
        val outerAmtKey = (scaledOuterAmt * 4f).roundToInt()
        val outerOpacityKey = (outerOpacity * 200f).roundToInt()
        val outerBandKey = (scaledOuterBand * 4f).roundToInt()
        val faceKey = if (applyVibrancy && faceRecipe.enabled) faceRecipe.quantizedHashKey() else 0
        val c0 = radii[0] * samplingScale
        val c1 = radii[1] * samplingScale
        val c2 = radii[2] * samplingScale
        val c3 = radii[3] * samplingScale
        val c0Key = (c0 * 4f).roundToInt()
        val c1Key = (c1 * 4f).roundToInt()
        val c2Key = (c2 * 4f).roundToInt()
        val c3Key = (c3 * 4f).roundToInt()

        if (
            cachedEffectValid &&
            cachedEffectScale == samplingScale &&
            cachedEffectScaledW == scaledW &&
            cachedEffectScaledH == scaledH &&
            cachedEffectPad == scaledPad &&
            cachedEffectBlurKey == blurKey &&
            cachedEffectRefrHKey == refrHKey &&
            cachedEffectRefrAmtKey == refrAmtKey &&
            cachedEffectOuterHKey == outerHKey &&
            cachedEffectOuterAmtKey == outerAmtKey &&
            cachedEffectOuterOpacityKey == outerOpacityKey &&
            cachedEffectOuterBandKey == outerBandKey &&
            cachedEffectFaceKey == faceKey &&
            cachedEffectDepth == depthEffect &&
            cachedEffectVibrancy == applyVibrancy &&
            cachedEffectApplyLens == applyLens &&
            cachedEffectC0Key == c0Key &&
            cachedEffectC1Key == c1Key &&
            cachedEffectC2Key == c2Key &&
            cachedEffectC3Key == c3Key
        ) {
            return cachedEffect
        }

        val canRunLensShader = applyLens && scaledRefrH > 0.5f && scaledRefrAmt > 0.5f
        val shader = if (canRunLensShader) {
            lensShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL)
            }.getOrNull()?.also { lensShader = it }
        } else {
            null
        }
        val effectiveFaceActive = applyVibrancy && faceRecipe.enabled
        val faceFusedIntoLens = effectiveFaceActive && shader != null

        var current: AndroidRenderEffect? = null
        if (scaledBlur > 0.05f) {
            current = AndroidRenderEffect.createBlurEffect(
                scaledBlur,
                scaledBlur,
                Shader.TileMode.CLAMP,
            )
        }
        if (shader != null) {
            shader.setFloatUniform("uSize", scaledW.toFloat(), scaledH.toFloat())
            shader.setFloatUniform("uOffset", -scaledPad.toFloat(), -scaledPad.toFloat())
            shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
            shader.setFloatUniform("uRefractionHeight", scaledRefrH)
            shader.setFloatUniform("uRefractionAmount", -scaledRefrAmt)
            shader.setFloatUniform("uDepthEffect", if (depthEffect) 1f else 0f)
            shader.setFloatUniform("uOuterLens", scaledOuterH, scaledOuterAmt, outerOpacity, scaledOuterBand)
            shader.setFloatUniform(
                "uFaceParams",
                faceRecipe.saturation,
                faceRecipe.black,
                faceRecipe.white,
                faceRecipe.lumaRollOff,
            )
            shader.setFloatUniform(
                "uFaceFill",
                faceRecipe.faceFillRed,
                faceRecipe.faceFillGreen,
                faceRecipe.faceFillBlue,
                faceRecipe.faceFillAlpha,
            )
            shader.setFloatUniform("uVibrancy", if (faceFusedIntoLens) 1f else 0f)
            val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
            current = if (current != null) {
                AndroidRenderEffect.createChainEffect(lensEffect, current)
            } else {
                lensEffect
            }
        } else if (effectiveFaceActive) {
            val planarShader = planarFaceShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL)
            }.getOrNull()?.also { planarFaceShader = it }
            if (planarShader != null) {
                planarShader.setFloatUniform(
                    "uFaceParams",
                    faceRecipe.saturation,
                    faceRecipe.black,
                    faceRecipe.white,
                    faceRecipe.lumaRollOff,
                )
                planarShader.setFloatUniform(
                    "uFaceFill",
                    faceRecipe.faceFillRed,
                    faceRecipe.faceFillGreen,
                    faceRecipe.faceFillBlue,
                    faceRecipe.faceFillAlpha,
                )
                val faceEffect = AndroidRenderEffect.createRuntimeShaderEffect(planarShader, "content")
                current = if (current != null) {
                    AndroidRenderEffect.createChainEffect(faceEffect, current)
                } else {
                    faceEffect
                }
            }
        }

        val composed = current?.asComposeRenderEffect()
        cachedEffect = composed
        cachedEffectValid = true
        cachedEffectScale = samplingScale
        cachedEffectScaledW = scaledW
        cachedEffectScaledH = scaledH
        cachedEffectPad = scaledPad
        cachedEffectBlurKey = blurKey
        cachedEffectRefrHKey = refrHKey
        cachedEffectRefrAmtKey = refrAmtKey
        cachedEffectOuterHKey = outerHKey
        cachedEffectOuterAmtKey = outerAmtKey
        cachedEffectOuterOpacityKey = outerOpacityKey
        cachedEffectOuterBandKey = outerBandKey
        cachedEffectFaceKey = faceKey
        cachedEffectDepth = depthEffect
        cachedEffectVibrancy = applyVibrancy
        cachedEffectApplyLens = applyLens
        cachedEffectC0Key = c0Key
        cachedEffectC1Key = c1Key
        cachedEffectC2Key = c2Key
        cachedEffectC3Key = c3Key
        return composed
    }
}

/**
 * Single-pass analytical exterior drop shadow painter for translucent Liquid Glass capsules:
 * - **API 33+**: evaluates exact Gaussian `erfc()` falloff outside the rounded-rectangle SDF
 *   (strictly `0` inside the glass body so translucent capsules never darken from underneath),
 *   eliminating per-capsule offscreen `shadowLayer` FBOs, `BlurMaskFilter`, and `DstOut` masks.
 * - **API 29-32**: quantized `BlurMaskFilter` fallback with cached filter reuse.
 */
class LiquidGlassExteriorShadowPainter {
    private val agslShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LIQUID_GLASS_EXTERIOR_SHADOW_AGSL) }.getOrNull()
    } else {
        null
    }
    private val paint: AndroidPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }
    private val radiiBuf = FloatArray(4)
    private var cachedBlurKeyPx: Int = -1
    private var cachedBlurFilter: BlurMaskFilter? = null

    fun draw(
        drawScope: DrawScope,
        shape: Shape,
        shadow: LiquidBackdropShadow,
    ) {
        val width = drawScope.size.width
        val height = drawScope.size.height
        if (width <= 2f || height <= 2f) return
        resolveCornerRadiiInto(shape, drawScope.size, drawScope, radiiBuf)
        drawInternal(
            drawScope = drawScope,
            left = 0f,
            top = 0f,
            width = width,
            height = height,
            c0 = radiiBuf[0],
            c1 = radiiBuf[1],
            c2 = radiiBuf[2],
            c3 = radiiBuf[3],
            shadow = shadow,
        )
    }

    /**
     * Draws the identical analytical exterior drop shadow around an arbitrary [rect] with uniform
     * [cornerRadiusPx] (used by morph containers so handoff to resting [liquidGlassSurface] has
     * exact pixel parity with zero shadow jump).
     */
    fun drawRect(
        drawScope: DrawScope,
        rect: Rect,
        cornerRadiusPx: Float,
        shadow: LiquidBackdropShadow,
    ) {
        val width = rect.width
        val height = rect.height
        if (
            !rect.left.isFinite() ||
            !rect.top.isFinite() ||
            !width.isFinite() ||
            !height.isFinite() ||
            width <= 2f ||
            height <= 2f
        ) {
            return
        }
        val maxR = min(width, height) * 0.5f
        val r = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxR) else 0f
        drawInternal(
            drawScope = drawScope,
            left = rect.left,
            top = rect.top,
            width = width,
            height = height,
            c0 = r,
            c1 = r,
            c2 = r,
            c3 = r,
            shadow = shadow,
        )
    }

    private fun drawInternal(
        drawScope: DrawScope,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        c0: Float,
        c1: Float,
        c2: Float,
        c3: Float,
        shadow: LiquidBackdropShadow,
    ) {
        val effectiveAlpha = (shadow.color.alpha * shadow.alpha).let {
            if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
        }
        val radiusPx = with(drawScope) { shadow.radius.toPx() }
        if (
            effectiveAlpha <= 0.002f ||
            !radiusPx.isFinite() ||
            radiusPx <= 0.5f ||
            width <= 2f ||
            height <= 2f
        ) {
            return
        }

        val offsetYPx = with(drawScope) { shadow.offsetY.toPx() }.let {
            if (it.isFinite()) it else 0f
        }
        val shader = agslShader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            // Matches Skia BlurMaskFilter(radius, NORMAL): sigma = radius * 0.57735 + 0.5
            val sigma = (radiusPx * 0.57735f + 0.5f).coerceAtLeast(1f)
            val pad = (sigma * 3.0f).coerceAtLeast(radiusPx * 1.75f)
            val extraTop = max(0f, -offsetYPx)
            val extraBottom = max(0f, offsetYPx)
            shader.setFloatUniform("uRectCenter", left + width * 0.5f, top + height * 0.5f)
            shader.setFloatUniform("uHalfSize", width * 0.5f, height * 0.5f)
            shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
            shader.setFloatUniform("uOffset", 0f, offsetYPx)
            shader.setFloatUniform("uSigma", sigma)
            shader.setFloatUniform(
                "uShadowColor",
                shadow.color.red,
                shadow.color.green,
                shadow.color.blue,
                effectiveAlpha,
            )
            // Re-bind shader so Android 13-16 HWUI snapshots updated RuntimeShader uniforms.
            paint.shader = null
            paint.shader = shader
            paint.maskFilter = null
            paint.alpha = 255
            drawScope.drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawRect(
                    left - pad,
                    top - pad - extraTop,
                    left + width + pad,
                    top + height + pad + extraBottom,
                    paint,
                )
            }
            return
        }

        val quantizedBlur = radiusPx.roundToInt().coerceIn(1, 160)
        if (quantizedBlur != cachedBlurKeyPx || cachedBlurFilter == null) {
            cachedBlurKeyPx = quantizedBlur
            cachedBlurFilter = BlurMaskFilter(quantizedBlur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        }
        paint.shader = null
        paint.maskFilter = cachedBlurFilter
        paint.color = AndroidColor.argb(
            (effectiveAlpha * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.red * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.green * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.blue * 255f).roundToInt().coerceIn(0, 255),
        )
        drawScope.drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRoundRect(
                left,
                top + offsetYPx,
                left + width,
                top + height + offsetYPx,
                c0,
                c0,
                paint,
            )
        }
    }
}

private fun resolveCornerRadiiInto(
    shape: Shape,
    size: Size,
    density: Density,
    out: FloatArray,
) {
    val maxR = min(size.width, size.height) * 0.5f
    if (shape == CircleShape || shape == ContinuousCapsule) {
        out[0] = maxR
        out[1] = maxR
        out[2] = maxR
        out[3] = maxR
        return
    }
    if (shape is CornerBasedShape) {
        out[0] = shape.topStart.toPx(size, density).coerceIn(0f, maxR)
        out[1] = shape.topEnd.toPx(size, density).coerceIn(0f, maxR)
        out[2] = shape.bottomEnd.toPx(size, density).coerceIn(0f, maxR)
        out[3] = shape.bottomStart.toPx(size, density).coerceIn(0f, maxR)
        return
    }
    out[0] = 0f
    out[1] = 0f
    out[2] = 0f
    out[3] = 0f
}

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

private val ReusableBackdropAlphaPaint: ThreadLocal<Paint> = object : ThreadLocal<Paint>() {
    override fun initialValue(): Paint = Paint()
}
