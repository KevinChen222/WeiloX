package com.amplayer.navidrome.core.designsystem.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledFadeSpec
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensFrame
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensStyle
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensActiveWeight
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensBackdropAlpha
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensRestingMaskAlpha
import com.amplayer.navidrome.core.liquidglass.optics.liquidSlidingLens
import com.amplayer.navidrome.core.liquidglass.physics.drawLiquidInteractiveHighlight
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.BottomBarBlurDefaults
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.content.mochiBounce

/**
 * Resolves the adaptive translucent glass tint shared by the split bottom dock capsules,
 * circular dock buttons, and floating MiniPlayer so all bottom chrome surfaces respond in
 * lockstep to real behind-dock luminance (`backdropDarkness`) and dynamic artwork palettes.
 *
 * On API 33+ ([ResolvedGlassEngine.LIQUID_GLASS_BACKDROP]), keeps the SrcOver veil de-fogged
 * (`0.00–0.10f` neutral, `0.10–0.16f` artwork-infused) because the fused AGSL face matrix handles
 * tonal separation; on API 29-32 / static fallback, preserves Glasmio's opaque-frosted fallback
 * (`#F8F8FA @ 0.64f` Light / `#1C1C1E @ 0.54f` Dark / `#121216 @ 0.62f` OLED).
 */
fun resolveDockGlassTint(
    isDarkSurface: Boolean,
    glassTintBar: Color,
    engine: ResolvedGlassEngine,
    isMiniPlayer: Boolean = false,
    palette: LiquidGlassPalette? = null,
    backdropDarkness: Float? = null,
    isOled: Boolean = false,
): Color {
    val role = if (isMiniPlayer) GlassSurfaceRole.MINI_PLAYER else GlassSurfaceRole.BOTTOM_DOCK
    val dynamicTokens = DynamicGlassTint.resolve(
        role = role,
        palette = palette,
        isDarkSurface = isDarkSurface,
    )
    if (engine != ResolvedGlassEngine.LIQUID_GLASS_BACKDROP) {
        val fallbackBase = DynamicGlassTint.resolveStaticFallbackFill(
            isDarkSurface = isDarkSurface,
            isOled = isOled,
        )
        return if (palette != null) {
            lerpColor(fallbackBase, dynamicTokens.primaryFill.copy(alpha = fallbackBase.alpha), 0.30f)
        } else {
            fallbackBase
        }
    }
    val baseFill = dynamicTokens.primaryFill
    if (backdropDarkness == null || !backdropDarkness.isFinite()) {
        return baseFill
    }
    val darkness = backdropDarkness.coerceIn(0f, 1f)
    if (palette == null) {
        return if (isDarkSurface) {
            val overBright = Color(0xFF141418).copy(alpha = if (isMiniPlayer) 0.06f else 0.05f)
            val overDark = Color(0xFF1C1C1E).copy(alpha = if (isMiniPlayer) 0.02f else 0.01f)
            lerpColor(overBright, overDark, darkness)
        } else {
            val overBright = Color(0xFFF8F8FA).copy(alpha = if (isMiniPlayer) 0.10f else 0.08f)
            val overDark = Color(0xFF1A1A1E).copy(alpha = if (isMiniPlayer) 0.06f else 0.04f)
            lerpColor(overBright, overDark, darkness)
        }
    }
    val deltaAlpha = if (isDarkSurface) {
        lerp(0.03f, 0f, darkness)
    } else {
        lerp(0.02f, -0.03f, darkness)
    }
    return baseFill.copy(alpha = (baseFill.alpha + deltaAlpha).coerceIn(0.06f, 0.18f))
}

fun resolveDockGlassTint(
    colors: AmColors,
    engine: ResolvedGlassEngine,
    isMiniPlayer: Boolean = false,
    palette: LiquidGlassPalette? = null,
    backdropDarkness: Float? = null,
): Color = resolveDockGlassTint(
    isDarkSurface = colors.isDark,
    glassTintBar = colors.glassTintBar,
    engine = engine,
    isMiniPlayer = isMiniPlayer,
    palette = palette,
    backdropDarkness = backdropDarkness,
    isOled = colors.isOled,
)

