package com.amplayer.navidrome.core.miniplayer

import android.content.Context
import android.os.Build
import android.view.RoundedCorner
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.resolveDockAdaptiveForegroundTokens
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.coroutines.cancellation.CancellationException

/**
 * Hardware analytic rounded-rectangle clip defined in overlay pixel coordinates so the
 * identity-transform content host clips cleanly to the expanding/collapsing vessel via HWUI's
 * zero-allocation `Outline.Rounded` fast path (avoiding per-frame `Path` allocations and full-screen
 * stencil masks that caused second-half expand jitter and GPU heat).
 */
@Immutable
private data class DynamicMorphContainerShape(
    private val rect: Rect,
    private val cornerRadiusPx: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = rect.width.coerceAtLeast(1f)
        val h = rect.height.coerceAtLeast(1f)
        val maxR = minOf(w, h) * 0.5f
        val r = cornerRadiusPx.coerceIn(0f, maxR)
        return if (r <= 0.5f) {
            Outline.Rectangle(
                Rect(
                    left = rect.left,
                    top = rect.top,
                    right = rect.left + w,
                    bottom = rect.top + h,
                ),
            )
        } else {
            Outline.Rounded(
                RoundRect(
                    left = rect.left,
                    top = rect.top,
                    right = rect.left + w,
                    bottom = rect.top + h,
                    cornerRadius = CornerRadius(r, r),
                ),
            )
        }
    }
}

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
    private var lastFrame: MiniPlayerMorphFrame? = null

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
            useCompactAnchor == lastUseCompactAnchor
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
        lastFrame = computed
        return computed
    }
}

