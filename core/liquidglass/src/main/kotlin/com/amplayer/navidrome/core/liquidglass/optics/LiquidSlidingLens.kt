package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.math.max

const val DEFAULT_SLIDING_LENS_REST_THRESHOLD: Float = 0.01f
const val DEFAULT_SLIDING_LENS_ENGAGE_BAND: Float = 0.52f

/**
 * Operational mode for a sliding Liquid Glass indicator lens (Bottom Dock TabBar indicator or
 * Context Menu vertical slider).
 */
@Immutable
enum class LiquidSlidingLensMode {
    /** Quiet translucent capsule mask at rest (0 backdrop sampling, 0 lens refraction, 0 shadow). */
    RESTING_MASK,
    /** Live optical refractive glass lens during press, drag, or glide. */
    ACTIVE_REFRACTIVE_LENS,
}

/**
 * Pure Kotlin decision function distinguishing a resting translucent indicator mask from an active
 * refractive glass lens.
 *
 * When [gateRestingLens] is `false`, always returns [LiquidSlidingLensMode.ACTIVE_REFRACTIVE_LENS]
 * to preserve continuous resting refraction. When `true`, collapses idle lenses
 * (`liquidIntensity <= restThreshold`) to [LiquidSlidingLensMode.RESTING_MASK].
 */
fun resolveSlidingLensMode(
    liquidIntensity: Float,
    restThreshold: Float = DEFAULT_SLIDING_LENS_REST_THRESHOLD,
    gateRestingLens: Boolean = false,
): LiquidSlidingLensMode {
    if (!gateRestingLens) return LiquidSlidingLensMode.ACTIVE_REFRACTIVE_LENS
    val safeIntensity = if (liquidIntensity.isFinite()) liquidIntensity else 0f
    val safeThreshold = if (restThreshold.isFinite()) restThreshold.coerceAtLeast(0f) else DEFAULT_SLIDING_LENS_REST_THRESHOLD
    return if (safeIntensity > safeThreshold) {
        LiquidSlidingLensMode.ACTIVE_REFRACTIVE_LENS
    } else {
        LiquidSlidingLensMode.RESTING_MASK
    }
}

/**
 * Smooth `[0f, 1f]` optical lens engagement weight used to crossfade between a quiet resting
 * capsule mask and full active refractive glass when [gateRestingLens] is enabled.
 */
fun computeSlidingLensActiveWeight(
    liquidIntensity: Float,
    restThreshold: Float = DEFAULT_SLIDING_LENS_REST_THRESHOLD,
    gateRestingLens: Boolean = false,
): Float {
    if (!gateRestingLens) return 1f
    val safeIntensity = if (liquidIntensity.isFinite()) liquidIntensity.coerceIn(0f, 1f) else 0f
    val safeThreshold = if (restThreshold.isFinite()) restThreshold.coerceAtLeast(0f) else DEFAULT_SLIDING_LENS_REST_THRESHOLD
    if (safeIntensity <= safeThreshold) return 0f
    return ((safeIntensity - safeThreshold) / DEFAULT_SLIDING_LENS_ENGAGE_BAND).coerceIn(0f, 1f)
}

/**
 * Smooth Hermite crossfade alpha `[0f, 1f]` applied to the active refractive glass layer of a
 * gated sliding lens so press attack and release tail dissolve seamlessly into the resting mask.
 */
fun computeSlidingLensBackdropAlpha(activeWeight: Float): Float {
    if (!activeWeight.isFinite()) return 0f
    val w = activeWeight.coerceIn(0f, 1f)
    if (w <= 0.001f) return 0f
    if (w >= 0.999f) return 1f
    val smooth = w * w * (3f - 2f * w)
    return if (smooth <= 0.001f) 0f else smooth
}

/**
 * Computes the resting translucent mask alpha `[0f, 1f]` paired with an external active refractive
 * lens layer composited on top via `GraphicsLayer.alpha = smoothWeight`.
 *
 * - On API 33+ hardware backdrop (`hasOpaqueBackdrop = true`), the active lens draws an opaque
 *   refracted backdrop inside the pill silhouette. Keeping the resting mask at `1f` for every
 *   partial crossfade weight (`smoothWeight < 0.999f`) guarantees exact monotonic linear SrcOver
 *   blending `w * Lens + (1 - w) * (Dock + Mask)` with zero luminance dip, while hiding the mask
 *   (`0f`) once `smoothWeight >= 0.999f` (`glassAlpha == 1f`) avoids anti-aliased 1px rim fringe.
 * - On non-backdrop fallbacks (`hasOpaqueBackdrop = false`), crossfades cleanly as `1f - smoothWeight`.
 */
fun computeSlidingLensRestingMaskAlpha(
    activeWeight: Float,
    hasOpaqueBackdrop: Boolean = true,
): Float {
    val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
    if (!hasOpaqueBackdrop) {
        return (1f - smoothWeight).coerceIn(0f, 1f)
    }
    return if (smoothWeight >= 0.999f) 0f else 1f
}

