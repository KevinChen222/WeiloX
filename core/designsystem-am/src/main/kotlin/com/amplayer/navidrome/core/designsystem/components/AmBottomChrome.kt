package com.amplayer.navidrome.core.designsystem.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.optics.AdaptiveBackdropTone
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalSharedBlurredBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.dockBackdropOuterExclusionBounds
import com.amplayer.navidrome.core.liquidglass.optics.dockBackdropProbeTarget
import com.amplayer.navidrome.core.liquidglass.optics.rememberAdaptiveDockBackdropState
import com.amplayer.navidrome.core.liquidglass.optics.rememberDockBackdropProbeBounds
import com.amplayer.navidrome.core.liquidglass.optics.rememberSharedBlurredBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.sharedBlurredBackdropHost
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.mask.MochiSmoothGradient

/**
 * Behind-dock luminance darkness factor (`0f` over bright light surfaces .. `1f` over dark
 * surfaces, or `null` outside a bottom dock) representing the settled tone. For visual
 * interpolation in [AmSplitGlassBottomDock], read [LocalDockBackdropDarknessProvider].
 */
val LocalDockBackdropDarkness: ProvidableCompositionLocal<Float?> = compositionLocalOf { null }

/**
 * Draw/layer-phase provider returning the animated behind-dock luminance darkness factor (`0f..1f`)
 * without triggering composition-phase recompositions across the 760ms crossfade.
 */
val LocalDockBackdropDarknessProvider: ProvidableCompositionLocal<(() -> Float)?> =
    staticCompositionLocalOf { null }

/**
 * Draw/layout-phase provider returning `true` when the bottom dock's scroll-driven collapse/expand
 * springs have settled (allowing [MiniPlayerBar] to report stable anchor bounds without writing
 * state on every morph frame).
 */
val LocalDockMorphSettledProvider: ProvidableCompositionLocal<() -> Boolean> =
    staticCompositionLocalOf { { true } }

/**
 * Draw/layout-phase provider returning the unified scroll-collapse progress (`0f` = expanded
 * stacked dock → `1f` = collapsed inline dock) driven by Mochi's `Present` spring so
 * [MiniPlayerBar] interpolates its internal gaps, marquee edge fade, and trailing Skip Next slot
 * continuously at 120Hz with zero recomposition and zero discrete threshold jumps.
 */
val LocalDockCollapseProgressProvider: ProvidableCompositionLocal<(() -> Float)?> =
    staticCompositionLocalOf { null }

private class BottomEdgeScrimBrushCache {
    private var cachedIsDark: Boolean = false
    private var cachedCanvasColor: Color = Color.Unspecified
    private var cachedDarknessBucket: Int = Int.MIN_VALUE
    private var cachedBrightnessBucket: Int = Int.MIN_VALUE
    private var cachedAlphaBucket: Int = Int.MIN_VALUE
    private var cachedTopYPx: Int = Int.MIN_VALUE
    private var cachedBottomYPx: Int = Int.MIN_VALUE
    private var cachedBrush: Brush? = null

    fun getOrCreate(
        isDark: Boolean,
        canvasColor: Color,
        backdropDarkness: Float,
        contentBrightness: Float,
        scrimAlpha: Float,
        topY: Float,
        bottomY: Float,
    ): Brush {
        val darknessBucket = (backdropDarkness.coerceIn(0f, 1f) * 64f).roundToInt()
        val brightnessBucket = (contentBrightness.coerceIn(0f, 1f) * 64f).roundToInt()
        val alphaBucket = (scrimAlpha.coerceIn(0f, 1f) * 64f).roundToInt()
        val topYInt = topY.roundToInt()
        val bottomYInt = bottomY.roundToInt()
        val existing = cachedBrush
        if (
            existing != null &&
            cachedIsDark == isDark &&
            cachedCanvasColor == canvasColor &&
            cachedDarknessBucket == darknessBucket &&
            cachedBrightnessBucket == brightnessBucket &&
            cachedAlphaBucket == alphaBucket &&
            cachedTopYPx == topYInt &&
            cachedBottomYPx == bottomYInt
        ) {
            return existing
        }
        val tokens = resolveBottomDockEdgeScrimTokens(
            isDark = isDark,
            canvasColor = canvasColor,
            backdropDarkness = backdropDarkness,
            contentBrightness = contentBrightness,
        )
        val endColor = tokens.stop3Color.copy(alpha = tokens.stop3Color.alpha * scrimAlpha)
        val created = MochiSmoothGradient.vertical(
            from = endColor.copy(alpha = 0f),
            to = endColor,
            startY = topY,
            endY = bottomY,
        )
        cachedIsDark = isDark
        cachedCanvasColor = canvasColor
        cachedDarknessBucket = darknessBucket
        cachedBrightnessBucket = brightnessBucket
        cachedAlphaBucket = alphaBucket
        cachedTopYPx = topYInt
        cachedBottomYPx = bottomYInt
        cachedBrush = created
        return created
    }
}

/**
 * iOS 26 split Liquid Glass floating TabBar:
 * - Left Liquid Glass primary capsule (`主页` / `资料库`, `ContinuousCapsule`) hosting a single
 *   continuous sliding Liquid Glass Lens Indicator with velocity-driven liquid stretch and
 *   press-and-drag horizontal scrubbing (`AmMotion.TabLensSpring`).
 * - Right independent circular Liquid Glass Search button (`🔍`, `testTag = "tab_search"`).
 * - When [isMinimizedOnScroll] is true, the left primary capsule collapses into a compact circular
 *   active-tab icon button so the MiniPlayer can expand horizontally into the row.
 */
