package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.dockBackdropOuterExclusionBounds
import com.amplayer.navidrome.core.liquidglass.optics.dockBackdropProbeTarget
import com.amplayer.navidrome.core.liquidglass.optics.rememberAdaptiveDockBackdropState
import com.amplayer.navidrome.core.liquidglass.optics.rememberDockBackdropProbeBounds
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier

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
    val probeBounds = rememberDockBackdropProbeBounds()
    val adaptiveBackdrop = rememberAdaptiveDockBackdropState(
        isDarkTheme = colors.isDark,
        backdrop = backdrop,
        probeBounds = probeBounds,
        sheetExpandProgress = currentSheetExpandProgress,
        isScrolling = isScrolling,
        sampleTriggerKey = backdropSampleTriggerKey to isMinimizedOnScroll,
    )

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
            isMinimized = isMinimizedOnScroll,
            expandedMaxWidthPx = expandedMaxWidthPx,
            expandFraction = expandFraction,
            onExpandFromMinimized = onExpandFromMinimized,
            backdropDarkness = adaptiveBackdrop.darknessFactor,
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
            backdropDarkness = adaptiveBackdrop.darknessFactor,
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
 * Unified MeiloX / iOS 26 bottom chrome dock coordinating [AmFloatingGlassTabBar] and the
 * persistent [miniPlayerSlot] driven by two-channel overlapping springs ([AmMiniPlayerChromeState]):
 * - **Regular mode (`!isMinimizedOnScroll`)**: floating capsule MiniPlayer (`48dp`) hovering `8dp`
 *   above the split Liquid Glass TabBar (`60dp`).
 * - **Inline compact mode (`isMinimizedOnScroll && miniPlayerSlot != null`)**: X/width and Y/height
 *   morph smoothly on staggered spring channels so the same MiniPlayer glides inline (`48dp`)
 *   between the compact left active-tab circle (`48dp`) and right Search circle (`48dp`) with zero flicker.
 */