/**
 * Resolves the effective blur radius (dp) for a sliding Liquid Glass lens.
 *
 * Unlike refraction (which tapers to `0` at rest), blur MUST NEVER be scaled down toward `0px`
 * during release or press attack while backdrop sampling is active — doing so punches a sharp,
 * unblurred raw backdrop window through the frosted outer Dock capsule. Instead, when
 * [gateRestingLens] is active and blur is enabled (`baseBlurDp > 0f`), the blur smoothly softens
 * toward a frosted dissolve radius (`max(baseBlurDp, restBlurDp * 2.5f)`) as [activeWeight]
 * approaches `0f`.
 */
fun resolveSlidingLensBlurDp(
    baseBlurDp: Float,
    restBlurDp: Float,
    activeWeight: Float,
    gateRestingLens: Boolean,
): Float {
    if (!baseBlurDp.isFinite() || baseBlurDp <= 0f) return 0f
    if (!gateRestingLens) return baseBlurDp
    val safeRestBlur = if (restBlurDp.isFinite()) restBlurDp.coerceAtLeast(0f) else 0f
    val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
    val dissolveBlurDp = max(baseBlurDp, safeRestBlur * SLIDING_LENS_DISSOLVE_BLUR_MULTIPLIER)
    return lerp(dissolveBlurDp, baseBlurDp, smoothWeight)
}

private const val SLIDING_LENS_DISSOLVE_BLUR_MULTIPLIER: Float = 2.5f

/**
 * Per-frame dynamic motion snapshot evaluated inside draw/layer/effect passes of
 * [Modifier.liquidSlidingLens] with zero Compose recomposition.
 */
@Immutable
data class LiquidSlidingLensFrame(
    val liquidIntensity: Float,
    val highlightBoost: Float = liquidIntensity,
    val chromaticBoost: Float = liquidIntensity,
    val highlightAngleDeg: Float = 45f,
    val localFingerX: Float = 0f,
    val localFingerY: Float = 0f,
    /** Optional per-frame blur radius override (e.g. TabBar lens continuous rest-to-active fade). */
    val blurDpOverride: Float? = null,
    val canSampleBackdrop: Boolean = true,
)

/**
 * Optical, shadow, and specular overlay recipe for a sliding Liquid Glass lens.
 *
 * Preconfigured with [TabBarDefault] and [ContextMenuDefault] presets matching the bottom dock
 * tab indicator and context menu floating slider.
 */
