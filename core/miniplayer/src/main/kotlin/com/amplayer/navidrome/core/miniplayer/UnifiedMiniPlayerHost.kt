package com.amplayer.navidrome.core.miniplayer

import android.os.Build
import android.view.RoundedCorner
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.navigation.LocalMochiPredictiveBack
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.computeArtworkDropShadowParams
import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottomPx
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.rememberLiveNowPlayingCoverPainter
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidGlassExteriorShadowPainter
import com.amplayer.navidrome.core.liquidglass.optics.LiquidMorphVesselLensFrame
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidMorphVesselBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.drawInsetFeatheredGlassVeilInRect
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.coroutines.cancellation.CancellationException

private class MorphFrameMemo {
    private var lastRawProgress: Float = Float.NaN
    private var lastDirection: MiniPlayerMorphDirection? = null
    private var lastIsDragging: Boolean = false
    private var lastLatched: Boolean = false
    private var lastMiniRect: Rect? = null
    private var lastMiniArtRect: Rect? = null
    private var lastTargetRect: Rect? = null
    private var lastFullRect: Rect? = null
    private var lastTargetScale: Float = Float.NaN
    private var lastTargetCornerDp: Float = Float.NaN
    private var lastUseCompactAnchor: Boolean = false
    private var lastMaxArtworkCornerRatio: Float = Float.NaN
    private var lastUseFullBleedStageCurve: Boolean = false
    private var lastFrame: MiniPlayerMorphFrame? = null

    private var lastOpticalProgressBits: Int = 0
    private var lastOpticalClipContainer: Boolean = false
    private var lastOpticalActiveOwner: Boolean = false
    private var lastOpticalState: MiniPlayerVesselOpticalState? = null

    fun getOrCompute(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        isDragging: Boolean,
        latched: Boolean,
        miniRect: Rect,
        miniArtRect: Rect,
        targetRect: Rect,
        fullRect: Rect,
        targetScale: Float,
        targetCornerDp: Float,
        useCompactAnchor: Boolean,
        maxArtworkCornerRatio: Float = 0.5f,
        useFullBleedStageCurve: Boolean = false,
        compute: () -> MiniPlayerMorphFrame,
    ): MiniPlayerMorphFrame {
        val cached = lastFrame
        if (
            cached != null &&
            rawProgress == lastRawProgress &&
            direction == lastDirection &&
            isDragging == lastIsDragging &&
            latched == lastLatched &&
            miniRect == lastMiniRect &&
            miniArtRect == lastMiniArtRect &&
            targetRect == lastTargetRect &&
            fullRect == lastFullRect &&
            targetScale == lastTargetScale &&
            targetCornerDp == lastTargetCornerDp &&
            useCompactAnchor == lastUseCompactAnchor &&
            maxArtworkCornerRatio == lastMaxArtworkCornerRatio &&
            useFullBleedStageCurve == lastUseFullBleedStageCurve
        ) {
            return cached
        }
        val computed = compute()
        lastRawProgress = rawProgress
        lastDirection = direction
        lastIsDragging = isDragging
        lastLatched = latched
        lastMiniRect = miniRect
        lastMiniArtRect = miniArtRect
        lastTargetRect = targetRect
        lastFullRect = fullRect
        lastTargetScale = targetScale
        lastTargetCornerDp = targetCornerDp
        lastUseCompactAnchor = useCompactAnchor
        lastMaxArtworkCornerRatio = maxArtworkCornerRatio
        lastUseFullBleedStageCurve = useFullBleedStageCurve
        lastFrame = computed
        return computed
    }

    fun getOrComputeOpticalState(
        progress: Float,
        clipContainer: Boolean,
        activeOwner: Boolean,
    ): MiniPlayerVesselOpticalState {
        val cached = lastOpticalState
        val progressBits = progress.toRawBits()
        if (
            cached != null &&
            progressBits == lastOpticalProgressBits &&
            clipContainer == lastOpticalClipContainer &&
            activeOwner == lastOpticalActiveOwner
        ) {
            return cached
        }
        val computed = MiniPlayerMorphEngine.computeVesselOpticalState(
            progress = progress,
            clipContainer = clipContainer,
            activeOwner = activeOwner,
        )
        lastOpticalProgressBits = progressBits
        lastOpticalClipContainer = clipContainer
        lastOpticalActiveOwner = activeOwner
        lastOpticalState = computed
        return computed
    }
}

/**
 * Standalone **Unified Single-Container MiniPlayer <-> Now Playing Morph Host**.
 *
 * Key engineering invariants:
 * - **Zero post-expand Hero shake**: Never applies `scaleX/scaleY` or translation to the container
 *   wrapping [content] (`NowPlayingFullScreen` / HeroArtwork); outer boundary jelly deformation
 *   (`frame.containerJelly`) is consumed exclusively by the sibling optical glass vessel.
 * - **100% pixel-identical Liquid Glass & border handoff**: The sibling glass vessel uses a
 *   dynamically placed local G2 `ContinuousRoundedRectangle` / `AmShapes.Pill` supporting live
 *   `vibrancy + blur(optics.miniPlayerCapsule.blurRadius) + Highlight(0.75dp, 45°)` matching
 *   [MiniPlayerBar], and hides atomically with `hideRestingMiniPlayer = false` (zero double-glass
 *   overlap flash).
 * - **100% regular & compact chrome parity**: Renders the exact shared [MiniPlayerChromeContent]
 *   tree with real-time [compactMode], [MiniPlayerUiData.isBuffering], and [MiniPlayerUiData.hasNext].
 * - The flying cover paints one cached preview synchronously, with only a thumbnail load on a miss.
 */
