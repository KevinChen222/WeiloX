package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeTopFeatherOccluder
import com.amplayer.navidrome.core.designsystem.motion.AmSheetReboundPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.optics.liquidProgressiveTopBlur
import com.amplayer.navidrome.core.liquidglass.optics.resolveAdaptiveProgressiveTopScrimColor
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.effect.content.mochiBlurReveal
import ui.feice.mochi.effect.mask.MochiSmoothGradient

/**
 * Scroll-driven state for Apple Music's dual-layer zero-reflow Large Title (`34sp Bold`)
 * to Pinned Inline Title (`17sp SemiBold`) collapsing navigation bar.
 *
 * Continuous scroll progress and pull-down overscroll are read strictly through lambdas inside
 * `Modifier.graphicsLayer`, guaranteeing zero layout reflow and zero recompositions while scrolling.
 */
@Stable
class AmLargeTitleCollapseState internal constructor(
    private val isAtTopProvider: () -> Boolean,
    private val currentScrollYPxProvider: () -> Float,
    private val collapseStartPx: Float,
    private val collapseEndPx: Float,
    private val pinThresholdPx: Float,
    private val scope: CoroutineScope,
) {
    private val pullOverscrollAnim = Animatable(0f)

    /**
     * Threshold-derived boolean that flips only once when scrolling across [pinThresholdPx]
     * (`38.dp` by default), triggering the pinned bar's crisp spring fade-in.
     */
    val isPinned: Boolean by derivedStateOf {
        currentScrollYPxProvider() > pinThresholdPx
    }

    /**
     * Lambda returning `[0f, 1f]` alpha for [AmLargeTitleHeader] across `28.dp .. 46.dp`.
     * Read inside `Modifier.graphicsLayer` to avoid recomposing the header during scroll.
     */
    val largeTitleAlpha: () -> Float = {
        val scrollY = currentScrollYPxProvider()
        when {
            scrollY <= collapseStartPx -> 1f
            scrollY >= collapseEndPx -> 0f
            else -> 1f - ((scrollY - collapseStartPx) / (collapseEndPx - collapseStartPx).coerceAtLeast(1f))
        }
    }

    /**
     * Lambda returning current pull-to-stretch overscroll in pixels (positive during downward pull,
     * briefly negative during spring release compression micro-bounce).
     */
    val pullOverscrollPx: () -> Float = { pullOverscrollAnim.value }

    /**
     * Attach via `Modifier.nestedScroll(collapseState.overscrollConnection)` on the parent container
     * of the scrollable list or grid to enable Q-elastic pull-down stretch and spring rebound.
     */
    val overscrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput) {
                if (available.y < 0f && pullOverscrollAnim.value > 0f) {
                    val next = (pullOverscrollAnim.value + available.y).coerceAtLeast(0f)
                    val consumed = next - pullOverscrollAnim.value
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { pullOverscrollAnim.snapTo(next) }
                    return Offset(0f, consumed)
                } else if (pullOverscrollAnim.value < 0f && available.y != 0f) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { pullOverscrollAnim.snapTo(0f) }
                }
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (source == NestedScrollSource.UserInput && available.y > 0f && isAtTopProvider()) {
                val dampedDelta = available.y * 0.64f
                val base = pullOverscrollAnim.value.coerceAtLeast(0f)
                val next = (base + dampedDelta).coerceAtMost(440f)
                scope.launch(start = CoroutineStart.UNDISPATCHED) { pullOverscrollAnim.snapTo(next) }
                return Offset(0f, available.y)
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (abs(pullOverscrollAnim.value) > 0.1f) {
                scope.launch {
                    pullOverscrollAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = AmSheetReboundPhysics.overscrollReboundSpring(),
                    )
                }
                return if (available.y > 0f) available else Velocity.Zero
            }
            return Velocity.Zero
        }
    }
}

@Composable
fun rememberLargeTitleCollapseState(
    listState: LazyListState,
    collapseStartDp: Dp = 28.dp,
    collapseEndDp: Dp = 46.dp,
    pinThresholdDp: Dp = 38.dp,
): AmLargeTitleCollapseState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val startPx = with(density) { collapseStartDp.toPx() }
    val endPx = with(density) { collapseEndDp.toPx() }
    val pinPx = with(density) { pinThresholdDp.toPx() }
    return remember(listState, startPx, endPx, pinPx, scope) {
        AmLargeTitleCollapseState(
            isAtTopProvider = {
                listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            },
            currentScrollYPxProvider = {
                if (listState.firstVisibleItemIndex == 0) {
                    listState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    endPx + pinPx + 1f
                }
            },
            collapseStartPx = startPx,
            collapseEndPx = endPx,
            pinThresholdPx = pinPx,
            scope = scope,
        )
    }
}