@Immutable
data class LiquidSlidingLensStyle(
    val restBlurDp: Float,
    val activeBlurDp: Float,
    val restRefractionHeightDp: Float,
    val activeRefractionHeightDp: Float,
    val restRefractionAmountDp: Float,
    val activeRefractionAmountDp: Float,
    val highlightWidthRestDp: Float,
    val highlightWidthActiveDp: Float,
    val highlightBlurDp: Float,
    val highlightAlphaRest: Float,
    val highlightAlphaActive: Float,
    val highlightColorAlphaDark: Float,
    val highlightColorAlphaLight: Float,
    val highlightFalloff: Float,
    val shadowRadiusRestDp: Float,
    val shadowRadiusActiveDp: Float,
    val shadowAlphaRest: Float,
    val shadowAlphaActive: Float,
    val innerShadowRadiusRestDp: Float,
    val innerShadowRadiusActiveDp: Float,
    val innerShadowAlphaRest: Float,
    val innerShadowAlphaActive: Float,
    // Specular sheen, fingertip radial bloom, chromatic meniscus & dual-contrast rim
    val upperSheenDarkRest: Float,
    val upperSheenDarkActive: Float,
    val upperSheenLightRest: Float,
    val upperSheenLightActive: Float,
    val upperSheenHorizontalInsetFraction: Float,
    val fingertipCoreDark: Float,
    val fingertipCoreLight: Float,
    val fingertipMidDark: Float,
    val fingertipMidLight: Float,
    val fingertipOuterDark: Float,
    val fingertipOuterLight: Float,
    val fingertipMidColor: Color,
    val fingertipMinRadiusPx: Float,
    val fingertipRadiusScale: Float,
    val chromaticThreshold: Float,
    val chromaticPrimaryAlpha: Float,
    val chromaticSecondaryAlpha: Float,
    val chromaticMidAlpha: Float,
    val chromaticColorStart: Color,
    val chromaticColorMid: Color?,
    val chromaticColorEnd: Color,
    val chromaticWidthRestDp: Float,
    val chromaticWidthActiveDp: Float,
    val rimDarkAlphaDark: Float,
    val rimDarkAlphaLightRest: Float,
    val rimDarkAlphaLightActive: Float,
    val rimWhiteTopDarkRest: Float,
    val rimWhiteTopDarkActive: Float,
    val rimWhiteTopLightRest: Float,
    val rimWhiteTopLightActive: Float,
    val rimWhiteBottomDarkRest: Float,
    val rimWhiteBottomDarkActive: Float,
    val rimWhiteBottomLightRest: Float,
    val rimWhiteBottomLightActive: Float,
    val rimWidthRestDp: Float,
    val rimWidthActiveDp: Float,
    // Resting translucent mask vs Active refractive glass gating
    val gateRestingLens: Boolean = false,
    /**
     * When `true` alongside [gateRestingLens], the resting capsule mask is rendered on a separate
     * sibling layer underneath and this modifier fades its entire active refractive lens atomically
     * via outer `GraphicsLayer.alpha = smoothWeight` while keeping internal `backdropAlpha = 1f`
     * (zero pre-effect `saveLayer` vibrancy shift and zero release pop).
     */
    val externalRestingMask: Boolean = false,
    val restThreshold: Float = DEFAULT_SLIDING_LENS_REST_THRESHOLD,
    val restingFillColor: Color = Color.Unspecified,
    val restingBorderColor: Color = Color.Transparent,
    /**
     * Per-style RGB dispersion switch. Deliberately **not** read from the global optics tuning:
     * the Dock lens and the Context-Menu sliding pill share this modifier, and a dock-only effect
     * must never leak into the menu (or vice versa).
     */
    val chromaticAberration: Boolean = false,
) {
    companion object {
        /** Calibrated sliding glass lens recipe for the floating Bottom Dock TabBar indicator. */
        val TabBarDefault: LiquidSlidingLensStyle = LiquidSlidingLensStyle(
            restBlurDp = 2.5f,
            activeBlurDp = 0.75f,
            restRefractionHeightDp = 10f,
            activeRefractionHeightDp = 20f,
            restRefractionAmountDp = 22f,
            activeRefractionAmountDp = 44f,
            highlightWidthRestDp = 0.80f,
            highlightWidthActiveDp = 1.65f,
            highlightBlurDp = 0.55f,
            highlightAlphaRest = 0.34f,
            highlightAlphaActive = 0.78f,
            highlightColorAlphaDark = 0.62f,
            highlightColorAlphaLight = 0.72f,
            highlightFalloff = 1.10f,
            shadowRadiusRestDp = 5f,
            shadowRadiusActiveDp = 18f,
            shadowAlphaRest = 0.12f,
            shadowAlphaActive = 0.34f,
            innerShadowRadiusRestDp = 2.5f,
            innerShadowRadiusActiveDp = 10f,
            innerShadowAlphaRest = 0.12f,
            innerShadowAlphaActive = 0.42f,
            upperSheenDarkRest = 0.08f,
            upperSheenDarkActive = 0.16f,
            upperSheenLightRest = 0.10f,
            upperSheenLightActive = 0.22f,
            upperSheenHorizontalInsetFraction = 0.06f,
            fingertipCoreDark = 0.12f,
            fingertipCoreLight = 0.18f,
            fingertipMidDark = 0.06f,
            fingertipMidLight = 0.09f,
            fingertipOuterDark = 0.02f,
            fingertipOuterLight = 0.03f,
            fingertipMidColor = Color.White,
            fingertipMinRadiusPx = 48f,
            fingertipRadiusScale = 0.86f,
            chromaticThreshold = 0.04f,
            chromaticPrimaryAlpha = 0f,
            chromaticSecondaryAlpha = 0f,
            chromaticMidAlpha = 0f,
            chromaticColorStart = Color.Transparent,
            chromaticColorMid = null,
            chromaticColorEnd = Color.Transparent,
            chromaticWidthRestDp = 0f,
            chromaticWidthActiveDp = 0f,
            rimDarkAlphaDark = 0.20f,
            rimDarkAlphaLightRest = 0.08f,
            rimDarkAlphaLightActive = 0.16f,
            rimWhiteTopDarkRest = 0.34f,
            rimWhiteTopDarkActive = 0.76f,
            rimWhiteTopLightRest = 0.44f,
            rimWhiteTopLightActive = 0.72f,
            rimWhiteBottomDarkRest = 0.16f,
            rimWhiteBottomDarkActive = 0.42f,
            rimWhiteBottomLightRest = 0.16f,
            rimWhiteBottomLightActive = 0.34f,
            rimWidthRestDp = 0.75f,
            rimWidthActiveDp = 1.35f,
        )

        /** Calibrated floating glass lens recipe for Liquid Menu / Context Menu sliding selection. */
        val ContextMenuDefault: LiquidSlidingLensStyle = LiquidSlidingLensStyle(
            restBlurDp = 2.0f,
            activeBlurDp = 0.55f,
            restRefractionHeightDp = 12f,
            activeRefractionHeightDp = 22f,
            restRefractionAmountDp = 24f,
            activeRefractionAmountDp = 48f,
            highlightWidthRestDp = 0.90f,
            highlightWidthActiveDp = 1.55f,
            highlightBlurDp = 0.65f,
            highlightAlphaRest = 0.40f,
            highlightAlphaActive = 0.72f,
            highlightColorAlphaDark = 0.68f,
            highlightColorAlphaLight = 0.76f,
            highlightFalloff = 1.05f,
            shadowRadiusRestDp = 8f,
            shadowRadiusActiveDp = 22f,
            shadowAlphaRest = 0.18f,
            shadowAlphaActive = 0.40f,
            innerShadowRadiusRestDp = 3.0f,
            innerShadowRadiusActiveDp = 12f,
            innerShadowAlphaRest = 0.18f,
            innerShadowAlphaActive = 0.52f,
            upperSheenDarkRest = 0.16f,
            upperSheenDarkActive = 0.32f,
            upperSheenLightRest = 0.18f,
            upperSheenLightActive = 0.36f,
            upperSheenHorizontalInsetFraction = 0.03f,
            fingertipCoreDark = 0.26f,
            fingertipCoreLight = 0.30f,
            fingertipMidDark = 0.12f,
            fingertipMidLight = 0.14f,
            fingertipOuterDark = 0.04f,
            fingertipOuterLight = 0.05f,
            fingertipMidColor = Color.White,
            fingertipMinRadiusPx = 64f,
            fingertipRadiusScale = 0.88f,
            chromaticThreshold = 0.04f,
            chromaticPrimaryAlpha = 0f,
            chromaticSecondaryAlpha = 0f,
            chromaticMidAlpha = 0f,
            chromaticColorStart = Color.Transparent,
            chromaticColorMid = null,
            chromaticColorEnd = Color.Transparent,
            chromaticWidthRestDp = 0f,
            chromaticWidthActiveDp = 0f,
            rimDarkAlphaDark = 0.26f,
            rimDarkAlphaLightRest = 0.16f,
            rimDarkAlphaLightActive = 0.28f,
            rimWhiteTopDarkRest = 0.42f,
            rimWhiteTopDarkActive = 0.74f,
            rimWhiteTopLightRest = 0.48f,
            rimWhiteTopLightActive = 0.76f,
            rimWhiteBottomDarkRest = 0.16f,
            rimWhiteBottomDarkActive = 0.36f,
            rimWhiteBottomLightRest = 0.18f,
            rimWhiteBottomLightActive = 0.38f,
            rimWidthRestDp = 0.80f,
            rimWidthActiveDp = 1.35f,
        )
    }
}