@Composable
fun AmFloatingGlassTabBar(
    selectedTab: AmTabDestination,
    onSelectTab: (AmTabDestination) -> Unit,
    modifier: Modifier = Modifier,
    primaryTabs: ImmutableList<AmTabDestination> = AmTabDestination.DefaultPrimaryTabs,
    blurEnabled: Boolean = true,
    isMinimizedOnScroll: Boolean = false,
    isDragging: Boolean = false,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    onExpandFromMinimized: (() -> Unit)? = null,
    sheetExpandProgress: () -> Float = { 0f },
    isScrolling: Boolean = LocalAmDockBackdropScrollSignal.current?.isScrolling ?: false,
    backdropSampleTriggerKey: Any = LocalAmDockBackdropScrollSignal.current?.sampleTriggerEpoch ?: 0,
) {
    @Suppress("UNUSED_VARIABLE")
    val unusedDragging = isDragging
    val haptics = rememberAmHaptics()
    val motion = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val currentSheetExpandProgress by rememberUpdatedState(sheetExpandProgress)
    val regularTabHeight = AmTheme.spacing.tabBarHeight
    val compactHeight = DOCK_COMPACT_ROW_HEIGHT_DP.dp
    val searchGap = DOCK_HORIZONTAL_GAP_DP.dp

    val expandSpringDp = spring<Dp>(
        dampingRatio = DOCK_CAPSULE_EXPAND_DAMPING,
        stiffness = motion.effectiveStiffness(DOCK_CAPSULE_EXPAND_STIFFNESS),
    )
    val barHeight by animateDpAsState(
        targetValue = if (isMinimizedOnScroll) compactHeight else regularTabHeight,
        animationSpec = expandSpringDp,
        label = "am_split_tab_height",
    )

    val colors = AmTheme.colors
    val scrollSignal = LocalAmDockBackdropScrollSignal.current
    val probeBounds = rememberDockBackdropProbeBounds()
    val probeRegions = remember(selectedTab, isMinimizedOnScroll, primaryTabs) {
        resolveDockTextProbeRegions(
            selectedTab = selectedTab,
            isCompactInline = isMinimizedOnScroll,
            primaryTabs = primaryTabs,
        )
    }
    val probeSurfaceVeil = remember(colors.isDark) {
        resolveDockProbeSurfaceVeil(isDarkSurface = colors.isDark)
    }
    val adaptiveBackdrop = rememberAdaptiveDockBackdropState(
        isDarkTheme = colors.isDark,
        backdrop = backdrop,
        probeBounds = probeBounds,
        sheetExpandProgress = currentSheetExpandProgress,
        isScrolling = isScrolling,
        sampleTriggerKey = backdropSampleTriggerKey,
        sampleRegions = probeRegions,
        surfaceVeil = probeSurfaceVeil,
        transitionPreview = scrollSignal?.transitionPreview,
    )
    val discreteTabBarDarkness = if (adaptiveBackdrop.tone == AdaptiveBackdropTone.DARK_BACKDROP) 1f else 0f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
            .dockBackdropProbeTarget(probeBounds)
            .graphicsLayer {
                val cushion = computeTabBarSympathyCushion(
                    rawSheetProgress = currentSheetExpandProgress(),
                    isDockMinimized = isMinimizedOnScroll,
                )
                transformOrigin = if (cushion.scaleY < 0.9995f) {
                    TransformOrigin(0.5f, 1f)
                } else {
                    TransformOrigin.Center
                }
                translationY = cushion.translationYDp.dp.toPx()
                scaleX = cushion.scaleX
                scaleY = cushion.scaleY
            },
    ) {
        val extraInset = lerp(
            DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP,
            DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP,
            if (isMinimizedOnScroll) 0f else 1f,
        ).dp
        val effectiveWidth = (maxWidth - extraInset * 2).coerceAtLeast(compactHeight * 2 + searchGap)
        val fullPrimaryWidth = (effectiveWidth - regularTabHeight - searchGap).coerceAtLeast(compactHeight)
        val targetPrimaryWidth = if (isMinimizedOnScroll) {
            compactHeight
        } else {
            (effectiveWidth - barHeight - searchGap).coerceAtLeast(compactHeight)
        }
        val animatedPrimaryWidth by animateDpAsState(
            targetValue = targetPrimaryWidth,
            animationSpec = expandSpringDp,
            label = "am_split_tab_primary_width",
        )
        val widthSpan = (fullPrimaryWidth - compactHeight).coerceAtLeast(1.dp)
        val expandFraction = ((animatedPrimaryWidth - compactHeight) / widthSpan).coerceIn(0f, 1f)
        val expandedMaxWidthPx = with(density) { fullPrimaryWidth.toPx() }
        val animatedExtraInset = lerp(
            DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP,
            DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP,
            expandFraction,
        ).dp

        // Single persistent primary capsule for both minimized circle & expanded multi-tab pill so
        // pointerInput stays alive across expansion for continuous hold/right-slide lens scrubbing.
        AmLiquidGlassPrimaryTabCapsule(
            selectedTab = selectedTab,
            onSelectTab = onSelectTab,
            blurEnabled = blurEnabled,
            glassTier = glassTier,
            backdrop = backdrop,
            primaryTabs = primaryTabs,
            isMinimized = isMinimizedOnScroll,
            expandedMaxWidthPx = expandedMaxWidthPx,
            expandFraction = expandFraction,
            onExpandFromMinimized = onExpandFromMinimized,
            backdropDarkness = discreteTabBarDarkness,
            backdropDarknessProvider = adaptiveBackdrop.darknessFactorProvider,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = animatedExtraInset)
                .width(animatedPrimaryWidth)
                .fillMaxHeight(),
        )

        // Right independent circular Liquid Glass Search button
        AmCircularGlassTabButton(
            destination = AmTabDestination.SEARCH,
            selected = selectedTab == AmTabDestination.SEARCH,
            blurEnabled = blurEnabled,
            glassTier = glassTier,
            backdrop = backdrop,
            backdropDarkness = discreteTabBarDarkness,
            backdropDarknessProvider = adaptiveBackdrop.darknessFactorProvider,
            iconSize = lerp(DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP, DOCK_SEARCH_ICON_EXPANDED_SIZE_DP, expandFraction).dp,
            onClick = {
                haptics.tick()
                onSelectTab(AmTabDestination.SEARCH)
            },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .offset(x = -animatedExtraInset)
                .size(barHeight),
        )
    }
}