@Composable
fun rememberLargeTitleCollapseState(
    gridState: LazyGridState,
    collapseStartDp: Dp = 28.dp,
    collapseEndDp: Dp = 46.dp,
    pinThresholdDp: Dp = 38.dp,
): AmLargeTitleCollapseState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val startPx = with(density) { collapseStartDp.toPx() }
    val endPx = with(density) { collapseEndDp.toPx() }
    val pinPx = with(density) { pinThresholdDp.toPx() }
    return remember(gridState, startPx, endPx, pinPx, scope) {
        AmLargeTitleCollapseState(
            isAtTopProvider = {
                gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
            },
            currentScrollYPxProvider = {
                if (gridState.firstVisibleItemIndex == 0) {
                    gridState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    endPx + pinPx + 1f
                }
            },
            collapseStartPx = startPx,
            collapseEndPx = endPx,
            pinThresholdPx = pinPx,
            scope = scope,
        )
    }
}

/**
 * Single source of truth for top chrome vertical geometry shared between top-level tab headers
 * ([AmLargeTitleHeader]) and detail corner top bars so navigating across pages never jumps.
 */
@Immutable
object AmTopChromeMetrics {
    val TopOffset: Dp = 6.dp
    val ControlRowHeight: Dp = 44.dp

    /**
     * Vertical fade-out extension below the top control band for [AmTopProgressiveScrim],
     * keeping active progressive blur and mist across the left/right control row and feathering
     * smoothly into the body below the controls with no visible bottom seam.
     */
    val ProgressiveScrimOverhang: Dp = 34.dp

    /**
     * Extra vertical recording margin below `TopOffset + ControlRowHeight` for top-chrome
     * [LiquidBackdrop] caps so offscreen recording always covers [ProgressiveScrimOverhang]
     * plus the progressive blur's downward sampling apron without clipping.
     */
    val BackdropRecordExtraMargin: Dp = 80.dp

    /**
     * Computes the canonical height of [AmTopProgressiveScrim] covering the status bar,
     * top control row (`TopOffset + ControlRowHeight`), and [ProgressiveScrimOverhang].
     */
    fun progressiveScrimHeight(
        statusBarTop: Dp,
        overhang: Dp = ProgressiveScrimOverhang,
    ): Dp = statusBarTop + TopOffset + ControlRowHeight + overhang

    /**
     * Computes the offscreen backdrop recording height (excluding `statusBarTop`) required for
     * top-chrome controls and [AmTopProgressiveScrim].
     */
    fun backdropMaxRecordContentHeight(
        extraMargin: Dp = BackdropRecordExtraMargin,
    ): Dp = TopOffset + ControlRowHeight + extraMargin
}

/**
 * First-item `LazyColumn` header rendering Apple Music's `34sp Bold` Large Title with
 * bottom-left anchored (`TransformOrigin(0f, 1f)`) rubber-band overscroll magnification and
 * zero-recomposition scroll fade out.
 */