/**
 * Unified sliding Liquid Glass lens modifier backing both the Bottom Dock TabBar lens and the
 * Context Menu floating selection block.
 *
 * Handles API 33+ live optical refraction, dynamic `Highlight`/`Shadow`/`InnerShadow`, resting
 * translucent mask gating ([LiquidSlidingLensStyle.gateRestingLens]), API 29-32 fallback, and
 * shared specular/fingertip/meniscus overlay rendering with zero per-frame recompositions.
 */
@Composable
fun Modifier.liquidSlidingLens(
    shape: Shape,
    style: LiquidSlidingLensStyle,
    frameProvider: () -> LiquidSlidingLensFrame,
    isDarkSurface: Boolean = LocalLiquidGlassEnvironment.current.isDark,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    cornerRadiusPxProvider: DrawScope.() -> Float = { size.height * 0.5f },
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    onDrawSurface: (DrawScope.(LiquidSlidingLensFrame) -> Unit)? = null,
    onDrawFallbackSurface: (DrawScope.(LiquidSlidingLensFrame) -> Unit)? = null,
    faceRecipe: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe.Clear,
): Modifier {
    val tuning = LocalLiquidGlassTuning.current
    val highlightTuning = tuning.pressHighlight
    val opticsTuning = tuning.optics
    val drawCache = remember { SlidingLensDrawCache() }
    val useAtomicLayerFade = style.gateRestingLens && style.externalRestingMask
    val effectiveLayerBlock: (GraphicsLayerScope.() -> Unit)? = if (useAtomicLayerFade) {
        {
            layerBlock?.invoke(this)
            val frame = frameProvider()
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = frame.liquidIntensity,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
            alpha = (alpha * smoothWeight).coerceIn(0f, 1f)
        }
    } else {
        layerBlock
    }

    return this.liquidBackdropSurface(
        backdrop = backdrop,
        shape = { shape },
        glassTier = glassTier,
        effects = { _ ->
            val frame = frameProvider()
            val liquid = frame.liquidIntensity.coerceIn(0f, 1f)
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = liquid,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
            if (smoothWeight <= 0.001f) {
                LiquidBackdropEffects.Disabled
            } else {
                val baseBlurDp = frame.blurDpOverride ?: lerp(style.restBlurDp, style.activeBlurDp, liquid)
                val effectiveBlurDp = if (useAtomicLayerFade) {
                    // Atomic outer GraphicsLayer alpha handles the full 1 -> 0 crossfade cleanly,
                    // so keep blur smoothly driven by baseBlurDp without pre-cutoff distortion.
                    baseBlurDp
                } else {
                    resolveSlidingLensBlurDp(
                        baseBlurDp = baseBlurDp,
                        restBlurDp = style.restBlurDp,
                        activeWeight = activeWeight,
                        gateRestingLens = style.gateRestingLens,
                    )
                }
                val refractionScale = if (useAtomicLayerFade) 1f else smoothWeight
                LiquidBackdropEffects(
                    blurRadiusPx = if (effectiveBlurDp > 0f) effectiveBlurDp.dp.toPx() else 0f,
                    refractionHeightPx = lerp(
                        style.restRefractionHeightDp.dp.toPx(),
                        style.activeRefractionHeightDp.dp.toPx(),
                        liquid,
                    ) * refractionScale,
                    refractionAmountPx = lerp(
                        style.restRefractionAmountDp.dp.toPx(),
                        style.activeRefractionAmountDp.dp.toPx(),
                        liquid,
                    ) * refractionScale,
                    depthEffect = opticsTuning.dockCapsule.depthEffect,
                    chromaticAberration = style.chromaticAberration,
                    applyVibrancy = opticsTuning.dockCapsule.vibrancy,
                    faceRecipe = faceRecipe,
                )
            }
        },
        highlight = {
            val frame = frameProvider()
            val liquid = frame.liquidIntensity.coerceIn(0f, 1f)
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = liquid,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
            if (smoothWeight <= 0.001f) {
                null
            } else {
                val accentWeight = if (useAtomicLayerFade) 1f else smoothWeight
                val colorAlpha = if (isDarkSurface) style.highlightColorAlphaDark else style.highlightColorAlphaLight
                LiquidBackdropHighlight(
                    width = lerp(style.highlightWidthRestDp, style.highlightWidthActiveDp, liquid).dp,
                    blurRadius = style.highlightBlurDp.dp,
                    alpha = highlightTuning.scaledLensAlpha(
                        lerp(style.highlightAlphaRest, style.highlightAlphaActive, liquid) * accentWeight,
                    ),
                    color = Color.White.copy(alpha = colorAlpha),
                    angle = frame.highlightAngleDeg,
                    falloff = style.highlightFalloff,
                )
            }
        },
        shadow = {
            val frame = frameProvider()
            val liquid = frame.liquidIntensity.coerceIn(0f, 1f)
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = liquid,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
            if (smoothWeight <= 0.001f) {
                null
            } else {
                val accentWeight = if (useAtomicLayerFade) 1f else smoothWeight
                LiquidBackdropShadow(
                    radius = lerp(style.shadowRadiusRestDp, style.shadowRadiusActiveDp, liquid).dp,
                    color = Color.Black.copy(
                        alpha = lerp(style.shadowAlphaRest, style.shadowAlphaActive, liquid) * accentWeight,
                    ),
                    alpha = 1f,
                )
            }
        },
        innerShadow = {
            val frame = frameProvider()
            val liquid = frame.liquidIntensity.coerceIn(0f, 1f)
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = liquid,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
            if (smoothWeight <= 0.001f) {
                null
            } else {
                val accentWeight = if (useAtomicLayerFade) 1f else smoothWeight
                LiquidBackdropInnerShadow(
                    radius = lerp(style.innerShadowRadiusRestDp, style.innerShadowRadiusActiveDp, liquid).dp,
                    alpha = lerp(style.innerShadowAlphaRest, style.innerShadowAlphaActive, liquid) * accentWeight,
                )
            }
        },
        layerBlock = effectiveLayerBlock,
        canSampleBackdrop = {
            val frame = frameProvider()
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = frame.liquidIntensity,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            frame.canSampleBackdrop && computeSlidingLensBackdropAlpha(activeWeight) > 0.001f
        },
        backdropAlpha = {
            if (useAtomicLayerFade) {
                // Render backdrop at full internal opacity before vibrancy/blur/lens; the outer
                // GraphicsLayer.alpha fades the finished lens atomically with zero color shift.
                1f
            } else {
                val frame = frameProvider()
                val activeWeight = computeSlidingLensActiveWeight(
                    liquidIntensity = frame.liquidIntensity,
                    restThreshold = style.restThreshold,
                    gateRestingLens = style.gateRestingLens,
                )
                computeSlidingLensBackdropAlpha(activeWeight)
            }
        },
        onDrawSurface = {
            val frame = frameProvider()
            if (useAtomicLayerFade) {
                val activeWeight = computeSlidingLensActiveWeight(
                    liquidIntensity = frame.liquidIntensity,
                    restThreshold = style.restThreshold,
                    gateRestingLens = style.gateRestingLens,
                )
                if (computeSlidingLensBackdropAlpha(activeWeight) > 0.001f) {
                    onDrawSurface?.invoke(this, frame)
                }
            } else {
                val mode = resolveSlidingLensMode(
                    liquidIntensity = frame.liquidIntensity,
                    restThreshold = style.restThreshold,
                    gateRestingLens = style.gateRestingLens,
                )
                if (mode == LiquidSlidingLensMode.RESTING_MASK && style.restingFillColor.isSpecified) {
                    drawRect(style.restingFillColor)
                } else {
                    onDrawSurface?.invoke(this, frame)
                }
            }
        },
        onDrawFront = {
            val frame = frameProvider()
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = frame.liquidIntensity,
                restThreshold = style.restThreshold,
                gateRestingLens = style.gateRestingLens,
            )
            val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
            val cornerRadiusPx = cornerRadiusPxProvider()
            if (!useAtomicLayerFade) {
                val restingBorderAlpha = style.restingBorderColor.alpha * (1f - smoothWeight)
                if (restingBorderAlpha > 0.001f) {
                    drawRoundRect(
                        color = style.restingBorderColor.copy(alpha = restingBorderAlpha.coerceIn(0f, 1f)),
                        cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                        style = Stroke(width = 0.5.dp.toPx()),
                    )
                }
            }
            if (smoothWeight > 0.001f) {
                drawLiquidSlidingLensOverlayInternal(
                    style = style,
                    isDarkSurface = isDarkSurface,
                    frame = frame,
                    cornerRadiusPx = cornerRadiusPx,
                    intensityScale = if (useAtomicLayerFade) 1f else smoothWeight,
                    tuning = highlightTuning,
                    cache = drawCache,
                )
            }
        },
        fallback = {
            val withLayer = if (effectiveLayerBlock != null) this.graphicsLayer { effectiveLayerBlock() } else this
            withLayer
                .clip(shape)
                .drawBehind {
                    val frame = frameProvider()
                    val activeWeight = computeSlidingLensActiveWeight(
                        liquidIntensity = frame.liquidIntensity,
                        restThreshold = style.restThreshold,
                        gateRestingLens = style.gateRestingLens,
                    )
                    val smoothWeight = computeSlidingLensBackdropAlpha(activeWeight)
                    val cornerRadiusPx = cornerRadiusPxProvider()
                    if (useAtomicLayerFade) {
                        if (smoothWeight > 0.001f) {
                            (onDrawFallbackSurface ?: onDrawSurface)?.invoke(this, frame)
                            drawLiquidSlidingLensOverlayInternal(
                                style = style,
                                isDarkSurface = isDarkSurface,
                                frame = frame,
                                cornerRadiusPx = cornerRadiusPx,
                                intensityScale = 1f,
                                tuning = highlightTuning,
                                cache = drawCache,
                            )
                        }
                    } else if (smoothWeight <= 0.001f && style.restingFillColor.isSpecified) {
                        drawRoundRect(
                            color = style.restingFillColor,
                            cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                        )
                        if (style.restingBorderColor.alpha > 0.001f) {
                            drawRoundRect(
                                color = style.restingBorderColor,
                                cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                                style = Stroke(width = 0.5.dp.toPx()),
                            )
                        }
                    } else {
                        (onDrawFallbackSurface ?: onDrawSurface)?.invoke(this, frame)
                        drawLiquidSlidingLensOverlayInternal(
                            style = style,
                            isDarkSurface = isDarkSurface,
                            frame = frame,
                            cornerRadiusPx = cornerRadiusPx,
                            intensityScale = smoothWeight,
                            tuning = highlightTuning,
                            cache = drawCache,
                        )
                    }
                }
        },
    )
}

