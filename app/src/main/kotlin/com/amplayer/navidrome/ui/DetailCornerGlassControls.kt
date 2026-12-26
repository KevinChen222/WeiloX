package com.amplayer.navidrome.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.physics.drawLiquidInteractiveHighlight
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsPresets
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuTriggerBloomState
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * Shared geometry and optical parameters for floating Liquid Glass corner controls on
 * [AlbumDetailScreen] and [ArtistDetailScreen], calibrated to the `44dp` back circle and
 * `104×44dp` two-action capsule proportions.
 */
internal object DetailCornerChromeMetrics {
    val ControlHeight: Dp = AmTopChromeMetrics.ControlRowHeight
    val PillSlotWidth: Dp = 52.dp
    val HorizontalPadding: Dp = 20.dp
    val TopOffset: Dp = AmTopChromeMetrics.TopOffset
    val TopBarCenterOffsetFromStatusBar: Dp = TopOffset + ControlHeight / 2

    val BackIconSize: Dp = 23.dp
    val BackIconOffsetX: Dp = (-1).dp
    val MoreIconSize: Dp = 22.dp
    val MoreIconOffsetX: Dp = 1.dp

    val BlurRadius: Dp = LiquidOpticsPresets.Default.buttonDefault.blurRadius
    val RefractionHeight: Dp = LiquidOpticsPresets.Default.buttonDefault.refractionHeight
    val RefractionAmount: Dp = LiquidOpticsPresets.Default.buttonDefault.refractionAmount

    const val MODE_TRANSITION_DURATION_MS: Int = 180
}

/**
 * Polarity regime for floating detail-screen corner Liquid Glass controls.
 */
@Immutable
internal enum class DetailCornerGlassMode {
    /** Smoked translucent crystal glass over dark cover backdrops, dark canvases, or hero photography. */
    DARK_TRANSLUCENT,

    /** Airy frosted translucent crystal glass over light cover backdrops or Light-theme canvases. */
    LIGHT_TRANSLUCENT,
}

/**
 * Unified optical fill, fallback, shadow, and foreground tint specification shared by both the
 * top-left circular back button and top-right two-action capsule across Album and Artist detail
 * screens.
 */
@Immutable
internal data class DetailCornerGlassSpec(
    val mode: DetailCornerGlassMode,
    val isLightSurface: Boolean,
    val lightSurfaceWeight: Float,
    val primaryFill: Color,
    val secondaryScrim: Color,
    val fallbackPrimaryFill: Color,
    val fallbackSecondaryScrim: Color,
    val iconTint: Color,
    val pressIndicationTint: Color,
    val pressIndicationAlpha: Float,
    val shadowRestAlpha: Float,
    val shadowPeakAlpha: Float,
    val liveBackdropTransmission: Float,
    val fallbackBackdropTransmission: Float,
)

private val DEFAULT_DARK_CORNER_ANCHOR: Color = Color(0xFF141418)
private val DEFAULT_LIGHT_CORNER_BASE: Color = Color(0xFFF3F3F7)
private val LIGHT_SURFACE_PRIMARY_INK: Color = Color(0xFF0A0A0C)

internal fun resolveDetailCornerGlassMode(isLightSurface: Boolean): DetailCornerGlassMode =
    if (isLightSurface) {
        DetailCornerGlassMode.LIGHT_TRANSLUCENT
    } else {
        DetailCornerGlassMode.DARK_TRANSLUCENT
    }

/**
 * Computes the optical backdrop transmission fraction `(0f..1f]` through a two-layer (`secondaryScrim`
 * underneath `primaryFill`) translucent glass stack.
 */
internal fun computeDetailCornerBackdropTransmission(
    primaryFillAlpha: Float,
    secondaryScrimAlpha: Float,
): Float {
    val p = if (primaryFillAlpha.isFinite()) primaryFillAlpha.coerceIn(0f, 1f) else 0f
    val s = if (secondaryScrimAlpha.isFinite()) secondaryScrimAlpha.coerceIn(0f, 1f) else 0f
    return ((1f - s) * (1f - p)).coerceIn(0f, 1f)
}

/**
 * Resolves the unified transparent Liquid Glass recipe for both Album and Artist detail corner
 * controls:
 * - **Dark / Hero (`isLightSurface = false`)**: derives harmonic smoked-crystal tints via
 *   [DynamicGlassTint] (`ON_ARTWORK_BUTTON`) with a subtle black contrast scrim (`0.22f..0.26f`)
 *   and luminous frosted veil (`~0.18f`), yielding ~`62%–64%` live optical transmission over
 *   scrolling artwork and hero photos while preserving crisp smoked depth over dark/OLED canvases.
 * - **Light (`isLightSurface = true`)**: derives clear frosted-crystal glass via
 *   [DynamicGlassTint] (`CLEAR_CONTROL`) with a single clean fill (`0.40f..0.44f`, never doubled)
 *   harmonized gently with pastel light covers, yielding ~`56%–60%` live optical transmission with
 *   WCAG-verified `#0A0A0C` icon contrast even when dark artwork scrolls directly behind.
 * - **API 29–32 Fallback**: raises opacity modestly while staying genuinely translucent
 *   (`~46%–56%` transmission) so legacy devices never show flat opaque buttons.
 */