@Composable
fun AmSplitGlassBottomDock(
    selectedTab: AmTabDestination,
    onSelectTab: (AmTabDestination) -> Unit,
    modifier: Modifier = Modifier,
    isMinimizedOnScroll: Boolean = false,
    onExpandFromMinimized: (() -> Unit)? = null,
    blurEnabled: Boolean = true,
    isDragging: Boolean = false,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    sheetExpandProgress: () -> Float = { 0f },
    isScrolling: Boolean = LocalAmDockBackdropScrollSignal.current?.isScrolling ?: false,
    backdropSampleTriggerKey: Any = LocalAmDockBackdropScrollSignal.current?.sampleTriggerEpoch ?: 0,
    miniPlayerSlot: (@Composable (compactMode: Boolean, modifier: Modifier) -> Unit)? = null,
) {
    val haptics = rememberAmHaptics()
    val motion = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val currentSheetExpandProgress by rememberUpdatedState(sheetExpandProgress)
    val hasMiniPlayer = miniPlayerSlot != null
    val targetCompactMode = isMinimizedOnScroll && hasMiniPlayer

    val regularTabHeight = AmTheme.spacing.tabBarHeight
    val regularMiniHeight = AmTheme.spacing.miniPlayerHeight
    val compactRowHeight = DOCK_COMPACT_ROW_HEIGHT_DP.dp
    val chromeGap = AmTheme.spacing.bottomChromeGap
    val inlineGap = DOCK_HORIZONTAL_GAP_DP.dp
    val regularGapBetweenTabAndSearch = DOCK_HORIZONTAL_GAP_DP.dp
    val verticalTravel = regularTabHeight + chromeGap

    val chromeState = rememberAmMiniPlayerChromeState(
        compact = targetCompactMode,
        snapImmediately = !hasMiniPlayer,
        verticalTravelDp = verticalTravel,
        slowMotionFactor = motion.slowMotionFactor,
    )

    val capsuleTargetExpanded = !targetCompactMode
    val calmCapsuleExpand by animateFloatAsState(
        targetValue = if (capsuleTargetExpanded) 1f else 0f,
        animationSpec = if (capsuleTargetExpanded) {
            spring(
                dampingRatio = DOCK_CAPSULE_EXPAND_DAMPING,
                stiffness = motion.effectiveStiffness(DOCK_CAPSULE_EXPAND_STIFFNESS),
            )
        } else {
            spring(
                dampingRatio = 0.86f,
                stiffness = motion.effectiveStiffness(200f),
            )
        },
        label = "am_dock_capsule_expand",
    )

    val hProgress = chromeState.horizontalProgress.value.coerceIn(0f, 1.08f)
    val vProgress = chromeState.verticalProgress.value.coerceIn(0f, 1.08f)
    val hClamped = hProgress.coerceIn(0f, 1f)
    val vClamped = vProgress.coerceIn(0f, 1f)
    val capsuleExpandFraction = calmCapsuleExpand.coerceIn(0f, 1f)
    // Keep live LiquidBackdrop glass consistent through every frame of dock morphing and
    // sheet gestures (never drop to opaque FEATHER_STATIC plastic during spring tails).
    @Suppress("UNUSED_VARIABLE")
    val keepCompatDraggingParam = isDragging

    val barRowHeight = lerp(compactRowHeight.value, regularTabHeight.value, capsuleExpandFraction).dp
    val miniHeight = lerp(regularMiniHeight.value, compactRowHeight.value, vClamped).dp
    val totalHeight = if (hasMiniPlayer) {
        val regularTotal = regularTabHeight.value + chromeGap.value + regularMiniHeight.value
        lerp(regularTotal, compactRowHeight.value, vClamped).dp
    } else {
        regularTabHeight
    }

    val leftDockMorphModifier = Modifier.graphicsLayer {
        val rawP = currentSheetExpandProgress()
        val p = rawP.coerceIn(0f, 1f)
        val compactBlend = hClamped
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
        val compactBlend = hClamped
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
    val navBarBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val probeBounds = rememberDockBackdropProbeBounds()
    val adaptiveBackdrop = rememberAdaptiveDockBackdropState(
        isDarkTheme = colors.isDark,
        backdrop = backdrop,
        probeBounds = probeBounds,
        sheetExpandProgress = currentSheetExpandProgress,
        isScrolling = isScrolling,
        sampleTriggerKey = backdropSampleTriggerKey to targetCompactMode,
    )
    val edgeScrimTokens = remember(
        colors.isDark,
        colors.bgCanvas,
        adaptiveBackdrop.darknessFactor,
        adaptiveBackdrop.smoothedBrightness,
    ) {
        resolveBottomDockEdgeScrimTokens(
            isDark = colors.isDark,
            canvasColor = colors.bgCanvas,
            backdropDarkness = adaptiveBackdrop.darknessFactor,
            contentBrightness = adaptiveBackdrop.smoothedBrightness,
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight)
            .dockBackdropOuterExclusionBounds(probeBounds)
            .drawBehind {
                val scrimAlpha = computeBottomDockEdgeScrimAlpha(currentSheetExpandProgress())
                if (scrimAlpha <= 0.001f) return@drawBehind
                val barRowPx = barRowHeight.toPx()
                val horizontalBleedPx = 32.dp.toPx()
                val bounds = computeBottomDockEdgeScrimBounds(
                    containerHeightPx = size.height,
                    barRowHeightPx = barRowPx,
                    navBarBottomPx = navBarBottomPx,
                    extraBottomBleedPx = 16.dp.toPx(),
                    isDark = colors.isDark,
                )
                val stopMid = lerpColor(edgeScrimTokens.stop2Color, edgeScrimTokens.stop3Color, 0.72f)
                val stop1Pos = if (colors.isDark) 0.28f else 0.36f
                val stop2Pos = if (colors.isDark) 0.60f else 0.68f
                val stopMidPos = if (colors.isDark) 0.84f else 0.88f
                val gradientBrush = Brush.verticalGradient(
                    0.00f to edgeScrimTokens.stop0Color,
                    stop1Pos to edgeScrimTokens.stop1Color.copy(alpha = edgeScrimTokens.stop1Color.alpha * scrimAlpha),
                    stop2Pos to edgeScrimTokens.stop2Color.copy(alpha = edgeScrimTokens.stop2Color.alpha * scrimAlpha),
                    stopMidPos to stopMid.copy(alpha = stopMid.alpha * scrimAlpha),
                    1.00f to edgeScrimTokens.stop3Color.copy(alpha = edgeScrimTokens.stop3Color.alpha * scrimAlpha),
                    startY = bounds.topY,
                    endY = bounds.bottomY,
                )
                drawRect(
                    brush = gradientBrush,
                    topLeft = Offset(x = -horizontalBleedPx, y = bounds.topY),
                    size = Size(
                        width = size.width + horizontalBleedPx * 2f,
                        height = (bounds.bottomY - bounds.topY).coerceAtLeast(1f),
                    ),
                )
            },
    ) {
        // Measure strictly the bottom dock bar row (not the upper MiniPlayer zone) so luminance
        // sampling always tracks the exact content behind the bottom bar and edge gradient shadow.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(barRowHeight)
                .dockBackdropProbeTarget(probeBounds),
        )
        val containerWidth = maxWidth
        val extraHorizontalInset = lerp(
            DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP,
            DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP,
            hClamped,
        ).dp
        val contentWidth = (containerWidth - extraHorizontalInset * 2).coerceAtLeast(160.dp)
        val searchSize = barRowHeight
        val fullLeftTabWidth = (contentWidth - regularTabHeight - regularGapBetweenTabAndSearch)
            .coerceAtLeast(compactRowHeight)
        val currentLeftTabWidth = lerp(compactRowHeight.value, fullLeftTabWidth.value, capsuleExpandFraction).dp
        val expandedLeftWidthPx = with(density) { fullLeftTabWidth.toPx() }

        // Single persistent bottom-left primary tab capsule smoothly morphing between compact
        // active-tab circle & full pill so hold/right-slide expands seamlessly into lens scrubbing.
        AmLiquidGlassPrimaryTabCapsule(
            selectedTab = selectedTab,
            onSelectTab = onSelectTab,
            blurEnabled = blurEnabled,
            glassTier = glassTier,
            backdrop = backdrop,
            isMinimized = targetCompactMode,
            expandedMaxWidthPx = expandedLeftWidthPx,
            expandFraction = capsuleExpandFraction,
            onExpandFromMinimized = onExpandFromMinimized,
            backdropDarkness = adaptiveBackdrop.darknessFactor,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset(x = extraHorizontalInset)
                .width(currentLeftTabWidth)
                .height(barRowHeight)
                .then(leftDockMorphModifier),
        )

        // Bottom-right persistent circular Liquid Glass Search button
        AmCircularGlassTabButton(
            destination = AmTabDestination.SEARCH,
            selected = selectedTab == AmTabDestination.SEARCH,
            blurEnabled = blurEnabled,
            glassTier = glassTier,
            backdrop = backdrop,
            backdropDarkness = adaptiveBackdrop.darknessFactor,
            iconSize = lerp(DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP, DOCK_SEARCH_ICON_EXPANDED_SIZE_DP, capsuleExpandFraction).dp,
            onClick = {
                haptics.tick()
                onSelectTab(AmTabDestination.SEARCH)
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = -extraHorizontalInset)
                .size(searchSize)
                .then(rightSearchMorphModifier),
        )

        // Single persistent floating capsule MiniPlayer morphing seamlessly between regular & inline
        if (miniPlayerSlot != null) {
            val stackedStart = DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP.dp
            val stackedWidth = (containerWidth - stackedStart * 2).coerceAtLeast(160.dp)
            val compactInset = DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP.dp
            val inlineStart = compactInset + compactRowHeight + inlineGap
            val inlineWidth = (containerWidth - compactInset * 2 - compactRowHeight * 2 - inlineGap * 2)
                .coerceAtLeast(120.dp)
            val currentStart = lerp(stackedStart.value, inlineStart.value, hClamped).dp
            val currentWidth = lerp(stackedWidth.value, inlineWidth.value, hClamped).dp
            val currentBottomOffset = lerp(regularTabHeight.value + chromeGap.value, 0f, vClamped).dp
            val slotModifier = Modifier
                .align(Alignment.BottomStart)
                .offset(x = currentStart, y = -currentBottomOffset)
                .width(currentWidth)
                .height(miniHeight)

            miniPlayerSlot(hClamped >= 0.55f, slotModifier)
        }
    }
}