/**
 * Shared optical overlay painter for sliding Liquid Glass lenses:
 * 1. Upper convex specular sheen band.
 * 2. Fingertip-tracking radial light bloom (`BlendMode.Plus`).
 * 3. Chromatic liquid meniscus iridescence during press/slide.
 * 4. Dual-contrast rim (delicate dark contact edge + bright caustic white rim).
 */
fun DrawScope.drawLiquidSlidingLensOverlay(
    style: LiquidSlidingLensStyle,
    isDarkSurface: Boolean,
    frame: LiquidSlidingLensFrame,
    cornerRadiusPx: Float = size.height * 0.5f,
    intensityScale: Float = 1f,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
) {
    drawLiquidSlidingLensOverlayInternal(
        style = style,
        isDarkSurface = isDarkSurface,
        frame = frame,
        cornerRadiusPx = cornerRadiusPx,
        intensityScale = intensityScale,
        tuning = tuning,
        cache = ThreadSlidingLensDrawCache.get(),
    )
}

private fun DrawScope.drawLiquidSlidingLensOverlayInternal(
    style: LiquidSlidingLensStyle,
    isDarkSurface: Boolean,
    frame: LiquidSlidingLensFrame,
    cornerRadiusPx: Float,
    intensityScale: Float,
    tuning: LiquidPressHighlightTuning,
    cache: SlidingLensDrawCache?,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val weight = intensityScale.coerceIn(0f, 1f)
    if (weight <= 0.001f) return

    val corner = CornerRadius(cornerRadiusPx, cornerRadiusPx)
    val clampedBoost = frame.highlightBoost.coerceIn(0f, 1f)
    val clampedPress = frame.liquidIntensity.coerceIn(0f, 1f)
    val clampedChromatic = frame.chromaticBoost.coerceIn(0f, 1f)

    // 1. Upper convex optical specular sheen band
    val sheenAlpha = tuning.scaledLensAlpha(
        (if (isDarkSurface) {
            lerp(style.upperSheenDarkRest, style.upperSheenDarkActive, clampedBoost)
        } else {
            lerp(style.upperSheenLightRest, style.upperSheenLightActive, clampedBoost)
        }) * weight,
    )
    if (sheenAlpha > 0.001f) {
        val inset = style.upperSheenHorizontalInsetFraction.coerceIn(0f, 0.25f)
        val sheenEndY = size.height * 0.56f
        val sheenBrush = cache?.sheenBrush(sheenAlpha, sheenEndY)
            ?: Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = sheenAlpha),
                    Color.Transparent,
                ),
                startY = 0f,
                endY = sheenEndY,
            )
        drawRoundRect(
            brush = sheenBrush,
            topLeft = Offset(size.width * inset, 1f),
            size = Size(size.width * (1f - 2f * inset), size.height * 0.54f),
            cornerRadius = corner,
        )
    }

    // 2. Fingertip-tracking radial specular pool
    if (clampedPress > 0.01f) {
        val center = Offset(
            x = frame.localFingerX.coerceIn(0f, size.width),
            y = frame.localFingerY.coerceIn(0f, size.height),
        )
        val glowRadius = (size.maxDimension * style.fingertipRadiusScale).coerceAtLeast(style.fingertipMinRadiusPx)
        val coreAlpha = tuning.scaledLensAlpha(
            (if (isDarkSurface) style.fingertipCoreDark else style.fingertipCoreLight) * clampedPress * weight,
        )
        val midAlpha = tuning.scaledLensAlpha(
            (if (isDarkSurface) style.fingertipMidDark else style.fingertipMidLight) * clampedPress * weight,
        )
        val outerAlpha = tuning.scaledLensAlpha(
            (if (isDarkSurface) style.fingertipOuterDark else style.fingertipOuterLight) * clampedPress * weight,
        )
        if (coreAlpha > 0.001f && glowRadius > 0f) {
            val fingertipBrush = cache?.fingertipBrush(
                coreAlpha = coreAlpha,
                midColor = style.fingertipMidColor,
                midAlpha = midAlpha,
                outerAlpha = outerAlpha,
                center = center,
                radius = glowRadius,
            ) ?: Brush.radialGradient(
                0.0f to Color.White.copy(alpha = coreAlpha),
                0.36f to style.fingertipMidColor.copy(alpha = midAlpha),
                0.72f to Color.White.copy(alpha = outerAlpha),
                1.0f to Color.Transparent,
                center = center,
                radius = glowRadius,
            )
            drawCircle(
                brush = fingertipBrush,
                radius = glowRadius,
                center = center,
                blendMode = BlendMode.Plus,
            )
        }
    }

    // 3. Optional chromatic liquid meniscus (disabled when style alphas are zeroed)
    if (
        clampedChromatic > style.chromaticThreshold &&
        (style.chromaticPrimaryAlpha > 0.001f || style.chromaticSecondaryAlpha > 0.001f || style.chromaticMidAlpha > 0.001f)
    ) {
        val c1 = tuning.scaledLensAlpha(style.chromaticPrimaryAlpha * clampedChromatic * weight)
        val c2 = tuning.scaledLensAlpha(style.chromaticSecondaryAlpha * clampedChromatic * weight)
        val hasMid = style.chromaticColorMid != null && style.chromaticMidAlpha > 0.001f
        val cMid = if (hasMid) tuning.scaledLensAlpha(style.chromaticMidAlpha * clampedChromatic * weight) else 0f
        val chromaticBrush = cache?.chromaticBrush(
            startColor = style.chromaticColorStart,
            c1 = c1,
            midColor = style.chromaticColorMid ?: Color.Unspecified,
            hasMid = hasMid,
            cMid = cMid,
            endColor = style.chromaticColorEnd,
            c2 = c2,
            widthPx = size.width,
            heightPx = size.height,
        ) ?: run {
            val colors = if (hasMid && style.chromaticColorMid != null) {
                listOf(
                    style.chromaticColorStart.copy(alpha = c1),
                    Color.Transparent,
                    style.chromaticColorMid.copy(alpha = cMid),
                    style.chromaticColorEnd.copy(alpha = c2),
                )
            } else {
                listOf(
                    style.chromaticColorStart.copy(alpha = c1),
                    Color.Transparent,
                    style.chromaticColorEnd.copy(alpha = c2),
                )
            }
            Brush.linearGradient(
                colors = colors,
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            )
        }
        drawRoundRect(
            brush = chromaticBrush,
            cornerRadius = corner,
            style = Stroke(width = lerp(style.chromaticWidthRestDp.dp.toPx(), style.chromaticWidthActiveDp.dp.toPx(), clampedChromatic)),
        )
    }

    // 4. Dual-contrast optical rim: delicate dark contact edge + caustic white rim
    val darkRimAlpha = (if (isDarkSurface) {
        style.rimDarkAlphaDark
    } else {
        lerp(style.rimDarkAlphaLightRest, style.rimDarkAlphaLightActive, clampedBoost)
    }) * weight
    drawRoundRect(
        color = Color.Black.copy(alpha = darkRimAlpha.coerceIn(0f, 1f)),
        cornerRadius = corner,
        style = Stroke(width = 0.75.dp.toPx()),
    )

    val rimTopAlpha = tuning.scaledLensAlpha(
        (if (isDarkSurface) {
            lerp(style.rimWhiteTopDarkRest, style.rimWhiteTopDarkActive, clampedBoost)
        } else {
            lerp(style.rimWhiteTopLightRest, style.rimWhiteTopLightActive, clampedBoost)
        }) * weight,
    )
    val rimBottomAlpha = tuning.scaledLensAlpha(
        (if (isDarkSurface) {
            lerp(style.rimWhiteBottomDarkRest, style.rimWhiteBottomDarkActive, clampedBoost)
        } else {
            lerp(style.rimWhiteBottomLightRest, style.rimWhiteBottomLightActive, clampedBoost)
        }) * weight,
    )
    val rimBrush = cache?.rimBrush(rimTopAlpha, rimBottomAlpha)
        ?: Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = rimTopAlpha),
                Color.White.copy(alpha = rimBottomAlpha),
            ),
        )
    drawRoundRect(
        brush = rimBrush,
        cornerRadius = corner,
        style = Stroke(width = lerp(style.rimWidthRestDp.dp.toPx(), style.rimWidthActiveDp.dp.toPx(), clampedBoost)),
    )
}