internal fun resolveDetailCornerGlassSpec(
    isLightSurface: Boolean,
    palette: LiquidGlassPalette? = null,
    isOverHeroArtwork: Boolean = false,
): DetailCornerGlassSpec {
    val mode = resolveDetailCornerGlassMode(isLightSurface)
    if (!isLightSurface) {
        val effectivePalette = palette ?: LiquidGlassPalette(
            anchorColor = DEFAULT_DARK_CORNER_ANCHOR,
            isAchromatic = true,
        )
        val tokens = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.ON_ARTWORK_BUTTON,
            palette = effectivePalette,
            isDarkSurface = true,
        )
        val scrimFloor = if (isOverHeroArtwork) 0.24f else 0.22f
        val liveScrimAlpha = max(tokens.secondaryFill.alpha, scrimFloor).coerceIn(0.20f, 0.26f)
        val livePrimaryAlpha = (tokens.primaryFill.alpha * 0.92f).coerceIn(0.15f, 0.19f)
        val primaryFill = tokens.primaryFill.copy(alpha = livePrimaryAlpha)
        val secondaryScrim = Color.Black.copy(alpha = liveScrimAlpha)

        val fallbackScrimAlpha = (liveScrimAlpha + 0.10f).coerceIn(0.30f, 0.36f)
        val fallbackSecondaryScrim = Color.Black.copy(alpha = fallbackScrimAlpha)
        val fallbackPrimaryFill = primaryFill

        return DetailCornerGlassSpec(
            mode = mode,
            isLightSurface = false,
            lightSurfaceWeight = 0f,
            primaryFill = primaryFill,
            secondaryScrim = secondaryScrim,
            fallbackPrimaryFill = fallbackPrimaryFill,
            fallbackSecondaryScrim = fallbackSecondaryScrim,
            iconTint = Color.White,
            pressIndicationTint = Color.White,
            pressIndicationAlpha = 0.14f,
            shadowRestAlpha = 0.14f,
            shadowPeakAlpha = 0.24f,
            liveBackdropTransmission = computeDetailCornerBackdropTransmission(
                primaryFillAlpha = primaryFill.alpha,
                secondaryScrimAlpha = secondaryScrim.alpha,
            ),
            fallbackBackdropTransmission = computeDetailCornerBackdropTransmission(
                primaryFillAlpha = fallbackPrimaryFill.alpha,
                secondaryScrimAlpha = fallbackSecondaryScrim.alpha,
            ),
        )
    }

    val tokens = DynamicGlassTint.resolve(
        role = GlassSurfaceRole.CLEAR_CONTROL,
        palette = palette,
        isDarkSurface = false,
    )
    val baseColor = if (palette != null) {
        val blendFraction = if (palette.anchorColor.luminance() >= 0.84f) 0.08f else 0.24f
        lerpColor(DEFAULT_LIGHT_CORNER_BASE, palette.anchorColor, blendFraction)
    } else {
        DEFAULT_LIGHT_CORNER_BASE
    }
    val livePrimaryAlpha = (tokens.primaryFill.alpha + 0.04f).coerceIn(0.40f, 0.44f)
    val primaryFill = baseColor.copy(alpha = livePrimaryAlpha)
    val fallbackPrimaryAlpha = (livePrimaryAlpha + 0.12f).coerceIn(0.52f, 0.56f)
    val fallbackPrimaryFill = baseColor.copy(alpha = fallbackPrimaryAlpha)

    return DetailCornerGlassSpec(
        mode = mode,
        isLightSurface = true,
        lightSurfaceWeight = 1f,
        primaryFill = primaryFill,
        secondaryScrim = Color.Transparent,
        fallbackPrimaryFill = fallbackPrimaryFill,
        fallbackSecondaryScrim = Color.Transparent,
        iconTint = LIGHT_SURFACE_PRIMARY_INK,
        pressIndicationTint = LIGHT_SURFACE_PRIMARY_INK,
        pressIndicationAlpha = 0.10f,
        shadowRestAlpha = 0.10f,
        shadowPeakAlpha = 0.18f,
        liveBackdropTransmission = computeDetailCornerBackdropTransmission(
            primaryFillAlpha = primaryFill.alpha,
            secondaryScrimAlpha = 0f,
        ),
        fallbackBackdropTransmission = computeDetailCornerBackdropTransmission(
            primaryFillAlpha = fallbackPrimaryFill.alpha,
            secondaryScrimAlpha = 0f,
        ),
    )
}

/**
 * Pure frame-exact interpolation between two [DetailCornerGlassSpec] states, evaluated in draw
 * phase so hero-to-canvas light/dark transitions animate smoothly with zero recompositions.
 */
internal fun lerpDetailCornerGlassSpec(
    start: DetailCornerGlassSpec,
    stop: DetailCornerGlassSpec,
    fraction: Float,
): DetailCornerGlassSpec {
    val t = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 1f
    if (t <= 0.001f) return start
    if (t >= 0.999f) return stop

    val lightWeight = lerp(start.lightSurfaceWeight, stop.lightSurfaceWeight, t).coerceIn(0f, 1f)
    val isLight = lightWeight >= 0.5f
    val primaryFill = lerpColor(start.primaryFill, stop.primaryFill, t)
    val secondaryScrim = lerpColor(start.secondaryScrim, stop.secondaryScrim, t)
    val fallbackPrimaryFill = lerpColor(start.fallbackPrimaryFill, stop.fallbackPrimaryFill, t)
    val fallbackSecondaryScrim = lerpColor(start.fallbackSecondaryScrim, stop.fallbackSecondaryScrim, t)

    return DetailCornerGlassSpec(
        mode = if (isLight) DetailCornerGlassMode.LIGHT_TRANSLUCENT else DetailCornerGlassMode.DARK_TRANSLUCENT,
        isLightSurface = isLight,
        lightSurfaceWeight = lightWeight,
        primaryFill = primaryFill,
        secondaryScrim = secondaryScrim,
        fallbackPrimaryFill = fallbackPrimaryFill,
        fallbackSecondaryScrim = fallbackSecondaryScrim,
        iconTint = lerpColor(start.iconTint, stop.iconTint, t),
        pressIndicationTint = lerpColor(start.pressIndicationTint, stop.pressIndicationTint, t),
        pressIndicationAlpha = lerp(start.pressIndicationAlpha, stop.pressIndicationAlpha, t),
        shadowRestAlpha = lerp(start.shadowRestAlpha, stop.shadowRestAlpha, t),
        shadowPeakAlpha = lerp(start.shadowPeakAlpha, stop.shadowPeakAlpha, t),
        liveBackdropTransmission = computeDetailCornerBackdropTransmission(
            primaryFillAlpha = primaryFill.alpha,
            secondaryScrimAlpha = secondaryScrim.alpha,
        ),
        fallbackBackdropTransmission = computeDetailCornerBackdropTransmission(
            primaryFillAlpha = fallbackPrimaryFill.alpha,
            secondaryScrimAlpha = fallbackSecondaryScrim.alpha,
        ),
    )
}

internal fun computeDetailCornerPressHighlightAlpha(
    lightSurfaceWeight: Float,
    boost: Float,
    tuning: LiquidPressHighlightTuning,
): Float {
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val safeBoost = if (boost.isFinite()) boost.coerceIn(0f, 1f) else 0f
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
    return tuning.scaledAlpha(lerp(baseAlpha, peakAlpha, safeBoost))
}

internal fun computeDetailCornerPressHighlightColorAlpha(
    lightSurfaceWeight: Float,
    tuning: LiquidPressHighlightTuning,
): Float {
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    return lerp(
        tuning.backdropHighlightColorAlphaDark,
        tuning.backdropHighlightColorAlphaLight,
        safeLight,
    ).coerceIn(0f, 1f)
}

internal fun computeDetailCornerShadowAlpha(
    spec: DetailCornerGlassSpec,
    boost: Float,
): Float {
    val safeBoost = if (boost.isFinite()) boost.coerceIn(0f, 1f) else 0f
    return lerp(spec.shadowRestAlpha, spec.shadowPeakAlpha, safeBoost).coerceIn(0f, 1f)
}

/**
 * Resolves the continuous Glasmio [LiquidGlassFaceRecipe] for detail corner controls strictly from
 * cover/hero surface polarity ([lightSurfaceWeight], `1f` = light, `0f` = dark) rather than app
 * theme polarity, eliminating Light+Dark milky washout and Dark/OLED+Light muddy darkening.
 */
internal fun resolveDetailCornerFaceRecipe(
    lightSurfaceWeight: Float,
    isOled: Boolean,
): LiquidGlassFaceRecipe {
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val darkFraction = (1f - safeLight).coerceIn(0f, 1f)
    // Full-bleed cover/hero corner controls intentionally cross-fade between LightRegular (over
    // light artwork) and DarkSmall / OledDarkSmall (over dark artwork) regardless of app theme.
    val darkPreset = if (isOled) LiquidGlassFaceRecipe.OledDarkSmall else LiquidGlassFaceRecipe.DarkSmall
    return LiquidGlassFaceRecipe.lerp(
        light = LiquidGlassFaceRecipe.LightRegular,
        dark = darkPreset,
        darkFraction = darkFraction,
    )
}

