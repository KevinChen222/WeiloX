package com.amplayer.navidrome.ui.navigation

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy as GraphicsCompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.SingletonImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.asPainter
import coil3.compose.rememberAsyncImagePainter
import coil3.memory.MemoryCache
import coil3.toBitmap
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuPreviewScrimAlpha
import com.amplayer.navidrome.ui.artwork.AlbumZoomDynamicTallCardBackdrop
import com.amplayer.navidrome.ui.artwork.rememberAnimatedArtworkRuntime
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.ResolvedCoverMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHitForCandidates
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.ui.HeroAlbumCardBottomBlurBackdrop
import com.amplayer.navidrome.ui.HeroAlbumCardEditorialOverlay
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.rememberAmbientArtwork
import com.amplayer.navidrome.ui.rememberHighRefreshBurstController
import com.amplayer.navidrome.ui.resolveAlbumBackdropFallback
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import ui.feice.mochi.anim.mochiReduceMotion

/**
 * Hardware analytic rounded-rectangle clip (`Outline.Rounded`) for the zooming album card.
 * Avoids per-frame `ContinuousRoundedRectangle` Path allocation and stencil masks for 120Hz low
 * heat while preserving strict immutability and structural equality for Compose `OutlineResolver`.
 */
@Immutable
private data class AnalyticZoomCardShape(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val cornerRadiusPx: Float,
) : Shape {
    constructor(rect: Rect, cornerRadiusPx: Float) : this(
        left = rect.left,
        top = rect.top,
        right = rect.right,
        bottom = rect.bottom,
        cornerRadiusPx = cornerRadiusPx,
    )

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        val r = cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
        return if (r <= 0.5f) {
            Outline.Rectangle(Rect(left, top, left + w, top + h))
        } else {
            Outline.Rounded(
                RoundRect(
                    left = left,
                    top = top,
                    right = left + w,
                    bottom = top + h,
                    cornerRadius = CornerRadius(r, r),
                ),
            )
        }
    }
}

/**
 * Hardware analytic rectangular clip (`Outline.Rectangle`) for smooth interior scroll-container
 * handoff (e.g., an album card partially tucked under a pinned top bar inside `LazyVerticalGrid`).
 */
@Immutable
private data class AnalyticViewportClipShape(
    val rect: Rect,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = rect.width.coerceAtLeast(1f)
        val h = rect.height.coerceAtLeast(1f)
        return Outline.Rectangle(Rect(rect.left, rect.top, rect.left + w, rect.top + h))
    }
}

internal data class AlbumZoomHeroPreview(
    val coverKey: String,
    val painter: Painter?,
    val artworkIdentityKey: String = "",
)

internal val LocalAlbumZoomHeroPreview = compositionLocalOf<AlbumZoomHeroPreview?> { null }
internal val LocalAlbumZoomSuppressDynamicStageBacking = compositionLocalOf<(() -> Boolean)?> { null }

@Immutable
private data class DynamicMorphCoverSpec(
    val sharedCoverPainter: Painter?,
    val isPodcastTarget: Boolean,
    val title: String,
    val placeholderColor: Color,
    val placeholderTint: Color,
    val sourceBorderColor: Color,
    val heroBorderColor: Color,
    val hasEditorialOverlay: Boolean,
    val baseSizeDp: Dp,
    val dynamicFrame: ImageBitmap,
    val dynamicMargins: VideoEdgeMargins,
    val backingColor: Color,
    val fullHeight: Dp,
    val viewportAspect: Float,
)

/**
 * Single-contour morph box shared by opaque 1:1 static C2 (`alpha ≡ 1.0f`) and dynamic C0
 * (paused frame / Frame-0 poster + melt) clipped inside the exact same `morphCoverRect` +
 * `morphCornerPx` envelope for zero nested edges, `combinedCoverOpacity ≡ 1.0f`, zero `Offscreen`
 * FBO, and zero per-frame `RenderEffect` blur overhead at 120Hz.
 */