private val ThreadSlidingLensDrawCache: ThreadLocal<SlidingLensDrawCache> =
    object : ThreadLocal<SlidingLensDrawCache>() {
        override fun initialValue(): SlidingLensDrawCache = SlidingLensDrawCache()
    }

@Stable
internal class SlidingLensDrawCache {
    private var lastSheenAlphaBits: Int = 0
    private var lastSheenEndYBits: Int = 0
    private var cachedSheenBrush: Brush? = null

    private var lastFingerCoreBits: Int = 0
    private var lastFingerMidColor: Color = Color.Unspecified
    private var lastFingerMidBits: Int = 0
    private var lastFingerOuterBits: Int = 0
    private var lastFingerCenterXBits: Int = 0
    private var lastFingerCenterYBits: Int = 0
    private var lastFingerRadiusBits: Int = 0
    private var cachedFingertipBrush: Brush? = null

    private var lastChromaticStartColor: Color = Color.Unspecified
    private var lastChromaticC1Bits: Int = 0
    private var lastChromaticMidColor: Color = Color.Unspecified
    private var lastChromaticHasMid: Boolean = false
    private var lastChromaticCMidBits: Int = 0
    private var lastChromaticEndColor: Color = Color.Unspecified
    private var lastChromaticC2Bits: Int = 0
    private var lastChromaticWBits: Int = 0
    private var lastChromaticHBits: Int = 0
    private var cachedChromaticBrush: Brush? = null