@Composable
fun AmLargeTitleHeader(
    title: String,
    modifier: Modifier = Modifier,
    titleAlpha: () -> Float = { 1f },
    overscrollPx: () -> Float = { 0f },
    subtitle: String? = null,
    includeTopBarSpacer: Boolean = true,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val spacing = AmTheme.spacing

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (includeTopBarSpacer) {
                    Modifier.statusBarsPadding()
                } else {
                    Modifier
                },
            )
            .padding(horizontal = spacing.screenHorizontal)
            .padding(top = AmTopChromeMetrics.TopOffset, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AmTopChromeMetrics.ControlRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .mochiBlurReveal(
                        visible = titleAlpha,
                        blur = 3.dp,
                        rise = 4.dp,
                    ),
            ) {
                MochiText(
                    text = title,
                    style = AmTheme.typography.largeTitle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    minFontScale = 0.85f,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    BasicText(
                        text = subtitle,
                        style = AmTheme.typography.subhead.copy(color = colors.labelSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingContent != null) {
                Spacer(modifier = Modifier.width(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = trailingContent,
                )
            }
        }
    }
}

/**
 * Convenience overload accepting [AmLargeTitleCollapseState] directly.
 */
@Composable
fun AmLargeTitleHeader(
    title: String,
    collapseState: AmLargeTitleCollapseState,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    includeTopBarSpacer: Boolean = true,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    AmLargeTitleHeader(
        title = title,
        modifier = modifier,
        titleAlpha = collapseState.largeTitleAlpha,
        overscrollPx = collapseState.pullOverscrollPx,
        subtitle = subtitle,
        includeTopBarSpacer = includeTopBarSpacer,
        trailingContent = trailingContent,
    )
}

private const val PINNED_TOP_BAR_VISIBILITY_THRESHOLD: Float = 0.005f

/**
 * Zero-recomposition provider supplied by the app shell indicating whether Layer-0 browse
 * surfaces are currently unobstructed (e.g. full-screen Now Playing is not settled-expanded
 * and no opaque modal overlay covers the browse stage).
 */
val LocalAmBrowseBackdropAllowed: ProvidableCompositionLocal<() -> Boolean> =
    staticCompositionLocalOf { { true } }

@Immutable
internal data class PinnedTopBarGlassPalette(
    val liveTopColor: Color,
    val liveBottomColor: Color,
    val fallbackTopColor: Color,
    val fallbackBottomColor: Color,
)

internal fun resolvePinnedTopBarGlassPalette(colors: AmColors): PinnedTopBarGlassPalette {
    val liveBase = when {
        colors.isOled -> Color(0xFF0A0A0C)
        colors.isDark -> Color(0xFF1A1A1E)
        else -> Color(0xFFF3F3F7)
    }
    val liveTopAlpha = when {
        colors.isOled -> 0.58f
        colors.isDark -> 0.52f
        else -> 0.56f
    }
    val liveBottomAlpha = when {
        colors.isOled -> 0.46f
        colors.isDark -> 0.42f
        else -> 0.44f
    }
    return PinnedTopBarGlassPalette(
        liveTopColor = liveBase.copy(alpha = liveTopAlpha),
        liveBottomColor = liveBase.copy(alpha = liveBottomAlpha),
        fallbackTopColor = colors.glassFallbackBar.copy(alpha = 0.94f),
        fallbackBottomColor = colors.glassTintBar.copy(alpha = 0.88f),
    )
}

internal const val TOP_PROGRESSIVE_SCRIM_BLURRED_TOP_ALPHA: Float = 0.78f
internal const val TOP_PROGRESSIVE_SCRIM_FALLBACK_TOP_ALPHA: Float = 0.94f
val DEFAULT_TOP_PROGRESSIVE_BLUR_RADIUS: Dp = 12.dp

internal fun resolveTopProgressiveScrimTopAlpha(isBlurActive: Boolean): Float =
    if (isBlurActive) TOP_PROGRESSIVE_SCRIM_BLURRED_TOP_ALPHA else TOP_PROGRESSIVE_SCRIM_FALLBACK_TOP_ALPHA

internal fun resolveTopProgressiveScrimOverlayAlpha(blurAlpha: Float, overlayAlphaOverride: Float?): Float {
    val raw = overlayAlphaOverride ?: blurAlpha
    return if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
}

private class TopProgressiveScrimBrushCache {
    private var cachedColor: Color = Color.Unspecified
    private var cachedHeight: Float = Float.NaN
    private var blurredBrush: Brush? = null
    private var fallbackBrush: Brush? = null

    fun obtain(baseColor: Color, height: Float, isBlurActive: Boolean): Brush {
        if (cachedColor != baseColor || cachedHeight != height || blurredBrush == null || fallbackBrush == null) {
            cachedColor = baseColor
            cachedHeight = height
            blurredBrush = buildTopProgressiveScrimBrush(
                baseColor = baseColor,
                startY = 0f,
                endY = height,
                topAlpha = TOP_PROGRESSIVE_SCRIM_BLURRED_TOP_ALPHA,
            )
            fallbackBrush = buildTopProgressiveScrimBrush(
                baseColor = baseColor,
                startY = 0f,
                endY = height,
                topAlpha = TOP_PROGRESSIVE_SCRIM_FALLBACK_TOP_ALPHA,
            )
        }
        return if (isBlurActive) blurredBrush!! else fallbackBrush!!
    }
}

/**
 * Builds the canonical anti-banding vertical progressive top scrim brush backed by
 * [MochiSmoothGradient] (16 smoothstep stops in `LinearExtendedSrgb` on API 29+), shared by
 * [AmTopProgressiveScrim] and `AlbumZoomTransitionHost` for exact Light/Dark/OLED parity.
 */
fun buildTopProgressiveScrimBrush(
    baseColor: Color,
    startY: Float = 0f,
    endY: Float = Float.POSITIVE_INFINITY,
    topAlpha: Float = TOP_PROGRESSIVE_SCRIM_FALLBACK_TOP_ALPHA,
): Brush = MochiSmoothGradient.vertical(
    from = baseColor.copy(alpha = topAlpha.coerceIn(0f, 1f)),
    to = baseColor.copy(alpha = 0f),
    startY = startY,
    endY = endY,
)

/**
 * Soft edge-free vertical progressive top blur + protective gradient scrim for top-level browse
 * tabs and floating headers. Visibility, base color, overlay mist alpha, and sampling are gated
 * strictly in the draw phase for zero recomposition during 120Hz scrolling.
 */
@Composable
fun AmTopProgressiveScrim(
    modifier: Modifier = Modifier,
    baseColor: Color = AmTheme.colors.bgCanvas,
    alphaProvider: () -> Float = { 1f },
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    enableProgressiveBlur: Boolean = LocalAmBrowseBackdropAllowed.current(),
    topBackdropDarkness: Float? = null,
    maxBlurRadius: Dp = DEFAULT_TOP_PROGRESSIVE_BLUR_RADIUS,
    canSampleBackdrop: (() -> Boolean)? = null,
    scrimOverlayAlphaProvider: (() -> Float)? = null,
    baseColorProvider: (() -> Color)? = null,
) {
    val glassTier = LocalLiquidGlassTier.current
    val effectiveScrimColor = remember(baseColor, topBackdropDarkness) {
        resolveAdaptiveProgressiveTopScrimColor(baseScrimColor = baseColor, topBackdropDarkness = topBackdropDarkness)
    }
    val brushCache = remember { TopProgressiveScrimBrushCache() }
    val currentOverlayAlphaProvider by rememberUpdatedState(scrimOverlayAlphaProvider)
    val currentBaseColorProvider by rememberUpdatedState(baseColorProvider)

    Box(
        modifier = modifier
            .previewChromeTopFeatherOccluder(alphaProvider = alphaProvider)
            .liquidProgressiveTopBlur(
                backdrop = backdrop,
                maxBlurRadius = maxBlurRadius,
                scrimColor = Color.Transparent,
                alphaProvider = alphaProvider,
                blurEnabled = enableProgressiveBlur,
                glassTier = glassTier,
                topBackdropDarkness = null,
                canSampleBackdrop = canSampleBackdrop,
                onDrawOverlay = { isBlurActive, a ->
                    val overlayAlpha = resolveTopProgressiveScrimOverlayAlpha(a, currentOverlayAlphaProvider?.invoke())
                    val resolvedColor = currentBaseColorProvider?.invoke()?.let {
                        resolveAdaptiveProgressiveTopScrimColor(baseScrimColor = it, topBackdropDarkness = topBackdropDarkness)
                    } ?: effectiveScrimColor
                    if (overlayAlpha > 0.001f && resolvedColor.alpha > 0.001f && size.width > 0f && size.height > 0f) {
                        val brush = brushCache.obtain(resolvedColor, size.height, isBlurActive)
                        drawRect(brush = brush, alpha = overlayAlpha)
                    }
                },
            ),
    )
}

/**
 * Fixed pinned top navigation bar (`statusBarsPadding` + `44.dp`) whose centered `17sp SemiBold`
 * inline title, live `4.dp` refraction-free frosted glass backdrop, and bottom `0.5dp` hairline
 * divider spring-fade in cleanly once [visible] becomes true.
 *
 * When [useProgressiveScrim] is `true`, replaces the rectangular frosted bar and bottom hairline
 * with [AmTopProgressiveScrim] (progressive variable-radius blur + smooth vertical mist with a
 * `34.dp` soft bottom overhang, falling back cleanly to a `0.94 -> 0f` gradient on API 29–32).
 * Set [showCollapsedTitle] to `false` on primary tab screens where the bottom dock already
 * highlights the active tab, preventing the inline title from colliding with trailing capsules.
 */
@Composable
fun AmPinnedGlassTopBar(
    title: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
    onBackClick: (() -> Unit)? = null,
    backLabel: String = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.designsystem.R.string.am_nav_back),
    blurEnabled: Boolean = true,
    backdrop: LiquidBackdrop? = null,
    canSampleBackdrop: (() -> Boolean)? = null,
    onGlassVisibleChanged: ((Boolean) -> Unit)? = null,
    useProgressiveScrim: Boolean = false,
    showCollapsedTitle: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val spacing = AmTheme.spacing
    val glassTier = LocalLiquidGlassTier.current
    val pinnedOptics = LocalLiquidGlassTuning.current.optics.pinnedTopBar
    val barAlphaState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = AmMotion.SoftFadeSpring,
        label = "am_pinned_top_bar_alpha",
    )
    val isGlassVisible by remember(barAlphaState) {
        derivedStateOf { barAlphaState.value > PINNED_TOP_BAR_VISIBILITY_THRESHOLD }
    }
    val currentOnGlassVisibleChanged by rememberUpdatedState(onGlassVisibleChanged)
    val currentCanSampleBackdrop by rememberUpdatedState(canSampleBackdrop)

    LaunchedEffect(isGlassVisible) {
        currentOnGlassVisibleChanged?.invoke(isGlassVisible)
    }
    DisposableEffect(Unit) {
        onDispose { currentOnGlassVisibleChanged?.invoke(false) }
    }

    Box(
        modifier = modifier.fillMaxWidth(),
    ) {
        // Background layer:
        // - useProgressiveScrim: permanently mounted progressive variable-radius blur + smooth
        //   gradient scrim gated strictly via alphaProvider & canSampleBackdrop in draw phase.
        // - non-progressive: live 4dp refraction-free frosted glass bar.
        if (useProgressiveScrim) {
            AmTopProgressiveScrim(
                modifier = Modifier.matchParentSize(),
                baseColor = colors.bgCanvas,
                alphaProvider = { barAlphaState.value },
                backdrop = backdrop,
                enableProgressiveBlur = blurEnabled,
                canSampleBackdrop = { currentCanSampleBackdrop?.invoke() != false },
            )
        } else if (isGlassVisible) {
            val palette = remember(colors) { resolvePinnedTopBarGlassPalette(colors) }
            val liveTopBarBrush = remember(palette.liveTopColor, palette.liveBottomColor) {
                Brush.verticalGradient(
                    colors = listOf(palette.liveTopColor, palette.liveBottomColor),
                )
            }
            val fallbackTopBarBrush = remember(palette.fallbackTopColor, palette.fallbackBottomColor) {
                Brush.verticalGradient(
                    colors = listOf(palette.fallbackTopColor, palette.fallbackBottomColor),
                )
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .previewChromeTopFeatherOccluder(
                        solidFraction = 0.85f,
                        alphaProvider = { barAlphaState.value },
                    )
                    .liquidBackdropSurface(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        blurEnabled = blurEnabled,
                        glassTier = glassTier,
                        effects = { _ ->
                            if (currentCanSampleBackdrop?.invoke() == false) {
                                LiquidBackdropEffects.Disabled
                            } else {
                                LiquidBackdropEffects(
                                    blurRadiusPx = pinnedOptics.blurRadius.toPx(),
                                    refractionHeightPx = pinnedOptics.refractionHeight.toPx(),
                                    refractionAmountPx = pinnedOptics.refractionAmount.toPx(),
                                    depthEffect = pinnedOptics.depthEffect,
                                    chromaticAberration = pinnedOptics.chromaticAberration,
                                    applyVibrancy = pinnedOptics.vibrancy,
                                )
                            }
                        },
                        layerBlock = { alpha = barAlphaState.value },
                        canSampleBackdrop = { currentCanSampleBackdrop?.invoke() != false },
                        onDrawSurface = {
                            val canSample = currentCanSampleBackdrop?.invoke() != false
                            drawRect(brush = if (canSample) liveTopBarBrush else fallbackTopBarBrush)
                        },
                        fallback = {
                            this
                                .graphicsLayer { alpha = barAlphaState.value }
                                .background(brush = fallbackTopBarBrush)
                        },
                    ),
            )
            AmHairlineDivider(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = barAlphaState.value },
            )
        }

        // Foreground 44dp navigation row (+ 34dp soft feather overhang under progressive scrim)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .then(
                    if (useProgressiveScrim) {
                        Modifier.padding(bottom = AmTopChromeMetrics.ProgressiveScrimOverhang)
                    } else {
                        Modifier
                    },
                )
                .height(spacing.pinnedTopBarHeight)
                .padding(horizontal = 12.dp),
        ) {
            if (onBackClick != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onBackClick,
                        )
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.ChevronLeft),
                        contentDescription = backLabel,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(20.dp),
                    )
                    if (backLabel.isNotEmpty()) {
                        BasicText(
                            text = backLabel,
                            style = AmTheme.typography.headline.copy(color = colors.brandPrimary),
                            maxLines = 1,
                        )
                    }
                }
            }

            if (showCollapsedTitle) {
                val readBarAlpha: () -> Float = remember(barAlphaState) { { barAlphaState.value } }
                MochiText(
                    text = title,
                    style = AmTheme.typography.navInlineTitle.copy(
                        textAlign = TextAlign.Center,
                    ),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    minFontScale = 0.85f,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.56f)
                        .mochiBlurReveal(
                            visible = readBarAlpha,
                            blur = 3.dp,
                            rise = 4.dp,
                        ),
                )
            }

            if (actions != null) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = actions,
                )
            }
        }
    }
}