/**
 * Pure threshold helper determining whether [ArtistDetailScreen]'s floating corner controls are
 * still positioned over the full-bleed 1:1 artist hero photo rather than the system canvas below.
 */
internal fun resolveArtistTopBarIsOverHero(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    heroHeightPx: Float,
    topBarCenterYPx: Float,
): Boolean {
    if (firstVisibleItemIndex != 0) return false
    if (!heroHeightPx.isFinite() || !topBarCenterYPx.isFinite()) return true
    val thresholdPx = (heroHeightPx - topBarCenterYPx).coerceAtLeast(0f)
    return firstVisibleItemScrollOffsetPx.toFloat() < thresholdPx
}

@Stable
private class AnimatedDetailCornerGlassState(
    initialSpec: DetailCornerGlassSpec,
) {
    private var startSpec: DetailCornerGlassSpec = initialSpec
    private var targetSpec: DetailCornerGlassSpec = initialSpec
    private val progressAnim = Animatable(1f)

    suspend fun animateTo(nextSpec: DetailCornerGlassSpec) {
        if (nextSpec == targetSpec) return
        startSpec = currentSpec()
        targetSpec = nextSpec
        progressAnim.snapTo(0f)
        progressAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
        )
    }

    fun currentSpec(): DetailCornerGlassSpec =
        lerpDetailCornerGlassSpec(startSpec, targetSpec, progressAnim.value)
}

@Composable
private fun rememberAnimatedDetailCornerGlassState(
    spec: DetailCornerGlassSpec,
    enabled: Boolean = true,
): AnimatedDetailCornerGlassState {
    val state = remember { AnimatedDetailCornerGlassState(spec) }
    if (enabled) {
        LaunchedEffect(spec) {
            state.animateTo(spec)
        }
    }
    return state
}

private fun DrawScope.drawDetailCornerGlassFill(
    spec: DetailCornerGlassSpec,
    useFallbackFill: Boolean,
) {
    val scrim = if (useFallbackFill) spec.fallbackSecondaryScrim else spec.secondaryScrim
    val fill = if (useFallbackFill) spec.fallbackPrimaryFill else spec.primaryFill
    if (scrim.alpha > 0.001f) {
        drawRect(color = scrim)
    }
    if (fill.alpha > 0.001f) {
        drawRect(color = fill)
    }
}

/**
 * Unified top-bar positioning frame for floating Liquid Glass corner controls on both
 * [AlbumDetailScreen] and [ArtistDetailScreen] (`statusBarsPadding` + `6.dp` top + `20.dp`
 * horizontal padding + `44.dp` control height).
 */
@Composable
internal fun DetailCornerTopBar(
    modifier: Modifier = Modifier, topOffset: Dp = DetailCornerChromeMetrics.TopOffset,
    topChromeAlphaProvider: (() -> Float)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(
                top = topOffset,
                start = DetailCornerChromeMetrics.HorizontalPadding,
                end = DetailCornerChromeMetrics.HorizontalPadding,
            )
            .height(DetailCornerChromeMetrics.ControlHeight)
            .then(
                if (topChromeAlphaProvider != null) {
                    Modifier.graphicsLayer {
                        alpha = topChromeAlphaProvider().coerceIn(0f, 1f)
                    }
                } else {
                    Modifier
                },
            ),
        content = content,
    )
}

/**
 * Unified `44dp` circular Liquid Glass Back (`<`) corner control shared across detail, library,
 * and settings screens. Delegates to [DetailCornerCircleButton] so every circular top-bar action
 * shares identical optical refraction, contour, shadow, and touch deformation physics.
 */
@Composable
internal fun DetailCornerBackButton(
    onClick: () -> Unit,
    spec: DetailCornerGlassSpec,
    iconTint: Color,
    backdrop: LiquidBackdrop?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String = stringResource(R.string.bm_back),
    testTag: String = "detail_back",
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    canSampleBackdrop: (() -> Boolean)? = null,
    liveSpecProvider: (() -> DetailCornerGlassSpec)? = null,
) {
    val fallbackAnimated = rememberAnimatedDetailCornerGlassState(spec, enabled = liveSpecProvider == null)
    val effectiveSpecProvider: () -> DetailCornerGlassSpec = liveSpecProvider ?: fallbackAnimated::currentSpec
    val syncIconWithSpec = liveSpecProvider != null || iconTint == spec.iconTint
    DetailCornerCircleButton(
        onClick = onClick,
        spec = spec,
        backdrop = backdrop,
        contentDescription = contentDescription,
        testTag = testTag,
        modifier = modifier,
        enabled = enabled,
        glassTier = glassTier,
        canSampleBackdrop = canSampleBackdrop,
        liveSpecProvider = effectiveSpecProvider,
    ) {
        DrawPhaseTintedVectorIcon(
            vector = WeiloMochiIcons.chevronBack(),
            tintProvider = {
                val baseTint = if (syncIconWithSpec) effectiveSpecProvider().iconTint else iconTint
                if (enabled) baseTint else baseTint.copy(alpha = 0.38f)
            },
            modifier = Modifier
                .offset(x = DetailCornerChromeMetrics.BackIconOffsetX)
                .size(DetailCornerChromeMetrics.BackIconSize),
        )
    }
}