@Composable
private fun DynamicMorphCoverLayer(
    spec: DynamicMorphCoverSpec,
    isActiveProvider: () -> Boolean,
    containerAlphaProvider: () -> Float,
    frameProvider: () -> JellyZoomFrame,
    morphRectProvider: () -> Rect,
    morphCornerPxProvider: () -> Float,
    handoffProvider: () -> AlbumZoomDynamicHandoffAlphas,
    effectiveVisualProgressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize().graphicsLayer {
            if (!isActiveProvider()) { clip = false; alpha = 0f; return@graphicsLayer }
            val a = containerAlphaProvider()
            if (a <= 0.001f) { clip = false; alpha = 0f; return@graphicsLayer }
            shape = AnalyticZoomCardShape(morphRectProvider(), morphCornerPxProvider())
            clip = true; alpha = a
        }.drawWithContent {
            drawContent()
            if (!isActiveProvider()) return@drawWithContent
            val outerAlpha = containerAlphaProvider()
            if (outerAlpha <= 0.001f) return@drawWithContent
            val staticVisibility = (1f - handoffProvider().dynamicFrameAlpha).coerceIn(0f, 1f)
            if (staticVisibility <= 0.001f) return@drawWithContent
            val effectiveP = effectiveVisualProgressProvider()
            val borderT = JellyPhysics.smoothstep(effectiveP.coerceIn(0f, 1f))
            val shadowStrength = computeAlbumHeroShadowStrength(effectiveP)
            val resolvedBorder = lerpColor(spec.sourceBorderColor, spec.heroBorderColor, borderT)
            val borderAlpha = if (spec.isPodcastTarget) resolvedBorder.alpha * outerAlpha * staticVisibility
            else resolvedBorder.alpha * outerAlpha * staticVisibility * if (spec.hasEditorialOverlay) shadowStrength else (0.35f + 0.65f * shadowStrength)
            if (borderAlpha <= 0.001f) return@drawWithContent
            val rect = morphRectProvider()
            val r = morphCornerPxProvider().coerceIn(0f, minOf(rect.width, rect.height) * 0.5f)
            drawRoundRect(
                color = resolvedBorder.copy(alpha = borderAlpha), topLeft = rect.topLeft, size = rect.size,
                cornerRadius = CornerRadius(r, r), style = Stroke(width = (if (spec.isPodcastTarget) 1.dp else 0.5.dp).toPx()),
            )
        },
    ) {
        Box(
            modifier = Modifier.size(spec.baseSizeDp).graphicsLayer {
                if (!isActiveProvider()) { alpha = 0f; return@graphicsLayer }
                val a = morphRectProvider()
                val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                val uScale = maxOf(a.width / baseW, a.height / baseH).coerceIn(0.05f, 4f)
                transformOrigin = TransformOrigin(0.5f, 0.5f)
                translationX = a.center.x - baseW * 0.5f; translationY = a.center.y - baseH * 0.5f
                scaleX = uScale; scaleY = uScale; alpha = 1f
            }.then(if (spec.sharedCoverPainter == null) Modifier.background(spec.placeholderColor) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            if (spec.sharedCoverPainter == null) {
                Image(
                    painter = rememberVectorPainter(if (spec.isPodcastTarget) WeiloMochiIcons.podcast(selected = false) else AmIcons.MusicNote),
                    contentDescription = null, colorFilter = ColorFilter.tint(spec.placeholderTint),
                    modifier = Modifier.size(spec.baseSizeDp * 0.42f),
                )
            } else {
                Image(
                    painter = spec.sharedCoverPainter, contentDescription = spec.title,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
            }
        }
        AlbumZoomDynamicTallCardBackdrop(
            frameBitmap = spec.dynamicFrame, edgeMargins = spec.dynamicMargins, backingColor = spec.backingColor,
            fullHeight = spec.fullHeight, viewportAspect = spec.viewportAspect, frameProvider = frameProvider, includeBacking = true,
            frameAlphaProvider = { if (isActiveProvider()) handoffProvider().dynamicFrameAlpha else 0f },
            meltOverlayAlphaProvider = { if (isActiveProvider()) handoffProvider().meltOverlayAlpha else 0f },
        )
    }
}

internal const val ALBUM_ZOOM_CLOSING_DETAIL_RECORD_SCALE: Float = 0.5f

internal fun resolveAlbumZoomClosingDetailRecordSize(
    viewportSize: IntSize, recordScale: Float = ALBUM_ZOOM_CLOSING_DETAIL_RECORD_SCALE,
): IntSize {
    if (viewportSize.width <= 0 || viewportSize.height <= 0) return IntSize.Zero
    val safeScale = if (recordScale.isFinite()) recordScale.coerceIn(0.25f, 1f) else 1f
    return IntSize((viewportSize.width * safeScale).roundToInt().coerceAtLeast(1), (viewportSize.height * safeScale).roundToInt().coerceAtLeast(1))
}

internal fun shouldActivateAlbumZoomHighRefreshBurst(
    isZoomTransitioning: Boolean, hasPredictiveBackPreCapturedFrame: Boolean,
): Boolean = isZoomTransitioning || hasPredictiveBackPreCapturedFrame

/**
 * Resolves the top-chrome alpha forwarded to `AlbumDetailScreen` inside Layer B: holds `1f`
 * throughout `CLOSING` because `closingDetailLayer` (`Layer C`) already fades the entire captured
 * foreground smoothly via `detailAlpha`, eliminating `968x124` offscreen allocs & `540x1170` dirtying.
 */
internal fun resolveAlbumZoomDetailTopChromeAlpha(
    isSessionActive: Boolean,
    isHandingOffToNavPush: Boolean,
    isClosing: Boolean,
    frameTopChromeAlpha: Float,
): Float = if (!isSessionActive) 0f else if (isHandingOffToNavPush || isClosing) 1f else frameTopChromeAlpha

internal fun shouldResetClosingDetailLayerCapture(isClosing: Boolean, isPredictiveBackPreWarm: Boolean): Boolean = !isClosing && !isPredictiveBackPreWarm

internal fun shouldRecordClosingDetailLayer(
    widthPx: Int, heightPx: Int, hasRecorded: Boolean, recordedSize: IntSize, currentSize: IntSize,
    recordedWithSuppressedBacking: Boolean, suppressNow: Boolean,
    recordedWithHiddenHero: Boolean = false, hideHeroNow: Boolean = false,
): Boolean = widthPx > 0 && heightPx > 0 && (
    !hasRecorded || recordedSize != currentSize || recordedWithSuppressedBacking != suppressNow || (!suppressNow && recordedWithHiddenHero != hideHeroNow)
)

private class ClosingDetailRecordState {
    var hasRecorded: Boolean by mutableStateOf(false)
    var preWarmFlushed: Boolean by mutableStateOf(false)
    var recordedSize: IntSize = IntSize.Zero; var recordedScaleX: Float = 1f; var recordedScaleY: Float = 1f
    var recordedWithSuppressedBacking: Boolean = false; var recordedWithHiddenHero: Boolean = false
}

internal fun shouldFetchZoomDetailUpgrade(matchedCacheKeyName: String?, originalCacheKey: String?, detailCacheKey: String?): Boolean =
    !detailCacheKey.isNullOrBlank() && (matchedCacheKeyName == null || (matchedCacheKeyName != originalCacheKey && matchedCacheKeyName != detailCacheKey))

private fun resolveTargetMemoryCacheHit(
    context: android.content.Context,
    target: AlbumZoomTarget,
): ResolvedCoverMemoryCacheHit? = runCatching {
    val memCache = SingletonImageLoader.get(context).memoryCache ?: return null
    val candidates = listOfNotNull(
        target.toCoverRequest(CoverArtTier.ORIGINAL)?.stableCacheKey,
        target.toCoverRequest(CoverArtTier.DETAIL_640)?.stableCacheKey,
        target.toCoverRequest(CoverArtTier.GRID_400)?.stableCacheKey,
        target.toCoverRequest(CoverArtTier.THUMBNAIL_240)?.stableCacheKey,
    ).distinct()
    if (candidates.isEmpty()) return null
    resolveMemoryCacheHitForCandidates(
        memoryCache = memCache,
        candidateKeys = candidates,
        exactKey = candidates.firstOrNull(),
    )
}.getOrNull()

/**
 * Three-sibling overlay host emitted directly inside Layer 0's `BoxWithConstraints` (sibling to
 * `IosParallaxNavHost` and beneath `AppShellBottomDockHost`) so `zIndex` ordering coordinates
 * seamlessly across all states:
 * - **Normal zoom (`OPENING` / `SETTLED` / `DRAGGING` / `CANCELING`)**:
 *   Layer A (`0.5f`, scrim + backing), Layer B (`1f`, interactive `AlbumDetailScreen`),
 *   Layer C (`1.5f`, shared morphing album cover + editorial overlay).
 * - **Interruptible `CLOSING`**:
 *   Layer B parks at `zIndex = -1f` (same composition slot, zero remount/scroll reset, unreachable
 *   by pointer hit-testing) and records its live display list into `closingDetailLayer` while
 *   `detailContentAlpha > 0f`, then unmounts cleanly. Layer A (`0.5f`) and Layer C (`1.5f`) contain
 *   zero `PointerInputModifierNode`s so Layer 0 (`0f`) is 100% scrollable and clickable from `t = 0ms`.
 * - **Parallax push handoff (Zoomed Album -> Artist)**:
 *   Layer B stays live at `zIndex = 1f` shifting `0% -> -24%` with dim scrim in 120Hz lock-step
 *   while `IosParallaxNavHost` (`zIndex = 2f`) slides `ArtistDetail` directly over it.
 */
@Composable
internal fun BoxWithConstraintsScope.AlbumZoomTransitionHost(
    controller: AlbumZoomController,
    hostOriginInRoot: Offset,
    content: @Composable (
        target: AlbumZoomTarget,
        isZoomTransitioning: Boolean,
        hideHeroArtworkProvider: () -> Boolean,
        hideHeroShadowProvider: () -> Boolean,
        topChromeAlphaProvider: () -> Float,
        onHeroArtworkBoundsChanged: (Rect) -> Unit,
    ) -> Unit,
) {
    DisposableEffect(controller) {
        controller.isHostComposed = true
        onDispose {
            controller.isHostComposed = false
        }
    }

    val dockScrollSignal = LocalAmDockBackdropScrollSignal.current
    val albumZoomSignalKey = remember { Any() }
    val isZoomTransitioning = controller.isTransitioning || controller.retiringFlights.isNotEmpty()
    val isHighRefreshBurstActive = shouldActivateAlbumZoomHighRefreshBurst(isZoomTransitioning, controller.hasPredictiveBackPreCapturedFrame)
    val highRefreshBurstController = rememberHighRefreshBurstController()
    DisposableEffect(dockScrollSignal, albumZoomSignalKey, isZoomTransitioning) {
        dockScrollSignal?.setSourceScrolling(albumZoomSignalKey, isZoomTransitioning)
        onDispose { dockScrollSignal?.clearSource(albumZoomSignalKey) }
    }
    DisposableEffect(highRefreshBurstController, isHighRefreshBurstActive) {
        highRefreshBurstController.setBurstActive(isHighRefreshBurstActive)
        onDispose { highRefreshBurstController.setBurstActive(false) }
    }

    // Layer D (zIndex = 1.8f, 0 pointerInput, ALWAYS MOUNTED): Replays the pre-recorded & frozen
    // source top-chrome GraphicsLayer (AmTopProgressiveScrim + floating `<` / inline title / `排序`
    // / `[ ☆ | ••• ]` / server pill / avatar) strictly above Layer A/B/C from Open Frame 0 with
    // zero composition/layout lag, zero idle draw cost, and zero Close Landing glass tint snap.
    var layerDOriginInRoot by remember { mutableStateOf(hostOriginInRoot) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(1.8f)
            .clipToBounds()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val pos = coords.positionInRoot()
                    if (pos.x.isFinite() && pos.y.isFinite() && layerDOriginInRoot != pos) {
                        layerDOriginInRoot = pos
                    }
                }
            }
            .graphicsLayer {
                compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                val topChromeKey = controller.activeAnchor?.topChromeKey
                if (topChromeKey == null || !controller.shouldProxySourceTopChrome(topChromeKey)) { alpha = 0f; return@graphicsLayer }
                alpha = controller.currentSourceTopChromeAlpha()
            }
            .drawBehind {
                val topChromeKey = controller.activeAnchor?.topChromeKey ?: return@drawBehind
                if (!controller.shouldProxySourceTopChrome(topChromeKey) || controller.currentSourceTopChromeAlpha() <= 0.001f) return@drawBehind
                if (controller.isTransitioning && !controller.shouldFreezeSourceTopChromeBackdrop(topChromeKey)) {
                    @Suppress("UNUSED_VARIABLE")
                    val observedOffset = controller.offsetPx
                }
                val chromeState = controller.resolveSourceTopChrome(topChromeKey) ?: return@drawBehind
                if (!chromeState.hasRecorded) return@drawBehind
                translate(left = chromeState.originInRoot.x - layerDOriginInRoot.x, top = chromeState.originInRoot.y - layerDOriginInRoot.y) {
                    drawLayer(chromeState.layer)
                }
            },
    )

    val context = LocalContext.current
    val density = LocalDensity.current
    val view = LocalView.current
    val colors = AmTheme.colors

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

    val fullW = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
    val fullH = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
    val fullRect = Rect(0f, 0f, fullW, fullH)
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    // Matches AlbumDetailScreen's floating top controls: statusBars + 6dp offset + 44dp height = 50dp.
    val heroVisibleTopBoundaryPx = statusBarTopPx + with(density) { 50.dp.toPx() }

    // Default hero rect matches AlbumDetailScreen's centered 67.7%-width cover (240..304dp) at
    // statusBars + 74dp top offset, or PodcastDetailScreen's centered 220dp cover at
    // statusBars + TopOffset + ControlRowHeight + 10dp, until onHeroArtworkBoundsChanged reports.
    val isActivePodcast = controller.activeTarget is AlbumZoomTarget.PodcastTarget
    val defaultHeroSizePx = if (isActivePodcast) with(density) { 220.dp.toPx() }
    else (fullW * 0.677f).coerceIn(with(density) { 240.dp.toPx() }, with(density) { 304.dp.toPx() })
    val defaultHeroTopPx = if (isActivePodcast) statusBarTopPx + with(density) { (AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 10.dp).toPx() }
    else statusBarTopPx + with(density) { 74.dp.toPx() }
    val defaultHeroRect = Rect((fullW - defaultHeroSizePx) * 0.5f, defaultHeroTopPx, (fullW + defaultHeroSizePx) * 0.5f, defaultHeroTopPx + defaultHeroSizePx)

    val bottomChromeExclusionPx = with(density) { (LocalAmBottomChromePadding.current - 12.dp).coerceAtLeast(0.dp).toPx() }
    SideEffect {
        controller.hostViewportSize = Size(fullW, fullH)
        controller.hostOriginInRoot = hostOriginInRoot
        controller.screenCornerRadiusPx = screenCornerRadiusPx
        controller.heroVisibleTopBoundaryPx = heroVisibleTopBoundaryPx
        controller.bottomChromeExclusionPx = bottomChromeExclusionPx
        controller.densityPxPerDp = density.density
        controller.defaultHeroBoundsInHost = defaultHeroRect
    }

    // Layer R (zIndex = 0.25f, 0 pointerInput): parallel retiring CLOSING flights keep shrinking
    // into their source cards independently while a newly opened album owns Layers A/B/C.
    controller.retiringFlights.forEach { flight ->
        key(flight.id) {
            fun currentRetiringFrame(): JellyZoomFrame =
                controller.resolveRetiringFrame(flight)
                    ?: JellyZoomTransitionMath.computeFrame(
                        rawProgress = flight.progress,
                        offsetPx = flight.offsetPx,
                        phase = JellyZoomPhase.CLOSING,
                        sourceArtworkRect = Rect.Zero,
                        fullViewportRect = fullRect,
                        targetHeroArtworkRect = flight.heroArtworkBoundsInRoot ?: defaultHeroRect,
                        sourceCornerDp = flight.anchor.cornerRadiusDp,
                        screenCornerRadiusPx = screenCornerRadiusPx,
                        densityPxPerDp = density.density,
                    )

            val retiringShadowPainter = remember { AmGaussianShadowPainter() }
            val retiringIsPodcast = flight.target is AlbumZoomTarget.PodcastTarget
            val retiringHeroRect = flight.heroArtworkBoundsInRoot ?: defaultHeroRect
            val retiringBaseSizeDp = with(density) { retiringHeroRect.width.coerceAtLeast(1f).toDp() }
            val retiringCoverPainter = flight.coverPainter
            val retiringCardBackingColor = flight.cardBackingColor
            val retiringSourceBorderColor = if (flight.anchor.editorialOverlay != null) Color.Transparent else colors.artworkBorder
            val retiringHeroBorderColor = if (retiringIsPodcast) colors.artworkBorder else if (flight.isLightBackdrop) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.10f)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0.25f)
                    .clipToBounds()
                    .graphicsLayer {
                        val clipRect = currentRetiringFrame().viewportClipRect
                        if (clipRect != null) {
                            shape = AnalyticViewportClipShape(clipRect)
                            clip = true
                        } else {
                            clip = false
                        }
                    },
            ) {
                Box(
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                        val frame = currentRetiringFrame()
                        val backingAlpha = if (frame.clipContainer) frame.cardBackgroundAlpha * flight.dissolveAlpha else 0f
                        if (backingAlpha <= 0.001f) { clip = false; alpha = 0f }
                        else { shape = AnalyticZoomCardShape(frame.containerRect, frame.containerCornerRadiusPx); clip = true; alpha = backingAlpha }
                    }.then(if (retiringCardBackingColor.alpha > 0.001f) Modifier.background(retiringCardBackingColor) else Modifier),
                )

                Box(
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        val frame = currentRetiringFrame()
                        if (frame.clipContainer) {
                            shape = AnalyticZoomCardShape(frame.containerRect, frame.containerCornerRadiusPx); clip = true
                        } else clip = false
                    },
                ) {
                    if (!retiringIsPodcast) {
                        Box(
                            modifier = Modifier.fillMaxSize().drawBehind {
                                val frame = currentRetiringFrame()
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) frame.sharedArtworkAlpha * flight.dissolveAlpha else 0f
                                if (effectiveAlpha <= 0.002f) return@drawBehind
                                val shadowStrength = computeAlbumHeroShadowStrength(controller.resolveRetiringEffectiveVisualProgress(flight))
                                if (shadowStrength <= 0.002f) return@drawBehind
                                retiringShadowPainter.draw(
                                    drawScope = this, rect = frame.artworkRect, cornerRadiusPx = frame.artworkCornerDp.dp.toPx(),
                                    blurRadiusPx = 22.dp.toPx() * shadowStrength, offsetYPx = 10.dp.toPx() * shadowStrength,
                                    alpha = (if (flight.isLightBackdrop) 0.34f else 0.42f) * shadowStrength * effectiveAlpha,
                                )
                            },
                        )
                    }

                    Box(
                        modifier = Modifier.size(retiringBaseSizeDp)
                            .graphicsLayer {
                                val frame = currentRetiringFrame()
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) frame.sharedArtworkAlpha * flight.dissolveAlpha else 0f
                                if (effectiveAlpha <= 0.001f) alpha = 0f
                                else {
                                    val a = frame.artworkRect
                                    val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                    val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                    val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                    val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                    val preScaleCornerPx = (frame.artworkCornerDp.dp.toPx() / uScale).coerceIn(0f, minOf(clipW, clipH) * 0.5f)
                                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                                    translationX = a.center.x - baseW * 0.5f; translationY = a.center.y - baseH * 0.5f
                                    scaleX = uScale; scaleY = uScale
                                    shape = AnalyticZoomCardShape(clipLeft, clipTop, clipLeft + clipW, clipTop + clipH, preScaleCornerPx)
                                    clip = true; alpha = effectiveAlpha
                                }
                            }
                            .then(if (retiringCoverPainter == null) Modifier.background(colors.artworkPlaceholder) else Modifier)
                            .drawWithContent {
                                drawContent()
                                val frame = currentRetiringFrame()
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) frame.sharedArtworkAlpha * flight.dissolveAlpha else 0f
                                if (effectiveAlpha <= 0.001f) return@drawWithContent
                                val a = frame.artworkRect
                                val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                val preScaleCornerPx = (frame.artworkCornerDp.dp.toPx() / uScale).coerceIn(0f, minOf(clipW, clipH) * 0.5f)
                                val borderT = JellyPhysics.smoothstep(controller.resolveRetiringEffectiveVisualProgress(flight).coerceIn(0f, 1f))
                                val resolvedBorder = lerpColor(retiringSourceBorderColor, retiringHeroBorderColor, borderT)
                                val borderAlpha = resolvedBorder.alpha * effectiveAlpha
                                if (borderAlpha <= 0.001f) return@drawWithContent
                                drawRoundRect(
                                    color = resolvedBorder.copy(alpha = borderAlpha), topLeft = Offset(clipLeft, clipTop),
                                    size = Size(clipW, clipH), cornerRadius = CornerRadius(preScaleCornerPx, preScaleCornerPx),
                                    style = Stroke(width = (if (retiringIsPodcast) 1.dp else 0.5.dp).toPx() / uScale),
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (retiringCoverPainter == null) {
                            Image(
                                painter = rememberVectorPainter(if (retiringIsPodcast) WeiloMochiIcons.podcast(selected = false) else AmIcons.MusicNote),
                                contentDescription = null, colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(retiringBaseSizeDp * 0.42f),
                            )
                        } else {
                            Image(painter = retiringCoverPainter, contentDescription = flight.target.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                    }

                    val editorialOverlay = flight.anchor.editorialOverlay
                    if (editorialOverlay != null) {
                        val overlayWidthDp = with(density) { flight.anchor.boundsInRoot.width.coerceAtLeast(1f).toDp() }
                        val overlayHeightDp = with(density) { flight.anchor.boundsInRoot.height.coerceAtLeast(1f).toDp() }
                        Box(
                            modifier = Modifier.size(width = overlayWidthDp, height = overlayHeightDp).graphicsLayer {
                                val frame = currentRetiringFrame()
                                val overlayAlpha = if (frame.isSharedArtworkVisible) frame.sourceOverlayAlpha * flight.dissolveAlpha else 0f
                                if (overlayAlpha <= 0.001f) alpha = 0f
                                else {
                                    val a = frame.artworkRect
                                    val boxW = size.width.coerceAtLeast(1f); val boxH = size.height.coerceAtLeast(1f)
                                    val uScale = (a.width / boxW).coerceIn(0.05f, 3f)
                                    val clipH = (a.height / uScale).coerceIn(1f, boxH); val clipTop = (boxH - clipH).coerceAtLeast(0f)
                                    val preScaleCornerPx = (frame.artworkCornerDp.dp.toPx() / uScale).coerceIn(0f, minOf(boxW, clipH) * 0.5f)
                                    transformOrigin = TransformOrigin(0.5f, 1f)
                                    translationX = a.center.x - boxW * 0.5f; translationY = a.bottom - boxH
                                    scaleX = uScale; scaleY = uScale
                                    shape = AnalyticZoomCardShape(0f, clipTop, boxW, boxH, preScaleCornerPx)
                                    clip = true; alpha = overlayAlpha
                                }
                            },
                        ) {
                            HeroAlbumCardEditorialOverlay(overlay = editorialOverlay, hasBlurBackdrop = false, modifier = Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
    }

    val target = controller.activeTarget
    val anchor = controller.activeAnchor
    if (target == null || anchor == null) return

    val sessionId = controller.openSessionId
    val isPodcastTarget = target is AlbumZoomTarget.PodcastTarget

    key(sessionId) {
        val zoomAmbient = if (target is AlbumZoomTarget.AlbumTarget) {
            rememberAmbientArtwork(
                serverId = target.album.serverId,
                coverArtId = target.album.coverArtId,
                isOledMode = colors.isOled,
                isDarkTheme = colors.isDark,
                prewarmFluidTexture = false,
            )
        } else {
            null
        }
        val zoomAlbumBackdrop = remember(zoomAmbient?.palette, colors.isDark, colors.bgCanvas, isPodcastTarget) {
            if (isPodcastTarget || zoomAmbient == null) {
                null
            } else {
                resolveAlbumBackdropFallback(
                    palette = zoomAmbient.palette,
                    isDarkTheme = colors.isDark,
                    lightFallbackColor = colors.bgCanvas,
                )
            }
        }
        val effectiveCardBackingColor = zoomAlbumBackdrop?.backgroundColor ?: colors.bgCanvas
        val effectiveCardIsLightBackdrop = zoomAlbumBackdrop?.isLightBackdrop ?: !colors.isDark
        val reduceMotion = mochiReduceMotion()
        val animatedArtworkRuntime = if (target is AlbumZoomTarget.AlbumTarget) rememberAnimatedArtworkRuntime() else null
        val preloadedWarmHit = remember(animatedArtworkRuntime, target.targetKey, reduceMotion) {
            if (reduceMotion) null else (target as? AlbumZoomTarget.AlbumTarget)?.let {
                animatedArtworkRuntime?.lookupCachedSync(it.album, includePoster = true, loadPosterFromRamOnly = true)
            }
        }
        val preloadedDynamicBackingColor = remember(preloadedWarmHit?.edgeSample) {
            preloadedWarmHit?.edgeSample?.let(AnimatedArtworkEdgeSampler::buildAlbumDetailMeltSpec)?.stableBackdropColor
        }

        val originalCover = remember(target.targetKey, target.coverArtId) { target.toCoverRequest(CoverArtTier.ORIGINAL) }
        val detailCover = remember(target.targetKey, target.coverArtId) { target.toCoverRequest(CoverArtTier.DETAIL_640) }
        val matchedCacheHit = remember(context, target.targetKey, target.coverArtId) { resolveTargetMemoryCacheHit(context = context, target = target) }
        val syncCachedCoverPainter: Painter? = remember(context, matchedCacheHit, anchor.sourceKey, detailCover) {
            val fromCache = matchedCacheHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
            fromCache ?: controller.resolveSourceCoverPainter(anchor.sourceKey) ?: detailCover?.cachedHeroPreview(context)?.asPainter(context)
        }
        val placeholderRequest = remember(context, target.targetKey, target.coverArtId, syncCachedCoverPainter) {
            if (syncCachedCoverPainter == null) target.toCoverRequest(CoverArtTier.GRID_400)?.toCoilImageRequest(context = context, crossfadeMillis = 0) else null
        }
        val detailRequest = remember(context, originalCover?.stableCacheKey, detailCover?.stableCacheKey, matchedCacheHit?.key?.key) {
            if (shouldFetchZoomDetailUpgrade(matchedCacheHit?.key?.key, originalCover?.stableCacheKey, detailCover?.stableCacheKey)) {
                detailCover?.toCoilImageRequest(context = context, crossfadeMillis = 0)
            } else null
        }
        val loadedPreviewPainter = if (placeholderRequest != null) {
            val state by rememberAsyncImagePainter(placeholderRequest, contentScale = ContentScale.Crop).state.collectAsState()
            (state as? AsyncImagePainter.State.Success)?.painter
        } else syncCachedCoverPainter
        val loadedDetailPainter = if (detailRequest != null) {
            val state by rememberAsyncImagePainter(detailRequest, contentScale = ContentScale.Crop).state.collectAsState()
            (state as? AsyncImagePainter.State.Success)?.painter
        } else null
        // Both layers use the same decoded artwork until the hero's higher tier is available.
        val sharedCoverPainter = loadedDetailPainter ?: loadedPreviewPainter
        val heroPreview = (originalCover ?: detailCover)?.let { cover ->
            AlbumZoomHeroPreview(coverKey = cover.stableCacheKey, painter = sharedCoverPainter, artworkIdentityKey = cover.artworkIdentityKey)
        }
        SideEffect {
            if (controller.isSessionActive(sessionId) && sharedCoverPainter != null && controller.activeCoverPainter !== sharedCoverPainter) {
                controller.activeCoverPainter = sharedCoverPainter
            }
            if (controller.isSessionActive(sessionId)) {
                controller.activeCardBackingColor = effectiveCardBackingColor
                controller.activeCardIsLightBackdrop = effectiveCardIsLightBackdrop
            }
        }
        val sharedShadowPainter = remember { AmGaussianShadowPainter() }
        val closingDetailLayer = rememberGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
        val closingDetailRecorded = remember { ClosingDetailRecordState() }
        val measuredHeroRect = controller.heroArtworkBoundsInRoot?.takeIf { !it.isEmpty } ?: defaultHeroRect
        val baseSizeDp = with(density) { measuredHeroRect.width.coerceAtLeast(1f).toDp() }
        val resolvedOpeningScrimAlpha = anchor.openingScrimAlpha ?: resolveAmContextMenuPreviewScrimAlpha(colors.isDark)

        val isOpening = controller.phase == JellyZoomPhase.OPENING
        val isDraggingOrCanceling = controller.phase == JellyZoomPhase.DRAGGING || controller.phase == JellyZoomPhase.CANCELING
        val isClosing = controller.phase == JellyZoomPhase.CLOSING
        val isDragDismissClosing = isClosing && controller.closingOriginRect != null
        val isReversingFromTightClose = isOpening && controller.reversingFromTightClose
        val isClosingFromMidOpen = isClosing && controller.closingFromMidOpen
        val isHandingOffToNavPush = controller.isHandingOffToNavPush
        val isClosingDetailFadeActive = controller.isClosingDetailFadeActive
        val effectiveDynamicBlend = when {
            isClosing && controller.closingFromScrolledHero -> 0f
            controller.activeDynamicArtworkProgress > 0.002f -> controller.activeDynamicArtworkProgress
            isOpening && preloadedWarmHit?.posterBitmap != null -> 1f
            else -> 0f
        }
        val effectiveDynamicFrame = controller.activeDynamicFrameBitmap ?: if (isOpening) preloadedWarmHit?.posterBitmap else null
        val effectiveDynamicMargins = if (controller.activeDynamicArtworkProgress > 0.002f) controller.activeDynamicEdgeMargins
        else (preloadedWarmHit?.edgeMargins ?: controller.activeDynamicEdgeMargins)
        val effectiveDynamicBacking = controller.activeDynamicBackdropColor ?: if (isOpening) preloadedDynamicBackingColor else null
        val hasDynamicOpeningCard = isOpening && effectiveDynamicFrame != null && effectiveDynamicBlend > 0.002f
        val hasDynamicDragCard = isDraggingOrCanceling && effectiveDynamicFrame != null && effectiveDynamicBlend > 0.002f
        val hasDynamicClosingCard = isClosing && !controller.closingFromScrolledHero && effectiveDynamicFrame != null && effectiveDynamicBlend > 0.002f
        val isSettledPredictiveBackPreWarm = !isClosing && !isOpening && !isDraggingOrCanceling && controller.hasPredictiveBackPreCapturedFrame
        val isDynamicPredictiveBackPreWarm = isSettledPredictiveBackPreWarm && !controller.closingFromScrolledHero && effectiveDynamicFrame != null && effectiveDynamicBlend > 0.002f
        val isStaticPredictiveBackPreWarm = isSettledPredictiveBackPreWarm && !isDynamicPredictiveBackPreWarm
        val wouldUseScrolledHeroClose = isStaticPredictiveBackPreWarm && shouldUseScrolledHeroClose(controller.phase, controller.isHeroArtworkComposed, controller.heroArtworkBoundsInRoot, fullH, heroVisibleTopBoundaryPx)
        val canHandOffStaticHeroForPreWarm = shouldPreWarmStaticClosingDetailHeroHandoff(isStaticPredictiveBackPreWarm, wouldUseScrolledHeroClose, controller.heroArtworkBoundsInRoot?.let { !it.isEmpty } == true, sharedCoverPainter != null || target.coverArtId.isNullOrBlank())
        val isPredictiveBackPreWarm = shouldPreWarmClosingDetailLayer(isDynamicPredictiveBackPreWarm, isStaticPredictiveBackPreWarm, wouldUseScrolledHeroClose, canHandOffStaticHeroForPreWarm)
        val isDynamicFullBleed = hasDynamicOpeningCard || hasDynamicDragCard || hasDynamicClosingCard
        val shouldMountDetailContent = shouldKeepAlbumDetailMountedDuringClose(isClosing, isClosingDetailFadeActive, hasDynamicClosingCard, controller.isOffscreenDissolving)

        fun currentFrame(): JellyZoomFrame =
            controller.resolveCurrentFrame(openingScrimAlpha = resolvedOpeningScrimAlpha, isDynamicFullBleedOverride = isDynamicFullBleed)
                ?: JellyZoomTransitionMath.computeFrame(
                    rawProgress = controller.progress, offsetPx = controller.offsetPx, phase = controller.phase,
                    sourceArtworkRect = Rect.Zero, fullViewportRect = fullRect, targetHeroArtworkRect = measuredHeroRect,
                    sourceCornerDp = anchor.cornerRadiusDp, screenCornerRadiusPx = screenCornerRadiusPx,
                    densityPxPerDp = density.density, isDynamicFullBleed = isDynamicFullBleed,
                )
        val dynamicVideoAspect = remember(effectiveDynamicFrame) {
            effectiveDynamicFrame?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
        }
        val dynamicStageFraction = remember(dynamicVideoAspect, fullW, fullH) {
            AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(dynamicVideoAspect, fullW / fullH, isNowPlaying = false)
        }
        val sourceBorderColor = if (anchor.editorialOverlay != null) Color.Transparent else colors.artworkBorder
        val heroBorderColor = if (isPodcastTarget) colors.artworkBorder else if (effectiveCardIsLightBackdrop) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.10f)
        val heroShadowBaseAlpha = if (effectiveCardIsLightBackdrop) 0.34f else 0.42f
        fun currentDynamicOpenProgress(): Float = if (isClosing) controller.progress else controller.effectiveVisualProgress
        fun currentDynamicHandoff(): AlbumZoomDynamicHandoffAlphas = evaluateAlbumZoomDynamicHandoff(
            currentDynamicOpenProgress(), effectiveDynamicBlend, isOpening, isDraggingOrCanceling, isClosing,
            isDragDismissClosing = isDragDismissClosing, reversingFromTightClose = isReversingFromTightClose, closingFromMidOpen = isClosingFromMidOpen,
        )
        fun currentDynamicBackingAlpha(): Float = computeAlbumZoomDynamicBackingAlpha(
            currentDynamicOpenProgress(), effectiveDynamicBlend, isOpening, isDraggingOrCanceling, isClosing,
            isDragDismissClosing = isDragDismissClosing, reversingFromTightClose = isReversingFromTightClose, closingFromMidOpen = isClosingFromMidOpen,
        )
        fun currentMorphCoverRect(frame: JellyZoomFrame): Rect = resolveAlbumZoomDynamicMorphCoverRect(
            frame, currentDynamicOpenProgress(), effectiveDynamicBlend, controller.phase, fullH, dynamicStageFraction,
            anchor.boundsInRoot, isDragDismissClosing, isReversingFromTightClose, isClosingFromMidOpen,
        )
        fun currentMorphCornerPx(frame: JellyZoomFrame, densityPx: Float): Float = resolveAlbumZoomDynamicMorphCornerPx(
            frame, currentDynamicOpenProgress(), densityPx, effectiveDynamicBlend, controller.phase,
            isDragDismissClosing, isReversingFromTightClose, isClosingFromMidOpen,
        )
        val recordingSuppressedPreWarm = remember { booleanArrayOf(false) }
        val suppressDynamicStageBackingProvider: () -> Boolean = remember(
            controller, sessionId, hasDynamicClosingCard, hasDynamicDragCard, hasDynamicOpeningCard, isReversingFromTightClose, isHandingOffToNavPush,
        ) {
            {
                if (recordingSuppressedPreWarm[0]) true
                else if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) false
                else shouldSuppressAlbumDetailDynamicStageBacking(
                    hasDynamicClosingCard = hasDynamicClosingCard, hasDynamicOpeningCard = hasDynamicOpeningCard,
                    openProgress = controller.effectiveVisualProgress, reversingFromTightClose = isReversingFromTightClose,
                    hasDynamicDragCard = hasDynamicDragCard,
                )
            }
        }
        SideEffect {
            if (shouldResetClosingDetailLayerCapture(isClosing, isPredictiveBackPreWarm)) {
                closingDetailRecorded.hasRecorded = false; closingDetailRecorded.preWarmFlushed = false
                closingDetailRecorded.recordedSize = IntSize.Zero; closingDetailRecorded.recordedWithSuppressedBacking = false; closingDetailRecorded.recordedWithHiddenHero = false
            }
        }
        LaunchedEffect(isPredictiveBackPreWarm, closingDetailRecorded.hasRecorded) {
            if (isPredictiveBackPreWarm && closingDetailRecorded.hasRecorded && !closingDetailRecorded.preWarmFlushed) {
                withFrameNanos {}; withFrameNanos {}; closingDetailRecorded.preWarmFlushed = true
            }
        }

        // Layer A (zIndex = 0.5f, 0 pointerInput): Backdrop dim scrim + clipped full-bleed album
        // backing (plus single-contour C2 + C0 morph on hot-cached OPENING p < 0.64).
        Box(modifier = Modifier.fillMaxSize().zIndex(0.5f).clipToBounds()) {
            Box(
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                        alpha = if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                        else currentFrame().backdropScrimAlpha * controller.dissolveAlpha
                    }
                    .background(Color.Black),
            )
            Box(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { clip = false; alpha = 0f; return@graphicsLayer }
                    val clipRect = currentFrame().viewportClipRect
                    if (clipRect != null) { shape = AnalyticViewportClipShape(clipRect); clip = true } else clip = false
                    alpha = 1f
                },
            ) {
                val hasDynamicLayerABacking = effectiveDynamicBlend > 0.002f && (effectiveDynamicBacking != null || effectiveDynamicFrame != null)
                Box(
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        compositingStrategy = resolveAlbumZoomLayerABackingCompositingStrategy(hasDynamicLayerABacking)
                        if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { clip = false; alpha = 0f; return@graphicsLayer }
                        val frame = currentFrame()
                        val containerAlpha = when {
                            !frame.clipContainer || hasDynamicClosingCard -> 0f
                            hasDynamicOpeningCard -> controller.dissolveAlpha
                            else -> frame.cardBackgroundAlpha * controller.dissolveAlpha
                        }
                        if (containerAlpha <= 0.001f) { clip = false; alpha = 0f }
                        else { shape = AnalyticZoomCardShape(frame.containerRect, frame.containerCornerRadiusPx); clip = true; alpha = containerAlpha }
                    },
                ) {
                    if (hasDynamicLayerABacking) {
                        val blendedBacking = effectiveDynamicBacking?.let { lerpColor(effectiveCardBackingColor, it, effectiveDynamicBlend) } ?: effectiveCardBackingColor
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer {
                                    compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                                    alpha = (if (hasDynamicOpeningCard) currentFrame().cardBackgroundAlpha else 1f) * currentDynamicBackingAlpha()
                                }
                                .background(blendedBacking),
                        )
                        if (hasDynamicOpeningCard && effectiveDynamicFrame != null) {
                            DynamicMorphCoverLayer(
                                spec = DynamicMorphCoverSpec(
                                    sharedCoverPainter, isPodcastTarget, target.title, colors.artworkPlaceholder, colors.labelTertiary,
                                    sourceBorderColor, heroBorderColor, anchor.editorialOverlay != null, baseSizeDp,
                                    effectiveDynamicFrame, effectiveDynamicMargins, blendedBacking, this@AlbumZoomTransitionHost.maxHeight,
                                    fullW / fullH,
                                ),
                                isActiveProvider = suppressDynamicStageBackingProvider,
                                containerAlphaProvider = { currentFrame().let { if (it.isSharedArtworkVisible) it.sharedArtworkAlpha else 0f } },
                                frameProvider = ::currentFrame,
                                morphRectProvider = { currentMorphCoverRect(currentFrame()) },
                                morphCornerPxProvider = { currentMorphCornerPx(currentFrame(), density.density) },
                                handoffProvider = ::currentDynamicHandoff,
                                effectiveVisualProgressProvider = { controller.effectiveVisualProgress },
                            )
                        } else if (!isClosing && effectiveDynamicFrame != null) {
                            AlbumZoomDynamicTallCardBackdrop(
                                frameBitmap = effectiveDynamicFrame, edgeMargins = effectiveDynamicMargins,
                                backingColor = blendedBacking, fullHeight = this@AlbumZoomTransitionHost.maxHeight, viewportAspect = fullW / fullH,
                                frameProvider = ::currentFrame, includeBacking = true,
                                frameAlphaProvider = { if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f else currentDynamicHandoff().dynamicFrameAlpha },
                                meltOverlayAlphaProvider = { if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f else currentDynamicHandoff().meltOverlayAlpha },
                            )
                        }
                    } else if (zoomAmbient != null && zoomAlbumBackdrop != null) {
                        AmImmersiveColorBackdrop(
                            palette = zoomAmbient.palette, albumBackdrop = zoomAlbumBackdrop,
                            isDarkTheme = colors.isDark, isOledMode = colors.isOled, modifier = Modifier.fillMaxSize(),
                        ) {}
                    } else {
                        Box(Modifier.fillMaxSize().background(colors.bgCanvas))
                    }
                }
            }
        }

        // Sibling hit-stop barrier at zIndex = -0.5f (strictly between Layer 0 at 0f and parked
        // Layer B at -1f): catches any stray touches falling through empty gaps in Layer 0 without
        // ever parenting Layer 0 under a conditional pointerInput (so unmounting this barrier on
        // close settle never triggers HitPathTracker dispatchCancel on active Layer 0 scrolls).
        if (isClosing && shouldMountDetailContent) {
            Box(
                modifier = Modifier.fillMaxSize().zIndex(-0.5f).pointerInput(sessionId) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                },
            )
        }

        if (isPredictiveBackPreWarm && !closingDetailRecorded.preWarmFlushed) {
            Box(
                modifier = Modifier.fillMaxSize().zIndex(-0.25f).drawBehind {
                    if (closingDetailRecorded.hasRecorded) {
                        scale(1f / closingDetailRecorded.recordedScaleX, 1f / closingDetailRecorded.recordedScaleY, pivot = Offset.Zero) { drawLayer(closingDetailLayer) }
                    }
                },
            )
        }

        // Layer B (zIndex = 1f while interactive or handing off; zIndex = -1f while CLOSING):
        // Preserves exact composition slot & scroll state across transitions. During CLOSING,
        // parks behind IosParallaxNavHost so 100% of touches pass straight to Layer 0, recording
        // its live display list into `closingDetailLayer` for Layer C until detailContentAlpha == 0f.
        if (shouldMountDetailContent) {
            val isParkedClosingDetail = isClosing && !isClosingDetailFadeActive
            val detailHandoffBlocker = if (isHandingOffToNavPush) {
                Modifier.pointerInput(sessionId) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            } else Modifier
            Box(
                modifier = Modifier.fillMaxSize().zIndex(if (isClosing) -1f else 1f)
                    .then(if (isParkedClosingDetail) Modifier.clearAndSetSemantics {} else Modifier)
                    .clipToBounds()
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isClosing || isHandingOffToNavPush) { clip = false; return@graphicsLayer }
                        val clipRect = currentFrame().viewportClipRect
                        if (clipRect != null) { shape = AnalyticViewportClipShape(clipRect); clip = true } else clip = false
                    }
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isClosing || isHandingOffToNavPush) { clip = false; return@graphicsLayer }
                        val frame = currentFrame()
                        if (frame.clipContainer) { shape = AnalyticZoomCardShape(frame.containerRect, frame.containerCornerRadiusPx); clip = true } else clip = false
                    }
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId)) { alpha = 0f; return@graphicsLayer }
                        if (isClosing) { translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f; alpha = if (isClosingDetailFadeActive) 1f else 0f; return@graphicsLayer }
                        if (isHandingOffToNavPush) {
                            translationX = -(size.width * 0.24f) * controller.readNavPushProgress()
                            translationY = 0f; scaleX = 1f; scaleY = 1f; alpha = 1f; return@graphicsLayer
                        }
                        val frame = currentFrame()
                        if (!frame.clipContainer) {
                            translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f; alpha = 1f
                        } else {
                            val effectiveScale = frame.contentScale * frame.contentZoom
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            translationX = frame.containerRect.center.x - size.width * 0.5f; translationY = frame.containerRect.top
                            scaleX = effectiveScale; scaleY = effectiveScale; alpha = frame.detailContentAlpha
                        }
                    }
                    // Placed INSIDE Layer B's `.graphicsLayer`s (0 intermediate OwnedLayers before
                    // `AlbumDetailScreen`'s `backingVisibilityModifier`) so predictive-back lead-in
                    // records a 100% transparent foreground into `closingDetailLayer` while Pass 2
                    // draws the live crisp 1080p stage, letting Commit Frame 0 skip re-recording.
                    .drawWithCache {
                        val widthPx = size.width.roundToInt(); val heightPx = size.height.roundToInt(); val currentSize = IntSize(widthPx, heightPx)
                        onDrawWithContent {
                            if (!controller.isSessionActive(sessionId)) return@onDrawWithContent
                            if (isClosing) {
                                if (!isClosingDetailFadeActive) return@onDrawWithContent
                                val alreadyRecorded = Snapshot.withoutReadObservation { closingDetailRecorded.hasRecorded }
                                val suppressNow = Snapshot.withoutReadObservation { suppressDynamicStageBackingProvider() }
                                val hideHeroNow = Snapshot.withoutReadObservation { !currentFrame().isHeroArtworkVisible }
                                if (
                                    shouldRecordClosingDetailLayer(widthPx, heightPx, alreadyRecorded, closingDetailRecorded.recordedSize, currentSize, closingDetailRecorded.recordedWithSuppressedBacking, suppressNow, closingDetailRecorded.recordedWithHiddenHero, hideHeroNow) &&
                                    Snapshot.withoutReadObservation { currentFrame().detailContentAlpha > 0.001f }
                                ) {
                                    val recSize = resolveAlbumZoomClosingDetailRecordSize(currentSize)
                                    val sx = recSize.width.toFloat() / widthPx.toFloat(); val sy = recSize.height.toFloat() / heightPx.toFloat()
                                    closingDetailLayer.record(size = recSize) { scale(sx, sy, pivot = Offset.Zero) { this@onDrawWithContent.drawContent() } }
                                    closingDetailRecorded.recordedSize = currentSize; closingDetailRecorded.recordedScaleX = sx; closingDetailRecorded.recordedScaleY = sy
                                    closingDetailRecorded.recordedWithSuppressedBacking = suppressNow; closingDetailRecorded.recordedWithHiddenHero = hideHeroNow; closingDetailRecorded.hasRecorded = true
                                }
                            } else if (isPredictiveBackPreWarm) {
                                val alreadyRecorded = Snapshot.withoutReadObservation { closingDetailRecorded.hasRecorded }
                                val suppressPreWarm = isDynamicPredictiveBackPreWarm; val hideHeroPreWarm = canHandOffStaticHeroForPreWarm
                                if (shouldRecordClosingDetailLayer(widthPx, heightPx, alreadyRecorded, closingDetailRecorded.recordedSize, currentSize, closingDetailRecorded.recordedWithSuppressedBacking, suppressPreWarm, closingDetailRecorded.recordedWithHiddenHero, hideHeroPreWarm)) {
                                    val recSize = resolveAlbumZoomClosingDetailRecordSize(currentSize)
                                    val sx = recSize.width.toFloat() / widthPx.toFloat(); val sy = recSize.height.toFloat() / heightPx.toFloat()
                                    if (suppressPreWarm) recordingSuppressedPreWarm[0] = true
                                    try { closingDetailLayer.record(size = recSize) { scale(sx, sy, pivot = Offset.Zero) { this@onDrawWithContent.drawContent() } } }
                                    finally { if (suppressPreWarm) recordingSuppressedPreWarm[0] = false }
                                    closingDetailRecorded.recordedSize = currentSize; closingDetailRecorded.recordedScaleX = sx; closingDetailRecorded.recordedScaleY = sy
                                    closingDetailRecorded.recordedWithSuppressedBacking = suppressPreWarm; closingDetailRecorded.recordedWithHiddenHero = hideHeroPreWarm; closingDetailRecorded.hasRecorded = true
                                }
                                drawContent()
                            } else {
                                if (Snapshot.withoutReadObservation { closingDetailRecorded.hasRecorded }) {
                                    closingDetailRecorded.hasRecorded = false; closingDetailRecorded.preWarmFlushed = false; closingDetailRecorded.recordedSize = IntSize.Zero
                                    closingDetailRecorded.recordedScaleX = 1f; closingDetailRecorded.recordedScaleY = 1f; closingDetailRecorded.recordedWithSuppressedBacking = false; closingDetailRecorded.recordedWithHiddenHero = false
                                }
                                drawContent()
                            }
                        }
                    }
                    .then(detailHandoffBlocker),
            ) {
                CompositionLocalProvider(
                    LocalAlbumZoomHeroPreview provides heroPreview,
                    LocalAlbumZoomSuppressDynamicStageBacking provides suppressDynamicStageBackingProvider,
                ) {
                    content(
                        target,
                        controller.isTransitioning,
                        { shouldHideAlbumDetailHeroArtwork(controller.isSessionActive(sessionId), isHandingOffToNavPush, currentFrame().isHeroArtworkVisible, controller.hasPredictiveBackPreCapturedFrame && canHandOffStaticHeroForPreWarm) },
                        { shouldHideAlbumHeroShadow(controller.isSessionActive(sessionId), isHandingOffToNavPush, currentFrame().isSharedArtworkVisible || (controller.hasPredictiveBackPreCapturedFrame && canHandOffStaticHeroForPreWarm)) },
                        { resolveAlbumZoomDetailTopChromeAlpha(controller.isSessionActive(sessionId), isHandingOffToNavPush, isClosing, currentFrame().topChromeAlpha) },
                        { localRect ->
                            if (
                                controller.phase != JellyZoomPhase.CLOSING && !controller.isHandingOffToNavPush &&
                                !localRect.isEmpty && controller.heroArtworkBoundsInRoot != localRect
                            ) {
                                controller.heroArtworkBoundsInRoot = localRect
                            }
                        },
                    )
                }
                if (isHandingOffToNavPush) {
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .graphicsLayer {
                                compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                                alpha = (controller.readNavPushProgress() * 0.16f).coerceIn(0f, 0.16f)
                            }
                            .background(Color.Black),
                    )
                }
            }
        }

        // Layer C (zIndex = 1.5f, 0 pointerInput): Visual-only top overlay with explicit sibling zIndex:
        // z=0 closingBacking -> z=0.5 static C1 -> z=1 shadow & static C2 ->
        // z=2 unified dynamic morphCoverRect (C2 + C0) -> z=3 transparent dynamic C1 -> z=4 C3 editorial overlay.
        Box(
            modifier = Modifier.fillMaxSize().zIndex(1.5f).clipToBounds().graphicsLayer {
                if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { clip = false; alpha = 0f; return@graphicsLayer }
                val clipRect = currentFrame().viewportClipRect
                if (clipRect != null) { shape = AnalyticViewportClipShape(clipRect); clip = true } else clip = false
                alpha = 1f
            },
        ) {
            Box(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { clip = false; alpha = 0f; return@graphicsLayer }
                    val frame = currentFrame()
                    if (frame.clipContainer) { shape = AnalyticZoomCardShape(frame.containerRect, frame.containerCornerRadiusPx); clip = true } else clip = false
                    alpha = 1f
                },
            ) {
                val closingBacking = if (hasDynamicClosingCard || isDynamicPredictiveBackPreWarm) {
                    lerpColor(effectiveCardBackingColor, effectiveDynamicBacking ?: effectiveCardBackingColor, effectiveDynamicBlend)
                } else effectiveCardBackingColor

                // z = 0: Dynamic closing backing wrapping the full-bleed card until near landing (0.28 -> 0.08).
                if (hasDynamicClosingCard || isDynamicPredictiveBackPreWarm) {
                    Box(
                        modifier = Modifier.fillMaxSize().zIndex(0f)
                            .graphicsLayer {
                                compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                                alpha = if (!hasDynamicClosingCard || !controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                                else currentFrame().cardBackgroundAlpha * controller.dissolveAlpha * currentDynamicBackingAlpha()
                            }
                            .background(closingBacking),
                    )
                }

                // z = 1 (shadow): Analytical Gaussian drop shadow (static flight; gated out for full-bleed dynamic cards).
                if (!isPodcastTarget && !hasDynamicOpeningCard) {
                    Box(
                        modifier = Modifier.fillMaxSize().zIndex(1f).drawBehind {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) return@drawBehind
                            val frame = currentFrame()
                            val shadowGate = (1f - effectiveDynamicBlend).coerceIn(0f, 1f)
                            val effectiveAlpha = resolveLayerCStaticArtworkAlpha(frame.isSharedArtworkVisible, frame.sharedArtworkAlpha, controller.hasPredictiveBackPreCapturedFrame && canHandOffStaticHeroForPreWarm, controller.dissolveAlpha, currentDynamicHandoff().sharedCoverAlpha * shadowGate)
                            if (effectiveAlpha <= 0.002f) return@drawBehind
                            val shadowStrength = computeAlbumHeroShadowStrength(controller.effectiveVisualProgress)
                            if (shadowStrength <= 0.002f) return@drawBehind
                            val artRect = currentMorphCoverRect(frame)
                            val artCornerPx = currentMorphCornerPx(frame, this.density)
                            sharedShadowPainter.draw(
                                drawScope = this, rect = artRect, cornerRadiusPx = artCornerPx,
                                blurRadiusPx = 22.dp.toPx() * shadowStrength, offsetYPx = 10.dp.toPx() * shadowStrength,
                                alpha = heroShadowBaseAlpha * shadowStrength * effectiveAlpha,
                            )
                        },
                    )
                }

                // z = 1: Static C2 cover (unchanged static path, BUG-01 guarded).
                if (!hasDynamicOpeningCard && !hasDynamicClosingCard) {
                    Box(
                        modifier = Modifier.size(baseSizeDp).zIndex(1f)
                            .graphicsLayer {
                                if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { alpha = 0f; return@graphicsLayer }
                                val frame = currentFrame()
                                val effectiveAlpha = resolveLayerCStaticArtworkAlpha(frame.isSharedArtworkVisible, frame.sharedArtworkAlpha, controller.hasPredictiveBackPreCapturedFrame && canHandOffStaticHeroForPreWarm, controller.dissolveAlpha, currentDynamicHandoff().sharedCoverAlpha)
                                if (effectiveAlpha <= 0.001f) alpha = 0f
                                else {
                                    val a = currentMorphCoverRect(frame)
                                    val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                    val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 4f)
                                    val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                    val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                    val cornerPx = currentMorphCornerPx(frame, this.density)
                                    val preScaleCornerPx = (cornerPx / uScale).coerceIn(0f, minOf(clipW, clipH) * 0.5f)
                                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                                    translationX = a.center.x - baseW * 0.5f; translationY = a.center.y - baseH * 0.5f
                                    scaleX = uScale; scaleY = uScale
                                    shape = AnalyticZoomCardShape(clipLeft, clipTop, clipLeft + clipW, clipTop + clipH, preScaleCornerPx)
                                    clip = true; alpha = effectiveAlpha
                                }
                            }
                            .then(if (sharedCoverPainter == null) Modifier.background(colors.artworkPlaceholder) else Modifier)
                            .drawWithContent {
                                drawContent()
                                if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) return@drawWithContent
                                val frame = currentFrame()
                                val effectiveAlpha = resolveLayerCStaticArtworkAlpha(frame.isSharedArtworkVisible, frame.sharedArtworkAlpha, controller.hasPredictiveBackPreCapturedFrame && canHandOffStaticHeroForPreWarm, controller.dissolveAlpha, currentDynamicHandoff().sharedCoverAlpha)
                                if (effectiveAlpha <= 0.001f) return@drawWithContent
                                val effectiveP = controller.effectiveVisualProgress
                                val borderT = JellyPhysics.smoothstep(effectiveP.coerceIn(0f, 1f))
                                val shadowStrength = computeAlbumHeroShadowStrength(effectiveP)
                                val resolvedBorder = lerpColor(sourceBorderColor, heroBorderColor, borderT)
                                val borderAlpha = if (isPodcastTarget) resolvedBorder.alpha * effectiveAlpha
                                else resolvedBorder.alpha * effectiveAlpha * if (anchor.editorialOverlay != null) shadowStrength else (0.35f + 0.65f * shadowStrength)
                                if (borderAlpha <= 0.001f) return@drawWithContent
                                val a = currentMorphCoverRect(frame)
                                val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 4f)
                                val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                val cornerPx = currentMorphCornerPx(frame, this.density)
                                val preScaleCornerPx = (cornerPx / uScale).coerceIn(0f, minOf(clipW, clipH) * 0.5f)
                                drawRoundRect(
                                    color = resolvedBorder.copy(alpha = borderAlpha), topLeft = Offset(clipLeft, clipTop),
                                    size = Size(clipW, clipH), cornerRadius = CornerRadius(preScaleCornerPx, preScaleCornerPx),
                                    style = Stroke(width = (if (isPodcastTarget) 1.dp else 0.5.dp).toPx() / uScale),
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (sharedCoverPainter == null) {
                            Image(
                                painter = rememberVectorPainter(if (isPodcastTarget) WeiloMochiIcons.podcast(selected = false) else AmIcons.MusicNote),
                                contentDescription = null, colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(baseSizeDp * 0.42f),
                            )
                        } else {
                            Image(painter = sharedCoverPainter, contentDescription = target.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                    }
                }

                // z = 2: Single-contour dynamic morph cover clipping BOTH opaque C2 (alpha ≡ 1.0f) and C0 inside morphCoverRect.
                // Pre-mounted silently (alpha = 0f) during predictive-back lead-in so Commit Frame 0 has 0 cold compose/measure cost.
                if ((hasDynamicClosingCard || isDynamicPredictiveBackPreWarm) && effectiveDynamicFrame != null) {
                    DynamicMorphCoverLayer(
                        spec = DynamicMorphCoverSpec(
                            sharedCoverPainter, isPodcastTarget, target.title, colors.artworkPlaceholder, colors.labelTertiary,
                            sourceBorderColor, heroBorderColor, anchor.editorialOverlay != null, baseSizeDp,
                            effectiveDynamicFrame, effectiveDynamicMargins, closingBacking, this@AlbumZoomTransitionHost.maxHeight, fullW / fullH,
                        ),
                        isActiveProvider = { hasDynamicClosingCard && controller.isSessionActive(sessionId) && !isHandingOffToNavPush },
                        containerAlphaProvider = {
                            if (!hasDynamicClosingCard) 0f else currentFrame().let { if (it.isSharedArtworkVisible) it.sharedArtworkAlpha * controller.dissolveAlpha else 0f }
                        },
                        frameProvider = ::currentFrame, morphRectProvider = { currentMorphCoverRect(currentFrame()) },
                        morphCornerPxProvider = { currentMorphCornerPx(currentFrame(), density.density) },
                        handoffProvider = ::currentDynamicHandoff, effectiveVisualProgressProvider = { controller.effectiveVisualProgress },
                        modifier = Modifier.zIndex(2f),
                    )
                }

                // z = 0.5 (static, behind C2) or 3 (dynamic transparent foreground, above morphCoverRect): Sub-layer C1 (closingDetailLayer).
                if ((isClosing && isClosingDetailFadeActive) || isPredictiveBackPreWarm) {
                    Box(
                        modifier = Modifier.fillMaxSize().zIndex(resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard || isDynamicPredictiveBackPreWarm))
                            .graphicsLayer {
                                compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                                if (!isClosing || !isClosingDetailFadeActive || !controller.isSessionActive(sessionId)) { alpha = 0f; return@graphicsLayer }
                                val frame = currentFrame()
                                val detailAlpha = controller.dynamicClosingDetailAlpha(frame.detailContentAlpha) * controller.dissolveAlpha
                                if (detailAlpha <= 0.001f) alpha = 0f
                                else {
                                    val effectiveScale = frame.contentScale * frame.contentZoom
                                    transformOrigin = TransformOrigin(0.5f, 0f)
                                    translationX = frame.containerRect.center.x - size.width * 0.5f; translationY = frame.containerRect.top
                                    scaleX = effectiveScale; scaleY = effectiveScale; alpha = detailAlpha
                                }
                            }
                            .drawBehind {
                                if (isClosing && isClosingDetailFadeActive && controller.isSessionActive(sessionId) && closingDetailRecorded.hasRecorded) {
                                    scale(1f / closingDetailRecorded.recordedScaleX, 1f / closingDetailRecorded.recordedScaleY, pivot = Offset.Zero) {
                                        drawLayer(closingDetailLayer)
                                    }
                                }
                            },
                    )
                }

                // z = 4: Sub-layer C3 (Home magazine editorial overlay) fading out on OPENING and back in on CLOSING.
                val editorialOverlay = anchor.editorialOverlay
                if (editorialOverlay != null) {
                    val overlayWidthDp = with(density) { anchor.boundsInRoot.width.coerceAtLeast(1f).toDp() }
                    val overlayHeightDp = with(density) { anchor.boundsInRoot.height.coerceAtLeast(1f).toDp() }
                    val overlayBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 4, stepPx = 2f)
                    val overlayBottomBlurEffect = remember(overlayBlurPool, density) {
                        overlayBlurPool.getOrNullForRadiusPx(with(density) { (HERO_EDITORIAL_BLUR_RADIUS_DP * HERO_EDITORIAL_BLUR_DOWNSCALE).toPx() })
                    }
                    val overlayBlurPainter = sharedCoverPainter
                    Box(
                        modifier = Modifier.size(width = overlayWidthDp, height = overlayHeightDp).zIndex(4f).graphicsLayer {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { alpha = 0f; return@graphicsLayer }
                            val frame = currentFrame()
                            val overlayAlpha = if (frame.isSharedArtworkVisible) {
                                frame.sourceOverlayAlpha * controller.dissolveAlpha * currentDynamicHandoff().sharedCoverAlpha
                            } else 0f
                            if (overlayAlpha <= 0.001f) alpha = 0f
                            else {
                                val a = currentMorphCoverRect(frame)
                                val boxW = size.width.coerceAtLeast(1f); val boxH = size.height.coerceAtLeast(1f)
                                val uScale = (a.width / boxW).coerceIn(0.05f, 4f)
                                val clipH = (a.height / uScale).coerceIn(1f, boxH); val clipTop = (boxH - clipH).coerceAtLeast(0f)
                                val cornerPx = currentMorphCornerPx(frame, this.density)
                                transformOrigin = TransformOrigin(0.5f, 1f)
                                translationX = a.center.x - boxW * 0.5f; translationY = a.bottom - boxH
                                scaleX = uScale; scaleY = uScale
                                shape = AnalyticZoomCardShape(0f, clipTop, boxW, boxH, (cornerPx / uScale).coerceIn(0f, minOf(boxW, clipH) * 0.5f))
                                clip = true; alpha = overlayAlpha
                            }
                        },
                    ) {
                        if (overlayBottomBlurEffect != null && overlayBlurPainter != null) {
                            HeroAlbumCardBottomBlurBackdrop(painter = overlayBlurPainter, blurEffect = overlayBottomBlurEffect, modifier = Modifier.fillMaxSize())
                        }
                        HeroAlbumCardEditorialOverlay(
                            overlay = editorialOverlay, hasBlurBackdrop = overlayBottomBlurEffect != null && overlayBlurPainter != null,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
    }
}

private class CoverSwipeCoordsHolder {
    var coords: LayoutCoordinates? = null
}

/**
 * Full-page vertical pull-to-dismiss gesture modifier for [AlbumDetailScreen]:
 * - Latches [isAtListTop] at `ACTION_DOWN` in [PointerEventPass.Initial]; if the list was scrolled
 *   down or mid-Mochi-overscroll rebound when the finger touched down, exits immediately so
 *   scrolling toward top and Mochi's top-hit rubber-band rebound stay 100% intact.
 * - While settled at top, stays non-consuming within `touchSlop` (preserving taps, double-taps,
 *   long-presses, and hold-to-open Liquid Menus) and yields immediately on upward scroll or
 *   horizontal swipe (`TrackSwipeActionRow`, edge back, or cover horizontal drag).
 * - When downward travel exceeds `touchSlop` and dominates horizontal travel (`dy > |dx| * 1.2f`)
 *   while still at top and unblocked, consumes the pointer stream in [PointerEventPass.Initial]
 *   (preventing `LazyColumn` / `MochiOverscrollEffect` from receiving any scroll delta) and drives
 *   [AlbumZoomController]'s exact 2D cover-drag & fling-dismiss pipeline.
 */
fun Modifier.albumPagePullToDismiss(
    controller: AlbumZoomController?,
    isAtListTop: () -> Boolean,
    isBlocked: () -> Boolean,
    viewportWidthPx: () -> Float,
    viewportHeightPx: () -> Float,
): Modifier {
    if (controller == null) return this
    return composed {
        val coordsHolder = remember { CoverSwipeCoordsHolder() }
        val currentIsAtListTop by rememberUpdatedState(isAtListTop)
        val currentIsBlocked by rememberUpdatedState(isBlocked)
        val currentViewportWidthPx by rememberUpdatedState(viewportWidthPx)
        val currentViewportHeightPx by rememberUpdatedState(viewportHeightPx)

        this
            .onGloballyPositioned { coords -> if (coords.isAttached) coordsHolder.coords = coords }
            .pointerInput(controller) {
                val touchSlop = viewConfiguration.touchSlop; val densityPx = density
                val dragVelocity = AlbumZoomDragVelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!controller.isActive || controller.phase == JellyZoomPhase.CLOSING ||
                        controller.phase == JellyZoomPhase.DRAGGING || controller.isHandingOffToNavPush || currentIsBlocked()
                    ) return@awaitEachGesture
                    // Latch top-settled state strictly at touch-down: a touch starting while
                    // scrolled down or mid-bounce must never switch into dismiss upon hitting top.
                    val isAtTopAtDown = currentIsAtListTop()
                    if (!isAtTopAtDown) return@awaitEachGesture

                    val pointerId = down.id
                    val startRootPos = coordsHolder.coords?.takeIf { it.isAttached }?.localToRoot(down.position) ?: down.position
                    var totalDelta = Offset.Zero; var dragLockOriginDelta = Offset.Zero; var lockedToZoomDrag = false
                    dragVelocity.reset(down.uptimeMillis, startRootPos)

                    var ended = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            val coords = coordsHolder.coords?.takeIf { it.isAttached }
                            val currentRootPos = coords?.localToRoot(change.position) ?: (startRootPos + totalDelta + change.positionChange())

                            if (!change.pressed) {
                                if (lockedToZoomDrag) {
                                    change.consume(); ended = true
                                    controller.endCoverDrag(totalDelta - dragLockOriginDelta, dragVelocity.calculateReleaseVelocity(change.uptimeMillis), densityPx)
                                }
                                break
                            }

                            if (!lockedToZoomDrag && (change.isConsumed || currentIsBlocked() ||
                                    controller.phase == JellyZoomPhase.DRAGGING || event.changes.count { it.pressed } > 1)
                            ) break

                            val nextDelta = currentRootPos - startRootPos
                            if (lockedToZoomDrag) change.consume()
                            dragVelocity.recordPressed(change.uptimeMillis, currentRootPos)
                            if (nextDelta == totalDelta) continue

                            if (!lockedToZoomDrag) {
                                totalDelta = nextDelta
                                when (
                                    evaluateAlbumPagePullDismissLock(
                                        isAtTopAtDown = isAtTopAtDown,
                                        isCurrentlyAtTop = currentIsAtListTop(),
                                        isBlocked = currentIsBlocked(),
                                        totalDxPx = totalDelta.x,
                                        totalDyPx = totalDelta.y,
                                        touchSlopPx = touchSlop,
                                    )
                                ) {
                                    AlbumPagePullDismissDecision.UNDECIDED -> Unit
                                    AlbumPagePullDismissDecision.YIELD -> break
                                    AlbumPagePullDismissDecision.LOCK_DISMISS -> {
                                        if (controller.beginCoverDrag()) {
                                            lockedToZoomDrag = true
                                            dragLockOriginDelta = totalDelta
                                            change.consume()
                                        } else {
                                            break
                                        }
                                    }
                                }
                            } else {
                                totalDelta = nextDelta
                                controller.updateCoverDrag(
                                    totalDragDeltaPx = totalDelta - dragLockOriginDelta,
                                    viewportWidthPx = currentViewportWidthPx(),
                                    viewportHeightPx = currentViewportHeightPx(),
                                )
                            }
                        }
                    } finally {
                        if (lockedToZoomDrag && !ended && controller.phase == JellyZoomPhase.DRAGGING) {
                            controller.endCoverDrag(
                                totalDragDeltaPx = Offset.Zero,
                                velocityPxPerSec = Offset.Zero,
                                densityPxPerDp = densityPx,
                            )
                        }
                    }
                }
            }
    }
}