@Composable
fun UnifiedMiniPlayerHost(
    sheetState: MiniPlayerSheetState,
    enabled: Boolean,
    sharedCoverRequest: SubsonicCoverRequest?,
    sharedCoverTitle: String?,
    miniPlayerArtworkBounds: Rect?,
    heroArtworkBounds: Rect?,
    isPlaying: Boolean = true,
    compactArtworkBounds: Rect? = null,
    useCompactArtworkAnchor: Boolean = false,
    interceptBackForSubView: Boolean = false,
    miniContainerBounds: Rect? = null,
    miniPlayerArtist: String? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    miniPlayerData: MiniPlayerUiData? = null,
    compactMode: Boolean = false,
    backdropDarknessProvider: () -> Float? = { null },
    longPressMenuCallbacks: MiniPlayerLongPressMenuCallbacks? = null,
    isOccludedByModal: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable (expandProgress: () -> Float, isExpanded: Boolean) -> Unit,
) {
    @Suppress("UNUSED_VARIABLE")
    val keepLongPressMenuContract = longPressMenuCallbacks
    val context = LocalContext.current
    val density = LocalDensity.current
    val view = LocalView.current
    val colors = AmTheme.colors
    val dynamicGlassPalette = LocalLiquidGlassPalette.current
    val glassEnv = LocalLiquidGlassEnvironment.current
    val glassTier = LocalLiquidGlassTier.current
    val glassTuning = LocalLiquidGlassTuning.current
    val optics = glassTuning.optics
    val highlightTuning = glassTuning.pressHighlight
    val dynamicArtworkActiveProvider = LocalMiniPlayerDynamicArtworkActiveProvider.current
    val dynamicArtworkSnapshotProvider = LocalMiniPlayerDynamicArtworkSnapshotProvider.current
    val dynamicArtworkIntentSnapshotProvider = LocalMiniPlayerDynamicArtworkIntentSnapshotProvider.current
    val settleVelocityPx = with(density) {
        MiniPlayerMorphEngine.SETTLE_VELOCITY_THRESHOLD_DP.dp.toPx()
    }
    val screenCornerRadiusPx = remember(view, density) {
        val fallbackPx = with(density) { 36.dp.toPx() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val insets = view.rootWindowInsets
            val detected = listOf(
                RoundedCorner.POSITION_TOP_LEFT,
                RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_LEFT,
                RoundedCorner.POSITION_BOTTOM_RIGHT,
            ).mapNotNull { insets?.getRoundedCorner(it)?.radius }.maxOrNull()?.toFloat()
            if (detected != null && detected > 0f) detected else fallbackPx
        } else {
            fallbackPx
        }
    }

    val predictiveBackEnabled = LocalMochiPredictiveBack.current
    val reduceMotion = mochiReduceMotion()
    val canCollapseOnBack = enabled && sheetState.isExpanded && !interceptBackForSubView
    BackHandler(enabled = !predictiveBackEnabled && canCollapseOnBack) {
        sheetState.collapse()
    }
    PredictiveBackHandler(
        enabled = predictiveBackEnabled && canCollapseOnBack,
    ) { progressFlow ->
        sheetState.beginInteractiveDrag(fromExpanded = true)
        try {
            progressFlow.collect { backEvent ->
                val targetProgress = (1f - backEvent.progress * 0.52f).coerceIn(0f, 1f)
                sheetState.snapProgress(targetProgress)
            }
            sheetState.collapse()
        } catch (_: CancellationException) {
            sheetState.cancelCollapseToExpanded()
        }
    }

    if (!enabled || !sheetState.isVisible) {
        return
    }

    val resolvedMiniData = miniPlayerData ?: MiniPlayerUiData(
        title = sharedCoverTitle.orEmpty(),
        artist = miniPlayerArtist.orEmpty(),
        coverRequest = sharedCoverRequest,
        isPlaying = isPlaying,
        isBuffering = false,
        hasNext = true,
    )

    val liveCoverHolder = LocalNowPlayingLiveCoverPainterHolder.current ?: remember { NowPlayingLiveCoverPainterHolder() }
    val effectiveCoverRequest = sharedCoverRequest ?: resolvedMiniData.coverRequest
    val mountFlyingArtwork = !sheetState.expandedHandoffLatched || sheetState.isDragging
    val dynamicSessionCache = remember { DynamicArtworkSessionCache() }
    val trackSessionKey = effectiveCoverRequest?.artworkIdentityKey ?: resolvedMiniData.title
    val dynamicMorphIntent = resolveMiniPlayerDynamicMorphIntent(
        direction = sheetState.morphDirection,
        isDragging = sheetState.isDragging,
        lastExpandOriginWasDragCancel = sheetState.lastExpandOriginWasDragCancel,
    )
    val dynamicSnapshot = dynamicSessionCache.resolve(
        isMorphActive = mountFlyingArtwork,
        trackKey = trackSessionKey,
        snapshotProvider = dynamicArtworkSnapshotProvider,
        activeProvider = dynamicArtworkActiveProvider,
        intent = dynamicMorphIntent,
        intentSnapshotProvider = dynamicArtworkIntentSnapshotProvider,
    )
    val isDynamicTallCardMode = dynamicSnapshot?.isActive == true && !useCompactArtworkAnchor
    val isDynamicArtworkActive = isDynamicTallCardMode || dynamicSessionCache.isDynamicActive
    val flyingPreview = if (mountFlyingArtwork) {
        remember(context, effectiveCoverRequest) { effectiveCoverRequest?.cachedHeroPreview(context) }
    } else null
    val flyingPainter = if (mountFlyingArtwork) {
        rememberLiveNowPlayingCoverPainter(context, effectiveCoverRequest, flyingPreview, liveCoverHolder)
    } else null

    var overlayOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                overlayOriginInRoot = coords.positionInRoot()
            },
    ) {
        val fullWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val fullHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
        val fullRect = Rect(0f, 0f, fullWidthPx, fullHeightPx)

        val defaultMiniHeightPx = with(density) {
            (if (compactMode) MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP.dp else AmTheme.spacing.miniPlayerHeight).toPx()
        }
        val defaultMiniHorizMarginPx = with(density) { 16.dp.toPx() }
        val defaultMiniBottomMarginPx = computeDefaultMiniPlayerBottomMarginPx(
            rawNavigationBarBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat(),
            density = density.density,
            compactMode = compactMode,
            tabBarHeightPx = with(density) { AmTheme.spacing.tabBarHeight.toPx() },
            bottomChromeGapPx = with(density) { AmTheme.spacing.bottomChromeGap.toPx() },
            dockBottomMarginPx = with(density) { 4.dp.toPx() },
        )
        val defaultMiniContainerRect = Rect(
            left = defaultMiniHorizMarginPx,
            top = (fullHeightPx - defaultMiniBottomMarginPx - defaultMiniHeightPx).coerceAtLeast(0f),
            right = (fullWidthPx - defaultMiniHorizMarginPx).coerceAtLeast(defaultMiniHorizMarginPx + 1f),
            bottom = (fullHeightPx - defaultMiniBottomMarginPx).coerceAtLeast(defaultMiniHeightPx),
        )
        val resolvedMiniContainerRect = miniContainerBounds?.translate(-overlayOriginInRoot.x, -overlayOriginInRoot.y)
            ?: defaultMiniContainerRect

        val defaultMiniArtSizePx = with(density) { MiniPlayerChromeSpec.ARTWORK_SIZE_DP.dp.toPx() }
        val defaultMiniStartPadPx = with(density) { MiniPlayerChromeSpec.HORIZONTAL_START_PADDING_DP.dp.toPx() }
        val resolvedMiniArtRect = miniPlayerArtworkBounds?.translate(-overlayOriginInRoot.x, -overlayOriginInRoot.y)
            ?: Rect(
                left = resolvedMiniContainerRect.left + defaultMiniStartPadPx,
                top = resolvedMiniContainerRect.center.y - defaultMiniArtSizePx * 0.5f,
                right = resolvedMiniContainerRect.left + defaultMiniStartPadPx + defaultMiniArtSizePx,
                bottom = resolvedMiniContainerRect.center.y + defaultMiniArtSizePx * 0.5f,
            )

        val defaultHeroSizePx = with(density) {
            (maxWidth - 64.dp).coerceIn(220.dp, 356.dp).toPx()
        }
        val defaultHeroTopPx = with(density) { 112.dp.toPx() }
        val cachedHeroAspectRatio = flyingPreview?.let { img ->
            if (img.width > 0 && img.height > 0) (img.width.toFloat() / img.height).coerceIn(0.25f, 4f) else null
        } ?: liveCoverHolder.aspectRatioFor(effectiveCoverRequest?.artworkIdentityKey) ?: 1f
        val resolvedHeroRect = heroArtworkBounds?.translate(-overlayOriginInRoot.x, -overlayOriginInRoot.y)
            ?: MiniPlayerMorphEngine.fitRectToAspectRatio(
                bounds = Rect(
                    left = (fullWidthPx - defaultHeroSizePx) * 0.5f,
                    top = defaultHeroTopPx,
                    right = (fullWidthPx + defaultHeroSizePx) * 0.5f,
                    bottom = defaultHeroTopPx + defaultHeroSizePx,
                ),
                aspectRatio = cachedHeroAspectRatio,
            )

        val resolvedCompactRect = compactArtworkBounds?.translate(-overlayOriginInRoot.x, -overlayOriginInRoot.y)

        val viewportAspect = if (fullHeightPx > 1f) fullWidthPx / fullHeightPx else 0.45f
        val dynamicStageFraction = if (isDynamicTallCardMode) {
            AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
                videoAspectRatio = dynamicSnapshot.videoAspectRatio,
                viewportAspectRatio = viewportAspect,
                isNowPlaying = true,
            )
        } else {
            MiniPlayerDynamicMorphMath.DEFAULT_STAGE_FRACTION
        }
        val dynamicStageRect = if (isDynamicTallCardMode) MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, dynamicStageFraction) else null
        val activeTarget = MiniPlayerMorphEngine.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = useCompactArtworkAnchor,
            compactArtworkBounds = resolvedCompactRect,
            resolvedHeroRect = resolvedHeroRect,
            isPlaying = resolvedMiniData.isPlaying,
        )
        val effectiveTargetRect = dynamicStageRect ?: activeTarget?.rect ?: resolvedHeroRect
        val effectiveTargetScale = if (isDynamicTallCardMode) 1f else activeTarget?.settledScale ?: if (resolvedMiniData.isPlaying) 1f else 0.78f
        val effectiveTargetCornerDp = if (isDynamicTallCardMode) {
            MiniPlayerDynamicMorphMath.DYNAMIC_ARTWORK_TARGET_CORNER_DP
        } else {
            activeTarget?.settledVisualCornerDp ?: (12f * effectiveTargetScale)
        }
        val effectiveMaxArtworkCornerRatio = if (isDynamicTallCardMode) MiniPlayerDynamicMorphMath.MAX_DYNAMIC_ARTWORK_CORNER_RATIO else 0.5f
        val miniCornerRadiusPx = (resolvedMiniContainerRect.height * 0.5f).coerceAtLeast(1f)

        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val frameMemo = remember { MorphFrameMemo() }
        val dynamicFrameMemo = remember { DynamicMorphFrameMemo() }
        fun currentFrame(): MiniPlayerMorphFrame = frameMemo.getOrCompute(
            rawProgress = sheetState.progress,
            direction = sheetState.geometryDirection,
            isDragging = sheetState.isDragging,
            latched = sheetState.expandedHandoffLatched,
            miniRect = resolvedMiniContainerRect,
            miniArtRect = resolvedMiniArtRect,
            targetRect = effectiveTargetRect,
            fullRect = fullRect,
            targetScale = effectiveTargetScale,
            targetCornerDp = effectiveTargetCornerDp,
            useCompactAnchor = useCompactArtworkAnchor,
            maxArtworkCornerRatio = effectiveMaxArtworkCornerRatio,
            useFullBleedStageCurve = isDynamicTallCardMode,
        ) {
            MiniPlayerMorphEngine.computeFrame(
                rawProgress = sheetState.progress,
                horizontalProgress = sheetState.horizontalProgress,
                direction = sheetState.geometryDirection,
                miniContainerRect = resolvedMiniContainerRect,
                miniArtworkRect = resolvedMiniArtRect,
                fullContainerRect = fullRect,
                targetArtworkRect = effectiveTargetRect,
                miniCornerRadiusPx = miniCornerRadiusPx,
                screenCornerRadiusPx = screenCornerRadiusPx,
                targetArtworkScale = effectiveTargetScale,
                targetArtworkCornerDp = effectiveTargetCornerDp,
                densityPxPerDp = density.density,
                isDragging = sheetState.isDragging,
                useCompactArtworkAnchor = useCompactArtworkAnchor,
                expandedHandoffLatched = sheetState.expandedHandoffLatched,
                maxArtworkCornerRatio = effectiveMaxArtworkCornerRatio,
                useFullBleedStageCurve = isDynamicTallCardMode,
            )
        }
        fun currentDynamicFrame(): MiniPlayerDynamicMorphFrame = dynamicFrameMemo.getOrCompute(
            rawProgress = sheetState.progress,
            direction = sheetState.geometryDirection,
            isDragging = sheetState.isDragging,
            latched = sheetState.expandedHandoffLatched,
        )
        fun GraphicsLayerScope.applyVesselJellyTransform(f: MiniPlayerMorphFrame) {
            val rect = f.containerRect
            val jelly = f.containerJelly
            transformOrigin = TransformOrigin(
                pivotFractionX = (rect.center.x / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
                pivotFractionY = (rect.center.y / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
            )
            translationX = jelly.translationXDp.dp.toPx()
            translationY = if (sheetState.geometryDirection != MiniPlayerMorphDirection.COLLAPSING) jelly.translationYDp.dp.toPx() else 0f
            scaleX = jelly.scaleX
            scaleY = jelly.scaleY
        }

        // Match MiniPlayerBar's exact resting Liquid Glass tokens on both hardware backdrop
        // (API 33+) and fallback (API 29-32 / no-backdrop) pipelines. Reading
        // `backdropDarknessProvider()` lazily inside draw passes avoids recomposing this host
        // when behind-dock luminance updates while preserving 0-delta p = 0f handoff.
        val currentBackdropDarknessProvider by rememberUpdatedState(backdropDarknessProvider)
        val restingTokensCache = remember(
            dynamicGlassPalette,
            colors.isDark,
            colors.glassTintBar,
            colors.glassBorderHighlight,
            glassEnv.defaultSurfaceTint,
            glassTier,
        ) {
            object {
                var initialized = false
                var lastDarkness: Float? = null
                var tokens: MiniPlayerRestingGlassTokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
                    dynamicPalette = dynamicGlassPalette,
                    isDarkSurface = colors.isDark,
                    glassTintBar = colors.glassTintBar,
                    glassBorderHighlight = colors.glassBorderHighlight,
                    defaultSurfaceTint = glassEnv.defaultSurfaceTint,
                    backdropDarkness = null,
                    glassTier = glassTier,
                )
            }
        }
        fun currentRestingGlassTokens(): MiniPlayerRestingGlassTokens {
            val darkness = currentBackdropDarknessProvider()
            if (!restingTokensCache.initialized || restingTokensCache.lastDarkness != darkness) {
                restingTokensCache.initialized = true
                restingTokensCache.lastDarkness = darkness
                restingTokensCache.tokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
                    dynamicPalette = dynamicGlassPalette,
                    isDarkSurface = colors.isDark,
                    glassTintBar = colors.glassTintBar,
                    glassBorderHighlight = colors.glassBorderHighlight,
                    defaultSurfaceTint = glassEnv.defaultSurfaceTint,
                    backdropDarkness = darkness,
                    glassTier = glassTier,
                )
            }
            return restingTokensCache.tokens
        }
        val miniArtBorderColor = colors.artworkBorder
        val heroArtBorderColor = Color.White.copy(alpha = 0.10f)

        // Layer 1: Backdrop dim scrim behind the expanding unified vessel
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val activeOwner = sheetState.hideRestingMiniPlayer || sheetState.isDragging
                    alpha = if (activeOwner) currentFrame().scrimAlpha else 0f
                }
                .background(Color.Black),
        )

        // Layer 2: Fixed-size full-viewport Liquid Glass Morph Vessel.
        // The inner `liquidMorphVesselBackdrop` caches a single 0.5x blurred + vibranced backdrop
        // offscreen layer per mount (0 per-frame Gaussian blur passes, 0 VkImage resizes) and
        // overlays a live-rect AGSL edge refraction lens while `optical.lensWeight > 0.002f`
        // (`p < 0.50f`) so `p = 0f` matches resting `MiniPlayerBar` bit-for-bit.
        val miniOptics = optics.miniPlayerCapsule
        val fixedMorphBlurPx = with(density) { miniOptics.blurRadius.toPx() }
        val morphRefractionHeightPx = with(density) { miniOptics.refractionHeight.toPx() }
        val morphRefractionAmountPx = with(density) { miniOptics.refractionAmount.toPx() }

        fun isVesselVisibleOwner(progress: Float = sheetState.progress): Boolean {
            val activeOwner = sheetState.hideRestingMiniPlayer || sheetState.isDragging
            if (!activeOwner) return false
            return !MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = progress,
                direction = sheetState.morphDirection,
                isDragging = sheetState.isDragging,
                useCompactArtworkAnchor = useCompactArtworkAnchor,
            )
        }

        fun currentVesselOpticalState(
            f: MiniPlayerMorphFrame,
            p: Float = sheetState.progress,
        ): MiniPlayerVesselOpticalState = frameMemo.getOrComputeOpticalState(
            progress = p,
            clipContainer = f.clipContainer,
            activeOwner = isVesselVisibleOwner(p),
        )

        val isVesselBackdropMounted by remember(sheetState, useCompactArtworkAnchor, reduceMotion) {
            derivedStateOf {
                val p = sheetState.progress
                MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(p, isVesselVisibleOwner(p), sheetState.isDragging, reduceMotion)
            }
        }

        val miniHeightDp = with(density) { resolvedMiniContainerRect.height.toDp() }
        val miniWidthDp = with(density) { resolvedMiniContainerRect.width.toDp() }
        val artworkGapDp = MiniPlayerChromeSpec.artworkToTextGapDp(compactMode).dp
        val artLeadingSpanPx = if (isRtl) resolvedMiniContainerRect.right - resolvedMiniArtRect.left else resolvedMiniArtRect.right - resolvedMiniContainerRect.left
        val miniChromeStartDp = with(density) { (artLeadingSpanPx + artworkGapDp.toPx()).coerceIn(40.dp.toPx(), 64.dp.toPx()).toDp() }

        // Layer 1.5: Exact analytical Gaussian `erfc()` exterior drop shadow matching MiniPlayerBar
        // 1:1 via shared LiquidGlassExteriorShadowPainter across both static and dynamic modes.
        val exteriorShadowPainter = remember { LiquidGlassExteriorShadowPainter() }
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { applyVesselJellyTransform(currentFrame()) }
                .drawBehind {
                    val f = currentFrame()
                    val p = sheetState.progress
                    val optical = currentVesselOpticalState(f, p)
                    val shadowFade = MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(p, optical.vesselLayerAlpha, f.morphSurfaceAlpha)
                    if (shadowFade <= 0.004f) return@drawBehind
                    val rect = f.containerRect
                    if (rect.width <= 2f || rect.height <= 2f) return@drawBehind
                    val shadowSpec = resolveLiquidGlassElevationShadow(colors.isDark, currentBackdropDarknessProvider())
                    exteriorShadowPainter.drawRect(this, rect, f.containerCornerRadiusPx, shadowSpec.copy(alpha = shadowSpec.alpha * shadowFade))
                },
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val f = currentFrame()
                    applyVesselJellyTransform(f)
                    val vesselAlpha = currentVesselOpticalState(f, sheetState.progress).vesselLayerAlpha.coerceIn(0f, 1f)
                    alpha = vesselAlpha
                    if (vesselAlpha > 0.001f) {
                        shape = DynamicMorphContainerShape(f.containerRect, f.containerCornerRadiusPx)
                        clip = true
                    } else {
                        clip = false
                    }
                },
        ) {
            if (isVesselBackdropMounted) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidMorphVesselBackdrop(
                            backdrop = backdrop, blurRadiusPx = fixedMorphBlurPx,
                            refractionHeightPx = morphRefractionHeightPx, refractionAmountPx = morphRefractionAmountPx,
                            depthEffect = miniOptics.depthEffect, applyVibrancy = miniOptics.vibrancy,
                            faceRecipeProvider = {
                                resolveMorphVesselFaceRecipe(
                                    colors.isDark, colors.isOled, currentBackdropDarknessProvider(),
                                    sheetState.progress, glassTier.isTintedStyle(), useCompactArtworkAnchor,
                                )
                            },
                            lensFrameProvider = {
                                val p = sheetState.progress
                                val drag = sheetState.isDragging
                                val dir = sheetState.morphDirection
                                val maxP = if (drag) MiniPlayerDynamicMorphMath.VESSEL_DRAG_LENS_MAX_PROGRESS else MiniPlayerDynamicMorphMath.VESSEL_COLLAPSE_LENS_MAX_PROGRESS
                                if (!p.isFinite() || p >= maxP || (!drag && (reduceMotion || dir != MiniPlayerMorphDirection.COLLAPSING))) null else {
                                    val f = currentFrame()
                                    val opt = currentVesselOpticalState(f, p)
                                    val w = MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(p, opt.lensWeight, opt.vesselLayerAlpha, dir, drag, reduceMotion)
                                    if (w > 0.002f) LiquidMorphVesselLensFrame(f.containerRect, f.containerCornerRadiusPx, w) else null
                                }
                            },
                            fallback = { this.drawBehind { drawRect(currentRestingGlassTokens().fallbackFill) } },
                        ),
                )
            }

            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val f = currentFrame()
                        if (currentVesselOpticalState(f).vesselLayerAlpha <= 0.001f) return@drawBehind
                        val restingTokens = currentRestingGlassTokens()
                        if (!isVesselBackdropMounted && reduceMotion) {
                            drawRect(restingTokens.fallbackFill)
                        } else if (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val fillAlpha = (restingTokens.backdropFill.alpha * f.morphSurfaceAlpha).coerceIn(0f, 1f)
                            drawInsetFeatheredGlassVeilInRect(f.containerRect, restingTokens.backdropFill.copy(alpha = fillAlpha))
                        }
                    },
            )
        }

        // Only attach vertical-drag touch interception when expanded, dragged, or above pass-through.
        val dragModifier = if (sheetState.shouldInterceptTouches) {
            Modifier.pointerInput(fullHeightPx, settleVelocityPx) {
                detectExpandedSheetVerticalDrag(fullHeightPx * 0.76f, sheetState, settleVelocityPx)
            }
        } else Modifier

        // Layer 3: IDENTITY-TRANSFORM UNIFIED CONTENT CLIP CONTAINER (wide containerRect across static & dynamic).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val activeOwner = sheetState.hideRestingMiniPlayer || sheetState.isDragging
                    alpha = if (activeOwner) 1f else 0f
                    val frame = currentFrame()
                    if (frame.clipContainer) {
                        shape = DynamicMorphContainerShape(frame.containerRect, frame.containerCornerRadiusPx)
                        clip = true
                    } else {
                        clip = false
                    }
                }
                .then(dragModifier),
        ) {
            // Sub-layer A & B (Dynamic Only): full-bleed melt backdrop + internal flying dynamic artwork
            if (isDynamicTallCardMode && mountFlyingArtwork) {
                MiniPlayerDynamicMeltBackdropLayer(
                    snapshot = dynamicSnapshot, stageFraction = dynamicStageFraction,
                    dynamicFrameProvider = { currentDynamicFrame() },
                    fallbackBackdropColor = ambientPalette?.fluidAnchors?.firstOrNull()?.copy(alpha = 1f) ?: Color(0xFF141416),
                )
                MiniPlayerDynamicFlyingArtworkLayer(
                    snapshot = dynamicSnapshot, stageFraction = dynamicStageFraction,
                    frameProvider = { currentFrame() }, dynamicFrameProvider = { currentDynamicFrame() },
                    progressProvider = { sheetState.progress }, flyingPainter = flyingPainter,
                    coverTitle = resolvedMiniData.title, borderColorProvider = { miniArtBorderColor },
                )
            }

            // Sub-layer C (Shared): NowPlayingFullScreen (controls stay above artwork; backdrop hands off [0.94, 0.985]).
            CompositionLocalProvider(
                LocalNowPlayingLiveCoverPainterHolder provides liveCoverHolder,
                LocalMiniPlayerContentRevealProvider provides {
                    if (sheetState.expandedHandoffLatched && !sheetState.isDragging) 1f else currentFrame().fullContentAlpha
                },
                LocalMiniPlayerHeroArtworkVisibleProvider provides { currentFrame().isHeroArtworkVisible },
                LocalMiniPlayerDynamicMorphBackdropAlphaProvider provides {
                    if (isDynamicTallCardMode) currentDynamicFrame().settledBackdropAlpha else 1f
                },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (isDynamicTallCardMode) 1f else currentFrame().fullBackgroundAlpha },
                ) {
                    content(
                        { if (sheetState.expandedHandoffLatched && !sheetState.isDragging) 1f else sheetState.progress.coerceIn(0f, 1f) },
                        sheetState.isExpanded,
                    )
                }
            }

            // Sub-layer D (Shared): Resting MiniPlayer chrome with symmetric LTR/RTL coverClearanceShift.
            MorphMiniChromeLayer(
                miniData = resolvedMiniData, compactMode = compactMode,
                miniWidthDp = miniWidthDp, miniHeightDp = miniHeightDp,
                miniChromeStartDp = miniChromeStartDp, artworkGapDp = artworkGapDp,
                isOccludedByModal = isOccludedByModal, frameProvider = { currentFrame() },
                backdropDarknessProvider = currentBackdropDarknessProvider,
            )

            // Sub-layer 3.5: Flying Cover Continuous Gaussian Drop Shadow bound to `frame.artworkRect`.
            // Suppressed when full-bleed dynamic artwork owns the tall rounded sheet (`!useCompactArtworkAnchor`).
            if (mountFlyingArtwork && activeTarget != null && !isDynamicTallCardMode) {
                val flyingShadowPainter = remember { AmGaussianShadowPainter() }
                val targetShadow = remember(isPlaying) {
                    computeArtworkDropShadowParams(breathFraction = if (isPlaying) 1f else 0f, expandProgress = 1f)
                }
                Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            if (shouldSuppressMiniPlayerHeroShadow(isDynamicArtworkActive, useCompactArtworkAnchor)) {
                                return@drawBehind
                            }
                            val frame = currentFrame()
                            if (!frame.isMorphArtworkVisible || frame.isHeroArtworkVisible) return@drawBehind
                            val p = sheetState.progress.coerceIn(0f, 1f)
                            val shadowT = AmJellyPhysics.smoothstep(((p - 0.08f) / 0.88f).coerceIn(0f, 1f))
                            if (shadowT <= 0.002f) return@drawBehind
                            val compactScaleGate = if (useCompactArtworkAnchor) 0.25f else 1f
                            val effAlpha = (targetShadow.alpha * shadowT * compactScaleGate).coerceIn(0f, 1f)
                            if (effAlpha <= 0.002f) return@drawBehind
                            flyingShadowPainter.draw(
                                drawScope = this, rect = frame.artworkRect,
                                cornerRadiusPx = frame.artworkCornerDp.dp.toPx(),
                                blurRadiusPx = (targetShadow.spreadDp * shadowT * compactScaleGate).dp.toPx(),
                                offsetYPx = (targetShadow.offsetYDp * shadowT * compactScaleGate).dp.toPx(),
                                alpha = effAlpha,
                            )
                        },
                )
            }

            // Sub-layer 4: Unified Morphing Album Cover with hardware Outline.Rounded clip and
            // uniform GPU scaling. Suppressed in dynamic tall-card mode (owned by Layer 2.5).
            if (mountFlyingArtwork && activeTarget != null && !isDynamicTallCardMode) {
                val thumbFallbackRequest = if (flyingPainter == null) {
                    remember(context, effectiveCoverRequest) {
                        MiniPlayerMorphEngine.resolveMiniPlayerCoverRequest(effectiveCoverRequest)
                            ?.toCoilImageRequest(context = context, crossfadeMillis = 0)
                    }
                } else null
                val baseWidthDp = with(density) { activeTarget.rect.width.coerceAtLeast(1f).toDp() }
                val baseHeightDp = with(density) { activeTarget.rect.height.coerceAtLeast(1f).toDp() }
                fun currentDynamicArtworkAlpha(): Float = computeMiniPlayerDynamicArtworkAlpha(
                    progress = sheetState.progress,
                    direction = sheetState.geometryDirection,
                    dynamicArtworkActive = isDynamicArtworkActive,
                    useCompactArtworkAnchor = useCompactArtworkAnchor,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val frame = currentFrame()
                            val artAlpha = currentDynamicArtworkAlpha()
                            if (!frame.isMorphArtworkVisible || artAlpha <= 0.002f) {
                                alpha = 0f
                                clip = false
                            } else {
                                alpha = artAlpha
                                shape = DynamicMorphContainerShape(frame.artworkRect, frame.artworkCornerDp.dp.toPx())
                                clip = true
                            }
                        },
                    contentAlignment = Alignment.TopStart,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = baseWidthDp, height = baseHeightDp)
                            .graphicsLayer {
                                val frame = currentFrame()
                                if (!frame.isMorphArtworkVisible || currentDynamicArtworkAlpha() <= 0.002f) {
                                    alpha = 0f
                                } else {
                                    val transform = MiniPlayerMorphEngine.computeMorphArtworkTransform(
                                        frame.artworkRect, size.width, size.height,
                                    )
                                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                                    translationX = transform.translationX
                                    translationY = transform.translationY
                                    scaleX = transform.scale
                                    scaleY = transform.scale
                                    alpha = 1f
                                }
                            }
                            .background(colors.artworkPlaceholder),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (flyingPainter != null) {
                            Image(
                                painter = flyingPainter, contentDescription = resolvedMiniData.title,
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Image(
                                painter = rememberVectorPainter(AmIcons.MusicNote), contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(minOf(baseWidthDp, baseHeightDp) * 0.44f),
                            )
                            if (thumbFallbackRequest != null) {
                                AsyncImage(
                                    model = thumbFallbackRequest, contentDescription = resolvedMiniData.title,
                                    contentScale = ContentScale.Crop,
                                    onSuccess = { state ->
                                        liveCoverHolder.publish(effectiveCoverRequest?.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                    Spacer(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val frame = currentFrame()
                                if (!frame.isMorphArtworkVisible || currentDynamicArtworkAlpha() <= 0.002f) return@drawBehind
                                val a = frame.artworkRect
                                val w = a.width.coerceAtLeast(1f)
                                val h = a.height.coerceAtLeast(1f)
                                val crPx = frame.artworkCornerDp.dp.toPx().coerceIn(0f, minOf(w, h) * 0.5f)
                                val borderColor = lerpColor(
                                    miniArtBorderColor, heroArtBorderColor,
                                    AmJellyPhysics.smoothstep(sheetState.progress.coerceIn(0f, 1f)),
                                )
                                drawRoundRect(
                                    color = borderColor, topLeft = a.topLeft, size = Size(w, h),
                                    cornerRadius = CornerRadius(crPx, crPx), style = Stroke(width = 1.dp.toPx()),
                                )
                            },
                    )
                }
            }
        }

        // Layer 4: Unclipped front dual-contrast glass contour (0.75dp dark contour + Fresnel
        // specular ring + 0.5dp contact hairline) matching MiniPlayerBar's onDrawFront 1:1 across
        // both static and dynamic artwork modes before finalizeCollapseHandoff().
        MorphVesselFrontContourLayer(
            sheetState = sheetState,
            backdrop = backdrop,
            isDarkSurface = colors.isDark,
            highlightTuning = highlightTuning,
            frameProvider = { currentFrame() },
            opticalStateProvider = { currentVesselOpticalState(it) },
            backdropDarknessProvider = currentBackdropDarknessProvider,
            restingGlassTokensProvider = { currentRestingGlassTokens() },
        )
    }
}