    private var lastRimTopBits: Int = 0
    private var lastRimBottomBits: Int = 0
    private var cachedRimBrush: Brush? = null

    fun sheenBrush(sheenAlpha: Float, endY: Float): Brush {
        val aBits = sheenAlpha.toRawBits()
        val yBits = endY.toRawBits()
        val prev = cachedSheenBrush
        if (prev != null && aBits == lastSheenAlphaBits && yBits == lastSheenEndYBits) {
            return prev
        }
        return Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = sheenAlpha),
                Color.Transparent,
            ),
            startY = 0f,
            endY = endY,
        ).also {
            lastSheenAlphaBits = aBits
            lastSheenEndYBits = yBits
            cachedSheenBrush = it
        }
    }

    fun fingertipBrush(
        coreAlpha: Float,
        midColor: Color,
        midAlpha: Float,
        outerAlpha: Float,
        center: Offset,
        radius: Float,
    ): Brush {
        val coreBits = coreAlpha.toRawBits()
        val midBits = midAlpha.toRawBits()
        val outerBits = outerAlpha.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedFingertipBrush
        if (
            prev != null &&
            coreBits == lastFingerCoreBits &&
            midColor == lastFingerMidColor &&
            midBits == lastFingerMidBits &&
            outerBits == lastFingerOuterBits &&
            cxBits == lastFingerCenterXBits &&
            cyBits == lastFingerCenterYBits &&
            rBits == lastFingerRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to Color.White.copy(alpha = coreAlpha),
            0.36f to midColor.copy(alpha = midAlpha),
            0.72f to Color.White.copy(alpha = outerAlpha),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            lastFingerCoreBits = coreBits
            lastFingerMidColor = midColor
            lastFingerMidBits = midBits
            lastFingerOuterBits = outerBits
            lastFingerCenterXBits = cxBits
            lastFingerCenterYBits = cyBits
            lastFingerRadiusBits = rBits
            cachedFingertipBrush = it
        }
    }

    fun chromaticBrush(
        startColor: Color,
        c1: Float,
        midColor: Color,
        hasMid: Boolean,
        cMid: Float,
        endColor: Color,
        c2: Float,
        widthPx: Float,
        heightPx: Float,
    ): Brush {
        val c1Bits = c1.toRawBits()
        val cMidBits = cMid.toRawBits()
        val c2Bits = c2.toRawBits()
        val wBits = widthPx.toRawBits()
        val hBits = heightPx.toRawBits()
        val prev = cachedChromaticBrush
        if (
            prev != null &&
            startColor == lastChromaticStartColor &&
            c1Bits == lastChromaticC1Bits &&
            midColor == lastChromaticMidColor &&
            hasMid == lastChromaticHasMid &&
            cMidBits == lastChromaticCMidBits &&
            endColor == lastChromaticEndColor &&
            c2Bits == lastChromaticC2Bits &&
            wBits == lastChromaticWBits &&
            hBits == lastChromaticHBits
        ) {
            return prev
        }
        val colors = if (hasMid) {
            listOf(
                startColor.copy(alpha = c1),
                Color.Transparent,
                midColor.copy(alpha = cMid),
                endColor.copy(alpha = c2),
            )
        } else {
            listOf(
                startColor.copy(alpha = c1),
                Color.Transparent,
                endColor.copy(alpha = c2),
            )
        }
        return Brush.linearGradient(
            colors = colors,
            start = Offset(0f, 0f),
            end = Offset(widthPx, heightPx),
        ).also {
            lastChromaticStartColor = startColor
            lastChromaticC1Bits = c1Bits
            lastChromaticMidColor = midColor
            lastChromaticHasMid = hasMid
            lastChromaticCMidBits = cMidBits
            lastChromaticEndColor = endColor
            lastChromaticC2Bits = c2Bits
            lastChromaticWBits = wBits
            lastChromaticHBits = hBits
            cachedChromaticBrush = it
        }
    }

    fun rimBrush(rimTopAlpha: Float, rimBottomAlpha: Float): Brush {
        val topBits = rimTopAlpha.toRawBits()
        val botBits = rimBottomAlpha.toRawBits()
        val prev = cachedRimBrush
        if (prev != null && topBits == lastRimTopBits && botBits == lastRimBottomBits) {
            return prev
        }
        return Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = rimTopAlpha),
                Color.White.copy(alpha = rimBottomAlpha),
            ),
        ).also {
            lastRimTopBits = topBits
            lastRimBottomBits = botBits
            cachedRimBrush = it
        }
    }
}
