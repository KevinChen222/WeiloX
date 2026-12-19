package com.amplayer.navidrome.core.liquidglass.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.physics.LiquidButtonState
import com.amplayer.navidrome.core.liquidglass.physics.LiquidGlassOutlineCache
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.physics.drawInsetFeatheredGlassVeil
import com.amplayer.navidrome.core.liquidglass.physics.drawLiquidInteractiveHighlight
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Optical surface recipes for [LiquidGlassButton] and [LiquidGlassCircleButton], each calibrated
 * with dual-contrast edge definition so the glass contour & foreground remain crisp across both
 * bright white and pitch-black backdrops.
 */
enum class LiquidGlassStyle {
    /** Clear adaptive Liquid Glass: high backdrop color clarity + crisp edge refraction. */
    CLEAR,
    /** Luminous frosted-white primary CTA glass (e.g. Album Detail Play pill) with dark ink. */
    PROMINENT_LIGHT,
    /** Brand-tinted Liquid Glass pill with translucent hue refraction. */
    PROMINENT_TINTED,
    /** Translucent luminous glass over rich artwork (e.g. `<`, `•••`, `⇄`, `+`, Now Playing pills). */
    ON_ARTWORK,
}

/**
 * Interactive Liquid Glass pill/rounded button built on [Modifier.liquidBackdropSurface] and
 * [LiquidButtonState]:
 * - Live background sampling + optical edge lens refraction on API 33+ (with translucent fallback
 *   on API 29-32 or when no [LiquidBackdrop] is attached).
 * - Zero-lag fingertip radial highlight compensated for button shift & stretch.
 * - Directional glass silhouette elongation + damped body shift + soft spring rebound.
 * - Crisp foreground slot with `<= 0.24x` parallax offset and zero anisotropic text distortion.
 * - Seamless vertical scroll coexistence inside `LazyColumn` and guaranteed single-fire `onClick`.
 */