/**
 * Search-bar choreography configuration for [AmSplitGlassBottomDock], enabling the right circular
 * Search button to morph seamlessly into a live Liquid Glass Search Bar while the left Tab capsule
 * collapses to the last-active primary tab icon and an optional right `✕` circle appears during
 * Active Search.
 */
@Stable
data class AmDockSearchConfig(
    val isSearchMode: Boolean,
    val isSearchActive: Boolean,
    val isImeOpen: Boolean,
    val previousPrimaryTab: AmTabDestination,
    val query: String,
    val focusRequestToken: Int,
    val imeLiftPxProvider: () -> Int = { 0 },
    val onQueryChange: (String) -> Unit,
    val onCommitSearch: (String) -> Unit,
    val onActivateSearchInput: () -> Unit,
    val onCloseSearchInput: () -> Unit,
    val onFocusChanged: (Boolean) -> Unit = {},
)

/**
 * Unified MeiloX / iOS 26 bottom chrome dock coordinating [AmFloatingGlassTabBar], the persistent
 * morphing Search capsule (when [searchConfig] is supplied), and the persistent [miniPlayerSlot]
 * driven by two-channel overlapping springs ([AmMiniPlayerChromeState]):
 * - **Regular mode (`!isMinimizedOnScroll`)**: floating capsule MiniPlayer (`44dp`) hovering `7dp`
 *   above the split Liquid Glass TabBar (`54dp`).
 * - **Inline compact mode (`isMinimizedOnScroll && miniPlayerSlot != null`)**: X/width and Y/height
 *   morph smoothly on staggered spring channels so the same MiniPlayer glides inline (`44dp`)
 *   between the compact left active-tab circle (`44dp`) and right Search circle (`44dp`) with zero flicker.
 * - **Search dock mode (`searchConfig?.isSearchMode == true`)**: right `🔍` circle expands smoothly
 *   into the Search Bar while the left Tab capsule shrinks to a `54dp` previous-tab circle; tapping
 *   the Search Bar opens the keyboard, hides MiniPlayer & left circle, and reveals the right `✕`
 *   circle while lifting cleanly above the IME at 120Hz with zero recomposition.
 *
 * [onBackdropDarknessProviderChanged] supplies a stable draw-phase provider for the sibling player
 * morph host. The callback runs when the provider is installed, independently of animation frames.
 */