/**
 * Interactive 2D cover-area swipe-to-dismiss gesture modifier for [AlbumDetailScreen]:
 * - Dragging UP yields cleanly to the album tracklist `LazyColumn` so scrolling tracks feels native.
 * - Dragging DOWN (when at top of list), LEFT, RIGHT, or DIAGONALLY on the cover region grabs the
 *   entire album card with 1:1 follow-finger shrinking & 2D tracking.
 * - Flinging in any dismiss direction feeds the 2D fling velocity into [AlbumZoomController] so
 *   the card flies along the finger's momentum then curves and accelerates right back into the
 *   source album cover slot on Home / Artist Detail.
 */
fun Modifier.albumCoverSwipeDismiss(
    controller: AlbumZoomController?,
    isAtListTop: () -> Boolean,
    viewportWidthPx: () -> Float,
    viewportHeightPx: () -> Float,
): Modifier {
    if (controller == null) return this
    return composed {
        val coordsHolder = remember { CoverSwipeCoordsHolder() }
        val currentIsAtListTop by rememberUpdatedState(isAtListTop)
        val currentViewportWidthPx by rememberUpdatedState(viewportWidthPx)
        val currentViewportHeightPx by rememberUpdatedState(viewportHeightPx)

        this
            .onGloballyPositioned { coords -> if (coords.isAttached) coordsHolder.coords = coords }
            .pointerInput(controller) {
                val touchSlop = viewConfiguration.touchSlop; val densityPx = density
                val dragVelocity = AlbumZoomDragVelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!controller.isActive || controller.phase == JellyZoomPhase.CLOSING ||
                        controller.phase == JellyZoomPhase.DRAGGING || controller.isHandingOffToNavPush
                    ) return@awaitEachGesture
                    val isAtTopAtDown = currentIsAtListTop()
                    val pointerId = down.id
                    val startRootPos = coordsHolder.coords?.takeIf { it.isAttached }?.localToRoot(down.position) ?: down.position
                    var totalDelta = Offset.Zero
                    var dragLockOriginDelta = Offset.Zero
                    var lockedToZoomDrag = false; var yieldedToScroll = false
                    dragVelocity.reset(down.uptimeMillis, startRootPos)

                    var ended = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            val coords = coordsHolder.coords?.takeIf { it.isAttached }
                            val currentRootPos = coords?.localToRoot(change.position) ?: (startRootPos + totalDelta + change.positionChange())

                            if (!change.pressed) {
                                if (lockedToZoomDrag) {
                                    change.consume(); ended = true
                                    controller.endCoverDrag(totalDelta - dragLockOriginDelta, dragVelocity.calculateReleaseVelocity(change.uptimeMillis), densityPx)
                                }
                                break
                            }

                            if (!lockedToZoomDrag && (change.isConsumed || controller.phase == JellyZoomPhase.DRAGGING)) {
                                yieldedToScroll = true
                                break
                            }

                            val nextDelta = currentRootPos - startRootPos
                            if (lockedToZoomDrag) change.consume()
                            if (!yieldedToScroll) dragVelocity.recordPressed(change.uptimeMillis, currentRootPos)
                            if (nextDelta == totalDelta) continue

                            if (!lockedToZoomDrag && !yieldedToScroll) {
                                totalDelta = nextDelta
                                val dist = hypot(totalDelta.x, totalDelta.y)
                                if (dist >= touchSlop) {
                                    val isPureUpwardScroll = totalDelta.y < 0f && abs(totalDelta.y) > abs(totalDelta.x) * 1.15f
                                    val isDownwardWhileScrolled = totalDelta.y > 0f &&
                                        abs(totalDelta.y) > abs(totalDelta.x) * 1.15f &&
                                        !(isAtTopAtDown && currentIsAtListTop())
                                    if (isPureUpwardScroll || isDownwardWhileScrolled) {
                                        yieldedToScroll = true
                                    } else if (controller.beginCoverDrag()) {
                                        lockedToZoomDrag = true
                                        dragLockOriginDelta = totalDelta
                                        change.consume()
                                    }
                                }
                            } else if (lockedToZoomDrag) {
                                totalDelta = nextDelta
                                controller.updateCoverDrag(
                                    totalDragDeltaPx = totalDelta - dragLockOriginDelta,
                                    viewportWidthPx = currentViewportWidthPx(),
                                    viewportHeightPx = currentViewportHeightPx(),
                                )
                            }
                        }
                    } finally {
                        if (lockedToZoomDrag && !ended && controller.phase == JellyZoomPhase.DRAGGING) {
                            controller.endCoverDrag(
                                totalDragDeltaPx = Offset.Zero,
                                velocityPxPerSec = Offset.Zero,
                                densityPxPerDp = densityPx,
                            )
                        }
                    }
                }
            }
    }
}