private fun resolveCachedMorphAspectRatio(
    context: Context,
    coverRequest: SubsonicCoverRequest?,
): Float? {
    if (coverRequest == null) return null
    val memCache = runCatching { SingletonImageLoader.get(context).memoryCache }.getOrNull() ?: return null
    val candidateKeys = listOf(
        coverRequest.stableCacheKey,
        SubsonicCoverRequest(coverRequest.serverId, coverRequest.coverArtId, CoverArtTier.GRID_400).stableCacheKey,
        SubsonicCoverRequest(coverRequest.serverId, coverRequest.coverArtId, CoverArtTier.THUMBNAIL_240).stableCacheKey,
    )
    for (key in candidateKeys) {
        val image = memCache[MemoryCache.Key(key)]?.image ?: continue
        val w = image.width
        val h = image.height
        if (w > 0 && h > 0) {
            val ratio = w.toFloat() / h.toFloat()
            if (ratio.isFinite() && ratio > 0f) {
                return ratio.coerceIn(0.25f, 4.0f)
            }
        }
    }
    return null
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
 * - **Zero first-frame artwork cutout**: Paints hot-cached `THUMBNAIL_240` synchronously beneath
 *   `DETAIL_640` (`crossfade = 0`) with G2 curvature and scale-compensated `1.dp` border.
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
    val optics = LocalLiquidGlassTuning.current.optics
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

    PredictiveBackHandler(
        enabled = enabled && sheetState.isExpanded && !interceptBackForSubView,
    ) { progressFlow ->
        sheetState.beginInteractiveDrag(fromExpanded = true)
        try {
            progressFlow.collect { backEvent ->
                val targetProgress = (1f - backEvent.progress * 0.52f).coerceIn(0f, 1f)
                sheetState.snapProgress(targetProgress)
            }
            sheetState.collapse()
        } catch (_: CancellationException) {
            sheetState.expand()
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

    val effectiveCoverRequest = sharedCoverRequest ?: resolvedMiniData.coverRequest
    // Hot-cached THUMBNAIL_240 request matching MiniPlayerBar identically for synchronous frame-0 paint.
    val thumbFallbackRequest = remember(context, effectiveCoverRequest) {
        MiniPlayerMorphEngine.resolveMiniPlayerCoverRequest(effectiveCoverRequest)
            ?.toCoilImageRequest(context = context, crossfadeMillis = 0)
    }
    val sharedDetailRequest = remember(context, effectiveCoverRequest) {
        effectiveCoverRequest?.let { req ->
            val lowResKey = SubsonicCoverRequest(
                serverId = req.serverId,
                coverArtId = req.coverArtId,
                tier = CoverArtTier.THUMBNAIL_240,
            ).stableCacheKey
            req.toCoilImageRequest(context = context, crossfadeMillis = 0)
                .newBuilder()
                .placeholderMemoryCacheKey(lowResKey)
                .build()
        }
    }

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
        val defaultMiniBottomMarginPx = with(density) {
            if (compactMode) 10.dp.toPx() else (AmTheme.spacing.tabBarHeight + AmTheme.spacing.bottomChromeGap + 10.dp).toPx()
        }
        val defaultMiniContainerRect = Rect(
            left = defaultMiniHorizMarginPx,
            top = (fullHeightPx - defaultMiniBottomMarginPx - defaultMiniHeightPx).coerceAtLeast(0f),
            right = (fullWidthPx - defaultMiniHorizMarginPx).coerceAtLeast(defaultMiniHorizMarginPx + 1f),
            bottom = (fullHeightPx - defaultMiniBottomMarginPx).coerceAtLeast(defaultMiniHeightPx),
        )
        val resolvedMiniContainerRect = miniContainerBounds?.let { b ->
            Rect(
                left = b.left - overlayOriginInRoot.x,
                top = b.top - overlayOriginInRoot.y,
                right = b.right - overlayOriginInRoot.x,
                bottom = b.bottom - overlayOriginInRoot.y,
            )
        } ?: defaultMiniContainerRect

        val defaultMiniArtSizePx = with(density) { MiniPlayerChromeSpec.ARTWORK_SIZE_DP.dp.toPx() }
        val defaultMiniStartPadPx = with(density) { MiniPlayerChromeSpec.HORIZONTAL_START_PADDING_DP.dp.toPx() }
        val resolvedMiniArtRect = miniPlayerArtworkBounds?.let { b ->
            Rect(
                left = b.left - overlayOriginInRoot.x,
                top = b.top - overlayOriginInRoot.y,
                right = b.right - overlayOriginInRoot.x,
                bottom = b.bottom - overlayOriginInRoot.y,
            )
        } ?: Rect(
            left = resolvedMiniContainerRect.left + defaultMiniStartPadPx,
            top = resolvedMiniContainerRect.center.y - defaultMiniArtSizePx * 0.5f,
            right = resolvedMiniContainerRect.left + defaultMiniStartPadPx + defaultMiniArtSizePx,
            bottom = resolvedMiniContainerRect.center.y + defaultMiniArtSizePx * 0.5f,
        )

        val defaultHeroSizePx = with(density) {
            (maxWidth - 64.dp).coerceIn(220.dp, 356.dp).toPx()
        }
        val defaultHeroTopPx = with(density) { 112.dp.toPx() }
        val cachedHeroAspectRatio = remember(context, effectiveCoverRequest, heroArtworkBounds == null) {
            if (heroArtworkBounds == null) {
                resolveCachedMorphAspectRatio(context, effectiveCoverRequest) ?: 1f
            } else {
                1f
            }
        }
        val resolvedHeroRect = heroArtworkBounds?.let { b ->
            Rect(
                left = b.left - overlayOriginInRoot.x,
                top = b.top - overlayOriginInRoot.y,
                right = b.right - overlayOriginInRoot.x,
                bottom = b.bottom - overlayOriginInRoot.y,
            )
        } ?: MiniPlayerMorphEngine.fitRectToAspectRatio(
            bounds = Rect(
                left = (fullWidthPx - defaultHeroSizePx) * 0.5f,
                top = defaultHeroTopPx,
                right = (fullWidthPx + defaultHeroSizePx) * 0.5f,
                bottom = defaultHeroTopPx + defaultHeroSizePx,
            ),
            aspectRatio = cachedHeroAspectRatio,
        )

        val resolvedCompactRect = compactArtworkBounds?.let { b ->
            Rect(
                left = b.left - overlayOriginInRoot.x,
                top = b.top - overlayOriginInRoot.y,
                right = b.right - overlayOriginInRoot.x,
                bottom = b.bottom - overlayOriginInRoot.y,
            )
        }

        val activeTarget = MiniPlayerMorphEngine.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = useCompactArtworkAnchor,
            compactArtworkBounds = resolvedCompactRect,
            resolvedHeroRect = resolvedHeroRect,
            isPlaying = resolvedMiniData.isPlaying,
        )
        val effectiveTargetRect = activeTarget?.rect ?: resolvedHeroRect
        val effectiveTargetScale = activeTarget?.settledScale ?: if (resolvedMiniData.isPlaying) 1f else 0.78f
        val effectiveTargetCornerDp = activeTarget?.settledVisualCornerDp ?: (12f * effectiveTargetScale)
        val miniCornerRadiusPx = (resolvedMiniContainerRect.height * 0.5f)
            .coerceAtLeast(1f)

        val frameMemo = remember { MorphFrameMemo() }
        fun currentFrame(): MiniPlayerMorphFrame = frameMemo.getOrCompute(
            rawProgress = sheetState.progress,
            direction = sheetState.morphDirection,
            isDragging = sheetState.isDragging,
            latched = sheetState.expandedHandoffLatched,
            miniRect = resolvedMiniContainerRect,
            miniArtRect = resolvedMiniArtRect,
            targetRect = effectiveTargetRect,
            fullRect = fullRect,
            targetScale = effectiveTargetScale,
            targetCornerDp = effectiveTargetCornerDp,
            useCompactAnchor = useCompactArtworkAnchor,
        ) {
            MiniPlayerMorphEngine.computeFrame(
                rawProgress = sheetState.progress,
                horizontalProgress = sheetState.horizontalProgress,
                direction = sheetState.morphDirection,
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
            )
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
        // The inner `liquidBackdropSurface` reads ZERO per-frame progress state so its static
        // Layer-0 `vibrancy + blur(fixedMorphBlurPx)` RenderNode is recorded ONCE and cached-
        // composited across all 120Hz expand/collapse frames (0 VkImage resizes, 0 per-frame
        // 1440p re-blur!), while the outer `graphicsLayer` drives live `DynamicMorphContainerShape`
        // clipping, `containerJelly` deformation, tint fill, and 45-degree specular rim at 120Hz.
        val morphBlurDp = optics.miniPlayerCapsule.blurRadius
        val fixedMorphBlurPx = with(density) { morphBlurDp.toPx() }

        fun isVesselVisibleOwner(progress: Float = sheetState.progress): Boolean {
            val activeOwner = sheetState.hideRestingMiniPlayer || sheetState.isDragging
            if (!activeOwner) return false
            return !MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = progress,
                direction = sheetState.morphDirection,
                isDragging = sheetState.isDragging,
            )
        }

        val isVesselBackdropMounted by remember(sheetState) {
            derivedStateOf {
                val p = sheetState.progress
                isVesselVisibleOwner(p) && p < MiniPlayerMorphEngine.VESSEL_BACKDROP_ENGAGE_PROGRESS
            }
        }

        // Layer 1.5: Soft outer elevation shadow matching MiniPlayerBar at p = 0f and smoothly
        // dissolving as the morph vessel expands, rendered with hardware analytical round-rects
        // (zero per-frame VkImage reallocation or offscreen shader pass).
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val f = currentFrame()
                    val rect = f.containerRect
                    val jelly = f.containerJelly
                    val applyJellyTranslationY = sheetState.morphDirection != MiniPlayerMorphDirection.COLLAPSING
                    transformOrigin = TransformOrigin(
                        pivotFractionX = (rect.center.x / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
                        pivotFractionY = (rect.center.y / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
                    )
                    translationX = jelly.translationXDp.dp.toPx()
                    translationY = if (applyJellyTranslationY) jelly.translationYDp.dp.toPx() else 0f
                    scaleX = jelly.scaleX
                    scaleY = jelly.scaleY
                }
                .drawBehind {
                    val f = currentFrame()
                    val p = sheetState.progress
                    val optical = MiniPlayerMorphEngine.computeVesselOpticalState(
                        progress = p,
                        clipContainer = f.clipContainer,
                        activeOwner = isVesselVisibleOwner(p),
                    )
                    val shadowFade = optical.vesselLayerAlpha * f.morphSurfaceAlpha *
                        (1f - AmJellyPhysics.smoothstep((p / 0.28f).coerceIn(0f, 1f)))
                    if (shadowFade <= 0.004f) return@drawBehind
                    val rect = f.containerRect
                    if (rect.width <= 2f || rect.height <= 2f) return@drawBehind
                    val shadowSpec = resolveLiquidGlassElevationShadow(
                        isDarkSurface = colors.isDark,
                        backdropDarkness = backdropDarknessProvider(),
                    )
                    val baseAlpha = (shadowSpec.color.alpha * shadowSpec.alpha * shadowFade).coerceIn(0f, 0.36f)
                    if (baseAlpha <= 0.002f) return@drawBehind
                    val maxR = (minOf(rect.width, rect.height) * 0.5f).coerceAtLeast(0f)
                    val cr = f.containerCornerRadiusPx.coerceIn(0f, maxR)
                    val offsetY = 2.dp.toPx()
                    val radiusPx = shadowSpec.radius.toPx()
                    // 3-band concentric analytical falloff approximates the 12dp diffuse shadow
                    val bands = floatArrayOf(0.22f, 0.52f, 0.88f)
                    val weights = floatArrayOf(0.38f, 0.24f, 0.11f)
                    for (i in bands.indices) {
                        val spread = radiusPx * bands[i]
                        val bandAlpha = (baseAlpha * weights[i]).coerceIn(0f, 1f)
                        if (bandAlpha > 0.001f) {
                            drawRoundRect(
                                color = Color.Black.copy(alpha = bandAlpha),
                                topLeft = Offset(rect.left - spread * 0.5f, rect.top - spread * 0.35f + offsetY),
                                size = Size(rect.width + spread, rect.height + spread * 0.85f),
                                cornerRadius = CornerRadius(cr + spread * 0.5f, cr + spread * 0.5f),
                            )
                        }
                    }
                },
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val f = currentFrame()
                    val rect = f.containerRect
                    val jelly = f.containerJelly
                    val applyJellyTranslationY = sheetState.morphDirection != MiniPlayerMorphDirection.COLLAPSING
                    transformOrigin = TransformOrigin(
                        pivotFractionX = (rect.center.x / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
                        pivotFractionY = (rect.center.y / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
                    )
                    translationX = jelly.translationXDp.dp.toPx()
                    translationY = if (applyJellyTranslationY) jelly.translationYDp.dp.toPx() else 0f
                    scaleX = jelly.scaleX
                    scaleY = jelly.scaleY
                    val p = sheetState.progress
                    val optical = MiniPlayerMorphEngine.computeVesselOpticalState(
                        progress = p,
                        clipContainer = f.clipContainer,
                        activeOwner = isVesselVisibleOwner(p),
                    )
                    alpha = optical.vesselLayerAlpha
                    if (optical.vesselLayerAlpha > 0.001f) {
                        shape = DynamicMorphContainerShape(
                            rect = rect,
                            cornerRadiusPx = f.containerCornerRadiusPx,
                        )
                        clip = true
                    } else {
                        clip = false
                    }
                },
        ) {
            if (isVesselBackdropMounted) {
                // Static blurred backdrop node reading ZERO per-frame spring state so Skia Vulkan
                // reuses its cached RenderNode across 120Hz frames. When blur radius >= 8px
                // (e.g. unified 4dp = 12px..16px on FHD+/QHD+), Nyquist theorem guarantees 0.5x
                // sampling with 0.5x blur radius + 2x bilinear GPU upscale matches full-res blur
                // while cutting GPU fill-rate and VRAM by 4x (1.12M vs 4.49M pixels on 1440p).
                val blurPlan = resolveVesselMorphBlurPlan(
                    requestedBlurPx = fixedMorphBlurPx,
                    hasBackdrop = backdrop != null,
                    sdkInt = Build.VERSION.SDK_INT,
                )
                val backdropBoxModifier = if (blurPlan.useHalfRes) {
                    Modifier
                        .width(this@BoxWithConstraints.maxWidth * 0.5f)
                        .height(this@BoxWithConstraints.maxHeight * 0.5f)
                } else {
                    Modifier.fillMaxSize()
                }
                Box(
                    modifier = backdropBoxModifier.liquidBackdropSurface(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        effects = { _ ->
                            LiquidBackdropEffects(
                                blurRadiusPx = blurPlan.effectiveBlurPx,
                                refractionHeightPx = 0f,
                                refractionAmountPx = 0f,
                                depthEffect = false,
                                chromaticAberration = false,
                                applyVibrancy = true,
                            )
                        },
                        layerBlock = if (blurPlan.useHalfRes) {
                            {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = 2f
                                scaleY = 2f
                            }
                        } else {
                            null
                        },
                        fallback = {
                            this.drawBehind {
                                drawRect(currentRestingGlassTokens().fallbackFill)
                            }
                        },
                    ),
                )
            }

            // Dynamic glass tint fill & hardware analytical 45-degree specular rim highlight
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val f = currentFrame()
                        val p = sheetState.progress
                        val optical = MiniPlayerMorphEngine.computeVesselOpticalState(
                            progress = p,
                            clipContainer = f.clipContainer,
                            activeOwner = isVesselVisibleOwner(p),
                        )
                        if (optical.vesselLayerAlpha <= 0.001f) return@drawBehind
                        val restingTokens = currentRestingGlassTokens()
                        val rect = f.containerRect
                        val maxR = (minOf(rect.width, rect.height) * 0.5f).coerceAtLeast(0f)
                        val cr = f.containerCornerRadiusPx.coerceIn(0f, maxR)
                        if (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val fillAlpha = (restingTokens.backdropFill.alpha * f.morphSurfaceAlpha).coerceIn(0f, 1f)
                            val edgeAlpha = (fillAlpha * 0.64f).coerceIn(0f, 1f)
                            val insetFrac = (3.dp.toPx() / rect.height.coerceAtLeast(1f)).coerceIn(0.04f, 0.24f)
                            // Match MiniPlayerBar's inset feathered veil 1:1 so p = 0..0.15 never flashes milky white.
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to restingTokens.backdropFill.copy(alpha = edgeAlpha),
                                    insetFrac to restingTokens.backdropFill.copy(alpha = fillAlpha),
                                    1f - insetFrac to restingTokens.backdropFill.copy(alpha = fillAlpha),
                                    1.0f to restingTokens.backdropFill.copy(alpha = edgeAlpha),
                                    startY = rect.top,
                                    endY = rect.bottom,
                                ),
                                topLeft = rect.topLeft,
                                size = rect.size,
                            )
                            val rimAlpha = (optics.surfaceHighlightAlpha * optics.surfaceHighlightColorAlpha *
                                optical.highlightWeight * f.morphSurfaceAlpha).coerceIn(0f, 0.55f)
                            if (rimAlpha > 0.004f && rect.width > 2f && rect.height > 2f) {
                                drawRoundRect(
                                    brush = Brush.linearGradient(
                                        0.0f to Color.White.copy(alpha = rimAlpha),
                                        0.42f to Color.White.copy(alpha = rimAlpha * 0.16f),
                                        0.62f to Color.White.copy(alpha = rimAlpha * 0.12f),
                                        1.0f to Color.White.copy(alpha = rimAlpha * 0.68f),
                                        start = rect.topLeft,
                                        end = rect.bottomRight,
                                    ),
                                    topLeft = rect.topLeft,
                                    size = rect.size,
                                    cornerRadius = CornerRadius(cr, cr),
                                    style = Stroke(width = optics.surfaceHighlightWidth.toPx()),
                                )
                            }
                            val contactStroke = resolveLiquidGlassOuterContactStrokeColor(
                                isDarkSurface = colors.isDark,
                                backdropDarkness = backdropDarknessProvider(),
                            )
                            val contactAlpha = (contactStroke.alpha * optical.highlightWeight * f.morphSurfaceAlpha)
                                .coerceIn(0f, 1f)
                            if (contactAlpha > 0.002f && rect.width > 2f && rect.height > 2f) {
                                drawRoundRect(
                                    color = contactStroke.copy(alpha = contactAlpha),
                                    topLeft = rect.topLeft,
                                    size = rect.size,
                                    cornerRadius = CornerRadius(cr, cr),
                                    style = Stroke(width = 0.5.dp.toPx()),
                                )
                            }
                        } else {
                            val borderWeight = optical.highlightWeight * f.morphSurfaceAlpha
                            if (borderWeight > 0.01f && rect.width > 2f && rect.height > 2f) {
                                val borderBrush = Brush.verticalGradient(
                                    colors = listOf(
                                        restingTokens.fallbackBorderTop.copy(
                                            alpha = restingTokens.fallbackBorderTop.alpha * borderWeight,
                                        ),
                                        restingTokens.fallbackBorderBottom.copy(
                                            alpha = restingTokens.fallbackBorderBottom.alpha * borderWeight,
                                        ),
                                    ),
                                    startY = rect.top,
                                    endY = rect.bottom,
                                )
                                drawRoundRect(
                                    brush = borderBrush,
                                    topLeft = rect.topLeft,
                                    size = rect.size,
                                    cornerRadius = CornerRadius(cr, cr),
                                    style = Stroke(width = 0.5.dp.toPx()),
                                )
                            }
                        }
                    },
            )
        }

        // Only attach vertical-drag touch interception when the sheet is expanded, actively dragged,
        // or still above the collapse pass-through threshold -> 0ms touch lockout on MiniPlayer!
        val dragModifier = if (sheetState.shouldInterceptTouches) {
            Modifier.pointerInput(fullHeightPx) {
                val velocityTracker = VelocityTracker()
                var cumulativeDragY = 0f
                detectVerticalDragGestures(
                    onDragStart = {
                        cumulativeDragY = 0f
                        velocityTracker.resetTracking()
                        sheetState.beginInteractiveDrag(fromExpanded = true)
                    },
                    onVerticalDrag = { change, dragAmount ->
                        if (dragAmount > 0f || sheetState.progress < 0.999f) {
                            change.consume()
                            cumulativeDragY += dragAmount
                            velocityTracker.addPosition(
                                change.uptimeMillis,
                                Offset(0f, cumulativeDragY),
                            )
                            sheetState.dragBy(
                                deltaYPx = dragAmount,
                                travelDistancePx = fullHeightPx * 0.76f,
                            )
                        }
                    },
                    onDragEnd = {
                        val vy = velocityTracker.calculateVelocity().y
                        sheetState.settleInteractiveDrag(
                            velocityYPxPerSec = vy,
                            velocityThresholdPxPerSec = settleVelocityPx,
                        )
                    },
                    onDragCancel = {
                        sheetState.settleInteractiveDrag(
                            velocityYPxPerSec = 0f,
                            velocityThresholdPxPerSec = settleVelocityPx,
                        )
                    },
                )
            }
        } else {
            Modifier
        }

        // Layer 3: IDENTITY-TRANSFORM UNIFIED CONTENT CLIP CONTAINER (never scales or translates
        // HeroArtwork / NowPlayingFullScreen so boundsInRoot() remains 100% pixel-exact!).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val frame = currentFrame()
                    val activeOwner = sheetState.hideRestingMiniPlayer || sheetState.isDragging
                    alpha = if (activeOwner) 1f else 0f
                    if (frame.clipContainer) {
                        shape = DynamicMorphContainerShape(
                            rect = frame.containerRect,
                            cornerRadiusPx = frame.containerCornerRadiusPx,
                        )
                        clip = true
                    } else {
                        clip = false
                    }
                }
                .then(dragModifier),
        ) {
            // Sub-layer 2: Full-Screen Now Playing UI with zero-recomposition reveal & atomic handoff providers
            CompositionLocalProvider(
                LocalMiniPlayerContentRevealProvider provides {
                    if (sheetState.expandedHandoffLatched && !sheetState.isDragging) {
                        1f
                    } else {
                        currentFrame().fullContentAlpha
                    }
                },
                LocalMiniPlayerHeroArtworkVisibleProvider provides {
                    currentFrame().isHeroArtworkVisible
                },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = currentFrame().fullBackgroundAlpha
                        },
                ) {
                    content(
                        {
                            if (sheetState.expandedHandoffLatched && !sheetState.isDragging) {
                                1f
                            } else {
                                sheetState.progress.coerceIn(0f, 1f)
                            }
                        },
                        sheetState.isExpanded,
                    )
                }
            }

            // Sub-layer 3: Shared MiniPlayerChromeContent riding cleanly at crisp 1:1 scale
            // (zero scaleX stretch distortion, 100% parity across regular & compact modes).
            val miniHeightDp = with(density) { resolvedMiniContainerRect.height.toDp() }
            val miniWidthDp = with(density) { resolvedMiniContainerRect.width.toDp() }
            val horizontalPadDp = MiniPlayerChromeSpec.HORIZONTAL_END_PADDING_DP.dp
            val artworkGapDp = MiniPlayerChromeSpec.artworkToTextGapDp(compactMode).dp
            val miniChromeStartDp = with(density) {
                ((resolvedMiniArtRect.right - resolvedMiniContainerRect.left) + artworkGapDp.toPx())
                    .coerceIn(40.dp.toPx(), 64.dp.toPx())
                    .toDp()
            }
            val adaptiveMiniFg = resolveDockAdaptiveForegroundTokens(
                isDarkTheme = colors.isDark,
                defaultPrimary = colors.labelPrimary,
                defaultSecondary = colors.labelSecondary,
                backdropDarkness = backdropDarknessProvider(),
            )
            Row(
                modifier = Modifier
                    .width(miniWidthDp)
                    .height(miniHeightDp)
                    .graphicsLayer {
                        val frame = currentFrame()
                        alpha = frame.miniChromeAlpha
                        val extraW = (frame.containerRect.width - size.width).coerceAtLeast(0f)
                        val baseRowLeft = frame.containerRect.left + extraW * 0.5f
                        val textStartInRow = miniChromeStartDp.toPx()
                        val gapPx = artworkGapDp.toPx()
                        val coverClearanceShift = (frame.artworkRect.right + gapPx - (baseRowLeft + textStartInRow))
                            .coerceAtLeast(0f)
                        translationX = baseRowLeft + coverClearanceShift
                        val maxRowTop = (frame.containerRect.bottom - size.height)
                            .coerceAtLeast(frame.containerRect.top)
                        val artworkAlignedTop = (frame.artworkRect.center.y - size.height * 0.5f)
                            .coerceIn(frame.containerRect.top, maxRowTop)
                        translationY = artworkAlignedTop
                    }
                    .padding(start = miniChromeStartDp, end = horizontalPadDp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiniPlayerChromeContent(
                    state = resolvedMiniData,
                    compactMode = compactMode,
                    interactive = false,
                    primaryInk = adaptiveMiniFg.primaryInk,
                    secondaryInk = adaptiveMiniFg.secondaryInk,
                    marqueeEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Sub-layer 3.5: Flying Cover Continuous Gaussian Drop Shadow (API 33+ AGSL erf() /
            // API 29-32 BlurMaskFilter). Bound directly to `frame.artworkRect` so shadow radius,
            // offset, and alpha bloom smoothly out from 0 on expand and gather back into the cover
            // on collapse, handing off 1:1 with AmNowPlayingArtwork at p = 0.990f.
            val flyingShadowPainter = remember { AmGaussianShadowPainter() }
            if (activeTarget != null) {
                Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val frame = currentFrame()
                            if (!frame.isMorphArtworkVisible || frame.isHeroArtworkVisible) {
                                return@drawBehind
                            }
                            val p = sheetState.progress.coerceIn(0f, 1f)
                            val shadowT = AmJellyPhysics.smoothstep(((p - 0.08f) / 0.88f).coerceIn(0f, 1f))
                            if (shadowT <= 0.002f) return@drawBehind
                            val breathFraction = if (isPlaying) 1f else 0f
                            val targetAlpha = if (breathFraction >= 0.5f) 0.42f else 0.30f
                            val targetOffsetYDp = if (breathFraction >= 0.5f) 16f else 8f
                            val targetBlurDp = if (breathFraction >= 0.5f) 28f else 14f
                            // Suppress drop shadow when flying into compact lyrics/queue thumbnail
                            val compactScaleGate = if (useCompactArtworkAnchor) 0.25f else 1f
                            val effAlpha = (targetAlpha * shadowT * compactScaleGate).coerceIn(0f, 1f)
                            if (effAlpha <= 0.002f) return@drawBehind
                            flyingShadowPainter.draw(
                                drawScope = this,
                                rect = frame.artworkRect,
                                cornerRadiusPx = frame.artworkCornerDp.dp.toPx(),
                                blurRadiusPx = (targetBlurDp * shadowT * compactScaleGate).dp.toPx(),
                                offsetYPx = (targetOffsetYDp * shadowT * compactScaleGate).dp.toPx(),
                                alpha = effAlpha,
                            )
                        },
                )
            }

            // Sub-layer 4: Unified Morphing Album Cover — hot THUMBNAIL_240 base + DETAIL_640 top.
            // Outer identity-scale container applies the hardware analytical Outline.Rounded clip
            // matching `frame.artworkRect`, while the inner natural-aspect artwork surface uses
            // strictly uniform GPU scaling (`scaleX == scaleY`) so non-square covers never stretch
            // horizontally or vertically and hand off pixel-identically to both `MiniPlayerBar`
            // (`p = 0`) and `AmNowPlayingArtwork` (`p = 1`).
            if (activeTarget != null) {
                val baseWidthDp = with(density) {
                    activeTarget.rect.width.coerceAtLeast(1f).toDp()
                }
                val baseHeightDp = with(density) {
                    activeTarget.rect.height.coerceAtLeast(1f).toDp()
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val frame = currentFrame()
                            if (!frame.isMorphArtworkVisible) {
                                alpha = 0f
                                clip = false
                            } else {
                                alpha = 1f
                                shape = DynamicMorphContainerShape(
                                    rect = frame.artworkRect,
                                    cornerRadiusPx = frame.artworkCornerDp.dp.toPx(),
                                )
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
                                if (!frame.isMorphArtworkVisible) {
                                    alpha = 0f
                                } else {
                                    val transform = MiniPlayerMorphEngine.computeMorphArtworkTransform(
                                        artworkRect = frame.artworkRect,
                                        baseWidthPx = size.width,
                                        baseHeightPx = size.height,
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
                        Image(
                            painter = rememberVectorPainter(AmIcons.MusicNote),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelTertiary),
                            modifier = Modifier.size(minOf(baseWidthDp, baseHeightDp) * 0.44f),
                        )
                        if (thumbFallbackRequest != null) {
                            AsyncImage(
                                model = thumbFallbackRequest,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (sharedDetailRequest != null) {
                            AsyncImage(
                                model = sharedDetailRequest,
                                contentDescription = resolvedMiniData.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    // Dedicated identity-scale RenderNode leaf for the 1dp hairline border inside
                    // the hardware rounded clip: zero stroke/corner distortion and zero AsyncImage
                    // DisplayList invalidation at 120Hz.
                    Spacer(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {}
                            .drawBehind {
                                val frame = currentFrame()
                                if (!frame.isMorphArtworkVisible) return@drawBehind
                                val a = frame.artworkRect
                                val w = a.width.coerceAtLeast(1f)
                                val h = a.height.coerceAtLeast(1f)
                                val crPx = frame.artworkCornerDp.dp.toPx()
                                    .coerceIn(0f, minOf(w, h) * 0.5f)
                                val p = sheetState.progress.coerceIn(0f, 1f)
                                val borderColor = lerpColor(
                                    miniArtBorderColor,
                                    heroArtBorderColor,
                                    AmJellyPhysics.smoothstep(p),
                                )
                                drawRoundRect(
                                    color = borderColor,
                                    topLeft = a.topLeft,
                                    size = Size(w, h),
                                    cornerRadius = CornerRadius(crPx, crPx),
                                    style = Stroke(width = 1.dp.toPx()),
                                )
                            },
                    )
                }
            }
        }
    }
}

internal data class VesselMorphBlurPlan(
    val useHalfRes: Boolean,
    val effectiveBlurPx: Float,
)

/**
 * Resolves the Nyquist-lossless half-resolution blur plan for the fixed full-viewport morph
 * vessel backdrop. On API 33+ with hardware backdrop and blur >= 8px (e.g. unified 4dp = 12px..16px
 * on FHD+/QHD+), 0.5x backdrop sampling with half blur radius + 2x bilinear GPU upscale matches
 * full-res blur while cutting fill-rate and VRAM by 4x.
 */
internal fun resolveVesselMorphBlurPlan(
    requestedBlurPx: Float,
    hasBackdrop: Boolean,
    sdkInt: Int,
): VesselMorphBlurPlan {
    val safeBlur = if (requestedBlurPx.isFinite()) requestedBlurPx.coerceAtLeast(0f) else 0f
    val useHalfRes = safeBlur >= 8f && hasBackdrop && sdkInt >= Build.VERSION_CODES.TIRAMISU
    return VesselMorphBlurPlan(
        useHalfRes = useHalfRes,
        effectiveBlurPx = if (useHalfRes) safeBlur * 0.5f else safeBlur,
    )
}