@Composable
fun AmSplitGlassBottomDock(
    selectedTab: AmTabDestination,
    onSelectTab: (AmTabDestination) -> Unit,
    modifier: Modifier = Modifier,
    primaryTabs: ImmutableList<AmTabDestination> = AmTabDestination.DefaultPrimaryTabs,
    isMinimizedOnScroll: Boolean = false,
    onExpandFromMinimized: (() -> Unit)? = null,
    blurEnabled: Boolean = true,
    isDragging: Boolean = false,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    sheetExpandProgress: () -> Float = { 0f },
    isScrolling: Boolean = LocalAmDockBackdropScrollSignal.current?.isScrolling ?: false,
    backdropSampleTriggerKey: Any = LocalAmDockBackdropScrollSignal.current?.sampleTriggerEpoch ?: 0,
    searchConfig: AmDockSearchConfig? = null,
    onBackdropDarknessChanged: ((Float) -> Unit)? = null,
    onBackdropDarknessProviderChanged: ((() -> Float) -> Unit)? = null,
    miniPlayerSlot: (@Composable (compactMode: Boolean, modifier: Modifier) -> Unit)? = null,
) {
    val haptics = rememberAmHaptics()
    val motion = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val currentSheetExpandProgress by rememberUpdatedState(sheetExpandProgress)
    val hasMiniPlayer = miniPlayerSlot != null
    val isSearchDockMode = searchConfig?.isSearchMode == true
    val isSearchActive = isSearchDockMode && searchConfig.isSearchActive
    val isSearchImeOpen = isSearchActive && searchConfig.isImeOpen
    val targetCompactMode = isMinimizedOnScroll && hasMiniPlayer && !isSearchDockMode

    val regularTabHeight = AmTheme.spacing.tabBarHeight
    val regularMiniHeight = AmTheme.spacing.miniPlayerHeight
    val compactRowHeight = DOCK_COMPACT_ROW_HEIGHT_DP.dp
    val chromeGap = AmTheme.spacing.bottomChromeGap
    val inlineGap = DOCK_HORIZONTAL_GAP_DP.dp
    val regularGapBetweenTabAndSearch = DOCK_HORIZONTAL_GAP_DP.dp

    // Single unified scroll-collapse clock aligned with Mochi `MochiTabBarScrollBehavior` +
    // `MochiMotionTokens.Present` (0.86 / 0.42s): Left Tab capsule, Right Search circle, Bottom
    // edge scrim, and MiniPlayer all start, glide, and settle together on one spring with zero
    // cross-channel lag and zero idle frames at rest.
    val reduceMotion = mochiReduceMotion()
    val collapseAnim = remember { Animatable(if (targetCompactMode) 1f else 0f) }
    LaunchedEffect(targetCompactMode, hasMiniPlayer, reduceMotion, motion.slowMotionFactor) {
        val target = if (targetCompactMode) 1f else 0f
        if (!hasMiniPlayer || reduceMotion) {
            collapseAnim.snapTo(target)
        } else {
            collapseAnim.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = DOCK_SCROLL_COLLAPSE_DAMPING,
                    stiffness = motion.effectiveStiffness(DOCK_SCROLL_COLLAPSE_STIFFNESS),
                    visibilityThreshold = AmMotion.Present.visibilityThreshold,
                ),
            )
        }
    }
    val readCollapseProgress: () -> Float = remember(collapseAnim) { { collapseAnim.value } }
    val readRowExpandFraction: () -> Float = remember(collapseAnim) {
        { (1f - collapseAnim.value.coerceIn(0f, 1f)).coerceIn(0f, 1f) }
    }

    val searchBarExpandState = animateFloatAsState(
        targetValue = if (isSearchDockMode) 1f else 0f,
        animationSpec = spring(
            dampingRatio = DOCK_SEARCH_MORPH_DAMPING,
            stiffness = motion.effectiveStiffness(DOCK_SEARCH_MORPH_STIFFNESS),
        ),
        label = "am_dock_search_bar_expand",
    )
    val searchCloseExpandState = animateFloatAsState(
        targetValue = if (isSearchActive) 1f else 0f,
        animationSpec = spring(
            dampingRatio = DOCK_SEARCH_AUX_CIRCLE_DAMPING,
            stiffness = motion.effectiveStiffness(DOCK_SEARCH_AUX_CIRCLE_STIFFNESS),
        ),
        label = "am_dock_search_close_expand",
    )
    val searchLeftHideState = animateFloatAsState(
        targetValue = if (isSearchImeOpen) 1f else 0f,
        animationSpec = spring(
            dampingRatio = DOCK_SEARCH_AUX_CIRCLE_DAMPING,
            stiffness = motion.effectiveStiffness(DOCK_SEARCH_AUX_CIRCLE_STIFFNESS),
        ),
        label = "am_dock_search_left_hide",
    )
    val miniPlayerSearchImeAlphaState = animateFloatAsState(
        targetValue = if (isSearchImeOpen) 0f else 1f,
        animationSpec = tween(durationMillis = if (isSearchImeOpen) 110 else 190),
        label = "am_dock_miniplayer_ime_alpha",
    )
    val searchFocusRequester = remember { FocusRequester() }

    // Keep live LiquidBackdrop glass consistent through every frame of dock morphing and
    // sheet gestures (never drop to opaque FEATHER_STATIC plastic during spring tails).
    @Suppress("UNUSED_VARIABLE")
    val keepCompatDraggingParam = isDragging

    // Keep outer dock container height locked to prevent per-frame relayout of the entire dock.
    val maxTotalHeight = if (hasMiniPlayer) {
        regularTabHeight + chromeGap + regularMiniHeight
    } else {
        regularTabHeight
    }

    val isSearchMorphActive by remember(searchBarExpandState, searchCloseExpandState, searchLeftHideState) {
        derivedStateOf {
            searchBarExpandState.value > 0.001f ||
                searchCloseExpandState.value > 0.001f ||
                searchLeftHideState.value > 0.001f
        }
    }
    val isLeftCapsuleLayoutExpanded by remember(isSearchDockMode, collapseAnim) {
        derivedStateOf {
            !isSearchDockMode && !isSearchMorphActive && collapseAnim.value < 0.5f
        }
    }
    val isMiniPlayerCompactMode by remember(collapseAnim) {
        derivedStateOf { collapseAnim.value >= 0.5f }
    }
    val isScrollMorphingProvider: () -> Boolean = remember(collapseAnim) {
        {
            val c = collapseAnim.value
            c > 0.005f && c < 0.995f
        }
    }
    val isDockMorphSettledProvider: () -> Boolean = remember(collapseAnim) {
        {
            val c = collapseAnim.value
            c <= 0.005f || c >= 0.995f
        }
    }

    val leftDockMorphModifier = Modifier.graphicsLayer {
        val rawP = currentSheetExpandProgress()
        val p = rawP.coerceIn(0f, 1f)
        val compactBlend = collapseAnim.value.coerceIn(0f, 1f)
        val cushion = computeTabBarSympathyCushion(
            rawSheetProgress = rawP,
            isDockMinimized = targetCompactMode,
            compactBlend = compactBlend,
        )
        val pushT = AmJellyPhysics.smootherstep((p / 0.65f).coerceIn(0f, 1f))
        val fadeAlpha = 1f - AmJellyPhysics.smoothstep(((p - 0.18f) / 0.40f).coerceIn(0f, 1f))
        // Regular dock pushes downward off-screen; compact inline dock pushes leftward with mild squeeze.
        val pushDownPx = pushT * 84.dp.toPx()
        val pushOutLeftPx = -pushT * 96.dp.toPx()
        val compactSqueezeScaleX = lerp(1f, 0.88f, pushT)
        transformOrigin = if (cushion.scaleY < 0.9995f) {
            TransformOrigin(0.5f, 1f)
        } else {
            TransformOrigin.Center
        }
        translationX = lerp(0f, pushOutLeftPx, compactBlend)
        translationY = cushion.translationYDp.dp.toPx() + lerp(pushDownPx, 0f, compactBlend)
        scaleX = cushion.scaleX * lerp(1f, compactSqueezeScaleX, compactBlend)
        scaleY = cushion.scaleY
        alpha = fadeAlpha
    }

    val rightSearchMorphModifier = Modifier.graphicsLayer {
        val rawP = currentSheetExpandProgress()
        val p = rawP.coerceIn(0f, 1f)
        val compactBlend = collapseAnim.value.coerceIn(0f, 1f)
        val cushion = computeTabBarSympathyCushion(
            rawSheetProgress = rawP,
            isDockMinimized = targetCompactMode,
            compactBlend = compactBlend,
        )
        val pushT = AmJellyPhysics.smootherstep((p / 0.65f).coerceIn(0f, 1f))
        val fadeAlpha = 1f - AmJellyPhysics.smoothstep(((p - 0.18f) / 0.40f).coerceIn(0f, 1f))
        // Regular dock pushes downward off-screen; compact inline dock pushes rightward with mild squeeze.
        val pushDownPx = pushT * 84.dp.toPx()
        val pushOutRightPx = pushT * 96.dp.toPx()
        val compactSqueezeScaleX = lerp(1f, 0.88f, pushT)
        transformOrigin = if (cushion.scaleY < 0.9995f) {
            TransformOrigin(0.5f, 1f)
        } else {
            TransformOrigin.Center
        }
        translationX = lerp(0f, pushOutRightPx, compactBlend)
        translationY = cushion.translationYDp.dp.toPx() + lerp(pushDownPx, 0f, compactBlend)
        scaleX = cushion.scaleX * lerp(1f, compactSqueezeScaleX, compactBlend)
        scaleY = cushion.scaleY
        alpha = fadeAlpha
    }

    val colors = AmTheme.colors
    val scrollSignal = LocalAmDockBackdropScrollSignal.current
    val navBarBottomPx = resolveEffectiveDockNavigationBarBottomPx(
        rawNavigationBarBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat(),
        density = density.density,
    )
    val probeBounds = rememberDockBackdropProbeBounds()
    val probeRegions = remember(
        selectedTab,
        targetCompactMode,
        isSearchDockMode,
        isSearchActive,
        isSearchImeOpen,
        primaryTabs,
    ) {
        resolveDockTextProbeRegions(
            selectedTab = selectedTab,
            isCompactInline = targetCompactMode,
            isSearchMode = isSearchDockMode,
            isSearchActive = isSearchActive,
            isSearchImeOpen = isSearchImeOpen,
            primaryTabs = primaryTabs,
        )
    }
    val probeSurfaceVeil = remember(colors.isDark) {
        resolveDockProbeSurfaceVeil(isDarkSurface = colors.isDark)
    }
    val adaptiveBackdrop = rememberAdaptiveDockBackdropState(
        isDarkTheme = colors.isDark,
        backdrop = backdrop,
        probeBounds = probeBounds,
        sheetExpandProgress = currentSheetExpandProgress,
        isScrolling = isScrolling,
        sampleTriggerKey = backdropSampleTriggerKey,
        sampleRegions = probeRegions,
        surfaceVeil = probeSurfaceVeil,
        transitionPreview = scrollSignal?.transitionPreview,
    )
    val currentDarknessProvider by rememberUpdatedState(adaptiveBackdrop.darknessFactorProvider)
    val readBackdropDarkness: () -> Float = remember { { currentDarknessProvider() } }
    LaunchedEffect(onBackdropDarknessProviderChanged, readBackdropDarkness) {
        onBackdropDarknessProviderChanged?.invoke(readBackdropDarkness)
    }
    // Keep the settled tone available to legacy callbacks and callers without a draw provider.
    val discreteBackdropDarkness = if (adaptiveBackdrop.tone == AdaptiveBackdropTone.DARK_BACKDROP) 1f else 0f
    val currentOnBackdropDarknessChanged by rememberUpdatedState(onBackdropDarknessChanged)
    val lastReportedBackdropDarkness = remember { FloatArray(1) { Float.NaN } }
    SideEffect {
        val callback = currentOnBackdropDarknessChanged
        if (callback != null && lastReportedBackdropDarkness[0] != discreteBackdropDarkness) {
            lastReportedBackdropDarkness[0] = discreteBackdropDarkness
            callback(discreteBackdropDarkness)
        }
    }
    val edgeScrimBrushCache = remember { BottomEdgeScrimBrushCache() }
    val dockBlurRadius = LocalLiquidGlassTuning.current.optics.dockCapsule.blurRadius
    val sharedDockBlurredBackdrop = rememberSharedBlurredBackdrop()
    val dockBackdropVisible: () -> Boolean = remember(currentSheetExpandProgress) { { currentSheetExpandProgress() < 0.58f } }
    val currentSearchConfig by rememberUpdatedState(searchConfig)
    val imeLiftStabilizer = remember { DockImeLiftStabilizer() }

    CompositionLocalProvider(LocalSharedBlurredBackdrop provides sharedDockBlurredBackdrop) {
    BoxWithConstraints(
        modifier = modifier
            .offset {
                val cfg = currentSearchConfig ?: return@offset IntOffset.Zero
                val rawLift = cfg.imeLiftPxProvider()
                val stabilized = imeLiftStabilizer.stabilize(
                    rawLiftPx = rawLift,
                    isSearchActive = cfg.isSearchMode && cfg.isSearchActive,
                    focusRequestToken = cfg.focusRequestToken,
                    nowUptimeMs = SystemClock.uptimeMillis(),
                )
                IntOffset(0, rawLift - stabilized)
            }
            .fillMaxWidth()
            .height(maxTotalHeight)
            .dockBackdropOuterExclusionBounds(probeBounds)
            .sharedBlurredBackdropHost(
                sharedBackdrop = sharedDockBlurredBackdrop,
                sourceBackdrop = backdrop,
                blurRadius = dockBlurRadius,
                enabled = blurEnabled && backdrop != null,
                canSampleBackdrop = dockBackdropVisible,
            )
            .drawWithCache {
                val horizontalBleedPx = 32.dp.toPx()
                val extraBottomBleedPx = 16.dp.toPx()
                val compactRowPx = compactRowHeight.toPx()
                val regularTabPx = regularTabHeight.toPx()
                onDrawBehind {
                    val scrimAlpha = computeBottomDockEdgeScrimAlpha(currentSheetExpandProgress()) *
                        miniPlayerSearchImeAlphaState.value.coerceIn(0f, 1f)
                    if (scrimAlpha <= 0.001f) return@onDrawBehind
                    val rowExpand = readRowExpandFraction()
                    val barRowPx = lerp(compactRowPx, regularTabPx, rowExpand)
                    val bounds = computeBottomDockEdgeScrimBounds(
                        containerHeightPx = size.height,
                        barRowHeightPx = barRowPx,
                        navBarBottomPx = navBarBottomPx,
                        extraBottomBleedPx = extraBottomBleedPx,
                        isDark = colors.isDark,
                    )
                    val gradientBrush = edgeScrimBrushCache.getOrCreate(
                        isDark = colors.isDark,
                        canvasColor = colors.bgCanvas,
                        backdropDarkness = readBackdropDarkness(),
                        contentBrightness = adaptiveBackdrop.brightnessFactorProvider(),
                        scrimAlpha = scrimAlpha,
                        topY = bounds.topY,
                        bottomY = bounds.bottomY,
                    )
                    drawRect(
                        brush = gradientBrush,
                        topLeft = Offset(x = -horizontalBleedPx, y = bounds.topY),
                        size = Size(
                            width = size.width + horizontalBleedPx * 2f,
                            height = (bounds.bottomY - bounds.topY).coerceAtLeast(1f),
                        ),
                    )
                }
            },
    ) {
        val targetBarRowHeight = if (targetCompactMode) compactRowHeight else regularTabHeight
        // Measure strictly the bottom dock bar row (not the upper MiniPlayer zone) so luminance
        // sampling always tracks the exact content behind the bottom bar and edge gradient shadow.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(targetBarRowHeight)
                .dockBackdropProbeTarget(probeBounds),
        )
        val containerWidth = maxWidth
        val stackedInset = DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP.dp
        val compactInset = DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP.dp
        val stackedContentWidth = (containerWidth - stackedInset * 2).coerceAtLeast(160.dp)
        val fullLeftTabWidth = (stackedContentWidth - regularTabHeight - regularGapBetweenTabAndSearch)
            .coerceAtLeast(compactRowHeight)
        val containerWidthPx = with(density) { containerWidth.toPx() }
        val expandedLeftWidthPx = with(density) { fullLeftTabWidth.toPx() }
        val stackedInsetPx = with(density) { stackedInset.toPx() }
        val compactInsetPx = with(density) { compactInset.toPx() }
        val compactRowHeightPx = with(density) { compactRowHeight.toPx() }
        val regularTabHeightPx = with(density) { regularTabHeight.toPx() }
        val regularMiniHeightPx = with(density) { regularMiniHeight.toPx() }
        val chromeGapPx = with(density) { chromeGap.toPx() }
        val inlineGapPx = with(density) { inlineGap.toPx() }
        val minStackedMiniWidthPx = with(density) { 160.dp.toPx() }
        val minInlineMiniWidthPx = with(density) { 120.dp.toPx() }
        val targetBarRowHeightPx = with(density) { targetBarRowHeight.toPx() }

        val collapseFrameMemo = remember(
            stackedInsetPx,
            compactInsetPx,
            regularTabHeightPx,
            compactRowHeightPx,
            regularMiniHeightPx,
            chromeGapPx,
            inlineGapPx,
            minStackedMiniWidthPx,
            minInlineMiniWidthPx,
        ) {
            object {
                var lastWidthBits: Int = 0
                var lastProgressBits: Int = 0
                var cached: AmSplitDockCollapseFrame? = null
            }
        }

        fun readCollapseFrame(): AmSplitDockCollapseFrame {
            val progress = collapseAnim.value
            val widthBits = containerWidthPx.toRawBits()
            val progressBits = progress.toRawBits()
            val existing = collapseFrameMemo.cached
            if (
                existing != null &&
                collapseFrameMemo.lastWidthBits == widthBits &&
                collapseFrameMemo.lastProgressBits == progressBits
            ) {
                return existing
            }
            val computed = computeSplitDockCollapseFrame(
                containerWidthPx = containerWidthPx,
                stackedInsetPx = stackedInsetPx,
                compactInsetPx = compactInsetPx,
                regularTabHeightPx = regularTabHeightPx,
                compactRowHeightPx = compactRowHeightPx,
                regularMiniHeightPx = regularMiniHeightPx,
                chromeGapPx = chromeGapPx,
                inlineGapPx = inlineGapPx,
                minStackedMiniWidthPx = minStackedMiniWidthPx,
                minInlineMiniWidthPx = minInlineMiniWidthPx,
                collapseProgress = progress,
            )
            collapseFrameMemo.lastWidthBits = widthBits
            collapseFrameMemo.lastProgressBits = progressBits
            collapseFrameMemo.cached = computed
            return computed
        }

        if (!isSearchDockMode && !isSearchMorphActive) {
            // Left Tab Capsule placed via Mochi `placedAt` (`offset + layout { Constraints.fixed }`):
            // zero recomposition, strictly 1:1 `scaleX == scaleY == 1f` (zero icon/label squashing,
            // crisp circular endcaps, and full `SharedBlurredBackdrop` single-pass baking).
            AmLiquidGlassPrimaryTabCapsule(
                selectedTab = selectedTab,
                onSelectTab = onSelectTab,
                blurEnabled = blurEnabled,
                glassTier = glassTier,
                backdrop = backdrop,
                primaryTabs = primaryTabs,
                isMinimized = targetCompactMode,
                expandedMaxWidthPx = expandedLeftWidthPx,
                expandFraction = if (isLeftCapsuleLayoutExpanded) 1f else 0f,
                expandFractionProvider = readRowExpandFraction,
                onExpandFromMinimized = onExpandFromMinimized,
                backdropDarkness = discreteBackdropDarkness,
                backdropDarknessProvider = readBackdropDarkness,
                useFastRoundRectProvider = isScrollMorphingProvider,
                collapsedTabOverride = null,
                isSearchCollapsedMode = false,
                canSampleBackdrop = dockBackdropVisible,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset {
                        IntOffset(x = readCollapseFrame().leftTabLeftPx.roundToInt(), y = 0)
                    }
                    .layout { measurable, _ ->
                        val frame = readCollapseFrame()
                        val w = frame.leftTabWidthPx.roundToInt().coerceAtLeast(1)
                        val h = frame.leftTabHeightPx.roundToInt().coerceAtLeast(1)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(w, h) { placeable.place(0, 0) }
                    }
                    .then(leftDockMorphModifier),
            )

            // Bottom-right Search circle: locked discrete size + mathematically exact uniform circle scale
            // synchronized to the single unified scroll-collapse clock.
            if (searchConfig != null) {
                AmLiquidGlassSearchCapsule(
                    searchQuery = searchConfig.query,
                    onSearchQueryChange = searchConfig.onQueryChange,
                    onCommitSearch = searchConfig.onCommitSearch,
                    isSearchMode = false,
                    isSearchActive = false,
                    expandFraction = 0f,
                    contentAlpha = 0f,
                    barHeightDp = targetBarRowHeight,
                    collapsedIconSize = if (targetCompactMode) {
                        DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP.dp
                    } else {
                        DOCK_SEARCH_ICON_EXPANDED_SIZE_DP.dp
                    },
                    focusRequester = searchFocusRequester,
                    focusRequestToken = searchConfig.focusRequestToken,
                    onEnterSearchTab = { onSelectTab(AmTabDestination.SEARCH) },
                    onActivateSearchInput = searchConfig.onActivateSearchInput,
                    onFocusChanged = searchConfig.onFocusChanged,
                    blurEnabled = blurEnabled,
                    glassTier = glassTier,
                    backdrop = backdrop,
                    backdropDarkness = discreteBackdropDarkness,
                    backdropDarknessProvider = readBackdropDarkness,
                    useFastRoundRectProvider = isScrollMorphingProvider,
                    canSampleBackdrop = dockBackdropVisible,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset {
                            IntOffset(x = -readCollapseFrame().searchRightInsetPx.roundToInt(), y = 0)
                        }
                        .size(targetBarRowHeight)
                        .graphicsLayer {
                            val s = (readCollapseFrame().searchSizePx / targetBarRowHeightPx).coerceIn(0.75f, 1.30f)
                            scaleX = s
                            scaleY = s
                            transformOrigin = TransformOrigin(1f, 1f)
                        }
                        .then(rightSearchMorphModifier),
                )
            } else {
                AmCircularGlassTabButton(
                    destination = AmTabDestination.SEARCH,
                    selected = selectedTab == AmTabDestination.SEARCH,
                    blurEnabled = blurEnabled,
                    glassTier = glassTier,
                    backdrop = backdrop,
                    backdropDarkness = discreteBackdropDarkness,
                    backdropDarknessProvider = readBackdropDarkness,
                    iconSize = if (targetCompactMode) {
                        DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP.dp
                    } else {
                        DOCK_SEARCH_ICON_EXPANDED_SIZE_DP.dp
                    },
                    canSampleBackdrop = dockBackdropVisible,
                    onClick = {
                        haptics.tick()
                        onSelectTab(AmTabDestination.SEARCH)
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset {
                            IntOffset(x = -readCollapseFrame().searchRightInsetPx.roundToInt(), y = 0)
                        }
                        .size(targetBarRowHeight)
                        .graphicsLayer {
                            val s = (readCollapseFrame().searchSizePx / targetBarRowHeightPx).coerceIn(0.75f, 1.30f)
                            scaleX = s
                            scaleY = s
                            transformOrigin = TransformOrigin(1f, 1f)
                        }
                        .then(rightSearchMorphModifier),
                )
            }
        } else {
            val searchExpandClamped = searchBarExpandState.value.coerceIn(0f, 1f)
            val rowHeightExpandFraction = (1f - collapseAnim.value.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            val leftCapsuleExpandFraction = (rowHeightExpandFraction * (1f - searchExpandClamped)).coerceIn(0f, 1f)
            val barRowHeight = lerp(compactRowHeight.value, regularTabHeight.value, rowHeightExpandFraction).dp
            val barRowHeightPx = with(density) { barRowHeight.toPx() }
            val extraHorizontalInset = lerp(DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP, DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP, collapseAnim.value.coerceIn(0f, 1f)).dp
            val extraHorizontalInsetPx = with(density) { extraHorizontalInset.toPx() }
            val contentWidthDp = (containerWidth - extraHorizontalInset * 2).coerceAtLeast(160.dp).value
            fun readSearchRowGeometry(): AmSplitDockSearchRowGeometry = computeSplitDockSearchRowGeometry(
                contentWidthDp = contentWidthDp,
                circleSizeDp = barRowHeight.value,
                gapDp = regularGapBetweenTabAndSearch.value,
                compactBlend = 1f - rowHeightExpandFraction,
                searchBarExpand = searchBarExpandState.value.coerceIn(0f, 1f),
                searchCloseExpand = searchCloseExpandState.value.coerceIn(0f, 1f),
                searchLeftHide = searchLeftHideState.value.coerceIn(0f, 1f),
            )
            val showLeftCapsule by remember(searchBarExpandState, searchLeftHideState) {
                derivedStateOf { (1f - searchLeftHideState.value.coerceIn(0f, 1f) * searchBarExpandState.value.coerceIn(0f, 1f) * 1.45f) > 0.005f }
            }
            val showCloseButton by remember(searchBarExpandState, searchCloseExpandState) {
                derivedStateOf { (searchCloseExpandState.value.coerceIn(0f, 1f) * searchBarExpandState.value.coerceIn(0f, 1f)) > 0.125f }
            }

            if (showLeftCapsule) {
                AmLiquidGlassPrimaryTabCapsule(
                    selectedTab = selectedTab,
                    onSelectTab = onSelectTab,
                    blurEnabled = blurEnabled,
                    glassTier = glassTier,
                    backdrop = backdrop,
                    primaryTabs = primaryTabs,
                    isMinimized = targetCompactMode,
                    expandedMaxWidthPx = expandedLeftWidthPx,
                    expandFraction = leftCapsuleExpandFraction,
                    onExpandFromMinimized = onExpandFromMinimized,
                    backdropDarkness = discreteBackdropDarkness,
                    backdropDarknessProvider = readBackdropDarkness,
                    useFastRoundRectProvider = { searchExpandClamped > 0.005f && searchExpandClamped < 0.995f },
                    collapsedTabOverride = if (isSearchDockMode || searchExpandClamped > 0.01f) searchConfig?.previousPrimaryTab else null,
                    isSearchCollapsedMode = isSearchDockMode,
                    canSampleBackdrop = dockBackdropVisible,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .placeSplitDockCapsulePx(
                            readStartPx = { extraHorizontalInsetPx },
                            readWidthPx = { readSearchRowGeometry().leftCapsuleWidthDp * density.density },
                            readHeightPx = { barRowHeightPx },
                        )
                        .graphicsLayer {
                            val g = readSearchRowGeometry()
                            alpha = g.leftCapsuleAlpha
                            scaleX = g.leftCapsuleScale
                            scaleY = g.leftCapsuleScale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .then(leftDockMorphModifier),
                )
            }

            if (searchConfig != null) {
                AmLiquidGlassSearchCapsule(
                    searchQuery = searchConfig.query,
                    onSearchQueryChange = searchConfig.onQueryChange,
                    onCommitSearch = searchConfig.onCommitSearch,
                    isSearchMode = searchConfig.isSearchMode,
                    isSearchActive = searchConfig.isSearchActive,
                    expandFraction = searchExpandClamped,
                    contentAlpha = AmJellyPhysics.smoothstep(((searchExpandClamped - 0.28f) / 0.52f).coerceIn(0f, 1f)),
                    barHeightDp = barRowHeight,
                    collapsedIconSize = lerp(DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP, DOCK_SEARCH_ICON_EXPANDED_SIZE_DP, rowHeightExpandFraction).dp,
                    focusRequester = searchFocusRequester,
                    focusRequestToken = searchConfig.focusRequestToken,
                    onEnterSearchTab = { onSelectTab(AmTabDestination.SEARCH) },
                    onActivateSearchInput = searchConfig.onActivateSearchInput,
                    onFocusChanged = searchConfig.onFocusChanged,
                    blurEnabled = blurEnabled,
                    glassTier = glassTier,
                    backdrop = backdrop,
                    backdropDarkness = discreteBackdropDarkness,
                    backdropDarknessProvider = readBackdropDarkness,
                    useFastRoundRectProvider = { searchExpandClamped > 0.005f && searchExpandClamped < 0.995f },
                    canSampleBackdrop = dockBackdropVisible,
                    modifier = Modifier.align(Alignment.BottomStart)
                        .placeSplitDockCapsulePx(
                            readStartPx = { extraHorizontalInsetPx + readSearchRowGeometry().searchCapsuleStartDp * density.density },
                            readWidthPx = { readSearchRowGeometry().searchCapsuleWidthDp * density.density },
                            readHeightPx = { barRowHeightPx },
                        )
                        .then(rightSearchMorphModifier),
                )

                if (showCloseButton) {
                    AmCircularGlassCloseButton(
                        blurEnabled = blurEnabled, glassTier = glassTier, backdrop = backdrop,
                        backdropDarkness = discreteBackdropDarkness, backdropDarknessProvider = readBackdropDarkness,
                        canSampleBackdrop = dockBackdropVisible,
                        onClick = { haptics.tick(); searchConfig.onCloseSearchInput() },
                        modifier = Modifier.align(Alignment.BottomStart)
                            .placeSplitDockCapsulePx(
                                readStartPx = { extraHorizontalInsetPx + readSearchRowGeometry().closeButtonStartDp * density.density },
                                readWidthPx = { readSearchRowGeometry().closeButtonWidthDp * density.density },
                                readHeightPx = { readSearchRowGeometry().closeButtonWidthDp * density.density },
                            )
                            .graphicsLayer {
                                val g = readSearchRowGeometry()
                                alpha = g.closeButtonAlpha
                                scaleX = g.closeButtonScale
                                scaleY = g.closeButtonScale
                                transformOrigin = TransformOrigin(1f, 0.5f)
                            }
                            .then(rightSearchMorphModifier),
                    )
                }
            }
        }

        if (miniPlayerSlot != null) {
            val slotModifier = Modifier
                .align(Alignment.BottomStart)
                .offset {
                    val frame = readCollapseFrame()
                    val counterLiftPx = if (currentSearchConfig != null) imeLiftStabilizer.currentLiftPx else 0
                    IntOffset(
                        x = frame.miniPlayerLeftPx.roundToInt(),
                        y = -frame.miniPlayerBottomOffsetPx.roundToInt() + counterLiftPx,
                    )
                }
                .layout { measurable, _ ->
                    val frame = readCollapseFrame()
                    val w = frame.miniPlayerWidthPx.roundToInt().coerceAtLeast(1)
                    val h = frame.miniPlayerHeightPx.roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) { placeable.place(0, 0) }
                }
                .graphicsLayer {
                    alpha = miniPlayerSearchImeAlphaState.value
                }

            CompositionLocalProvider(
                LocalDockBackdropDarkness provides discreteBackdropDarkness,
                LocalDockBackdropDarknessProvider provides readBackdropDarkness,
                LocalDockMorphSettledProvider provides isDockMorphSettledProvider,
                LocalDockCollapseProgressProvider provides readCollapseProgress,
            ) {
                miniPlayerSlot(isMiniPlayerCompactMode, slotModifier)
            }
        }
    }
    }
}