@Composable
internal fun DetailCornerCircleButton(
    onClick: () -> Unit,
    spec: DetailCornerGlassSpec,
    backdrop: LiquidBackdrop?,
    contentDescription: String,
    testTag: String,
    modifier: Modifier = Modifier,
    size: Dp = DetailCornerChromeMetrics.ControlHeight,
    enabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    canSampleBackdrop: (() -> Boolean)? = null,
    liveSpecProvider: (() -> DetailCornerGlassSpec)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val glassEnv = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val pressHighlightTuning = tuning.pressHighlight
    val optics = tuning.optics
    val buttonOptics = optics.buttonDefault
    val buttonState = rememberLiquidButtonState()
    val animatedGlass = rememberAnimatedDetailCornerGlassState(spec, enabled = liveSpecProvider == null)
    val lensSupported = remember { isLiquidGlassLensSupportedShape(CircleShape) }
    val currentCanSample by rememberUpdatedState(canSampleBackdrop)
    val currentLiveSpecProvider by rememberUpdatedState(liveSpecProvider)
    val resolveLiveSpec: () -> DetailCornerGlassSpec = { currentLiveSpecProvider?.invoke() ?: animatedGlass.currentSpec() }

    Box(
        modifier = modifier
            .size(size)
            .previewChromeCapsuleOccluder(zone = PreviewChromeOccluderZone.TOP_CAPSULE)
            .testTag(testTag)
            .liquidButtonGesture(
                state = buttonState,
                enabled = enabled,
                allowVerticalScrollYield = false,
                role = Role.Button,
                contentDescription = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidBackdropSurface(
                    backdrop = backdrop,
                    shape = { CircleShape },
                    glassTier = glassTier,
                    effects = { _ ->
                        if (currentCanSample?.invoke() == false) {
                            LiquidBackdropEffects.Disabled
                        } else {
                            val liveSpec = resolveLiveSpec()
                            val pressBoost = buttonState.pressProgress.coerceIn(0f, 1.15f)
                            LiquidBackdropEffects(
                                blurRadiusPx = buttonOptics.blurRadius.toPx(),
                                refractionHeightPx = buttonOptics.refractionHeight.toPx() *
                                    (1f + pressBoost * optics.buttonPressRefractionHeightBoost),
                                refractionAmountPx = buttonOptics.refractionAmount.toPx() *
                                    (1f + pressBoost * optics.buttonPressRefractionAmountBoost),
                                depthEffect = buttonOptics.depthEffect,
                                chromaticAberration = buttonOptics.chromaticAberration,
                                applyVibrancy = buttonOptics.vibrancy,
                                faceRecipe = resolveDetailCornerFaceRecipe(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    isOled = glassEnv.isOled,
                                ),
                            )
                        }
                    },
                    highlight = {
                        if (!lensSupported || currentCanSample?.invoke() == false) {
                            null
                        } else {
                            val liveSpec = resolveLiveSpec()
                            val boost = buttonState.pressProgress.coerceIn(0f, 1f)
                            val delta = buttonState.dragDelta
                            val dragMag = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                            val targetAngle = if (dragMag > 4f) {
                                Math.toDegrees(atan2(delta.y.toDouble(), delta.x.toDouble())).toFloat()
                            } else {
                                45f
                            }
                            LiquidBackdropHighlight(
                                width = lerp(0.65f, 1.45f, boost).dp,
                                blurRadius = lerp(0.6f, 1.4f, boost).dp,
                                alpha = computeDetailCornerPressHighlightAlpha(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    boost = boost,
                                    tuning = pressHighlightTuning,
                                ),
                                color = Color.White.copy(
                                    alpha = computeDetailCornerPressHighlightColorAlpha(
                                        lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                        tuning = pressHighlightTuning,
                                    ),
                                ),
                                angle = targetAngle,
                                falloff = 1.15f,
                            )
                        }
                    },
                    shadow = {
                        val liveSpec = resolveLiveSpec()
                        val boost = buttonState.pressProgress.coerceIn(0f, 1f)
                        LiquidBackdropShadow(
                            radius = lerp(8f, 14f, boost).dp,
                            color = Color.Black.copy(
                                alpha = computeDetailCornerShadowAlpha(
                                    spec = liveSpec,
                                    boost = boost,
                                ),
                            ),
                            alpha = 1f,
                        )
                    },
                    canSampleBackdrop = { currentCanSample?.invoke() != false },
                    layerBlock = {
                        val def = buttonState.currentDeformation(this.size, density, reducedMotion)
                        translationX = def.translationX
                        translationY = def.translationY
                        scaleX = def.scaleX
                        scaleY = def.scaleY
                        transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                    },
                    onDrawSurface = {
                        drawDetailCornerGlassFill(spec = resolveLiveSpec(), useFallbackFill = false)
                    },
                    onDrawFront = {
                        val liveSpec = resolveLiveSpec()
                        val def = buttonState.currentDeformation(this.size, density, reducedMotion)
                        drawDualContrastGlassContour(
                            shape = CircleShape,
                            isLightSurface = liveSpec.isLightSurface,
                            edgeBoost = def.edgeBoost,
                            tuning = pressHighlightTuning,
                            lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                        )
                        drawLiquidInteractiveHighlight(
                            deformation = def,
                            shape = CircleShape,
                            highlightColor = Color.White,
                            isLightSurface = liveSpec.isLightSurface,
                            tuning = pressHighlightTuning,
                            lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                        )
                    },
                    fallback = {
                        this
                            .graphicsLayer {
                                val def = buttonState.currentDeformation(this.size, density, reducedMotion)
                                translationX = def.translationX
                                translationY = def.translationY
                                scaleX = def.scaleX
                                scaleY = def.scaleY
                                transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                            }
                            .clip(CircleShape)
                            .drawWithContent {
                                val liveSpec = resolveLiveSpec()
                                val def = buttonState.currentDeformation(this.size, density, reducedMotion)
                                drawDetailCornerGlassFill(spec = liveSpec, useFallbackFill = true)
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = CircleShape,
                                    isLightSurface = liveSpec.isLightSurface,
                                    edgeBoost = def.edgeBoost,
                                    tuning = pressHighlightTuning,
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                                )
                                drawLiquidInteractiveHighlight(
                                    deformation = def,
                                    shape = CircleShape,
                                    highlightColor = Color.White,
                                    isLightSurface = liveSpec.isLightSurface,
                                    tuning = pressHighlightTuning,
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                )
                            }
                    },
                ),
        )

        Box(
            modifier = Modifier.graphicsLayer {
                val def = buttonState.currentDeformation(this.size, density, reducedMotion)
                translationX = def.contentOffsetX
                translationY = def.contentOffsetY
                val subtleScale = (1f + (def.scaleX + def.scaleY - 2f) * 0.10f).coerceIn(0.985f, 1.025f)
                scaleX = subtleScale
                scaleY = subtleScale
            },
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/**
 * Unified `44dp` circular Liquid Glass overflow (`•••`) menu trigger shared by
 * [PlaylistDetailScreen] and [PodcastDetailScreen], with identical
 * [DetailCornerGlassSpec] optics and Liquid Menu trigger bloom handoff.
 */
@Composable
internal fun DetailCornerMoreButton(
    spec: DetailCornerGlassSpec,
    iconTint: Color,
    backdrop: LiquidBackdrop?,
    anchorId: String,
    contentDescription: String,
    testTag: String,
    onOpenMenu: (Float, Rect) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    canSampleBackdrop: (() -> Boolean)? = null,
    liveSpecProvider: (() -> DetailCornerGlassSpec)? = null,
) {
    val fallbackAnimated = rememberAnimatedDetailCornerGlassState(spec, enabled = liveSpecProvider == null)
    val effectiveSpecProvider: () -> DetailCornerGlassSpec = liveSpecProvider ?: fallbackAnimated::currentSpec
    val syncIconWithSpec = liveSpecProvider != null || iconTint == spec.iconTint
    DetailCornerMenuGlassSurface(
        spec = spec,
        backdrop = backdrop,
        shape = CircleShape,
        anchorId = anchorId,
        contentDescription = contentDescription,
        testTag = testTag,
        onOpenMenu = onOpenMenu,
        enabled = enabled,
        glassTier = glassTier,
        canSampleBackdrop = canSampleBackdrop,
        liveSpecProvider = effectiveSpecProvider,
        modifier = modifier.size(DetailCornerChromeMetrics.ControlHeight),
    ) {
        DrawPhaseTintedVectorIcon(
            vector = AmIcons.MoreHorizontal,
            tintProvider = { if (syncIconWithSpec) effectiveSpecProvider().iconTint else iconTint },
            modifier = Modifier.size(DetailCornerChromeMetrics.MoreIconSize),
        )
    }
}

/**
 * Unified `44dp` capsule Liquid Glass top-bar pill button (e.g. `来源管理`) matching
 * [DetailCornerBackButton]'s exact optical glass, contour, shadow, and interactive press physics.
 */
@Composable
internal fun DetailCornerPillButton(
    onClick: () -> Unit,
    spec: DetailCornerGlassSpec,
    backdrop: LiquidBackdrop?,
    contentDescription: String,
    testTag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    canSampleBackdrop: (() -> Boolean)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val glassEnv = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val pressHighlightTuning = tuning.pressHighlight
    val optics = tuning.optics
    val buttonOptics = optics.buttonDefault
    val buttonState = rememberLiquidButtonState()
    val animatedGlass = rememberAnimatedDetailCornerGlassState(spec)
    val lensSupported = remember { isLiquidGlassLensSupportedShape(ContinuousCapsule) }
    val currentCanSample by rememberUpdatedState(canSampleBackdrop)

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = DetailCornerChromeMetrics.ControlHeight)
            .height(DetailCornerChromeMetrics.ControlHeight)
            .previewChromeCapsuleOccluder(zone = PreviewChromeOccluderZone.TOP_CAPSULE)
            .testTag(testTag)
            .liquidButtonGesture(
                state = buttonState,
                enabled = enabled,
                allowVerticalScrollYield = false,
                role = Role.Button,
                contentDescription = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidBackdropSurface(
                    backdrop = backdrop,
                    shape = { ContinuousCapsule },
                    glassTier = glassTier,
                    effects = { _ ->
                        if (currentCanSample?.invoke() == false) {
                            LiquidBackdropEffects.Disabled
                        } else {
                            val liveSpec = animatedGlass.currentSpec()
                            val pressBoost = buttonState.pressProgress.coerceIn(0f, 1.15f)
                            LiquidBackdropEffects(
                                blurRadiusPx = buttonOptics.blurRadius.toPx(),
                                refractionHeightPx = buttonOptics.refractionHeight.toPx() *
                                    (1f + pressBoost * optics.buttonPressRefractionHeightBoost),
                                refractionAmountPx = buttonOptics.refractionAmount.toPx() *
                                    (1f + pressBoost * optics.buttonPressRefractionAmountBoost),
                                depthEffect = buttonOptics.depthEffect,
                                chromaticAberration = buttonOptics.chromaticAberration,
                                applyVibrancy = buttonOptics.vibrancy,
                                faceRecipe = resolveDetailCornerFaceRecipe(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    isOled = glassEnv.isOled,
                                ),
                            )
                        }
                    },
                    highlight = {
                        if (!lensSupported || currentCanSample?.invoke() == false) {
                            null
                        } else {
                            val liveSpec = animatedGlass.currentSpec()
                            val boost = buttonState.pressProgress.coerceIn(0f, 1f)
                            val delta = buttonState.dragDelta
                            val dragMag = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                            val targetAngle = if (dragMag > 4f) {
                                Math.toDegrees(atan2(delta.y.toDouble(), delta.x.toDouble())).toFloat()
                            } else {
                                45f
                            }
                            LiquidBackdropHighlight(
                                width = lerp(0.65f, 1.45f, boost).dp,
                                blurRadius = lerp(0.6f, 1.4f, boost).dp,
                                alpha = computeDetailCornerPressHighlightAlpha(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    boost = boost,
                                    tuning = pressHighlightTuning,
                                ),
                                color = Color.White.copy(
                                    alpha = computeDetailCornerPressHighlightColorAlpha(
                                        lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                        tuning = pressHighlightTuning,
                                    ),
                                ),
                                angle = targetAngle,
                                falloff = 1.15f,
                            )
                        }
                    },
                    shadow = {
                        val liveSpec = animatedGlass.currentSpec()
                        val boost = buttonState.pressProgress.coerceIn(0f, 1f)
                        LiquidBackdropShadow(
                            radius = lerp(8f, 14f, boost).dp,
                            color = Color.Black.copy(
                                alpha = computeDetailCornerShadowAlpha(
                                    spec = liveSpec,
                                    boost = boost,
                                ),
                            ),
                            alpha = 1f,
                        )
                    },
                    canSampleBackdrop = { currentCanSample?.invoke() != false },
                    layerBlock = {
                        val def = buttonState.currentDeformation(size, density, reducedMotion)
                        translationX = def.translationX
                        translationY = def.translationY
                        scaleX = def.scaleX
                        scaleY = def.scaleY
                        transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                    },
                    onDrawSurface = {
                        val liveSpec = animatedGlass.currentSpec()
                        drawDetailCornerGlassFill(
                            spec = liveSpec,
                            useFallbackFill = false,
                        )
                    },
                    onDrawFront = {
                        val liveSpec = animatedGlass.currentSpec()
                        val def = buttonState.currentDeformation(size, density, reducedMotion)
                        drawDualContrastGlassContour(
                            shape = ContinuousCapsule,
                            isLightSurface = liveSpec.isLightSurface,
                            edgeBoost = def.edgeBoost,
                            tuning = pressHighlightTuning,
                            lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                        )
                        drawLiquidInteractiveHighlight(
                            deformation = def,
                            shape = ContinuousCapsule,
                            highlightColor = Color.White,
                            isLightSurface = liveSpec.isLightSurface,
                            tuning = pressHighlightTuning,
                            lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                        )
                    },
                    fallback = {
                        this
                            .graphicsLayer {
                                val def = buttonState.currentDeformation(size, density, reducedMotion)
                                translationX = def.translationX
                                translationY = def.translationY
                                scaleX = def.scaleX
                                scaleY = def.scaleY
                                transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                            }
                            .clip(ContinuousCapsule)
                            .drawWithContent {
                                val liveSpec = animatedGlass.currentSpec()
                                val def = buttonState.currentDeformation(size, density, reducedMotion)
                                drawDetailCornerGlassFill(
                                    spec = liveSpec,
                                    useFallbackFill = true,
                                )
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = ContinuousCapsule,
                                    isLightSurface = liveSpec.isLightSurface,
                                    edgeBoost = def.edgeBoost,
                                    tuning = pressHighlightTuning,
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                                )
                                drawLiquidInteractiveHighlight(
                                    deformation = def,
                                    shape = ContinuousCapsule,
                                    highlightColor = Color.White,
                                    isLightSurface = liveSpec.isLightSurface,
                                    tuning = pressHighlightTuning,
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                )
                            }
                    },
                ),
        )

        Box(
            modifier = Modifier
                .padding(contentPadding)
                .graphicsLayer {
                    val def = buttonState.currentDeformation(size, density, reducedMotion)
                    translationX = def.contentOffsetX
                    translationY = def.contentOffsetY
                    val subtleScale = (1f + (def.scaleX + def.scaleY - 2f) * 0.10f).coerceIn(0.985f, 1.025f)
                    scaleX = subtleScale
                    scaleY = subtleScale
                },
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/**
 * Unified `44dp` capsule Liquid Glass menu trigger (e.g. `排序` pills on Albums and Songs subpages)
 * sharing [DetailCornerGlassSpec] optics and Liquid Menu bloom handoff with [DetailCornerMoreButton].
 */
@Composable
internal fun DetailCornerMenuPillButton(
    spec: DetailCornerGlassSpec,
    backdrop: LiquidBackdrop?,
    anchorId: String,
    contentDescription: String,
    testTag: String,
    onOpenMenu: (Float, Rect) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp),
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    canSampleBackdrop: (() -> Boolean)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    DetailCornerMenuGlassSurface(
        spec = spec,
        backdrop = backdrop,
        shape = ContinuousCapsule,
        anchorId = anchorId,
        contentDescription = contentDescription,
        testTag = testTag,
        onOpenMenu = onOpenMenu,
        enabled = enabled,
        glassTier = glassTier,
        canSampleBackdrop = canSampleBackdrop,
        modifier = modifier
            .defaultMinSize(minHeight = DetailCornerChromeMetrics.ControlHeight)
            .height(DetailCornerChromeMetrics.ControlHeight),
    ) {
        Box(
            modifier = Modifier.padding(contentPadding),
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

@Composable
private fun DetailCornerMenuGlassSurface(
    spec: DetailCornerGlassSpec,
    backdrop: LiquidBackdrop?,
    shape: Shape,
    anchorId: String,
    contentDescription: String,
    testTag: String,
    onOpenMenu: (Float, Rect) -> Unit,
    enabled: Boolean,
    glassTier: LiquidGlassTier,
    canSampleBackdrop: (() -> Boolean)?,
    modifier: Modifier = Modifier,
    liveSpecProvider: (() -> DetailCornerGlassSpec)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val dragSession = LocalLiquidMenuDragSession.current
    val glassEnv = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val pressHighlightTuning = tuning.pressHighlight
    val buttonOptics = tuning.optics.buttonDefault
    val animatedGlass = rememberAnimatedDetailCornerGlassState(spec, enabled = liveSpecProvider == null)
    val lensSupported = remember(shape) { isLiquidGlassLensSupportedShape(shape) }
    val currentCanSample by rememberUpdatedState(canSampleBackdrop)
    val currentLiveSpecProvider by rememberUpdatedState(liveSpecProvider)
    val resolveLiveSpec: () -> DetailCornerGlassSpec = { currentLiveSpecProvider?.invoke() ?: animatedGlass.currentSpec() }

    Box(
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.TOP_CAPSULE,
                alphaProvider = { dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f },
            )
            .testTag(testTag)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .graphicsLayer {
                val sourceAlpha = dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f
                alpha = (if (enabled) 1f else 0.45f) * sourceAlpha
            }
            .amContextMenuAnchorTrigger(
                onTap = null,
                enabled = enabled,
                isInScrollableContainer = false,
                bloomShape = shape,
                anchorId = anchorId,
                onOpenMenuLabel = contentDescription,
                onOpenMenu = onOpenMenu,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidBackdropSurface(
                    backdrop = backdrop,
                    shape = { shape },
                    glassTier = glassTier,
                    effects = { _ ->
                        val isFullyHidden =
                            (dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f) <= 0.001f
                        if (isFullyHidden || currentCanSample?.invoke() == false) {
                            LiquidBackdropEffects.Disabled
                        } else {
                            val liveSpec = resolveLiveSpec()
                            LiquidBackdropEffects(
                                blurRadiusPx = buttonOptics.blurRadius.toPx(),
                                refractionHeightPx = buttonOptics.refractionHeight.toPx(),
                                refractionAmountPx = buttonOptics.refractionAmount.toPx(),
                                depthEffect = buttonOptics.depthEffect,
                                chromaticAberration = buttonOptics.chromaticAberration,
                                applyVibrancy = buttonOptics.vibrancy,
                                faceRecipe = resolveDetailCornerFaceRecipe(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    isOled = glassEnv.isOled,
                                ),
                            )
                        }
                    },
                    highlight = {
                        val isFullyHidden =
                            (dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f) <= 0.001f
                        if (isFullyHidden || !lensSupported || currentCanSample?.invoke() == false) {
                            null
                        } else {
                            val liveSpec = resolveLiveSpec()
                            LiquidBackdropHighlight(
                                width = 0.65.dp,
                                blurRadius = 0.6.dp,
                                alpha = computeDetailCornerPressHighlightAlpha(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    boost = 0f,
                                    tuning = pressHighlightTuning,
                                ),
                                color = Color.White.copy(
                                    alpha = computeDetailCornerPressHighlightColorAlpha(
                                        lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                        tuning = pressHighlightTuning,
                                    ),
                                ),
                                angle = 45f,
                                falloff = 1.15f,
                            )
                        }
                    },
                    shadow = {
                        val sourceAlpha = dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f
                        if (sourceAlpha < 0.999f) {
                            return@liquidBackdropSurface null
                        }
                        val liveSpec = resolveLiveSpec()
                        LiquidBackdropShadow(
                            radius = 8.dp,
                            color = Color.Black.copy(
                                alpha = computeDetailCornerShadowAlpha(
                                    spec = liveSpec,
                                    boost = 0f,
                                ),
                            ),
                            alpha = 1f,
                        )
                    },
                    canSampleBackdrop = {
                        currentCanSample?.invoke() != false &&
                            (dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f) > 0.001f
                    },
                    onDrawSurface = {
                        drawDetailCornerGlassFill(spec = resolveLiveSpec(), useFallbackFill = false)
                    },
                    onDrawFront = {
                        val liveSpec = resolveLiveSpec()
                        drawDualContrastGlassContour(
                            shape = shape,
                            isLightSurface = liveSpec.isLightSurface,
                            edgeBoost = 0f,
                            tuning = pressHighlightTuning,
                            lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                        )
                    },
                    fallback = {
                        this
                            .clip(shape)
                            .drawWithContent {
                                val liveSpec = resolveLiveSpec()
                                drawDetailCornerGlassFill(spec = liveSpec, useFallbackFill = true)
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = shape,
                                    isLightSurface = liveSpec.isLightSurface,
                                    edgeBoost = 0f,
                                    tuning = pressHighlightTuning,
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                                )
                            }
                    },
                ),
        )
        content()
    }
}

/**
 * Unified `104×44dp` merged two-action Liquid Glass capsule (`[PrimaryAction | •••]`) shared by
 * [AlbumDetailScreen] (`[Share | •••]`) and [ArtistDetailScreen] (`[☆ | •••]`).
 *
 * Uses the exact same [DetailCornerGlassSpec], optical refraction recipe, dual-contrast specular
 * rim, draw-phase light/dark interpolation, `canSampleBackdrop` transition gating, and API 29–32
 * translucent fallback as [DetailCornerBackButton], plus 4-layer liquid fingertip bloom and
 * anchor handoff to the Liquid Context Menu.
 */
@Composable
internal fun DetailCornerActionCapsule(
    spec: DetailCornerGlassSpec,
    backdrop: LiquidBackdrop?,
    primaryActionContentDescription: String,
    primaryActionTestTag: String,
    onPrimaryActionClick: () -> Unit,
    moreAnchorId: String,
    moreTestTag: String,
    moreIconTint: Color,
    onOpenMoreMenu: (Rect) -> Unit,
    modifier: Modifier = Modifier,
    primaryActionEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    canSampleBackdrop: (() -> Boolean)? = null,
    liveSpecProvider: (() -> DetailCornerGlassSpec)? = null,
    primaryActionIcon: @Composable BoxScope.() -> Unit,
) {
    val moreBloomState = rememberLiquidMenuTriggerBloomState()
    val dragSession = LocalLiquidMenuDragSession.current
    val glassEnv = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val pressHighlightTuning = tuning.pressHighlight
    val buttonOptics = tuning.optics.buttonDefault
    val capsuleLensSupported = remember { isLiquidGlassLensSupportedShape(ContinuousCapsule) }
    val animatedGlass = rememberAnimatedDetailCornerGlassState(spec, enabled = liveSpecProvider == null)
    val currentCanSample by rememberUpdatedState(canSampleBackdrop)
    val currentLiveSpecProvider by rememberUpdatedState(liveSpecProvider)
    val resolveLiveSpec: () -> DetailCornerGlassSpec = { currentLiveSpecProvider?.invoke() ?: animatedGlass.currentSpec() }
    val syncMoreIconWithSpec = liveSpecProvider != null || moreIconTint == spec.iconTint
    var capsuleBoundsInRoot by remember { mutableStateOf<Rect?>(null) }

    val primaryInteraction = remember { MutableInteractionSource() }
    val isPrimaryPressed by primaryInteraction.collectIsPressedAsState()
    val primaryPressAnim = remember { Animatable(0f) }
    LaunchedEffect(isPrimaryPressed) {
        primaryPressAnim.animateTo(
            targetValue = if (isPrimaryPressed) 1f else 0f,
            animationSpec = spring(
                dampingRatio = if (isPrimaryPressed) 0.78f else 0.72f,
                stiffness = if (isPrimaryPressed) 780f else 360f,
            ),
        )
    }

    val pillIndication = amTrackRowPressIndication(
        tint = spec.pressIndicationTint,
        alpha = spec.pressIndicationAlpha,
    )

    Row(
        modifier = modifier
            .height(DetailCornerChromeMetrics.ControlHeight)
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.TOP_CAPSULE,
                alphaProvider = { dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f },
            )
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    capsuleBoundsInRoot = coords.boundsInRoot()
                }
            }
            .graphicsLayer {
                val sourceAlpha = dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f
                val isHandedOff = sourceAlpha < 0.999f
                if (isHandedOff) {
                    scaleX = 1f
                    scaleY = 1f
                    alpha = sourceAlpha
                } else {
                    val moreLift = lerp(1f, 1.07f, moreBloomState.pressProgress.coerceIn(0f, 1f))
                    val primaryLift = lerp(1f, 1.035f, primaryPressAnim.value.coerceIn(0f, 1f))
                    val lift = max(moreLift, primaryLift)
                    scaleX = lift
                    scaleY = lift
                    alpha = 1f
                }
            }
            .liquidBackdropSurface(
                backdrop = backdrop,
                shape = { ContinuousCapsule },
                glassTier = glassTier,
                effects = { _ ->
                    val isFullyHidden =
                        (dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f) <= 0.001f
                    if (isFullyHidden || currentCanSample?.invoke() == false) {
                        LiquidBackdropEffects.Disabled
                    } else {
                        val liveSpec = resolveLiveSpec()
                        LiquidBackdropEffects(
                            blurRadiusPx = buttonOptics.blurRadius.toPx(),
                            refractionHeightPx = buttonOptics.refractionHeight.toPx(),
                            refractionAmountPx = buttonOptics.refractionAmount.toPx(),
                            depthEffect = buttonOptics.depthEffect,
                            chromaticAberration = buttonOptics.chromaticAberration,
                            applyVibrancy = buttonOptics.vibrancy,
                            faceRecipe = resolveDetailCornerFaceRecipe(
                                lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                isOled = glassEnv.isOled,
                            ),
                        )
                    }
                },
                highlight = {
                    val sourceAlpha = dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f
                    if (
                        sourceAlpha <= 0.001f ||
                        !capsuleLensSupported ||
                        currentCanSample?.invoke() == false
                    ) {
                        null
                    } else {
                        val liveSpec = resolveLiveSpec()
                        val boost = if (sourceAlpha < 0.999f) {
                            0f
                        } else {
                            max(
                                moreBloomState.pressProgress.coerceIn(0f, 1f),
                                primaryPressAnim.value.coerceIn(0f, 1f) * 0.65f,
                            )
                        }
                        LiquidBackdropHighlight(
                            width = lerp(0.65f, 1.45f, boost).dp,
                            blurRadius = lerp(0.6f, 1.4f, boost).dp,
                            alpha = computeDetailCornerPressHighlightAlpha(
                                lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                boost = boost,
                                tuning = pressHighlightTuning,
                            ),
                            color = Color.White.copy(
                                alpha = computeDetailCornerPressHighlightColorAlpha(
                                    lightSurfaceWeight = liveSpec.lightSurfaceWeight,
                                    tuning = pressHighlightTuning,
                                ),
                            ),
                            angle = 45f,
                            falloff = 1.15f,
                        )
                    }
                },
                shadow = {
                    val sourceAlpha = dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f
                    if (sourceAlpha < 0.999f) {
                        return@liquidBackdropSurface null
                    }
                    val liveSpec = resolveLiveSpec()
                    val boost = max(
                        moreBloomState.pressProgress.coerceIn(0f, 1f),
                        primaryPressAnim.value.coerceIn(0f, 1f) * 0.65f,
                    )
                    LiquidBackdropShadow(
                        radius = lerp(8f, 14f, boost).dp,
                        color = Color.Black.copy(
                            alpha = computeDetailCornerShadowAlpha(
                                spec = liveSpec,
                                boost = boost,
                            ),
                        ),
                        alpha = 1f,
                    )
                },
                canSampleBackdrop = {
                    currentCanSample?.invoke() != false &&
                        (dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f) > 0.001f
                },
                onDrawSurface = {
                    drawDetailCornerGlassFill(spec = resolveLiveSpec(), useFallbackFill = false)
                },
                onDrawFront = {
                    val liveSpec = resolveLiveSpec()
                    val isHandedOff =
                        (dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f) < 0.999f
                    val edgeBoost = if (isHandedOff) {
                        0f
                    } else {
                        max(
                            moreBloomState.pressProgress.coerceIn(0f, 1f),
                            primaryPressAnim.value.coerceIn(0f, 1f) * 0.65f,
                        )
                    }
                    drawDualContrastGlassContour(
                        shape = ContinuousCapsule,
                        isLightSurface = liveSpec.isLightSurface,
                        edgeBoost = edgeBoost,
                        tuning = pressHighlightTuning,
                        lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                    )
                },
                fallback = {
                    this
                        .clip(ContinuousCapsule)
                        .drawWithContent {
                            val liveSpec = resolveLiveSpec()
                            val isHandedOff =
                                (dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f) < 0.999f
                            drawDetailCornerGlassFill(spec = liveSpec, useFallbackFill = true)
                            drawContent()
                            val edgeBoost = if (isHandedOff) {
                                0f
                            } else {
                                max(
                                    moreBloomState.pressProgress.coerceIn(0f, 1f),
                                    primaryPressAnim.value.coerceIn(0f, 1f) * 0.65f,
                                )
                            }
                            drawDualContrastGlassContour(
                                shape = ContinuousCapsule,
                                isLightSurface = liveSpec.isLightSurface,
                                edgeBoost = edgeBoost,
                                tuning = pressHighlightTuning,
                                lightSurfaceWeight = liveSpec.lightSurfaceWeight, backdropDarkness = 0f,
                            )
                        }
                },
            )
            .drawWithContent {
                val isHandedOff =
                    (dragSession?.triggerVisibilityAlpha(moreAnchorId) ?: 1f) < 0.999f
                drawContent()
                val moreGlow = if (isHandedOff) 0f else moreBloomState.glowProgress
                val primaryGlow = if (isHandedOff) 0f else primaryPressAnim.value * 0.55f
                val activeGlow = max(moreGlow, primaryGlow)
                if (activeGlow > 0.004f) {
                    val clampedGlow = activeGlow.coerceIn(0f, 1f)
                    val outline = ContinuousCapsule.createOutline(size, layoutDirection, this)
                    val useMoreBloom = moreGlow >= primaryGlow
                    val bloomCenter = if (useMoreBloom) {
                        val touchLocal = moreBloomState.touchLocalOffset
                        val halfW = size.width * 0.5f
                        if (
                            touchLocal != Offset.Unspecified &&
                            touchLocal.x.isFinite() &&
                            touchLocal.y.isFinite()
                        ) {
                            Offset(
                                x = (halfW + touchLocal.x.coerceIn(0f, halfW)).coerceIn(0f, size.width),
                                y = touchLocal.y.coerceIn(0f, size.height),
                            )
                        } else {
                            Offset(size.width * 0.75f, size.height * 0.5f)
                        }
                    } else {
                        Offset(size.width * 0.25f, size.height * 0.5f)
                    }
                    val dissipation = if (useMoreBloom) {
                        moreBloomState.dissipationProgress.coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    drawDetailCornerCapsuleBloom(
                        outline = outline,
                        bloomCenter = bloomCenter,
                        clampedGlow = clampedGlow,
                        dissipation = dissipation,
                        pressHighlightTuning = pressHighlightTuning,
                    )
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(
                    width = DetailCornerChromeMetrics.PillSlotWidth,
                    height = DetailCornerChromeMetrics.ControlHeight,
                )
                .testTag(primaryActionTestTag)
                .semantics { contentDescription = primaryActionContentDescription }
                .clip(ContinuousCapsule)
                .clickable(
                    enabled = primaryActionEnabled,
                    interactionSource = primaryInteraction,
                    indication = pillIndication,
                    role = Role.Button,
                    onClick = onPrimaryActionClick,
                ),
            contentAlignment = Alignment.Center,
            content = primaryActionIcon,
        )

        val moreDesc = stringResource(R.string.bm_more)
        Box(
            modifier = Modifier
                .size(
                    width = DetailCornerChromeMetrics.PillSlotWidth,
                    height = DetailCornerChromeMetrics.ControlHeight,
                )
                .testTag(moreTestTag)
                .semantics {
                    role = Role.Button
                    contentDescription = moreDesc
                }
                .liquidMenuTrigger(
                    isInScrollableContainer = false,
                    bloomShape = ContinuousCapsule,
                    bloomLiftScale = 1.0f,
                    onOpen = onOpenMoreMenu,
                    bloomState = moreBloomState,
                    drawBuiltInBloom = false,
                    anchorId = moreAnchorId,
                    customAnchorBoundsProvider = { capsuleBoundsInRoot },
                ),
            contentAlignment = Alignment.Center,
        ) {
            DrawPhaseTintedVectorIcon(
                vector = AmIcons.MoreHorizontal,
                tintProvider = { if (syncMoreIconWithSpec) resolveLiveSpec().iconTint else moreIconTint },
                modifier = Modifier
                    .offset(x = DetailCornerChromeMetrics.MoreIconOffsetX)
                    .size(DetailCornerChromeMetrics.MoreIconSize),
            )
        }
    }
}

private fun DrawScope.drawDetailCornerCapsuleBloom(
    outline: androidx.compose.ui.graphics.Outline,
    bloomCenter: Offset,
    clampedGlow: Float,
    dissipation: Float,
    pressHighlightTuning: LiquidPressHighlightTuning,
) {
    val haloRadius = minOf(size.minDimension * 0.65f, 34.dp.toPx())
        .coerceAtLeast(18.dp.toPx()) * (1f + 0.55f * dissipation)
    val coreRadius = minOf(size.minDimension * 0.85f, 52.dp.toPx())
        .coerceAtLeast(24.dp.toPx()) * (1f + 1.50f * dissipation)

    val haloAlpha = pressHighlightTuning.scaledAlpha(0.05f * clampedGlow)
    if (haloAlpha > 0.002f) {
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to Color.White.copy(alpha = haloAlpha),
                0.60f to Color.White.copy(alpha = haloAlpha * 0.35f),
                1.0f to Color.Transparent,
                center = bloomCenter,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = bloomCenter,
            blendMode = BlendMode.SrcOver,
        )
    }

    val liftAlpha = pressHighlightTuning.scaledAlpha(0.06f * clampedGlow)
    if (liftAlpha > 0.002f) {
        drawOutline(
            outline = outline,
            color = Color.White.copy(alpha = liftAlpha),
            blendMode = BlendMode.SrcOver,
        )
    }

    val coreAlpha = pressHighlightTuning.scaledAlpha(0.20f * clampedGlow)
    if (coreAlpha > 0.002f) {
        drawOutline(
            outline = outline,
            brush = Brush.radialGradient(
                0.0f to Color.White.copy(alpha = coreAlpha),
                0.48f to Color(0xFFEAF3FF).copy(alpha = coreAlpha * 0.42f),
                1.0f to Color.Transparent,
                center = bloomCenter,
                radius = coreRadius,
            ),
            blendMode = BlendMode.Screen,
        )
    }

    val rimAlpha = pressHighlightTuning.scaledAlpha(0.24f * clampedGlow)
    if (rimAlpha > 0.002f) {
        drawOutline(
            outline = outline,
            color = Color.White.copy(alpha = rimAlpha),
            style = Stroke(width = 0.9.dp.toPx()),
            blendMode = BlendMode.Screen,
        )
    }
}

/**
 * Caps offscreen [LiquidBackdrop] recording height to the top navigation bar + progressive blur
 * margin (`statusBar + TopOffset + ControlRowHeight + BackdropRecordExtraMargin`) on scrollable
 * screens whose backdrop is exclusively sampled by top chrome.
 */
@Composable
internal fun rememberTopChromeBackdropMaxRecordHeightPxProvider(
    extraMargin: Dp = AmTopChromeMetrics.BackdropRecordExtraMargin,
): () -> Int {
    val density = LocalDensity.current
    val statusBarInsets = WindowInsets.statusBars
    return remember(statusBarInsets, density, extraMargin) {
        {
            statusBarInsets.getTop(density) + with(density) {
                AmTopChromeMetrics.backdropMaxRecordContentHeight(extraMargin).roundToPx()
            }
        }
    }
}
