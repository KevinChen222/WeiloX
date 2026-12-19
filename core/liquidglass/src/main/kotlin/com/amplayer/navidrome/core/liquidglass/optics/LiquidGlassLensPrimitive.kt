package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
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
import kotlin.math.abs
import kotlin.math.min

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

        val planarStageCache = remember { PlanarBackdropStageCache() }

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
                            planarStageCache.obtainPlanarFaceEffect(resolvedFace)?.let { faceEffect ->
                                effect(faceEffect)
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
                        planarStageCache.obtainHighlight(spec)
                    }
                }
            } ?: { null },
            shadow = shadow?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                        null
                    } else {
                        planarStageCache.obtainShadow(spec)
                    }
                }
            } ?: { null },
            innerShadow = innerShadow?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                        null
                    } else {
                        planarStageCache.obtainInnerShadow(spec)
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

internal val ReusableBackdropAlphaPaint: ThreadLocal<Paint> = object : ThreadLocal<Paint>() {
    override fun initialValue(): Paint = Paint()
}

private class PlanarBackdropStageCache {
    private var planarShader: RuntimeShader? = null
    private var faceValid: Boolean = false
    private var lastSatBits: Int = 0
    private var lastBlackBits: Int = 0
    private var lastWhiteBits: Int = 0
    private var lastRollOffBits: Int = 0
    private var lastFillRBits: Int = 0
    private var lastFillGBits: Int = 0
    private var lastFillBBits: Int = 0
    private var lastFillABits: Int = 0
    private var cachedFaceEffect: AndroidRenderEffect? = null

    private var lastHighlightSpec: LiquidBackdropHighlight? = null
    private var cachedHighlight: Highlight? = null

    private var lastShadowSpec: LiquidBackdropShadow? = null
    private var cachedShadow: Shadow? = null

    private var lastInnerShadowSpec: LiquidBackdropInnerShadow? = null
    private var cachedInnerShadow: InnerShadow? = null

    fun obtainPlanarFaceEffect(recipe: LiquidGlassFaceRecipe): AndroidRenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val satBits = recipe.saturation.toRawBits()
        val blackBits = recipe.black.toRawBits()
        val whiteBits = recipe.white.toRawBits()
        val rollOffBits = recipe.lumaRollOff.toRawBits()
        val rBits = recipe.faceFillRed.toRawBits()
        val gBits = recipe.faceFillGreen.toRawBits()
        val bBits = recipe.faceFillBlue.toRawBits()
        val aBits = recipe.faceFillAlpha.toRawBits()
        val prev = cachedFaceEffect
        if (
            faceValid &&
            prev != null &&
            satBits == lastSatBits &&
            blackBits == lastBlackBits &&
            whiteBits == lastWhiteBits &&
            rollOffBits == lastRollOffBits &&
            rBits == lastFillRBits &&
            gBits == lastFillGBits &&
            bBits == lastFillBBits &&
            aBits == lastFillABits
        ) {
            return prev
        }
        return runCatching {
            val shader = planarShader ?: RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL).also {
                planarShader = it
            }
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
            AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").also { created ->
                cachedFaceEffect = created
                faceValid = true
                lastSatBits = satBits
                lastBlackBits = blackBits
                lastWhiteBits = whiteBits
                lastRollOffBits = rollOffBits
                lastFillRBits = rBits
                lastFillGBits = gBits
                lastFillBBits = bBits
                lastFillABits = aBits
            }
        }.getOrNull()
    }

    fun obtainHighlight(spec: LiquidBackdropHighlight): Highlight {
        val prev = cachedHighlight
        if (prev != null && spec == lastHighlightSpec) return prev
        return Highlight(
            width = spec.width,
            blurRadius = spec.blurRadius,
            alpha = spec.alpha.coerceIn(0f, 1f),
            style = HighlightStyle.Default(
                color = spec.color,
                angle = spec.angle,
                falloff = spec.falloff,
            ),
        ).also {
            lastHighlightSpec = spec
            cachedHighlight = it
        }
    }

    fun obtainShadow(spec: LiquidBackdropShadow): Shadow {
        val prev = cachedShadow
        if (prev != null && spec == lastShadowSpec) return prev
        return Shadow(
            radius = spec.radius,
            offset = DpOffset(0.dp, spec.offsetY),
            color = spec.color,
            alpha = spec.alpha.coerceIn(0f, 1f),
        ).also {
            lastShadowSpec = spec
            cachedShadow = it
        }
    }

    fun obtainInnerShadow(spec: LiquidBackdropInnerShadow): InnerShadow {
        val prev = cachedInnerShadow
        if (prev != null && spec == lastInnerShadowSpec) return prev
        return InnerShadow(
            radius = spec.radius,
            alpha = spec.alpha.coerceIn(0f, 1f),
        ).also {
            lastInnerShadowSpec = spec
            cachedInnerShadow = it
        }
    }
}