@Composable
internal fun AmLiquidGlassPrimaryTabCapsule(
    selectedTab: AmTabDestination,
    onSelectTab: (AmTabDestination) -> Unit,
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    modifier: Modifier = Modifier,
    isMinimized: Boolean = false,
    expandedMaxWidthPx: Float = 0f,
    expandFraction: Float = if (isMinimized) 0f else 1f,
    onExpandFromMinimized: (() -> Unit)? = null,
    backdropDarkness: Float? = null,
    collapsedTabOverride: AmTabDestination? = null,
    isSearchCollapsedMode: Boolean = false,
    canSampleBackdrop: (() -> Boolean)? = null,
    expandFractionProvider: (() -> Float)? = null,
    backdropDarknessProvider: (() -> Float)? = null,
    useFastRoundRectProvider: (() -> Boolean)? = null,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val motion = LocalAmMotionConfig.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dynamicPalette = LocalLiquidGlassPalette.current
    val glassTuning = LocalLiquidGlassTuning.current
    val opticsTuning = glassTuning.optics
    val pressHighlightTuning = glassTuning.pressHighlight

    val primaryTabs = remember {
        persistentListOf(AmTabDestination.LISTEN_NOW, AmTabDestination.LIBRARY)
    }
    val selectedPrimaryIndex = primaryTabs.indexOf(selectedTab)
    val collapsedTab = when {
        collapsedTabOverride == AmTabDestination.LISTEN_NOW ||
            collapsedTabOverride == AmTabDestination.LIBRARY -> collapsedTabOverride
        selectedTab == AmTabDestination.LIBRARY -> AmTabDestination.LIBRARY
        else -> AmTabDestination.LISTEN_NOW
    }
    val collapsedSelected = selectedTab == collapsedTab
    val initialProgress = if (selectedPrimaryIndex >= 0) selectedPrimaryIndex.toFloat() else 0f

    val jellyTimeScale = LocalJellyTimeScale.current
    val reduceMotion = mochiReduceMotion()
    val dualSpring = remember { AmTabDualSpringState(initialProgress) }
    val dualSpringWake = remember { Channel<Unit>(Channel.CONFLATED) }
    var dualSpringTarget by remember { mutableFloatStateOf(initialProgress) }
    var liveHeadPos by remember { mutableFloatStateOf(initialProgress) }
    var liveTailPos by remember { mutableFloatStateOf(initialProgress) }
    var liveLensVelocity by remember { mutableFloatStateOf(0f) }

    val lensAlpha = remember { Animatable(if (selectedPrimaryIndex >= 0) 1f else 0f) }
    val pressProgress = remember { Animatable(0f) }
    // Drives active liquid-glass lens engagement across press-down, short-tap bloom, and drag
    // scrubbing on the expanded dock while staying 0f at rest and on collapsed-circle taps.
    val lensEngageProgress = remember { Animatable(0f) }
    val dragVelocityAnim = remember { Animatable(0f) }
    val containerDragOffsetPx = remember { Animatable(0f) }
    val containerDragOffsetYPx = remember { Animatable(0f) }

    var isPointerActive by remember { mutableStateOf(false) }
    var isLensSessionActive by remember { mutableStateOf(false) }
    var isActivelyDragging by remember { mutableStateOf(false) }
    var activeDragProgress by remember { mutableFloatStateOf(initialProgress) }
    var activeContainerDragDxPx by remember { mutableFloatStateOf(0f) }
    var activeContainerDragDyPx by remember { mutableFloatStateOf(0f) }
    var dragPreviewIndex by remember { mutableIntStateOf(-1) }
    var dragVelocityTabsPerSec by remember { mutableFloatStateOf(0f) }
    var fingerPointerX by remember { mutableFloatStateOf(0f) }
    var fingerPointerY by remember { mutableFloatStateOf(0f) }

    val currentOnSelectTab by rememberUpdatedState(onSelectTab)
    val currentSelectedTab by rememberUpdatedState(selectedTab)
    val currentSelectedPrimaryIndex by rememberUpdatedState(selectedPrimaryIndex)
    val currentMotion by rememberUpdatedState(motion)
    val currentJellyTimeScale by rememberUpdatedState(jellyTimeScale)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentIsMinimized by rememberUpdatedState(isMinimized)
    val currentExpandedWidthPx by rememberUpdatedState(expandedMaxWidthPx)
    val currentOnExpandFromMinimized by rememberUpdatedState(onExpandFromMinimized)
    val currentCollapsedTab by rememberUpdatedState(collapsedTab)
    val currentIsSearchCollapsedMode by rememberUpdatedState(isSearchCollapsedMode)

    // Dual-spring leading/trailing indicator loop (Mochi TabBarState):
    // parks on wakeChannel at rest for 0 idle frame callbacks and 0 CPU overhead.
    LaunchedEffect(dualSpring) {
        var lastNanos = 0L
        while (true) {
            val target = dualSpringTarget
            val held = isActivelyDragging
            if (currentReduceMotion) {
                if (liveHeadPos != target || liveTailPos != target || liveLensVelocity != 0f) {
                    dualSpring.snapTo(target)
                    liveHeadPos = target
                    liveTailPos = target
                    liveLensVelocity = 0f
                }
                lastNanos = 0L
                dualSpringWake.receive()
                continue
            }
            if (!held && dualSpring.isAtRest(target)) {
                dualSpring.snapTo(target)
                liveHeadPos = target
                liveTailPos = target
                liveLensVelocity = 0f
                lastNanos = 0L
                dualSpringWake.receive()
                continue
            }
            val now = withFrameNanos { it }
            val dt = if (lastNanos == 0L) 1f / 120f else ((now - lastNanos) / 1e9f).coerceIn(0f, 0.05f)
            lastNanos = now
            val effectiveTimeScale = (currentMotion.slowMotionFactor * currentJellyTimeScale)
                .coerceIn(0.05f, 2.0f)
            val snap = dualSpring.step(
                target = dualSpringTarget,
                dtSeconds = dt,
                held = isActivelyDragging,
                timeScale = effectiveTimeScale,
                reduceMotion = currentReduceMotion,
            )
            liveHeadPos = snap.pos
            liveTailPos = snap.tail
            liveLensVelocity = snap.velocity
        }
    }

    // Synchronize external tab changes with Mochi TabBarState dual-spring glide
    LaunchedEffect(selectedPrimaryIndex, isPointerActive, motion, reduceMotion) {
        if (!isPointerActive) {
            if (selectedPrimaryIndex >= 0) {
                dualSpringTarget = selectedPrimaryIndex.toFloat()
                dualSpringWake.trySend(Unit)
                launch {
                    lensAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = motion.softFadeSpring(),
                    )
                }
            } else {
                launch {
                    lensAlpha.animateTo(
                        targetValue = 0f,
                        animationSpec = motion.softFadeSpring(),
                    )
                }
            }
        }
    }

    val capsuleHorizontalPadding = DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP.dp
    val capsuleVerticalPadding = DOCK_ACTIVE_PILL_VERTICAL_INSET_DP.dp
    val capsuleHorizontalPaddingPx = with(density) { capsuleHorizontalPadding.toPx() }
    val capsuleVerticalPaddingPx = with(density) { capsuleVerticalPadding.toPx() }
    val dragSlopPx = with(density) { 6.dp.toPx() }
    val slideExpandThresholdPx = with(density) { SLIDE_TO_EXPAND_THRESHOLD_DP.dp.toPx() }
    val holdCancelVerticalPx = with(density) { 18.dp.toPx() }
    val highlightedIndex = if (dragPreviewIndex >= 0) dragPreviewIndex else selectedPrimaryIndex
    val liveLensEngine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val effectiveBackdropDarkness = backdropDarkness?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f
    val currentExpandFractionProvider by rememberUpdatedState(expandFractionProvider)
    val currentBackdropDarknessProvider by rememberUpdatedState(backdropDarknessProvider)
    val readExpandFraction: () -> Float = remember(expandFraction) {
        { currentExpandFractionProvider?.invoke() ?: expandFraction }
    }
    val readBackdropDarkness: () -> Float? = remember(backdropDarkness) {
        { currentBackdropDarknessProvider?.invoke() ?: backdropDarkness }
    }
    val readEffectiveBackdropDarkness: () -> Float = remember(colors.isDark, effectiveBackdropDarkness) {
        {
            val raw = currentBackdropDarknessProvider?.invoke() ?: backdropDarkness
            raw?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f
        }
    }
    // Dark/OLED faces are clamped to the dark preset by `LiquidGlassFaceRecipe`
    // (`DARK_THEME_MIN_DARK_FRACTION`). Foreground ink and the outer contact stroke must use the
    // same lower bound, otherwise a bright cover in dark mode paints near-black text on a dark
    // glass face.
    val readSurfaceDarkness: () -> Float? = remember(colors.isDark) {
        {
            val raw = readBackdropDarkness()
            if (colors.isDark) {
                max(raw ?: 0f, LiquidGlassFaceRecipe.DARK_THEME_MIN_DARK_FRACTION)
            } else {
                raw
            }
        }
    }
    // Composition-time twin for the non-provider API surface (no extra snapshot reads).
    val staticSurfaceDarkness: Float? = if (colors.isDark) {
        max(backdropDarkness ?: 0f, LiquidGlassFaceRecipe.DARK_THEME_MIN_DARK_FRACTION)
    } else {
        backdropDarkness
    }
    // Interpolate directly from the single unified animated backdropDarkness so capsule fill,
    // resting mask/border, and bottom edge gradient scrim transition in 100% visual lockstep.
    val dockTint = resolveDockGlassTint(
        colors = colors,
        engine = liveLensEngine,
        isMiniPlayer = false,
        palette = dynamicPalette,
        backdropDarkness = staticSurfaceDarkness,
    )
    val dockOptics = opticsTuning.dockCapsule
    val showLensLayer by remember(readExpandFraction) {
        derivedStateOf { computeTabCapsuleMorphAlphas(readExpandFraction()).lensVisibilityAlpha > 0.001f }
    }
    val showCollapsedIconLayer by remember(readExpandFraction) {
        derivedStateOf { computeTabCapsuleMorphAlphas(readExpandFraction()).collapsedIconAlpha > 0.001f }
    }
    val showExpandedTabsLayer by remember(readExpandFraction) {
        derivedStateOf { computeTabCapsuleMorphAlphas(readExpandFraction()).expandedTabsAlpha > 0.001f }
    }
    val isCollapsedSemanticsActive by remember(readExpandFraction) {
        derivedStateOf { readExpandFraction() <= 0.55f }
    }
    val readForeground = rememberDockAdaptiveForeground(readSurfaceDarkness)
    var measuredCapsuleWidthPx by remember { mutableFloatStateOf(expandedMaxWidthPx) }
    // Nested capture of the Dock's own composited content: the frosted glass face plus the tab
    // icons and labels. The sliding lens samples this instead of the raw page backdrop so it
    // refracts an already-frosted, icon-bearing surface rather than letting unblurred page
    // pixels punch through the dock glass.
    val dockContentBackdrop = rememberLiquidBackdrop()
    // Accent-tinted icon row, recorded into its own layer and replayed only into the offscreen
    // capture (never onto the screen). This is what puts accent glyphs in the lens' refraction
    // input without painting a second icon on top of the pill.
    val accentIconsLayer = rememberGraphicsLayer()
    // Reused every frame for the neutral-pass pill cut (no per-frame Path allocation).
    val neutralPassCutPath = remember { Path() }

    // Plain Box (eliminating BoxWithConstraints Subcomposition overhead per MochiTabBar) so
    // Mochi-style placedAt layout-phase width morphing runs at 120Hz with zero recomposition
    // and strictly 1:1 undistorted icon/label/capsule rendering.
    Box(
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .onSizeChanged { measuredCapsuleWidthPx = it.width.toFloat() }
            .systemGestureExclusion()
            // Keep keys strictly invariant across minimize <-> expand so the same pointer stream
            // stays alive seamlessly from hold/right-slide expansion into live lens scrubbing.
            .pointerInput(
                primaryTabs,
                capsuleHorizontalPaddingPx,
                dragSlopPx,
                slideExpandThresholdPx,
                holdCancelVerticalPx,
            ) {
                var pressAnimJob: Job? = null
                var lensEngageJob: Job? = null
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startedSearchCollapsed = currentIsSearchCollapsedMode
                    val startedMinimized = currentIsMinimized && !startedSearchCollapsed
                    val engageLensOnDown = shouldEngageDockLensOnPointerDown(
                        startedMinimized = startedMinimized,
                        startedSearchCollapsed = startedSearchCollapsed,
                    )
                    val initialWidthPx = if (startedMinimized && currentExpandedWidthPx > 1f) {
                        currentExpandedWidthPx
                    } else {
                        size.width.toFloat().coerceAtLeast(1f)
                    }
                    val downProgress = AmTabLensMath.computeRubberBandDragProgress(
                        pointerX = down.position.x,
                        containerWidthPx = initialWidthPx,
                        tabCount = primaryTabs.size,
                        horizontalPaddingPx = capsuleHorizontalPaddingPx,
                    )
                    val downIndex = AmTabLensMath.resolveTargetIndex(downProgress, primaryTabs.size)

                    var hasDragged = false
                    var hasPulledContainer = false
                    var expandedDuringThisGesture = false
                    var holdCancelledByVerticalDrag = false
                    var lastPreviewIndex = if (currentSelectedPrimaryIndex >= 0) {
                        currentSelectedPrimaryIndex
                    } else {
                        downIndex
                    }
                    var lastProgress = if (currentSelectedPrimaryIndex >= 0) {
                        liveHeadPos
                    } else {
                        downIndex.toFloat()
                    }
                    var lastReleaseX = down.position.x
                    var lastDragDxPx = 0f
                    var lastDragDyPx = 0f
                    var lastTimeMs = down.uptimeMillis
                    var releasedCleanly = false
                    val gestureStartNanos = System.nanoTime()

                    fun resolveScrubWidthPx(): Float =
                        if (startedMinimized && currentExpandedWidthPx > 1f) {
                            currentExpandedWidthPx
                        } else {
                            size.width.toFloat().coerceAtLeast(1f)
                        }

                    fun triggerExpandIntoLiveScrub(pointerX: Float, eventTimeMs: Long) {
                        if (expandedDuringThisGesture) return
                        expandedDuringThisGesture = true
                        hasDragged = true
                        hasPulledContainer = true
                        isLensSessionActive = true
                        isActivelyDragging = true
                        haptics.tick()
                        currentOnExpandFromMinimized?.invoke()

                        val liveProgress = AmTabLensMath.computeRubberBandDragProgress(
                            pointerX = pointerX,
                            containerWidthPx = resolveScrubWidthPx(),
                            tabCount = primaryTabs.size,
                            horizontalPaddingPx = capsuleHorizontalPaddingPx,
                        )
                        lastProgress = liveProgress
                        activeDragProgress = liveProgress
                        dualSpring.snapTo(liveProgress)
                        liveHeadPos = liveProgress
                        liveTailPos = liveProgress
                        dualSpringTarget = liveProgress
                        dualSpringWake.trySend(Unit)
                        lastTimeMs = eventTimeMs
                        val previewIdx = AmTabLensMath.resolveTargetIndex(liveProgress, primaryTabs.size)
                        dragPreviewIndex = previewIdx
                        lastPreviewIndex = previewIdx
                        scope.launch {
                            lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                        }
                        lensEngageJob?.cancel()
                        lensEngageJob = scope.launch {
                            lensEngageProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(
                                    dampingRatio = DOCK_LENS_ENGAGE_ATTACK_DAMPING,
                                    stiffness = currentMotion.effectiveStiffness(DOCK_LENS_ENGAGE_ATTACK_STIFFNESS),
                                ),
                            )
                        }
                    }

                    isPointerActive = true
                    isLensSessionActive = engageLensOnDown
                    isActivelyDragging = false
                    activeDragProgress = lastProgress
                    activeContainerDragDxPx = 0f
                    activeContainerDragDyPx = 0f
                    dragVelocityTabsPerSec = 0f
                    fingerPointerX = down.position.x
                    fingerPointerY = down.position.y
                    if (!startedMinimized && !startedSearchCollapsed && currentSelectedPrimaryIndex < 0) {
                        dragPreviewIndex = downIndex
                        dualSpring.snapTo(downIndex.toFloat())
                        liveHeadPos = downIndex.toFloat()
                        liveTailPos = downIndex.toFloat()
                        dualSpringTarget = downIndex.toFloat()
                        scope.launch {
                            lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                        }
                    }
                    pressAnimJob?.cancel()
                    lensEngageJob?.cancel()
                    scope.launch {
                        if (containerDragOffsetPx.value != 0f) {
                            launch {
                                containerDragOffsetPx.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.72f,
                                        stiffness = currentMotion.effectiveStiffness(360f),
                                    ),
                                )
                            }
                        }
                        if (containerDragOffsetYPx.value != 0f) {
                            launch {
                                containerDragOffsetYPx.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.72f,
                                        stiffness = currentMotion.effectiveStiffness(360f),
                                    ),
                                )
                            }
                        }
                    }
                    pressAnimJob = scope.launch {
                        pressProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.54f,
                                stiffness = currentMotion.effectiveStiffness(320f),
                            ),
                        )
                    }
                    if (engageLensOnDown) {
                        lensEngageJob = scope.launch {
                            lensEngageProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(
                                    dampingRatio = DOCK_LENS_ENGAGE_ATTACK_DAMPING,
                                    stiffness = currentMotion.effectiveStiffness(DOCK_LENS_ENGAGE_ATTACK_STIFFNESS),
                                ),
                            )
                        }
                    }

                    val pointerId = down.id
                    while (true) {
                        val event = if (startedMinimized && !expandedDuringThisGesture && !holdCancelledByVerticalDrag) {
                            val elapsedMs = (System.nanoTime() - gestureStartNanos) / 1_000_000L
                            val remainingMs = HOLD_TO_EXPAND_DELAY_MS - elapsedMs
                            if (remainingMs <= 0L) {
                                triggerExpandIntoLiveScrub(
                                    pointerX = lastReleaseX,
                                    eventTimeMs = lastTimeMs + elapsedMs.coerceAtLeast(1L),
                                )
                                awaitPointerEvent()
                            } else {
                                val timedEvent = withTimeoutOrNull(remainingMs) {
                                    awaitPointerEvent()
                                }
                                if (timedEvent == null) {
                                    triggerExpandIntoLiveScrub(
                                        pointerX = lastReleaseX,
                                        eventTimeMs = lastTimeMs + HOLD_TO_EXPAND_DELAY_MS,
                                    )
                                    continue
                                }
                                timedEvent
                            }
                        } else {
                            awaitPointerEvent()
                        }

                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        lastReleaseX = change.position.x
                        fingerPointerX = change.position.x
                        fingerPointerY = change.position.y
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                            if (hasDragged || hasPulledContainer || expandedDuringThisGesture) {
                                change.consume()
                            }
                            releasedCleanly = true
                            break
                        }

                        val rawDragDx = change.position.x - down.position.x
                        val rawDragDy = change.position.y - down.position.y
                        lastDragDxPx = rawDragDx
                        lastDragDyPx = rawDragDy
                        activeContainerDragDxPx = rawDragDx
                        activeContainerDragDyPx = rawDragDy

                        if (startedSearchCollapsed) {
                            val distFromDown = hypot(rawDragDx.toDouble(), rawDragDy.toDouble()).toFloat()
                            if (!hasPulledContainer && distFromDown >= dragSlopPx) {
                                hasPulledContainer = true
                            }
                            if (hasPulledContainer) {
                                change.consume()
                            }
                            continue
                        } else if (startedMinimized && !expandedDuringThisGesture) {
                            if (shouldTriggerMinimizedSlideExpand(rawDragDx, rawDragDy, slideExpandThresholdPx)) {
                                change.consume()
                                triggerExpandIntoLiveScrub(
                                    pointerX = change.position.x,
                                    eventTimeMs = change.uptimeMillis,
                                )
                            } else if (shouldCancelMinimizedHold(rawDragDx, rawDragDy, holdCancelVerticalPx)) {
                                holdCancelledByVerticalDrag = true
                            }
                            if (!expandedDuringThisGesture) {
                                val distFromDown = hypot(rawDragDx.toDouble(), rawDragDy.toDouble()).toFloat()
                                if (!hasPulledContainer && distFromDown >= dragSlopPx) {
                                    hasPulledContainer = true
                                }
                                if (hasPulledContainer) {
                                    change.consume()
                                }
                                continue
                            }
                        } else {
                            val distFromDown = hypot(rawDragDx.toDouble(), rawDragDy.toDouble()).toFloat()
                            if (!hasPulledContainer && distFromDown >= dragSlopPx) {
                                hasPulledContainer = true
                            }
                            val dxFromDown = abs(rawDragDx)
                            if (!hasDragged && dxFromDown >= dragSlopPx) {
                                hasDragged = true
                                isLensSessionActive = true
                                isActivelyDragging = true
                                if (lensEngageJob?.isActive != true && lensEngageProgress.value < 0.99f) {
                                    lensEngageJob = scope.launch {
                                        lensEngageProgress.animateTo(
                                            targetValue = 1f,
                                            animationSpec = spring(
                                                dampingRatio = DOCK_LENS_ENGAGE_ATTACK_DAMPING,
                                                stiffness = currentMotion.effectiveStiffness(DOCK_LENS_ENGAGE_ATTACK_STIFFNESS),
                                            ),
                                        )
                                    }
                                }
                            }

                            if (hasPulledContainer) {
                                change.consume()
                            }
                        }

                        if (hasDragged) {
                            val nextProgress = AmTabLensMath.computeRubberBandDragProgress(
                                pointerX = change.position.x,
                                containerWidthPx = resolveScrubWidthPx(),
                                tabCount = primaryTabs.size,
                                horizontalPaddingPx = capsuleHorizontalPaddingPx,
                            )
                            val dtSec = ((change.uptimeMillis - lastTimeMs).coerceAtLeast(1L)) / 1000f
                            val instVel = ((nextProgress - lastProgress) / dtSec).coerceIn(-12f, 12f)
                            dragVelocityTabsPerSec = lerp(dragVelocityTabsPerSec, instVel, 0.35f)
                            scope.launch {
                                dragVelocityAnim.snapTo(dragVelocityTabsPerSec)
                                dragVelocityAnim.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.85f,
                                        stiffness = currentMotion.effectiveStiffness(180f),
                                    ),
                                )
                            }
                            lastProgress = nextProgress
                            activeDragProgress = nextProgress
                            dualSpringTarget = nextProgress
                            dualSpringWake.trySend(Unit)
                            lastTimeMs = change.uptimeMillis

                            val previewIdx = AmTabLensMath.resolveTargetIndex(nextProgress, primaryTabs.size)
                            dragPreviewIndex = previewIdx
                            if (previewIdx != lastPreviewIndex) {
                                lastPreviewIndex = previewIdx
                                haptics.tick()
                            }
                        }
                    }

                    // Resolve synchronously from lastProgress so release never races with async snapTo
                    val releaseProgress = if (hasDragged) {
                        lastProgress
                    } else {
                        AmTabLensMath.computeRubberBandDragProgress(
                            pointerX = lastReleaseX,
                            containerWidthPx = resolveScrubWidthPx(),
                            tabCount = primaryTabs.size,
                            horizontalPaddingPx = capsuleHorizontalPaddingPx,
                        )
                    }
                    val finalIndex = AmTabLensMath.resolveTargetIndex(releaseProgress, primaryTabs.size)

                    isPointerActive = false
                    isLensSessionActive = false
                    isActivelyDragging = false
                    activeContainerDragDxPx = 0f
                    activeContainerDragDyPx = 0f
                    dragPreviewIndex = -1
                    dragVelocityTabsPerSec = 0f

                    val reboundSpring = spring<Float>(
                        dampingRatio = 0.58f,
                        stiffness = currentMotion.effectiveStiffness(260f),
                    )
                    // Critically damped release ensures pressProgress & lensEngageProgress settle
                    // monotonically 1f -> 0f with zero negative undershoot and zero rebound flash.
                    val pressReleaseSpring = spring<Float>(
                        dampingRatio = DOCK_PRESS_RELEASE_DAMPING,
                        stiffness = currentMotion.effectiveStiffness(DOCK_PRESS_RELEASE_STIFFNESS),
                    )
                    val shouldPulseTap = shouldPulseDockTapLens(
                        releasedCleanly = releasedCleanly,
                        hasDragged = hasDragged,
                        startedMinimized = startedMinimized,
                        startedSearchCollapsed = startedSearchCollapsed,
                        currentEngageProgress = lensEngageProgress.value,
                    )
                    val pulseDurationMs = computeDockTapPulseDurationMs(currentMotion.slowMotionFactor)
                    pressAnimJob?.cancel()
                    lensEngageJob?.cancel()
                    pressAnimJob = scope.launch {
                        if (shouldPulseTap && pressProgress.value < DOCK_TAP_LENS_PULSE_THRESHOLD) {
                            pressProgress.animateTo(
                                targetValue = DOCK_TAP_LENS_PULSE_PEAK,
                                animationSpec = tween(durationMillis = pulseDurationMs),
                            )
                        }
                        pressProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = pressReleaseSpring,
                        )
                    }
                    if (shouldPulseTap || lensEngageProgress.value > 0.0001f) {
                        lensEngageJob = scope.launch {
                            if (shouldPulseTap) {
                                lensEngageProgress.animateTo(
                                    targetValue = DOCK_TAP_LENS_PULSE_PEAK,
                                    animationSpec = tween(durationMillis = pulseDurationMs),
                                )
                            }
                            lensEngageProgress.animateTo(
                                targetValue = 0f,
                                animationSpec = pressReleaseSpring,
                            )
                        }
                    }
                    scope.launch {
                        launch {
                            dragVelocityAnim.animateTo(0f, currentMotion.tabLensSpring())
                        }
                        launch {
                            if (abs(lastDragDxPx) > 0.5f) {
                                containerDragOffsetPx.snapTo(lastDragDxPx)
                            }
                            containerDragOffsetPx.animateTo(
                                targetValue = 0f,
                                animationSpec = reboundSpring,
                            )
                        }
                        launch {
                            if (abs(lastDragDyPx) > 0.5f) {
                                containerDragOffsetYPx.snapTo(lastDragDyPx)
                            }
                            containerDragOffsetYPx.animateTo(
                                targetValue = 0f,
                                animationSpec = reboundSpring,
                            )
                        }
                    }

                    if (releasedCleanly) {
                        if (startedSearchCollapsed) {
                            val targetTab = currentCollapsedTab
                            val targetIdx = primaryTabs.indexOf(targetTab).coerceAtLeast(0)
                            haptics.tick()
                            currentOnSelectTab(targetTab)
                            dualSpring.snapTo(targetIdx.toFloat())
                            liveHeadPos = targetIdx.toFloat()
                            liveTailPos = targetIdx.toFloat()
                            dualSpringTarget = targetIdx.toFloat()
                            scope.launch {
                                lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                            }
                        } else if (startedMinimized && !expandedDuringThisGesture) {
                            if (!holdCancelledByVerticalDrag) {
                                haptics.tick()
                                currentOnExpandFromMinimized?.invoke()
                                val targetTab = currentCollapsedTab
                                val collapsedIdx = primaryTabs.indexOf(targetTab).coerceAtLeast(0)
                                if (
                                    shouldDispatchPrimaryTabSelection(
                                        targetTab = targetTab,
                                        selectedTab = currentSelectedTab,
                                        startedMinimized = true,
                                        startedSearchCollapsed = false,
                                        hasExpandFromMinimizedCallback = currentOnExpandFromMinimized != null,
                                    )
                                ) {
                                    currentOnSelectTab(targetTab)
                                }
                                dualSpringTarget = collapsedIdx.toFloat()
                                dualSpringWake.trySend(Unit)
                                scope.launch {
                                    lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                                }
                            }
                        } else {
                            if (!hasDragged) {
                                haptics.tick()
                            }
                            val targetTab = primaryTabs[finalIndex]
                            if (
                                shouldDispatchPrimaryTabSelection(
                                    targetTab = targetTab,
                                    selectedTab = currentSelectedTab,
                                    startedMinimized = startedMinimized,
                                    startedSearchCollapsed = false,
                                    hasExpandFromMinimizedCallback = currentOnExpandFromMinimized != null,
                                )
                            ) {
                                currentOnSelectTab(targetTab)
                            }
                            dualSpringTarget = finalIndex.toFloat()
                            dualSpringWake.trySend(Unit)
                            scope.launch {
                                lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                            }
                        }
                    } else {
                        val restoreIdx = currentSelectedPrimaryIndex
                        if (restoreIdx >= 0) {
                            dualSpringTarget = restoreIdx.toFloat()
                            dualSpringWake.trySend(Unit)
                        } else {
                            scope.launch {
                                lensAlpha.animateTo(0f, currentMotion.softFadeSpring())
                            }
                        }
                    }
                }
            },
    ) {
        val resolvedExpandedWidthPx = if (expandedMaxWidthPx > 1f) {
            expandedMaxWidthPx
        } else {
            measuredCapsuleWidthPx.coerceAtLeast(1f)
        }
        val innerWidthDp = with(density) {
            (resolvedExpandedWidthPx - capsuleHorizontalPaddingPx * 2f).coerceAtLeast(1f).toDp()
        }
        val slotWidthDp = innerWidthDp / primaryTabs.size
        val slotWidthPx = with(density) { slotWidthDp.toPx() }.coerceAtLeast(1f)
        // Subtle Mochi TabBarState track follow capped strictly at <= 4dp x 2dp
        val maxContainerPullXPx = with(density) { AmTabLensMath.TAB_TRACK_MAX_FOLLOW_X_DP.dp.toPx() }
        val maxContainerPullYPx = with(density) { AmTabLensMath.TAB_TRACK_MAX_FOLLOW_Y_DP.dp.toPx() }
        val isTabMotionActive by remember {
            derivedStateOf {
                !reduceMotion && (
                    isPointerActive ||
                        isActivelyDragging ||
                        abs(liveHeadPos - liveTailPos) > 0.002f ||
                        abs(liveLensVelocity) > 0.01f
                    )
            }
        }

            // Accent icon row recorder: invisible on screen (alpha = 0), but its pixels are
            // recorded into `accentIconsLayer`, which the capture's `onDrawOverlay` replays into
            // the offscreen lens input. Geometry mirrors the neutral pass exactly.
            if (showExpandedTabsLayer) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 0f }
                        .padding(horizontal = capsuleHorizontalPadding, vertical = capsuleVerticalPadding),
                ) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .wrapContentWidth(Alignment.Start, unbounded = true)
                            .width(innerWidthDp)
                            .fillMaxHeight()
                            .drawWithContent {
                                val visibleW = (measuredCapsuleWidthPx - capsuleHorizontalPaddingPx * 2f)
                                    .coerceAtLeast(0f)
                                if (visibleW <= 0f) return@drawWithContent
                                accentIconsLayer.record {
                                    // Same collapse clip as the neutral pass, recorded into the
                                    // layer so the refracted row shrinks in lockstep with it.
                                    clipRect(right = visibleW) {
                                        this@drawWithContent.drawContent()
                                    }
                                }
                                // Deliberately NOT painted to the screen: these accent glyphs
                                // exist only inside the lens' offscreen refraction input.
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        primaryTabs.forEachIndexed { index, destination ->
                            AmFloatingTabItem(
                                destination = destination,
                                selected = index == highlightedIndex,
                                bounceSelected = destination == selectedTab,
                                tabIndex = index,
                                isMotionActive = isTabMotionActive,
                                indicatorProgressProvider = { liveHeadPos },
                                unselectedTint = ColorProducer { readForeground().primaryInk },
                                lensProximityProvider = {
                                    val proximity = AmTabLensMath.computeTabLabelSelectionWeight(liveHeadPos, index)
                                    proximity * pressProgress.value.coerceIn(0f, 1.15f)
                                },
                                onSemanticClick = {},
                                modifier = Modifier.weight(1f),
                                accentOverlay = true,
                            )
                        }
                    }
                }
            }

        // ── Dock content capture stage ────────────────────────────────────────────
        // Everything the lens should refract is recorded into `dockContentBackdrop`: the frosted
        // dock face PLUS the accent-coloured icon row. The accent row is supplied through
        // `onDrawOverlay`, which writes only into the offscreen capture and never onto the screen —
        // so the accent glyphs exist in the lens input and nowhere else. On screen the neutral
        // white icons are painted outside this capture and clipped to everything except the pill,
        // making the two passes exact complements with exactly one glyph visible per pixel.
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidGlassSource(
                    backdrop = dockContentBackdrop,
                    enabled = blurEnabled && backdrop != null,
                    onDrawOverlay = { _ ->
                        // Accent icon row, pre-recorded into its own layer, replayed ONLY into the
                        // offscreen capture so the lens refracts accent glyphs.
                        if (accentIconsLayer.size.height > 0) {
                            // The recording is in row-local coordinates; the neutral pass (and the
                            // lens) sit one capsule inset in. Shift the replay so all three share
                            // a single origin.
                            translate(
                                left = capsuleHorizontalPaddingPx,
                                top = capsuleVerticalPaddingPx,
                            ) {
                                drawLayer(accentIconsLayer)
                            }
                        }
                    },
                ),
        ) {
            // Separate background glass capsule so the magnified Liquid Glass Lens Indicator can
            // swell and overflow past the top/bottom capsule borders unclipped, while the outer
            // capsule subtly swells (1.045x) and follows the finger within <= 4dp x 2dp.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val dragDxPx = if (isPointerActive) activeContainerDragDxPx else containerDragOffsetPx.value
                        val dragDyPx = if (isPointerActive) activeContainerDragDyPx else containerDragOffsetYPx.value
                        val follow = AmTabLensMath.computeSubtleTrackFollow(
                            dragDxPx = dragDxPx,
                            dragDyPx = dragDyPx,
                            containerWidthPx = size.width,
                            containerHeightPx = size.height,
                            maxFollowXPx = maxContainerPullXPx,
                            maxFollowYPx = maxContainerPullYPx,
                        )
                        val coupling = AmTabLensMath.computeContainerCoupling(
                            dragDeltaPx = dragDxPx,
                            containerWidthPx = size.width,
                            pressFraction = if (reduceMotion) 0f else pressProgress.value,
                            maxTranslationXPx = maxContainerPullXPx,
                            pressScale = DOCK_CONTAINER_PRESS_SCALE,
                            dragDyPx = dragDyPx,
                            containerHeightPx = size.height,
                            maxTranslationYPx = maxContainerPullYPx,
                        )
                        translationX = if (reduceMotion) 0f else follow.x
                        translationY = if (reduceMotion) 0f else follow.y
                        scaleX = coupling.scaleX
                        scaleY = coupling.scaleY
                    }
                    .liquidGlassSurface(
                        shape = AmShapes.Pill,
                        blurRadius = dockOptics.blurRadius,
                        tintColor = dockTint,
                        borderColor = colors.glassBorderHighlight,
                        blurEnabled = blurEnabled,
                        showBorder = true,
                        glassTier = glassTier,
                        backdrop = backdrop,
                        refractionHeight = dockOptics.refractionHeight,
                        refractionAmount = dockOptics.refractionAmount,
                        canSampleBackdrop = canSampleBackdrop,
                        elevationShadow = {
                            resolveLiquidGlassElevationShadow(
                                isDarkSurface = colors.isDark,
                                backdropDarkness = readSurfaceDarkness(),
                            )
                        },
                        outerContactStrokeColor = resolveLiquidGlassOuterContactStrokeColor(
                            isDarkSurface = colors.isDark,
                            backdropDarkness = staticSurfaceDarkness,
                        ),
                        tintColorProvider = if (backdropDarknessProvider != null) {
                            {
                                resolveDockGlassTint(
                                    colors = colors,
                                    engine = liveLensEngine,
                                    isMiniPlayer = false,
                                    palette = dynamicPalette,
                                    backdropDarkness = readSurfaceDarkness(),
                                )
                            }
                        } else {
                            null
                        },
                        outerContactStrokeColorProvider = if (backdropDarknessProvider != null) {
                            {
                                resolveLiquidGlassOuterContactStrokeColor(
                                    isDarkSurface = colors.isDark,
                                    backdropDarkness = readSurfaceDarkness(),
                                )
                            }
                        } else {
                            null
                        },
                        useFastRoundRect = useFastRoundRectProvider,
                        faceDarkFraction = effectiveBackdropDarkness,
                        faceDarkFractionProvider = readEffectiveBackdropDarkness,
                    )
                    .clip(CircleShape)
                    .drawWithContent {
                        drawContent()
                        val pressLift = pressProgress.value.coerceIn(0f, 1f)
                        if (pressLift > 0.002f) {
                            val liftAlpha = (if (colors.isDark) 0.055f else 0.04f) * pressLift
                            drawRect(color = Color.White.copy(alpha = liftAlpha))
                        }
                    },
            )

        }


        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (!reduceMotion) {
                        val dragDxPx = if (isPointerActive) activeContainerDragDxPx else containerDragOffsetPx.value
                        val dragDyPx = if (isPointerActive) activeContainerDragDyPx else containerDragOffsetYPx.value
                        val follow = AmTabLensMath.computeSubtleTrackFollow(
                            dragDxPx = dragDxPx,
                            dragDyPx = dragDyPx,
                            containerWidthPx = size.width,
                            containerHeightPx = size.height,
                            maxFollowXPx = maxContainerPullXPx,
                            maxFollowYPx = maxContainerPullYPx,
                        )
                        translationX = follow.x * 0.45f
                        translationY = follow.y * 0.45f
                    }
                }
                .padding(horizontal = capsuleHorizontalPadding, vertical = capsuleVerticalPadding),
        ) {
            fun activeLiquidIntensity(
                velocityTabsPerSec: Float,
                currentProgress: Float,
            ): Float {
                val engage = lensEngageProgress.value.coerceIn(0f, 1f)
                val targetIndex = if (dragPreviewIndex >= 0) {
                    dragPreviewIndex
                } else {
                    selectedPrimaryIndex.coerceAtLeast(0)
                }
                return computeDockLensOpticalIntensity(
                    pressProgress = engage,
                    velocityTabsPerSec = velocityTabsPerSec,
                    distanceToTarget = abs(currentProgress - targetIndex.toFloat()),
                    isPointerActive = isLensSessionActive,
                )
            }

            val restingTabFill = remember(colors.isDark, effectiveBackdropDarkness) {
                resolveTabLensSurfaceTokens(
                    isDark = colors.isDark,
                    liquidIntensity = 0f,
                    backdropDarkness = effectiveBackdropDarkness,
                )
            }
            val useExternalRestingMask = opticsTuning.gateDockRestingLens
            val tabLensStyle = remember(opticsTuning.gateDockRestingLens, useExternalRestingMask, restingTabFill) {
                LiquidSlidingLensStyle.TabBarDefault.copy(
                    gateRestingLens = opticsTuning.gateDockRestingLens,
                    externalRestingMask = useExternalRestingMask,
                    restingFillColor = restingTabFill.fillColor.copy(alpha = restingTabFill.liveFillAlpha),
                    restingBorderColor = restingTabFill.restingBorderColor,
                )
            }

            // Resolves the pill cut-out for the neutral pass. Every input is read from snapshot
            // state *inside the draw pass* (never during composition), so a drag invalidates
            // drawing only, and the cut can never diverge from what the lens is actually emitting:
            // no blur / no backdrop / un-samplable backdrop / resting lens all mean "do not cut".
            val resolveNeutralPassPillBounds: (Float) -> Rect? = { rowHeightPx ->
                val trail = AmTabLensMath.computeTrailIndicatorGeometry(
                    headPos = liveHeadPos,
                    tailPos = liveTailPos,
                )
                val liquid = activeLiquidIntensity(
                    if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity,
                    liveHeadPos,
                )
                val activeWeight = computeSlidingLensActiveWeight(
                    liquidIntensity = liquid,
                    restThreshold = tabLensStyle.restThreshold,
                    gateRestingLens = tabLensStyle.gateRestingLens,
                )
                if (!shouldCutNeutralPassForLens(
                        blurEnabled = blurEnabled,
                        hasBackdrop = backdrop != null,
                        canSampleBackdrop = canSampleBackdrop?.invoke() ?: true,
                        lensLayerVisible = showLensLayer,
                        backdropAlpha = computeSlidingLensBackdropAlpha(activeWeight),
                    )
                ) {
                    null
                } else {
                    val press = if (reduceMotion) {
                        0f
                    } else {
                        max(lensEngageProgress.value.coerceIn(0f, 1.18f), liquid * 0.78f)
                    }
                    val presence = lerp(0.92f, 1f, lensAlpha.value.coerceIn(0f, 1f))
                    val scaleX = (1f + (1.14f - 1f) * press) * trail.widthMultiplier * presence
                    computeDockLensPillBounds(
                        centerProgress = trail.centerProgress,
                        slotWidthPx = slotWidthPx,
                        expandFraction = readExpandFraction(),
                        scaleX = scaleX,
                        topPx = 0f,
                        heightPx = rowHeightPx,
                    )
                }
            }

            // Single continuous refractive Liquid Glass Lens Indicator (zero per-frame recompositions)
            val lensModifier = Modifier
                .width(slotWidthDp)
                .fillMaxHeight()
                .liquidSlidingLens(
                    shape = AmShapes.Pill,
                    style = tabLensStyle,
                    isDarkSurface = colors.isDark,
                    // Sample the Dock's own capture (frosted face + icons), never the raw page.
                    backdrop = if (blurEnabled && backdrop != null) dockContentBackdrop else null,
                    glassTier = glassTier,
                    frameProvider = {
                        val activeVel = if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity
                        val currentProgress = liveHeadPos
                        val liquid = activeLiquidIntensity(activeVel, currentProgress)
                        val deformation = AmTabLensMath.computeLiquidDeformation(
                            velocityTabsPerSec = activeVel,
                            pressFraction = max(lensEngageProgress.value.coerceIn(0f, 1.18f), liquid * 0.78f),
                            maxStretch = 0.08f,
                            pressScale = 1.14f,
                            pressScaleY = 1.24f,
                        )
                        val lensBlurDp = BottomBarBlurDefaults.resolveTabLensBlurDp(
                            activeProgress = liquid,
                        )
                        LiquidSlidingLensFrame(
                            liquidIntensity = liquid,
                            highlightBoost = max(deformation.highlightBoost, liquid),
                            chromaticBoost = liquid,
                            localFingerX = fingerPointerX - capsuleHorizontalPaddingPx - currentProgress * slotWidthPx,
                            localFingerY = fingerPointerY - capsuleVerticalPaddingPx,
                            blurDpOverride = lensBlurDp,
                            canSampleBackdrop = canSampleBackdrop?.invoke() ?: true,
                        )
                    },
                    layerBlock = {
                        val activeVel = if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity
                        val headProgress = liveHeadPos
                        val tailProgress = liveTailPos
                        val trailGeom = AmTabLensMath.computeTrailIndicatorGeometry(
                            headPos = headProgress,
                            tailPos = tailProgress,
                        )
                        val liquidPress = if (reduceMotion) {
                            0f
                        } else {
                            max(
                                lensEngageProgress.value.coerceIn(0f, 1.18f),
                                activeLiquidIntensity(activeVel, headProgress) * 0.78f,
                            )
                        }
                        val pressScaleX = 1f + (1.14f - 1f) * liquidPress
                        val pressScaleY = 1f + (1.24f - 1f) * liquidPress
                        val expand = readExpandFraction()
                        val lensMorphAlpha = computeTabCapsuleMorphAlphas(expand).lensVisibilityAlpha
                        val currentAlpha = (lensAlpha.value.coerceIn(0f, 1f) * lensMorphAlpha).coerceIn(0f, 1f)
                        val presenceScale = lerp(0.92f, 1f, currentAlpha)
                        translationX = trailGeom.centerProgress * slotWidthPx * expand
                        scaleX = pressScaleX * trailGeom.widthMultiplier * presenceScale
                        scaleY = pressScaleY * trailGeom.heightThinningScale * presenceScale
                        alpha = currentAlpha
                    },
                    onDrawSurface = { frame ->
                        val lensTokens = resolveTabLensSurfaceTokens(
                            isDark = colors.isDark,
                            liquidIntensity = frame.liquidIntensity,
                            backdropDarkness = readEffectiveBackdropDarkness(),
                        )
                        drawRect(lensTokens.fillColor.copy(alpha = lensTokens.liveFillAlpha))
                        if (lensTokens.brandTintAlpha > 0.001f) {
                            drawRect(color = colors.brandPrimary.copy(alpha = lensTokens.brandTintAlpha))
                        }
                    },
                    onDrawFallbackSurface = { frame ->
                        val lensTokens = resolveTabLensSurfaceTokens(
                            isDark = colors.isDark,
                            liquidIntensity = frame.highlightBoost,
                            backdropDarkness = readEffectiveBackdropDarkness(),
                        )
                        val corner = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    lensTokens.fillColor.copy(alpha = lensTokens.fallbackTopAlpha),
                                    lensTokens.fillColor.copy(alpha = lensTokens.fallbackBottomAlpha),
                                ),
                            ),
                            cornerRadius = corner,
                        )
                        if (lensTokens.brandTintAlpha > 0.001f) {
                            drawRoundRect(
                                color = colors.brandPrimary.copy(alpha = lensTokens.brandTintAlpha),
                                cornerRadius = corner,
                            )
                        }
                    },
                )

            if (showLensLayer) {
                if (useExternalRestingMask) {
                    val hasOpaqueBackdrop = liveLensEngine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP
                    // Quiet resting capsule mask underneath the active refractive glass layer:
                    // stays at alpha = 1f across the release crossfade so HWUI composites the
                    // fading glass layer linearly onto Dock + Mask with zero luminance flash.
                    Box(
                        modifier = Modifier
                            .width(slotWidthDp)
                            .fillMaxHeight()
                            .graphicsLayer {
                                val activeVel = if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity
                                val headProgress = liveHeadPos
                                val tailProgress = liveTailPos
                                val trailGeom = AmTabLensMath.computeTrailIndicatorGeometry(
                                    headPos = headProgress,
                                    tailPos = tailProgress,
                                )
                                val liquid = activeLiquidIntensity(activeVel, headProgress)
                                val activeWeight = computeSlidingLensActiveWeight(
                                    liquidIntensity = liquid,
                                    restThreshold = tabLensStyle.restThreshold,
                                    gateRestingLens = true,
                                )
                                val maskAlpha = computeSlidingLensRestingMaskAlpha(
                                    activeWeight = activeWeight,
                                    hasOpaqueBackdrop = hasOpaqueBackdrop,
                                )
                                val liquidPress = if (reduceMotion) {
                                    0f
                                } else {
                                    max(lensEngageProgress.value.coerceIn(0f, 1.18f), liquid * 0.78f)
                                }
                                val pressScaleX = 1f + (1.14f - 1f) * liquidPress
                                val pressScaleY = 1f + (1.24f - 1f) * liquidPress
                                val expand = readExpandFraction()
                                val lensMorphAlpha = computeTabCapsuleMorphAlphas(expand).lensVisibilityAlpha
                                val currentAlpha = (lensAlpha.value.coerceIn(0f, 1f) * lensMorphAlpha)
                                    .coerceIn(0f, 1f)
                                val presenceScale = lerp(0.92f, 1f, currentAlpha)
                                translationX = trailGeom.centerProgress * slotWidthPx * expand
                                scaleX = pressScaleX * trailGeom.widthMultiplier * presenceScale
                                scaleY = pressScaleY * trailGeom.heightThinningScale * presenceScale
                                alpha = (currentAlpha * maskAlpha).coerceIn(0f, 1f)
                            }
                            .clip(CircleShape)
                            .drawBehind {
                                val liveRestingFill = resolveTabLensSurfaceTokens(
                                    isDark = colors.isDark,
                                    liquidIntensity = 0f,
                                    backdropDarkness = readEffectiveBackdropDarkness(),
                                )
                                drawRect(liveRestingFill.fillColor.copy(alpha = liveRestingFill.liveFillAlpha))
                                if (liveRestingFill.restingBorderColor.alpha > 0.001f) {
                                    val corner = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                                    drawRoundRect(
                                        color = liveRestingFill.restingBorderColor,
                                        cornerRadius = corner,
                                        style = Stroke(width = 0.5.dp.toPx()),
                                    )
                                }
                            },
                    )
                }
                Box(modifier = lensModifier)
            }

            // Collapsed single-icon circle visual (smoothly crossfades out as capsule expands past 55%)
            if (showCollapsedIconLayer) {
                val showCollapsedBrandAccent = collapsedSelected || (isSearchCollapsedMode && isPointerActive)
                val collapsedSelectionWeightState = animateFloatAsState(
                    targetValue = if (showCollapsedBrandAccent) 1f else 0f,
                    animationSpec = tween(durationMillis = 160),
                    label = "am_collapsed_tab_selection_weight",
                )
                val collapsedTint = ColorProducer {
                    resolveTabItemForegroundColor(
                        unselectedInk = readForeground().primaryInk,
                        selectedInk = colors.brandPrimary,
                        selectionWeight = collapsedSelectionWeightState.value,
                    )
                }
                val collapsedSemanticsModifier = if (isCollapsedSemanticsActive) {
                    Modifier
                        .testTag(collapsedTab.testTag)
                        .semantics(mergeDescendants = true) {
                            this.selected = collapsedSelected
                            this.contentDescription = collapsedTab.label
                            this.role = Role.Tab
                            onClick(label = collapsedTab.label) {
                                haptics.tick()
                                val startedMinimized = !isSearchCollapsedMode
                                if (startedMinimized) {
                                    onExpandFromMinimized?.invoke()
                                }
                                if (
                                    shouldDispatchPrimaryTabSelection(
                                        targetTab = collapsedTab,
                                        selectedTab = selectedTab,
                                        startedMinimized = startedMinimized,
                                        startedSearchCollapsed = isSearchCollapsedMode,
                                        hasExpandFromMinimizedCallback = onExpandFromMinimized != null,
                                    )
                                ) {
                                    onSelectTab(collapsedTab)
                                }
                                true
                            }
                        }
                } else {
                    Modifier
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .aspectRatio(1f)
                        .graphicsLayer {
                            alpha = computeTabCapsuleMorphAlphas(readExpandFraction()).collapsedIconAlpha
                        }
                        .drawBehind {
                            val p = pressProgress.value.coerceIn(0f, 1f)
                            if (p > 0.01f) {
                                if (isSearchCollapsedMode) {
                                    drawCircle(
                                        color = colors.brandPrimary.copy(alpha = 0.22f * p),
                                        radius = size.minDimension * 0.48f,
                                        center = center,
                                    )
                                }
                                val coreAlpha = pressHighlightTuning.scaledAlpha(
                                    (if (colors.isDark) 0.15f else 0.18f) * p,
                                )
                                val midAlpha = pressHighlightTuning.scaledAlpha(
                                    (if (colors.isDark) 0.06f else 0.07f) * p,
                                )
                                if (coreAlpha > 0.001f) {
                                    val radius = (size.maxDimension * 0.82f).coerceAtLeast(24f)
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            0.0f to Color.White.copy(alpha = coreAlpha),
                                            0.55f to Color.White.copy(alpha = midAlpha),
                                            1.0f to Color.Transparent,
                                            center = center,
                                            radius = radius,
                                        ),
                                        radius = radius,
                                        center = center,
                                        blendMode = BlendMode.Plus,
                                    )
                                }
                            }
                        }
                        .then(collapsedSemanticsModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    AmTintedIcon(
                        painter = rememberVectorPainter(destinationIcon(collapsedTab)),
                        contentDescription = null,
                        tint = collapsedTint,
                        modifier = Modifier
                            .size(DOCK_COLLAPSED_ACTIVE_ICON_SIZE_DP.dp)
                            .mochiBounce(trigger = collapsedSelected, depth = 0.16f)
                            .graphicsLayer {
                                val s = 1f + 0.08f * pressProgress.value.coerceIn(0f, 1.15f)
                                scaleX = s
                                scaleY = s
                            },
                    )
                }
            }

            // ── Neutral (unselected) icon pass ──────────────────────────────────────────────
            // Drawn OUTSIDE the capture, and clipped to everything EXCEPT the lens pill. The pill
            // interior is supplied solely by the lens refracting the capture (which holds the same
            // icons in accent colour). Because the two passes are exact complements there is
            // always exactly one glyph on screen — never the old doubled/ghosted pair.
            // Pill geometry is resolved inside the draw pass (see `resolveNeutralPassPillBounds`)
            // so dragging never recomposes the dock, and the cut path is reused frame to frame.
            if (showExpandedTabsLayer) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .wrapContentWidth(Alignment.Start, unbounded = true)
                        .width(innerWidthDp)
                        .fillMaxHeight()
                        .graphicsLayer {
                            alpha = computeTabCapsuleMorphAlphas(readExpandFraction()).expandedTabsAlpha
                        }
                        .drawWithContent {
                            val visibleW = (measuredCapsuleWidthPx - capsuleHorizontalPaddingPx * 2f)
                                .coerceAtLeast(0f)
                            if (visibleW <= 0f) return@drawWithContent
                            clipRect(right = visibleW) {
                                val bounds = resolveNeutralPassPillBounds(size.height)
                                if (bounds != null && bounds.right > bounds.left) {
                                    // Cut the pill out: only the region OUTSIDE the drop paints.
                                    val pillHeight = size.height
                                    val radius = pillHeight * 0.5f
                                    neutralPassCutPath.rewind()
                                    neutralPassCutPath.addRoundRect(
                                        RoundRect(
                                            rect = Rect(
                                                left = bounds.left,
                                                top = 0f,
                                                right = bounds.right,
                                                bottom = pillHeight,
                                            ),
                                            cornerRadius = CornerRadius(radius, radius),
                                        ),
                                    )
                                    clipPath(path = neutralPassCutPath, clipOp = ClipOp.Difference) {
                                        this@drawWithContent.drawContent()
                                    }
                                } else {
                                    this@drawWithContent.drawContent()
                                }
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    primaryTabs.forEachIndexed { index, destination ->
                        AmFloatingTabItem(
                            destination = destination,
                            selected = index == highlightedIndex,
                            bounceSelected = destination == selectedTab,
                            tabIndex = index,
                            isMotionActive = isTabMotionActive,
                            indicatorProgressProvider = { liveHeadPos },
                            unselectedTint = ColorProducer { readForeground().primaryInk },
                            lensProximityProvider = {
                                val proximity = AmTabLensMath.computeTabLabelSelectionWeight(liveHeadPos, index)
                                proximity * pressProgress.value.coerceIn(0f, 1.15f)
                            },
                            onSemanticClick = {
                                haptics.tick()
                                onSelectTab(destination)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

        }
    }
}

@Composable
internal fun AmCircularGlassTabButton(
    destination: AmTabDestination,
    selected: Boolean,
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdropDarkness: Float? = null,
    iconSize: Dp = DOCK_SEARCH_ICON_EXPANDED_SIZE_DP.dp,
    canSampleBackdrop: (() -> Boolean)? = null,
    backdropDarknessProvider: (() -> Float)? = null,
) {
    val colors = AmTheme.colors
    val motion = LocalAmMotionConfig.current
    val icon = destinationIcon(destination)
    val readDarkness = { backdropDarknessProvider?.invoke() ?: backdropDarkness }
    val readForeground = rememberDockAdaptiveForeground(readDarkness)
    val circleSelectionWeightState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "am_circle_tab_selection_weight",
    )
    val animatedTint = ColorProducer {
        resolveTabItemForegroundColor(
            unselectedInk = readForeground().primaryInk,
            selectedInk = colors.brandPrimary,
            selectionWeight = circleSelectionWeightState.value,
        )
    }
    val selectionProgressState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = motion.tabLensSpring(),
        label = "am_circle_tab_selection",
    )
    val dynamicPalette = LocalLiquidGlassPalette.current
    val effectiveTier = if (blurEnabled) glassTier else LiquidGlassTier.FEATHER_STATIC
    val circleEngine = resolveGlassEngine(
        tier = effectiveTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val resolveCircleTint: (Float?) -> Color = { darkness ->
        resolveDockGlassTint(colors, circleEngine, false, dynamicPalette, darkness)
    }
    val dockOptics = LocalLiquidGlassTuning.current.optics.dockCapsule

    LiquidGlassCircleButton(
        onClick = onClick,
        contentDescription = destination.label,
        style = LiquidGlassStyle.CLEAR,
        tintColor = resolveCircleTint(backdropDarkness),
        tintColorProvider = backdropDarknessProvider?.let { { resolveCircleTint(it()) } },
        faceDarkFractionProvider = { readDarkness()?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f },
        backdrop = if (blurEnabled) backdrop else null,
        glassTier = effectiveTier,
        blurRadius = dockOptics.blurRadius,
        refractionHeight = dockOptics.refractionHeight,
        refractionAmount = dockOptics.refractionAmount,
        allowVerticalScrollYield = false,
        role = Role.Tab,
        canSampleBackdrop = canSampleBackdrop,
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .testTag(destination.testTag)
            .semantics {
                this.selected = selected
            },
    ) {
        Box(
            modifier = Modifier
                .padding(DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP.dp)
                .matchParentSize()
                .graphicsLayer {
                    val p = selectionProgressState.value.coerceIn(0f, 1.08f)
                    val s = lerp(0.76f, 1f, p)
                    scaleX = s
                    scaleY = s
                    alpha = p.coerceIn(0f, 1f)
                }
                .clip(CircleShape)
                .drawBehind {
                    val activeCircleFill = resolveTabLensSurfaceTokens(
                        isDark = colors.isDark,
                        liquidIntensity = 0f,
                        backdropDarkness = readDarkness() ?: if (colors.isDark) 1f else 0f,
                    )
                    drawRect(activeCircleFill.fillColor.copy(alpha = activeCircleFill.liveFillAlpha))
                },
        )
        AmTintedIcon(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            tint = animatedTint,
            modifier = Modifier
                .size(iconSize)
                .mochiBounce(trigger = selected, depth = 0.16f)
                .graphicsLayer {
                    val s = lerp(1f, 1.08f, selectionProgressState.value.coerceIn(0f, 1.08f))
                    scaleX = s
                    scaleY = s
                },
        )
    }
}

@Composable
private fun AmFloatingTabItem(
    destination: AmTabDestination,
    selected: Boolean,
    bounceSelected: Boolean = selected,
    tabIndex: Int,
    isMotionActive: Boolean,
    indicatorProgressProvider: () -> Float,
    onSemanticClick: () -> Unit,
    modifier: Modifier = Modifier,
    unselectedTint: ColorProducer,
    lensProximityProvider: () -> Float = { 0f },
    /**
     * Paints the item flat in the accent colour for the lens-masked pass. Geometry, proximity
     * scaling and bounce are deliberately **unchanged**: the accent pass must stay a pixel-exact
     * copy of the neutral pass (only the tint differs), otherwise the two passes seam at the lens
     * rim while icons scale or bounce.
     */
    accentOverlay: Boolean = false,
) {
    val colors = AmTheme.colors
    val icon = destinationIcon(destination)
    // Animate only selection weight (0f <-> 1f) so unselectedTint follows backdropDarkness
    // frame-for-frame in lockstep with MiniPlayer and Search controls without restarting a tween.
    val selectionWeightState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "am_floating_tab_selection_weight",
    )
    val animatedTint = ColorProducer {
        if (accentOverlay) {
            colors.brandPrimary
        } else {
            val weight = if (isMotionActive) {
                AmTabLensMath.computeTabLabelSelectionWeight(indicatorProgressProvider(), tabIndex)
            } else {
                selectionWeightState.value
            }
            resolveTabItemForegroundColor(
                unselectedInk = unselectedTint(),
                selectedInk = colors.brandPrimary,
                selectionWeight = weight,
            )
        }
    }
    val selectedBrandTint = remember(colors.brandPrimary) { ColorProducer { colors.brandPrimary } }
    val baseLabelStyle = AmTheme.typography.caption1
    val normalLabelStyle = remember(baseLabelStyle) {
        baseLabelStyle.copy(
            fontSize = DOCK_TAB_LABEL_FONT_SIZE_SP.sp,
            lineHeight = DOCK_TAB_LABEL_LINE_HEIGHT_SP.sp,
            fontWeight = FontWeight.Normal,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }
    val boldLabelStyle = remember(baseLabelStyle) {
        baseLabelStyle.copy(
            fontSize = DOCK_TAB_LABEL_FONT_SIZE_SP.sp,
            lineHeight = DOCK_TAB_LABEL_LINE_HEIGHT_SP.sp,
            fontWeight = FontWeight.SemiBold,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .graphicsLayer {
                // Geometry/animation is identical in both passes; only the tint differs.
                val activeBoost = lensProximityProvider().coerceIn(0f, 1.15f)
                val s = 1f + 0.12f * activeBoost
                scaleX = s
                scaleY = s
            }
            .then(
                if (accentOverlay) {
                    // Decorative duplicate: the neutral pass owns semantics and input.
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier
                        .testTag(destination.testTag)
                        .semantics(mergeDescendants = true) {
                            this.selected = selected
                            this.contentDescription = destination.label
                            this.role = Role.Tab
                            onClick(label = destination.label) {
                                onSemanticClick()
                                true
                            }
                        }
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AmTintedIcon(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            tint = animatedTint,
            modifier = Modifier
                .size(DOCK_TAB_ICON_SIZE_DP.dp)
                .mochiBounce(trigger = bounceSelected, depth = 0.16f),
        )
        Spacer(modifier = Modifier.height(DOCK_TAB_ICON_LABEL_GAP_DP.dp))
        if (!isMotionActive) {
            // Single text layer at rest: zero idle overhead
            BasicText(
                text = destination.label,
                color = animatedTint,
                style = if (selected) boldLabelStyle else normalLabelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            // Smooth Normal <-> SemiBold crossfade driven continuously by live indicator position
            Box(contentAlignment = Alignment.Center) {
                BasicText(
                    text = destination.label,
                    color = unselectedTint,
                    style = normalLabelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        alpha = 1f - AmTabLensMath.computeTabLabelSelectionWeight(
                            indicatorProgressProvider(),
                            tabIndex,
                        )
                    },
                )
                BasicText(
                    text = destination.label,
                    color = selectedBrandTint,
                    style = boldLabelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        alpha = AmTabLensMath.computeTabLabelSelectionWeight(
                            indicatorProgressProvider(),
                            tabIndex,
                        )
                    },
                )
            }
        }
    }
}

private fun destinationIcon(destination: AmTabDestination): ImageVector = when (destination) {
    AmTabDestination.LISTEN_NOW -> AmIcons.ListenNow
    AmTabDestination.LIBRARY -> AmIcons.Library
    AmTabDestination.SEARCH -> AmIcons.Search
}

/**
 * Single persistent Liquid Glass Search capsule that smoothly morphs between:
 * - State A (`expandFraction = 0f`): standalone circular Search tab button (`🔍`) with liquid
 *   press bloom & tactile swell.
 * - State B (`expandFraction = 1f, !isSearchActive`): wide Search Bar pill displaying leading `🔍`
 *   and placeholder text; tapping anywhere activates search input and opens the soft keyboard.
 * - State C / D (`expandFraction = 1f, isSearchActive`): live editable `BasicTextField` with
 *   brand-accent cursor, inline clear-text button when non-empty, and `ImeAction.Search` commit.
 */
@Composable
internal fun AmLiquidGlassSearchCapsule(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    isSearchMode: Boolean,
    isSearchActive: Boolean,
    expandFraction: Float,
    contentAlpha: Float,
    barHeightDp: Dp,
    collapsedIconSize: Dp,
    focusRequester: FocusRequester,
    focusRequestToken: Int,
    onEnterSearchTab: () -> Unit,
    onActivateSearchInput: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    backdropDarkness: Float? = null,
    placeholderText: String = "艺人、歌曲、专辑或流派",
    canSampleBackdrop: (() -> Boolean)? = null,
    modifier: Modifier = Modifier,
    backdropDarknessProvider: (() -> Float)? = null,
    useFastRoundRectProvider: (() -> Boolean)? = null,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val keyboardController = LocalSoftwareKeyboardController.current
    val glassTuning = LocalLiquidGlassTuning.current
    val highlightTuning = glassTuning.pressHighlight
    val dockOptics = glassTuning.optics.dockCapsule
    val dynamicPalette = LocalLiquidGlassPalette.current
    val buttonState = rememberLiquidButtonState()

    val effectiveTier = if (blurEnabled) glassTier else LiquidGlassTier.FEATHER_STATIC
    val resolvedEngine = resolveGlassEngine(
        tier = effectiveTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val currentSearchDarknessProvider by rememberUpdatedState(backdropDarknessProvider)
    val readSearchDarkness: () -> Float? = remember(backdropDarkness) {
        { currentSearchDarknessProvider?.invoke() ?: backdropDarkness }
    }
    val capsuleTint = resolveDockGlassTint(
        colors = colors,
        engine = resolvedEngine,
        isMiniPlayer = false,
        palette = dynamicPalette,
        backdropDarkness = backdropDarkness,
    )

    var lastHandledFocusToken by remember { mutableIntStateOf(focusRequestToken) }
    LaunchedEffect(isSearchMode, isSearchActive, focusRequestToken) {
        if (isSearchMode && isSearchActive && focusRequestToken > 0 && focusRequestToken != lastHandledFocusToken) {
            lastHandledFocusToken = focusRequestToken
            // Ensure BasicTextField node is attached before requesting focus & showing IME.
            withFrameNanos { }
            val focused = runCatching {
                focusRequester.requestFocus()
                true
            }.getOrElse { false }
            if (!focused) {
                withFrameNanos { }
                runCatching { focusRequester.requestFocus() }
            }
            keyboardController?.show()
        } else if (!isSearchActive) {
            lastHandledFocusToken = focusRequestToken
        }
    }

    val safeExpand = expandFraction.coerceIn(0f, 1f)
    val safeContentAlpha = contentAlpha.coerceIn(0f, 1f)
    val iconSizeDp = lerp(collapsedIconSize.value, 18f, safeExpand).dp
    val collapsedIconStartDp = ((barHeightDp.value - collapsedIconSize.value) * 0.5f).coerceAtLeast(8f)
    val iconStartDp = lerp(collapsedIconStartDp, 16f, safeExpand).dp
    val readForeground = rememberDockAdaptiveForeground(readSearchDarkness)
    val iconTint = ColorProducer {
        val inks = readForeground()
        lerpColor(inks.primaryInk, inks.secondaryInk, safeExpand)
    }

    val useLiquidTapGesture = !isSearchMode || !isSearchActive
    val gestureModifier = if (useLiquidTapGesture) {
        Modifier.liquidButtonGesture(
            state = buttonState,
            enabled = true,
            allowVerticalScrollYield = false,
            role = if (isSearchMode) Role.Button else Role.Tab,
            contentDescription = AmTabDestination.SEARCH.label,
            onClick = {
                haptics.tick()
                if (!isSearchMode) {
                    onEnterSearchTab()
                } else {
                    onActivateSearchInput()
                }
            },
        )
    } else {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) {
            onActivateSearchInput()
        }
    }

    Box(
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .testTag(if (isSearchMode) "bottom_docked_search_pill" else AmTabDestination.SEARCH.testTag)
            .semantics {
                if (!isSearchMode) {
                    this.selected = false
                    this.contentDescription = AmTabDestination.SEARCH.label
                    this.role = Role.Tab
                }
            }
            .then(gestureModifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Persistent Liquid Glass capsule surface with directional touch swell & highlight
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val def = buttonState.currentDeformation(size, density, reducedMotion)
                    val damp = if (isSearchMode) 0.45f else 1f
                    translationX = def.translationX * damp
                    translationY = def.translationY * damp
                    scaleX = lerp(1f, def.scaleX, damp)
                    scaleY = lerp(1f, def.scaleY, damp)
                    transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                }
                .liquidGlassSurface(
                    shape = AmShapes.Pill,
                    blurRadius = dockOptics.blurRadius,
                    tintColor = capsuleTint,
                    borderColor = colors.glassBorderHighlight,
                    blurEnabled = blurEnabled,
                    showBorder = true,
                    glassTier = effectiveTier,
                    backdrop = if (blurEnabled) backdrop else null,
                    refractionHeight = dockOptics.refractionHeight,
                    refractionAmount = dockOptics.refractionAmount,
                    canSampleBackdrop = canSampleBackdrop,
                    elevationShadow = {
                        resolveLiquidGlassElevationShadow(
                            isDarkSurface = colors.isDark,
                            backdropDarkness = readSearchDarkness(),
                        )
                    },
                    outerContactStrokeColor = resolveLiquidGlassOuterContactStrokeColor(
                        isDarkSurface = colors.isDark,
                        backdropDarkness = backdropDarkness,
                    ),
                    tintColorProvider = if (backdropDarknessProvider != null) {
                        {
                            resolveDockGlassTint(
                                colors = colors,
                                engine = resolvedEngine,
                                isMiniPlayer = false,
                                palette = dynamicPalette,
                                backdropDarkness = readSearchDarkness(),
                            )
                        }
                    } else {
                        null
                    },
                    outerContactStrokeColorProvider = if (backdropDarknessProvider != null) {
                        {
                            resolveLiquidGlassOuterContactStrokeColor(
                                isDarkSurface = colors.isDark,
                                backdropDarkness = readSearchDarkness(),
                            )
                        }
                    } else {
                        null
                    },
                    useFastRoundRect = useFastRoundRectProvider,
                    faceDarkFraction = backdropDarkness?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f,
                    faceDarkFractionProvider = { readSearchDarkness()?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f },
                )
                .clip(CircleShape)
                .drawWithContent {
                    drawContent()
                    if (buttonState.pressProgress > 0.002f) {
                        val def = buttonState.currentDeformation(size, density, reducedMotion)
                        val liveDarkness = readSearchDarkness()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                            ?: if (colors.isDark) 1f else 0f
                        val liveLightWeight = (1f - liveDarkness).coerceIn(0f, 1f)
                        drawLiquidInteractiveHighlight(
                            deformation = def,
                            shape = AmShapes.Pill,
                            highlightColor = Color.White,
                            isLightSurface = liveLightWeight >= 0.5f,
                            tuning = highlightTuning,
                            lightSurfaceWeight = liveLightWeight,
                        )
                    }
                },
        )

        // Leading search icon smoothly glides from centered circle icon -> search bar leading slot
        AmTintedIcon(
            painter = rememberVectorPainter(WeiloMochiIcons.search()),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier
                .padding(start = iconStartDp)
                .size(iconSizeDp)
                .mochiBounce(trigger = isSearchMode, depth = 0.16f)
                .graphicsLayer {
                    val def = buttonState.currentDeformation(size, density, reducedMotion)
                    val s = (1f + (def.scaleX + def.scaleY - 2f) * 0.14f).coerceIn(0.98f, 1.06f)
                    scaleX = s
                    scaleY = s
                },
        )

        // Search input / placeholder text revealed inside the expanding capsule
        if (safeContentAlpha > 0.01f) {
            val placeholderVisible = searchQuery.isEmpty()
            val placeholderAlphaSpec = rememberScaledFadeSpec(fadeOut = !placeholderVisible)
            val placeholderAlphaState = animateFloatAsState(
                targetValue = if (placeholderVisible) 1f else 0f,
                animationSpec = placeholderAlphaSpec,
                label = "dock_search_placeholder_alpha",
            )
            val showPlaceholder by remember {
                derivedStateOf { placeholderVisible || placeholderAlphaState.value > 0.001f }
            }
            val placeholderSettled by remember {
                derivedStateOf { placeholderVisible && placeholderAlphaState.value >= 0.999f }
            }

            val clearVisible = isSearchMode && isSearchActive && searchQuery.isNotEmpty()
            val clearScaleSpec = rememberScaledMochiSpring(
                if (clearVisible) AmMotion.Pop else AmMotion.Control,
            )
            val clearAlphaSpec = rememberScaledFadeSpec(fadeOut = !clearVisible)
            val clearScaleState = animateFloatAsState(
                targetValue = if (clearVisible) 1f else 0f,
                animationSpec = clearScaleSpec,
                label = "dock_search_clear_scale",
            )
            val clearAlphaState = animateFloatAsState(
                targetValue = if (clearVisible) 1f else 0f,
                animationSpec = clearAlphaSpec,
                label = "dock_search_clear_alpha",
            )
            val showClear by remember {
                derivedStateOf {
                    clearVisible || clearScaleState.value > 0.001f || clearAlphaState.value > 0.001f
                }
            }
            val closeIcon = WeiloMochiIcons.close()

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = safeContentAlpha }
                    .padding(start = iconStartDp + iconSizeDp + 10.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (showPlaceholder) {
                        BasicText(
                            text = placeholderText,
                            color = ColorProducer { readForeground().placeholderInk },
                            style = AmTheme.typography.body,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (placeholderSettled) {
                                Modifier
                            } else {
                                Modifier.graphicsLayer {
                                    alpha = placeholderAlphaState.value.coerceIn(0f, 1f)
                                }
                            },
                        )
                    }
                    if (isSearchMode && isSearchActive) {
                        AmDockSearchInput(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            ink = ColorProducer { readForeground().primaryInk },
                            accentColor = colors.brandPrimary,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    onCommitSearch(searchQuery)
                                    keyboardController?.hide()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .onFocusChanged { onFocusChanged(it.isFocused) }
                                .testTag("m1_search_input"),
                        )
                    } else if (searchQuery.isNotEmpty()) {
                        BasicText(
                            text = searchQuery,
                            color = ColorProducer { readForeground().primaryInk },
                            style = AmTheme.typography.body,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Inline quick clear-text icon inside the pill when typing so user can clear text
                // without leaving Active Search, aligned with MochiSearchBar Pop/Control + Fade/FadeOut.
                if (showClear) {
                    val clearBadgeColor = if (colors.isDark) {
                        Color.White.copy(alpha = 0.22f)
                    } else {
                        Color.Black.copy(alpha = 0.14f)
                    }
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .then(
                                if (clearVisible) {
                                    Modifier
                                        .testTag("m1_search_clear")
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = "清空关键词"
                                        }
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            haptics.tick()
                                            onSearchQueryChange("")
                                        }
                                } else {
                                    Modifier
                                },
                            )
                            .graphicsLayer {
                                val s = (0.5f + 0.5f * clearScaleState.value).coerceAtLeast(0f)
                                scaleX = s
                                scaleY = s
                                alpha = clearAlphaState.value.coerceIn(0f, 1f)
                            }
                            .clip(CircleShape)
                            .background(clearBadgeColor, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        AmTintedIcon(
                            painter = rememberVectorPainter(closeIcon),
                            contentDescription = null,
                            tint = ColorProducer { readForeground().primaryInk },
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
            }
        }
    }
}

// String BasicTextField takes a TextStyle, so confine color updates to this editable leaf.
@Composable
private fun AmDockSearchInput(
    value: String,
    onValueChange: (String) -> Unit,
    ink: ColorProducer,
    accentColor: Color,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
) {
    val cursorBrush = remember(accentColor) { SolidColor(accentColor) }
    val selectionColors = remember(accentColor) {
        TextSelectionColors(
            handleColor = accentColor,
            backgroundColor = accentColor.copy(alpha = 0.30f),
        )
    }
    CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = AmTheme.typography.body.copy(color = if (value.isEmpty()) Color.Unspecified else ink()),
            cursorBrush = cursorBrush,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            modifier = modifier,
        )
    }
}

/**
 * Right circular Liquid Glass `✕` cancel button shown beside the expanded Search Bar during
 * Active Search (both with keyboard open and keyboard dismissed).
 */
@Composable
internal fun AmCircularGlassCloseButton(
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdropDarkness: Float? = null,
    iconSize: Dp = 19.dp,
    canSampleBackdrop: (() -> Boolean)? = null,
    backdropDarknessProvider: (() -> Float)? = null,
) {
    val colors = AmTheme.colors
    val dynamicPalette = LocalLiquidGlassPalette.current
    val effectiveTier = if (blurEnabled) glassTier else LiquidGlassTier.FEATHER_STATIC
    val circleEngine = resolveGlassEngine(
        tier = effectiveTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val resolveCircleTint: (Float?) -> Color = { darkness ->
        resolveDockGlassTint(colors, circleEngine, false, dynamicPalette, darkness)
    }
    val dockOptics = LocalLiquidGlassTuning.current.optics.dockCapsule
    val readCloseDarkness = { backdropDarknessProvider?.invoke() ?: backdropDarkness }
    val readForeground = rememberDockAdaptiveForeground(readCloseDarkness)

    LiquidGlassCircleButton(
        onClick = onClick,
        contentDescription = "退出搜索",
        style = LiquidGlassStyle.CLEAR,
        tintColor = resolveCircleTint(backdropDarkness),
        tintColorProvider = backdropDarknessProvider?.let { { resolveCircleTint(it()) } },
        faceDarkFractionProvider = { readCloseDarkness()?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f },
        backdrop = if (blurEnabled) backdrop else null,
        glassTier = effectiveTier,
        blurRadius = dockOptics.blurRadius,
        refractionHeight = dockOptics.refractionHeight,
        refractionAmount = dockOptics.refractionAmount,
        allowVerticalScrollYield = false,
        role = Role.Button,
        canSampleBackdrop = canSampleBackdrop,
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .testTag("dock_search_close"),
    ) {
        AmTintedIcon(
            painter = rememberVectorPainter(WeiloMochiIcons.close()),
            contentDescription = null,
            tint = ColorProducer { readForeground().primaryInk },
            modifier = Modifier.size(iconSize),
        )
    }
}