/**
 * Resolves the adaptive Glasmio [LiquidGlassFaceRecipe] for [UnifiedMiniPlayerHost]'s morphing
 * vessel: matches resting [MiniPlayerBar]'s live behind-dock [backdropDarkness] bit-for-bit at
 * `expandProgress = 0f` (staying on bright frosted [LiquidGlassFaceRecipe.LightRegular] <->
 * [LiquidGlassFaceRecipe.LightOnDark] in Light mode) and blends smoothly toward dark polarity
 * (`DarkSmall` / `OledDarkSmall` / Tinted) as `expandProgress -> 1f` into Now Playing.
 */
internal fun resolveMorphVesselFaceRecipe(
    isDarkSurface: Boolean,
    isOled: Boolean,
    backdropDarkness: Float?,
    expandProgress: Float,
    isTinted: Boolean = false,
    useCompactArtworkAnchor: Boolean = false,
): LiquidGlassFaceRecipe {
    val restingFace = LiquidGlassFaceRecipe.resolve(
        isDark = isDarkSurface,
        isOled = isOled,
        isLarge = false,
        isTinted = isTinted,
        darkFraction = backdropDarkness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
    )
    val expandedDarkFace = LiquidGlassFaceRecipe.resolve(isDark = true, isOled = isOled, isLarge = false, isTinted = isTinted)
    val p = if (expandProgress.isFinite()) expandProgress.coerceIn(0f, 1f) else 0f
    val darkProgress = if (useCompactArtworkAnchor) (p / MiniPlayerMorphEngine.COMPACT_ANCHOR_BACKGROUND_FADE_END_PROGRESS).coerceIn(0f, 1f) else p
    return LiquidGlassFaceRecipe.lerp(restingFace, expandedDarkFace, AmJellyPhysics.smootherstep(darkProgress))
}