@Composable
fun LiquidGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ContinuousCapsule,
    style: LiquidGlassStyle = LiquidGlassStyle.CLEAR,
    tintColor: Color = Color.Unspecified,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    blurRadius: Dp = LocalLiquidGlassTuning.current.optics.buttonDefault.blurRadius,
    refractionHeight: Dp = LocalLiquidGlassTuning.current.optics.buttonDefault.refractionHeight,
    refractionAmount: Dp = LocalLiquidGlassTuning.current.optics.buttonDefault.refractionAmount,
    allowVerticalScrollYield: Boolean = true,
    role: Role = Role.Button,
    contentDescription: String? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
    minHeight: Dp = 48.dp,
    state: LiquidButtonState = rememberLiquidButtonState(),
    canSampleBackdrop: (() -> Boolean)? = null,
    faceDarkFractionProvider: (() -> Float)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    LiquidGlassButtonScaffold(
        onClick = onClick,
        containerModifier = modifier.defaultMinSize(minHeight = minHeight),
        enabled = enabled,
        shape = shape,
        style = style,
        tintColor = tintColor,
        backdrop = backdrop,
        glassTier = glassTier,
        blurRadius = blurRadius,
        refractionHeight = refractionHeight,
        refractionAmount = refractionAmount,
        allowVerticalScrollYield = allowVerticalScrollYield,
        role = role,
        contentDescription = contentDescription,
        state = state,
        canSampleBackdrop = canSampleBackdrop,
        faceDarkFractionProvider = faceDarkFractionProvider,
    ) { foregroundModifier ->
        Row(
            modifier = foregroundModifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

/**
 * Interactive circular Liquid Glass icon button (48dp default; ideal for `<`, `•••`, `⇄`, `+`,
 * Search, and Now Playing circular controls).
 *
 * Visual fill, refraction, and dual-contrast specular border are rendered inside the deformed
 * glass layer (`layerBlock`). Do not attach `.border(...)` or `.background(...)` to [modifier],
 * as [modifier] sits on the stationary outer hit-test container.
 */
@Composable
fun LiquidGlassCircleButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    enabled: Boolean = true,
    style: LiquidGlassStyle = LiquidGlassStyle.ON_ARTWORK,
    tintColor: Color = Color.Unspecified,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    blurRadius: Dp = LocalLiquidGlassTuning.current.optics.circleButtonDefault.blurRadius,
    refractionHeight: Dp = LocalLiquidGlassTuning.current.optics.circleButtonDefault.refractionHeight,
    refractionAmount: Dp = LocalLiquidGlassTuning.current.optics.circleButtonDefault.refractionAmount,
    allowVerticalScrollYield: Boolean = true,
    role: Role = Role.Button,
    state: LiquidButtonState = rememberLiquidButtonState(),
    canSampleBackdrop: (() -> Boolean)? = null,
    tintColorProvider: (() -> Color)? = null,
    faceDarkFractionProvider: (() -> Float)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    LiquidGlassButtonScaffold(
        onClick = onClick,
        containerModifier = modifier.size(size),
        enabled = enabled,
        shape = CircleShape,
        style = style,
        tintColor = tintColor,
        backdrop = backdrop,
        glassTier = glassTier,
        blurRadius = blurRadius,
        refractionHeight = refractionHeight,
        refractionAmount = refractionAmount,
        allowVerticalScrollYield = allowVerticalScrollYield,
        role = role,
        contentDescription = contentDescription,
        state = state,
        canSampleBackdrop = canSampleBackdrop,
        tintColorProvider = tintColorProvider,
        faceDarkFractionProvider = faceDarkFractionProvider,
    ) { foregroundModifier ->
        Box(
            modifier = foregroundModifier,
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/**
 * Lightweight interactive Liquid Glass physics modifier for custom existing buttons and pills
 * (Now Playing controls, Queue mode pills, Quality badges, etc.) that adds directional stretch,
 * damped shift, zero-lag fingertip radial specular glow, directional rim brightness, spring
 * rebound, and scroll-safe single-fire click without requiring a structural wrapper rewrite.
 */
@Composable
fun Modifier.liquidInteractiveGlass(
    onClick: () -> Unit,
    shape: Shape = ContinuousCapsule,
    enabled: Boolean = true,
    allowVerticalScrollYield: Boolean = true,
    role: Role = Role.Button,
    highlightColor: Color = Color.White,
    isLightSurface: Boolean = false,
    contentDescription: String? = null,
    state: LiquidButtonState = rememberLiquidButtonState(),
): Modifier {
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val highlightTuning = LocalLiquidGlassTuning.current.pressHighlight
    val outlineCache = remember { LiquidGlassOutlineCache() }

    return this
        .liquidButtonGesture(
            state = state,
            enabled = enabled,
            allowVerticalScrollYield = allowVerticalScrollYield,
            role = role,
            contentDescription = contentDescription,
            onClick = onClick,
        )
        .graphicsLayer {
            val def = state.currentDeformation(size, density, reducedMotion)
            translationX = def.translationX
            translationY = def.translationY
            scaleX = def.scaleX
            scaleY = def.scaleY
            transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
        }
        .drawWithContent {
            drawContent()
            val def = state.currentDeformation(size, density, reducedMotion)
            drawLiquidInteractiveHighlight(
                deformation = def,
                shape = shape,
                highlightColor = highlightColor,
                isLightSurface = isLightSurface,
                tuning = highlightTuning,
                outlineCache = outlineCache,
            )
        }
}

@Composable
private fun LiquidGlassButtonScaffold(
    onClick: () -> Unit,
    containerModifier: Modifier,
    enabled: Boolean,
    shape: Shape,
    style: LiquidGlassStyle,
    tintColor: Color,
    backdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    blurRadius: Dp,
    refractionHeight: Dp,
    refractionAmount: Dp,
    allowVerticalScrollYield: Boolean,
    role: Role,
    contentDescription: String?,
    state: LiquidButtonState,
    canSampleBackdrop: (() -> Boolean)? = null,
    tintColorProvider: (() -> Color)? = null,
    faceDarkFractionProvider: (() -> Float)? = null,
    foregroundSlot: @Composable (Modifier) -> Unit,
) {
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()

    Box(
        modifier = containerModifier.liquidButtonGesture(
            state = state,
            enabled = enabled,
            allowVerticalScrollYield = allowVerticalScrollYield,
            role = role,
            contentDescription = contentDescription,
            onClick = onClick,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidGlassButtonVisualLayer(
                    state = state,
                    shape = shape,
                    style = style,
                    tintColor = tintColor,
                    backdrop = backdrop,
                    glassTier = glassTier,
                    blurRadius = blurRadius,
                    refractionHeight = refractionHeight,
                    refractionAmount = refractionAmount,
                    enabled = enabled,
                    reducedMotion = reducedMotion,
                    canSampleBackdrop = canSampleBackdrop,
                    tintColorProvider = tintColorProvider,
                    faceDarkFractionProvider = faceDarkFractionProvider,
                ),
        )

        val foregroundModifier = Modifier.graphicsLayer {
            val def = state.currentDeformation(size, density, reducedMotion)
            translationX = def.contentOffsetX
            translationY = def.contentOffsetY
            val subtleScale = (1f + (def.scaleX + def.scaleY - 2f) * 0.10f).coerceIn(0.985f, 1.025f)
            scaleX = subtleScale
            scaleY = subtleScale
        }
        foregroundSlot(foregroundModifier)
    }
}

@Composable
private fun Modifier.liquidGlassButtonVisualLayer(
    state: LiquidButtonState,
    shape: Shape,
    style: LiquidGlassStyle,
    tintColor: Color,
    backdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    blurRadius: Dp,
    refractionHeight: Dp,
    refractionAmount: Dp,
    enabled: Boolean,
    reducedMotion: Boolean,
    canSampleBackdrop: (() -> Boolean)? = null,
    tintColorProvider: (() -> Color)? = null,
    faceDarkFractionProvider: (() -> Float)? = null,
): Modifier {
    val env = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val highlightTuning = tuning.pressHighlight
    val optics = tuning.optics
    val density = LocalDensity.current
    val dynamicPalette = LocalLiquidGlassPalette.current
    val outlineCache = remember { LiquidGlassOutlineCache() }
    val staticLightWeight = resolveLiquidGlassButtonLightSurfaceWeight(
        style = style,
        envIsDark = env.isDark,
        faceDarkFraction = null,
    )
    fun currentLightSurfaceWeight(): Float = resolveLiquidGlassButtonLightSurfaceWeight(
        style = style,
        envIsDark = env.isDark,
        faceDarkFraction = faceDarkFractionProvider?.invoke(),
    )
    val disabledFactor = if (enabled) 1f else 0.55f

    fun resolveLiveTints(tint: Color) = resolveDynamicButtonTints(
        style = style,
        tintColor = tint,
        palette = dynamicPalette,
        isDark = env.isDark,
        disabledFactor = disabledFactor,
        defaultBrandAccent = env.defaultBrandAccent,
    )
    val liveTints = resolveLiveTints(tintColor)
    fun resolveFallbackTints(tint: Color, live: LiquidButtonResolvedTints) = resolveStaticFallbackButtonTints(
        style = style,
        tintColor = tint,
        liveTints = live,
        isDark = env.isDark,
    )
    val fallbackTints = resolveFallbackTints(tintColor, liveTints)
    val buttonOptics = when {
        style == LiquidGlassStyle.ON_ARTWORK -> optics.onArtworkButton
        shape == CircleShape -> optics.circleButtonDefault
        else -> optics.buttonDefault
    }
    val lensSupported = isLiquidGlassLensSupportedShape(shape)

    return this.liquidBackdropSurface(
        backdrop = backdrop,
        shape = { shape },
        glassTier = glassTier,
        effects = { _ ->
            if (canSampleBackdrop?.invoke() == false) {
                LiquidBackdropEffects.Disabled
            } else {
                val pressBoost = state.pressProgress.coerceIn(0f, 1.15f)
                val darkFrac = faceDarkFractionProvider?.invoke()
                val resolvedFace = LiquidGlassFaceRecipe.resolve(
                    isDark = env.isDark && style != LiquidGlassStyle.PROMINENT_LIGHT,
                    isOled = env.isOled,
                    isLarge = false,
                    isClear = style == LiquidGlassStyle.ON_ARTWORK,
                    darkFraction = if (style == LiquidGlassStyle.CLEAR) darkFrac else null,
                    isTinted = glassTier.isTintedStyle(),
                )
                LiquidBackdropEffects(
                    blurRadiusPx = blurRadius.toPx(),
                    refractionHeightPx = refractionHeight.toPx() * (1f + pressBoost * optics.buttonPressRefractionHeightBoost),
                    refractionAmountPx = refractionAmount.toPx() * (1f + pressBoost * optics.buttonPressRefractionAmountBoost),
                    depthEffect = buttonOptics.depthEffect,
                    chromaticAberration = buttonOptics.chromaticAberration,
                    applyVibrancy = buttonOptics.vibrancy,
                    outerRefractionHeightPx = buttonOptics.outerRefractionHeight.toPx(),
                    outerRefractionAmountPx = buttonOptics.outerRefractionAmount.toPx(),
                    outerRefractionOpacity = buttonOptics.outerRefractionOpacity,
                    faceRecipe = resolvedFace,
                )
            }
        },
        highlight = {
            if (!lensSupported) {
                null
            } else {
                val boost = state.pressProgress.coerceIn(0f, 1f)
                val delta = state.dragDelta
                val dragMag = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                val targetAngle = if (dragMag > 4f) {
                    Math.toDegrees(atan2(delta.y.toDouble(), delta.x.toDouble())).toFloat()
                } else {
                    0f
                }
                val liveLightWeight = currentLightSurfaceWeight()
                val liveBackdropDarkness = faceDarkFractionProvider?.invoke()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                    ?: if (env.isDark) 1f else 0f
                val highlightParams = resolveLiquidGlassButtonHighlightParams(
                    lightSurfaceWeight = liveLightWeight,
                    pressBoost = boost,
                    tuning = highlightTuning,
                    backdropDarkness = liveBackdropDarkness,
                )
                LiquidBackdropHighlight(
                    width = lerp(lerp(0.65f, 1.00f, liveLightWeight * liveBackdropDarkness), 1.45f, boost).dp,
                    blurRadius = lerp(0.6f, 1.4f, boost).dp,
                    alpha = highlightParams.alpha,
                    color = Color.White.copy(alpha = highlightParams.colorAlpha),
                    angle = targetAngle,
                    falloff = 1.15f,
                )
            }
        },
        shadow = {
            val boost = state.pressProgress.coerceIn(0f, 1f)
            val resting = resolveLiquidGlassElevationShadow(
                isDarkSurface = env.isDark && staticLightWeight < 0.5f,
                backdropDarkness = faceDarkFractionProvider?.invoke(),
            )
            LiquidBackdropShadow(
                radius = lerp(resting.radius.value, resting.radius.value + 4f, boost).dp,
                color = Color.Black.copy(
                    alpha = lerp(resting.color.alpha, (resting.color.alpha + 0.08f).coerceAtMost(0.28f), boost),
                ),
                alpha = 1f,
                offsetY = resting.offsetY,
            )
        },
        canSampleBackdrop = canSampleBackdrop?.let { gate -> { gate() } },
        layerBlock = {
            val def = state.currentDeformation(size, density, reducedMotion)
            translationX = def.translationX
            translationY = def.translationY
            scaleX = def.scaleX
            scaleY = def.scaleY
            transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
        },
        onDrawSurface = {
            val tint = tintColorProvider?.invoke() ?: tintColor
            val tints = if (tint == tintColor) liveTints else resolveLiveTints(tint)
            if (style == LiquidGlassStyle.PROMINENT_TINTED && tint.isSpecified) {
                drawRect(tint, blendMode = BlendMode.Hue)
                drawRect(tints.primaryFill)
            } else {
                if (style == LiquidGlassStyle.ON_ARTWORK && tints.secondaryScrim.alpha > 0.001f) {
                    drawInsetFeatheredGlassVeil(
                        tintColor = tints.secondaryScrim,
                        outlineCache = outlineCache,
                    )
                }
                drawInsetFeatheredGlassVeil(
                    tintColor = tints.primaryFill,
                    outlineCache = outlineCache,
                )
            }
        },
        onDrawFront = {
            val def = state.currentDeformation(size, density, reducedMotion)
            val liveLightWeight = currentLightSurfaceWeight()
            val liveIsLight = liveLightWeight >= 0.5f
            val liveBackdropDarkness = faceDarkFractionProvider?.invoke()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                ?: if (env.isDark) 1f else 0f
            drawDualContrastGlassContour(
                shape = shape,
                isLightSurface = liveIsLight,
                edgeBoost = def.edgeBoost,
                tuning = highlightTuning,
                outlineCache = outlineCache,
                lightSurfaceWeight = liveLightWeight,
                backdropDarkness = liveBackdropDarkness,
            )
            drawLiquidInteractiveHighlight(
                deformation = def,
                shape = shape,
                highlightColor = Color.White,
                isLightSurface = liveIsLight,
                tuning = highlightTuning,
                outlineCache = outlineCache,
                lightSurfaceWeight = liveLightWeight,
            )
        },
        fallback = {
            this
                .graphicsLayer {
                    val def = state.currentDeformation(size, density, reducedMotion)
                    translationX = def.translationX
                    translationY = def.translationY
                    scaleX = def.scaleX
                    scaleY = def.scaleY
                    transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                }
                .clip(shape)
                .drawWithContent {
                    val def = state.currentDeformation(size, density, reducedMotion)
                    val liveLightWeight = currentLightSurfaceWeight()
                    val liveIsLight = liveLightWeight >= 0.5f
                    val liveBackdropDarkness = faceDarkFractionProvider?.invoke()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                        ?: if (env.isDark) 1f else 0f
                    val tint = tintColorProvider?.invoke() ?: tintColor
                    val tints = if (tint == tintColor) fallbackTints else resolveFallbackTints(tint, resolveLiveTints(tint))
                    if (tints.secondaryScrim.alpha > 0.001f) {
                        drawRect(color = tints.secondaryScrim)
                    }
                    drawRect(color = tints.primaryFill)
                    drawContent()
                    drawDualContrastGlassContour(
                        shape = shape,
                        isLightSurface = liveIsLight,
                        edgeBoost = def.edgeBoost,
                        tuning = highlightTuning,
                        outlineCache = outlineCache,
                        lightSurfaceWeight = liveLightWeight,
                        backdropDarkness = liveBackdropDarkness,
                    )
                    drawLiquidInteractiveHighlight(
                        deformation = def,
                        shape = shape,
                        highlightColor = Color.White,
                        isLightSurface = liveIsLight,
                        tuning = highlightTuning,
                        outlineCache = outlineCache,
                        lightSurfaceWeight = liveLightWeight,
                    )
                }
        },
    )
}

@Immutable
data class LiquidButtonHighlightParams(
    val alpha: Float,
    val colorAlpha: Float,
)

/**
 * Resolves the surface polarity weight for [LiquidGlassButton] and [LiquidGlassCircleButton]
 * contours & specular highlights, keeping [LiquidGlassStyle.CLEAR] strictly aligned to theme
 * polarity ([envIsDark]) while preserving fixed polarity for prominent and on-artwork styles.
 */
fun resolveLiquidGlassButtonLightSurfaceWeight(
    style: LiquidGlassStyle,
    envIsDark: Boolean,
    faceDarkFraction: Float?,
): Float {
    @Suppress("UNUSED_VARIABLE")
    val ignoredBackdropDarkness = faceDarkFraction
    return when (style) {
        LiquidGlassStyle.PROMINENT_LIGHT -> 1f
        LiquidGlassStyle.CLEAR -> if (envIsDark) 0f else 1f
        LiquidGlassStyle.ON_ARTWORK,
        LiquidGlassStyle.PROMINENT_TINTED,
        -> 0f
    }
}

/**
 * Continuously interpolates [LiquidGlassButton] backdrop specular highlight opacity & color alpha
 * across [lightSurfaceWeight] (`0f` = dark, `1f` = light), [pressBoost], and [backdropDarkness].
 * When Light-mode glass floats over dark covers (`lightSurfaceWeight -> 1f`, `backdropDarkness -> 1f`),
 * gently lifts the white rim specular highlight so circular dock controls match adjacent capsules.
 */
fun resolveLiquidGlassButtonHighlightParams(
    lightSurfaceWeight: Float,
    pressBoost: Float,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
    backdropDarkness: Float = 0f,
): LiquidButtonHighlightParams {
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val safeBoost = if (pressBoost.isFinite()) pressBoost.coerceIn(0f, 1f) else 0f
    val safeBackdropDark = if (backdropDarkness.isFinite()) backdropDarkness.coerceIn(0f, 1f) else 0f
    val lightOnDarkBoost = safeLight * safeBackdropDark
    val baseAlpha = lerp(
        tuning.backdropHighlightBaseAlphaDark,
        tuning.backdropHighlightBaseAlphaLight,
        safeLight,
    )
    val peakAlpha = lerp(
        tuning.backdropHighlightPeakAlphaDark,
        tuning.backdropHighlightPeakAlphaLight,
        safeLight,
    )
    val scaledAlpha = tuning.scaledAlpha(lerp(baseAlpha, peakAlpha, safeBoost))
    val resolvedAlpha = lerp(scaledAlpha, maxOf(scaledAlpha, 0.34f), lightOnDarkBoost).coerceIn(0f, 1f)
    val baseColorAlpha = lerp(
        tuning.backdropHighlightColorAlphaDark,
        tuning.backdropHighlightColorAlphaLight,
        safeLight,
    )
    val colorAlpha = lerp(baseColorAlpha, maxOf(baseColorAlpha, 0.78f), lightOnDarkBoost).coerceIn(0f, 1f)
    return LiquidButtonHighlightParams(
        alpha = resolvedAlpha,
        colorAlpha = colorAlpha,
    )
}

@Immutable
data class LiquidButtonResolvedTints(
    val primaryFill: Color,
    val secondaryScrim: Color,
)

fun resolveDynamicButtonTints(
    style: LiquidGlassStyle,
    tintColor: Color,
    palette: LiquidGlassPalette?,
    isDark: Boolean,
    disabledFactor: Float = 1f,
    defaultBrandAccent: Color = Color(0xFFFA233B),
): LiquidButtonResolvedTints {
    val scale = disabledFactor.coerceIn(0f, 1f)
    return when (style) {
        LiquidGlassStyle.ON_ARTWORK -> {
            val dynamic = DynamicGlassTint.resolve(
                role = GlassSurfaceRole.ON_ARTWORK_BUTTON,
                palette = palette,
                isDarkSurface = isDark,
            )
            val primaryBase = if (tintColor.isSpecified) tintColor else dynamic.primaryFill
            LiquidButtonResolvedTints(
                primaryFill = primaryBase.copy(alpha = (primaryBase.alpha * scale).coerceIn(0f, 1f)),
                secondaryScrim = dynamic.secondaryFill.copy(
                    alpha = (dynamic.secondaryFill.alpha * scale).coerceIn(0f, 1f),
                ),
            )
        }

        LiquidGlassStyle.CLEAR -> {
            val primaryBase = if (tintColor.isSpecified) {
                tintColor
            } else {
                DynamicGlassTint.resolve(
                    role = GlassSurfaceRole.CLEAR_CONTROL,
                    palette = palette,
                    isDarkSurface = isDark,
                ).primaryFill
            }
            LiquidButtonResolvedTints(
                primaryFill = primaryBase.copy(alpha = (primaryBase.alpha * scale).coerceIn(0f, 1f)),
                secondaryScrim = Color.Transparent,
            )
        }

        LiquidGlassStyle.PROMINENT_LIGHT -> {
            val baseColor = if (tintColor.isSpecified) tintColor else Color.White
            LiquidButtonResolvedTints(
                primaryFill = baseColor.copy(alpha = (0.66f * scale).coerceIn(0f, 1f)),
                secondaryScrim = Color.Transparent,
            )
        }

        LiquidGlassStyle.PROMINENT_TINTED -> {
            val baseColor = if (tintColor.isSpecified) tintColor else defaultBrandAccent
            LiquidButtonResolvedTints(
                primaryFill = baseColor.copy(alpha = (0.62f * scale).coerceIn(0f, 1f)),
                secondaryScrim = Color.Transparent,
            )
        }
    }
}

/**
 * Aligns API 29-32 / no-backdrop static fallback fills for translucent [LiquidGlassStyle.CLEAR]
 * buttons with [resolveStaticFallbackGlassMaxAlpha] (`0.64f` light / `0.54f` dark) so circular
 * glass buttons match adjacent [Modifier.liquidGlassSurface] capsules, while preserving opaque
 * card tints (`alpha >= 0.99f`), [LiquidGlassStyle.PROMINENT_LIGHT],
 * [LiquidGlassStyle.PROMINENT_TINTED], and [LiquidGlassStyle.ON_ARTWORK].
 */
fun resolveStaticFallbackButtonTints(
    style: LiquidGlassStyle,
    tintColor: Color,
    liveTints: LiquidButtonResolvedTints,
    isDark: Boolean,
): LiquidButtonResolvedTints {
    if (style != LiquidGlassStyle.CLEAR) return liveTints
    if (tintColor.isSpecified && tintColor.alpha >= 0.99f) return liveTints
    val maxAlpha = resolveStaticFallbackGlassMaxAlpha(isDark = isDark)
    if (!tintColor.isSpecified && liveTints.primaryFill.alpha < 0.15f) {
        return liveTints.copy(
            primaryFill = DynamicGlassTint.resolveStaticFallbackFill(isDarkSurface = isDark),
        )
    }
    if (liveTints.primaryFill.alpha <= maxAlpha) return liveTints
    return liveTints.copy(
        primaryFill = liveTints.primaryFill.copy(alpha = maxAlpha),
    )
}