internal data class VesselMorphBlurPlan(val useHalfRes: Boolean, val effectiveBlurPx: Float)

internal fun resolveVesselMorphBlurPlan(requestedBlurPx: Float, hasBackdrop: Boolean, sdkInt: Int): VesselMorphBlurPlan {
    val safeBlur = if (requestedBlurPx.isFinite()) requestedBlurPx.coerceAtLeast(0f) else 0f
    val useHalfRes = safeBlur >= 8f && hasBackdrop && sdkInt >= Build.VERSION_CODES.TIRAMISU
    return VesselMorphBlurPlan(useHalfRes = useHalfRes, effectiveBlurPx = if (useHalfRes) safeBlur * 0.5f else safeBlur)
}

internal fun computeDefaultMiniPlayerBottomMarginPx(
    rawNavigationBarBottomPx: Float,
    density: Float,
    compactMode: Boolean,
    tabBarHeightPx: Float,
    bottomChromeGapPx: Float,
    dockBottomMarginPx: Float,
): Float {
    val effectiveNavBarBottomPx = resolveEffectiveDockNavigationBarBottomPx(rawNavigationBarBottomPx, density)
    val safeDockBottomMargin = if (dockBottomMarginPx.isFinite()) dockBottomMarginPx.coerceAtLeast(0f) else 0f
    if (compactMode) return effectiveNavBarBottomPx + safeDockBottomMargin
    val safeTabHeight = if (tabBarHeightPx.isFinite()) tabBarHeightPx.coerceAtLeast(0f) else 0f
    val safeGap = if (bottomChromeGapPx.isFinite()) bottomChromeGapPx.coerceAtLeast(0f) else 0f
    return effectiveNavBarBottomPx + safeDockBottomMargin + safeTabHeight + safeGap
}
