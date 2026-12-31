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
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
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
import com.amplayer.navidrome.ui.artwork.resolveAlbumZoomSharedArtworkCornerPx
import com.amplayer.navidrome.ui.artwork.resolveAlbumZoomSharedArtworkRect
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
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.ui.HeroAlbumCardBottomBlurBackdrop
import com.amplayer.navidrome.ui.HeroAlbumCardEditorialOverlay
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.rememberAmbientArtwork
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

private class ClosingDetailRecordState {
    var hasRecorded: Boolean by mutableStateOf(false)
    var recordedSize: IntSize = IntSize.Zero
}

internal fun shouldFetchZoomDetailUpgrade(
    matchedCacheKeyName: String?,
    originalCacheKey: String?,
    detailCacheKey: String?,
): Boolean {
    if (detailCacheKey.isNullOrBlank()) return false
    if (matchedCacheKeyName != null && (matchedCacheKeyName == originalCacheKey || matchedCacheKeyName == detailCacheKey)) {
        return false
    }
    return true
}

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
    // Pause behind-dock GPU luminance readbacks (`probeLayer.toImageBitmap()`) while album zoom
    // transitions are active so no mid-flight GPU pipeline stall drops frames.
    DisposableEffect(dockScrollSignal, albumZoomSignalKey, isZoomTransitioning) {
        dockScrollSignal?.setSourceScrolling(albumZoomSignalKey, isZoomTransitioning)
        onDispose {
            dockScrollSignal?.clearSource(albumZoomSignalKey)
        }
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
                val topChromeKey = controller.activeAnchor?.topChromeKey
                if (
                    topChromeKey == null ||
                    !controller.shouldProxySourceTopChrome(topChromeKey)
                ) {
                    alpha = 0f
                    return@graphicsLayer
                }
                alpha = controller.currentSourceTopChromeAlpha()
            }
            .drawBehind {
                val topChromeKey = controller.activeAnchor?.topChromeKey ?: return@drawBehind
                if (!controller.shouldProxySourceTopChrome(topChromeKey)) {
                    return@drawBehind
                }
                if (controller.currentSourceTopChromeAlpha() <= 0.001f) {
                    return@drawBehind
                }
                if (controller.isTransitioning) {
                    @Suppress("UNUSED_VARIABLE")
                    val observedOffset = controller.offsetPx
                }
                val chromeState = controller.resolveSourceTopChrome(topChromeKey)
                    ?: return@drawBehind
                if (!chromeState.hasRecorded) return@drawBehind
                val dx = chromeState.originInRoot.x - layerDOriginInRoot.x
                val dy = chromeState.originInRoot.y - layerDOriginInRoot.y
                translate(left = dx, top = dy) {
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
    val defaultHeroSizePx = if (isActivePodcast) {
        with(density) { 220.dp.toPx() }
    } else {
        (fullW * 0.677f).coerceIn(with(density) { 240.dp.toPx() }, with(density) { 304.dp.toPx() })
    }
    val defaultHeroTopPx = if (isActivePodcast) {
        statusBarTopPx + with(density) {
            (AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 10.dp).toPx()
        }
    } else {
        statusBarTopPx + with(density) { 74.dp.toPx() }
    }
    val defaultHeroRect = Rect(
        left = (fullW - defaultHeroSizePx) * 0.5f,
        top = defaultHeroTopPx,
        right = (fullW + defaultHeroSizePx) * 0.5f,
        bottom = defaultHeroTopPx + defaultHeroSizePx,
    )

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
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val frame = currentRetiringFrame()
                            val backingAlpha = if (frame.clipContainer) {
                                frame.cardBackgroundAlpha * flight.dissolveAlpha
                            } else {
                                0f
                            }
                            if (backingAlpha <= 0.001f) {
                                clip = false
                                alpha = 0f
                            } else {
                                shape = AnalyticZoomCardShape(frame.containerRect, frame.containerCornerRadiusPx)
                                clip = true
                                alpha = backingAlpha
                            }
                        }
                        .then(if (retiringCardBackingColor.alpha > 0.001f) Modifier.background(retiringCardBackingColor) else Modifier),
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val frame = currentRetiringFrame()
                            if (frame.clipContainer) {
                                shape = AnalyticZoomCardShape(
                                    rect = frame.containerRect,
                                    cornerRadiusPx = frame.containerCornerRadiusPx,
                                )
                                clip = true
                            } else {
                                clip = false
                            }
                        },
                ) {
                    if (!retiringIsPodcast) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    val frame = currentRetiringFrame()
                                    val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                        frame.sharedArtworkAlpha * flight.dissolveAlpha
                                    } else {
                                        0f
                                    }
                                    if (effectiveAlpha <= 0.002f) return@drawBehind
                                    val shadowStrength = computeAlbumHeroShadowStrength(
                                        controller.resolveRetiringEffectiveVisualProgress(flight),
                                    )
                                    if (shadowStrength <= 0.002f) return@drawBehind
                                    retiringShadowPainter.draw(
                                        drawScope = this,
                                        rect = frame.artworkRect,
                                        cornerRadiusPx = frame.artworkCornerDp.dp.toPx(),
                                        blurRadiusPx = 22.dp.toPx() * shadowStrength,
                                        offsetYPx = 10.dp.toPx() * shadowStrength,
                                        alpha = (if (flight.isLightBackdrop) 0.34f else 0.42f) *
                                            shadowStrength * effectiveAlpha,
                                    )
                                },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(retiringBaseSizeDp)
                            .graphicsLayer {
                                val frame = currentRetiringFrame()
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                    frame.sharedArtworkAlpha * flight.dissolveAlpha
                                } else {
                                    0f
                                }
                                if (effectiveAlpha <= 0.001f) {
                                    alpha = 0f
                                } else {
                                    val a = frame.artworkRect
                                    val baseW = size.width.coerceAtLeast(1f)
                                    val baseH = size.height.coerceAtLeast(1f)
                                    val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                    val clipW = (a.width / uScale).coerceIn(1f, baseW)
                                    val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                    val clipLeft = (baseW - clipW) * 0.5f
                                    val clipTop = (baseH - clipH) * 0.5f
                                    val preScaleCornerPx = (frame.artworkCornerDp.dp.toPx() / uScale)
                                        .coerceIn(0f, minOf(clipW, clipH) * 0.5f)
                                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                                    translationX = a.center.x - baseW * 0.5f
                                    translationY = a.center.y - baseH * 0.5f
                                    scaleX = uScale
                                    scaleY = uScale
                                    shape = AnalyticZoomCardShape(
                                        left = clipLeft,
                                        top = clipTop,
                                        right = clipLeft + clipW,
                                        bottom = clipTop + clipH,
                                        cornerRadiusPx = preScaleCornerPx,
                                    )
                                    clip = true
                                    alpha = effectiveAlpha
                                }
                            }
                            .then(
                                if (retiringCoverPainter == null) {
                                    Modifier.background(colors.artworkPlaceholder)
                                } else {
                                    Modifier
                                },
                            )
                            .drawWithContent {
                                drawContent()
                                val frame = currentRetiringFrame()
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                    frame.sharedArtworkAlpha * flight.dissolveAlpha
                                } else {
                                    0f
                                }
                                if (effectiveAlpha <= 0.001f) return@drawWithContent
                                val a = frame.artworkRect
                                val baseW = size.width.coerceAtLeast(1f)
                                val baseH = size.height.coerceAtLeast(1f)
                                val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                val clipW = (a.width / uScale).coerceIn(1f, baseW)
                                val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                val clipLeft = (baseW - clipW) * 0.5f
                                val clipTop = (baseH - clipH) * 0.5f
                                val preScaleCornerPx = (frame.artworkCornerDp.dp.toPx() / uScale)
                                    .coerceIn(0f, minOf(clipW, clipH) * 0.5f)
                                val borderT = JellyPhysics.smoothstep(
                                    controller.resolveRetiringEffectiveVisualProgress(flight).coerceIn(0f, 1f),
                                )
                                val resolvedBorder = lerpColor(
                                    retiringSourceBorderColor,
                                    retiringHeroBorderColor,
                                    borderT,
                                )
                                val borderAlpha = resolvedBorder.alpha * effectiveAlpha
                                if (borderAlpha <= 0.001f) return@drawWithContent
                                drawRoundRect(
                                    color = resolvedBorder.copy(alpha = borderAlpha),
                                    topLeft = Offset(clipLeft, clipTop),
                                    size = Size(clipW, clipH),
                                    cornerRadius = CornerRadius(preScaleCornerPx, preScaleCornerPx),
                                    style = Stroke(width = (if (retiringIsPodcast) 1.dp else 0.5.dp).toPx() / uScale),
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (retiringCoverPainter == null) {
                            Image(
                                painter = rememberVectorPainter(
                                    if (retiringIsPodcast) {
                                        WeiloMochiIcons.podcast(selected = false)
                                    } else {
                                        AmIcons.MusicNote
                                    },
                                ),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(retiringBaseSizeDp * 0.42f),
                            )
                        } else {
                            Image(
                                painter = retiringCoverPainter,
                                contentDescription = flight.target.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    val editorialOverlay = flight.anchor.editorialOverlay
                    if (editorialOverlay != null) {
                        val overlayWidthDp = with(density) {
                            flight.anchor.boundsInRoot.width.coerceAtLeast(1f).toDp()
                        }
                        val overlayHeightDp = with(density) {
                            flight.anchor.boundsInRoot.height.coerceAtLeast(1f).toDp()
                        }
                        Box(
                            modifier = Modifier
                                .size(width = overlayWidthDp, height = overlayHeightDp)
                                .graphicsLayer {
                                    val frame = currentRetiringFrame()
                                    val overlayAlpha = if (frame.isSharedArtworkVisible) {
                                        frame.sourceOverlayAlpha * flight.dissolveAlpha
                                    } else {
                                        0f
                                    }
                                    if (overlayAlpha <= 0.001f) {
                                        alpha = 0f
                                    } else {
                                        val a = frame.artworkRect
                                        val boxW = size.width.coerceAtLeast(1f)
                                        val boxH = size.height.coerceAtLeast(1f)
                                        val uScale = (a.width / boxW).coerceIn(0.05f, 3f)
                                        val clipH = (a.height / uScale).coerceIn(1f, boxH)
                                        val clipTop = (boxH - clipH).coerceAtLeast(0f)
                                        val preScaleCornerPx = (frame.artworkCornerDp.dp.toPx() / uScale)
                                            .coerceIn(0f, minOf(boxW, clipH) * 0.5f)
                                        transformOrigin = TransformOrigin(0.5f, 1f)
                                        translationX = a.center.x - boxW * 0.5f
                                        translationY = a.bottom - boxH
                                        scaleX = uScale
                                        scaleY = uScale
                                        shape = AnalyticZoomCardShape(
                                            left = 0f,
                                            top = clipTop,
                                            right = boxW,
                                            bottom = boxH,
                                            cornerRadiusPx = preScaleCornerPx,
                                        )
                                        clip = true
                                        alpha = overlayAlpha
                                    }
                                },
                        ) {
                            HeroAlbumCardEditorialOverlay(
                                overlay = editorialOverlay,
                                hasBlurBackdrop = false,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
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
        val animatedArtworkRuntime = if (target is AlbumZoomTarget.AlbumTarget) rememberAnimatedArtworkRuntime() else null
        val preloadedWarmHit = remember(animatedArtworkRuntime, target.targetKey) {
            (target as? AlbumZoomTarget.AlbumTarget)?.let {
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

        fun currentFrame(): JellyZoomFrame =
            controller.resolveCurrentFrame(openingScrimAlpha = resolvedOpeningScrimAlpha)
                ?: JellyZoomTransitionMath.computeFrame(
                    rawProgress = controller.progress, offsetPx = controller.offsetPx, phase = controller.phase,
                    sourceArtworkRect = Rect.Zero, fullViewportRect = fullRect, targetHeroArtworkRect = measuredHeroRect,
                    sourceCornerDp = anchor.cornerRadiusDp, screenCornerRadiusPx = screenCornerRadiusPx, densityPxPerDp = density.density,
                )

        val isOpening = controller.phase == JellyZoomPhase.OPENING
        val isDraggingOrCanceling = controller.phase == JellyZoomPhase.DRAGGING || controller.phase == JellyZoomPhase.CANCELING
        val isClosing = controller.phase == JellyZoomPhase.CLOSING
        val isHandingOffToNavPush = controller.isHandingOffToNavPush
        val isClosingDetailFadeActive = controller.isClosingDetailFadeActive
        val shouldMountDetailContent = !isClosing || isClosingDetailFadeActive
        val effectiveDynamicBlend = when {
            controller.activeDynamicArtworkProgress > 0.002f -> controller.activeDynamicArtworkProgress
            isOpening && preloadedWarmHit?.posterBitmap != null -> 1f
            else -> 0f
        }
        val effectiveDynamicFrame = controller.activeDynamicFrameBitmap ?: if (isOpening) preloadedWarmHit?.posterBitmap else null
        val effectiveDynamicMargins = if (controller.activeDynamicArtworkProgress > 0.002f) controller.activeDynamicEdgeMargins
        else (preloadedWarmHit?.edgeMargins ?: controller.activeDynamicEdgeMargins)
        val effectiveDynamicBacking = controller.activeDynamicBackdropColor ?: if (isOpening) preloadedDynamicBackingColor else null
        val hasDynamicOpeningCard = isOpening && effectiveDynamicFrame != null && effectiveDynamicBlend > 0.002f
        val hasDynamicClosingCard = isClosing && effectiveDynamicFrame != null && effectiveDynamicBlend > 0.002f
        val reduceMotion = mochiReduceMotion()
        val dynamicCloseBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 6, stepPx = 2f)
        fun currentDynamicHandoff(): AlbumZoomDynamicHandoffAlphas = evaluateAlbumZoomDynamicHandoff(
            if (isClosing) controller.progress else controller.effectiveVisualProgress, effectiveDynamicBlend, isOpening, isDraggingOrCanceling, isClosing,
        )
        SideEffect {
            if (!isClosing) {
                closingDetailRecorded.hasRecorded = false; closingDetailRecorded.recordedSize = IntSize.Zero
            }
        }

        // Layer A (zIndex = 0.5f, 0 pointerInput): Backdrop dim scrim + clipped full-bleed album
        // gradient backing (plus opaque 1:1 static base + C0 dynamic frame on OPENING/DRAGGING).
        Box(modifier = Modifier.fillMaxSize().zIndex(0.5f).clipToBounds()) {
            Box(
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer {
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
                Box(
                    modifier = Modifier.fillMaxSize().graphicsLayer {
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
                    if (effectiveDynamicBlend > 0.002f && (effectiveDynamicBacking != null || effectiveDynamicFrame != null)) {
                        val blendedBacking = effectiveDynamicBacking?.let { lerpColor(effectiveCardBackingColor, it, effectiveDynamicBlend) } ?: effectiveCardBackingColor
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer { alpha = if (hasDynamicOpeningCard) currentFrame().cardBackgroundAlpha else 1f }
                                .background(blendedBacking),
                        )
                        if (hasDynamicOpeningCard && sharedCoverPainter != null) {
                            // Opaque 1:1 static base (z = 1) beneath C0 dynamic frame (z = 2) so alphaTotal == 1.0f across OPENING.
                            Box(
                                modifier = Modifier.size(baseSizeDp).graphicsLayer {
                                    if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { alpha = 0f; return@graphicsLayer }
                                    val frame = currentFrame()
                                    val coverAlpha = if (frame.isSharedArtworkVisible) frame.sharedArtworkAlpha * currentDynamicHandoff().sharedCoverAlpha else 0f
                                    if (coverAlpha <= 0.001f) { alpha = 0f; return@graphicsLayer }
                                    val a = resolveAlbumZoomSharedArtworkRect(frame, anchor.boundsInRoot, effectiveDynamicBlend, controller.phase)
                                    val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                    val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                    val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                    val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                    val cornerPx = resolveAlbumZoomSharedArtworkCornerPx(frame, this.density, effectiveDynamicBlend, controller.phase)
                                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                                    translationX = a.center.x - baseW * 0.5f; translationY = a.center.y - baseH * 0.5f
                                    scaleX = uScale; scaleY = uScale
                                    shape = AnalyticZoomCardShape(clipLeft, clipTop, clipLeft + clipW, clipTop + clipH, (cornerPx / uScale).coerceIn(0f, minOf(clipW, clipH) * 0.5f))
                                    clip = true; alpha = coverAlpha
                                },
                            ) {
                                Image(painter = sharedCoverPainter, contentDescription = target.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                        }
                        if (!isClosing && effectiveDynamicFrame != null) {
                            AlbumZoomDynamicTallCardBackdrop(
                                frameBitmap = effectiveDynamicFrame, edgeMargins = effectiveDynamicMargins,
                                backingColor = blendedBacking, fullHeight = this@AlbumZoomTransitionHost.maxHeight, viewportAspect = fullW / fullH,
                                frameProvider = ::currentFrame, includeBacking = false,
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
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(-0.5f)
                    .pointerInput(sessionId) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }

        // Layer B (zIndex = 1f while interactive or handing off; zIndex = -1f while CLOSING):
        // Preserves exact composition slot & scroll state across transitions. During CLOSING,
        // parks behind IosParallaxNavHost so 100% of touches pass straight to Layer 0, recording
        // its live display list into `closingDetailLayer` for Layer C until detailContentAlpha == 0f.
        if (shouldMountDetailContent) {
            val detailHandoffBlocker = if (isHandingOffToNavPush) {
                Modifier.pointerInput(sessionId) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            } else {
                Modifier
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (isClosing) -1f else 1f)
                    // Placed OUTSIDE all `.graphicsLayer`s so Layer B (`zIndex = -1f`) runs
                    // synchronously inside `BoxWithConstraints`'s root draw pass BEFORE Layer C
                    // (`zIndex = 1.5f`) replays `closingDetailLayer` on Frame 0 of `CLOSING`.
                    .drawWithCache {
                        val widthPx = size.width.roundToInt()
                        val heightPx = size.height.roundToInt()
                        val currentSize = IntSize(widthPx, heightPx)
                        onDrawWithContent {
                            if (!controller.isSessionActive(sessionId)) return@onDrawWithContent
                            if (isClosing) {
                                val alreadyRecorded = Snapshot.withoutReadObservation {
                                    closingDetailRecorded.hasRecorded
                                }
                                if (
                                    widthPx > 0 &&
                                    heightPx > 0 &&
                                    (!alreadyRecorded || closingDetailRecorded.recordedSize != currentSize) &&
                                    Snapshot.withoutReadObservation {
                                        currentFrame().detailContentAlpha > 0.001f
                                    }
                                ) {
                                    closingDetailLayer.record(size = currentSize) {
                                        this@onDrawWithContent.drawContent()
                                    }
                                    closingDetailRecorded.recordedSize = currentSize
                                    closingDetailRecorded.hasRecorded = true
                                }
                            } else {
                                if (Snapshot.withoutReadObservation { closingDetailRecorded.hasRecorded }) {
                                    closingDetailRecorded.hasRecorded = false
                                    closingDetailRecorded.recordedSize = IntSize.Zero
                                }
                                drawContent()
                            }
                        }
                    }
                    .clipToBounds()
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isClosing || isHandingOffToNavPush) {
                            clip = false
                            return@graphicsLayer
                        }
                        val clipRect = currentFrame().viewportClipRect
                        if (clipRect != null) {
                            shape = AnalyticViewportClipShape(clipRect)
                            clip = true
                        } else {
                            clip = false
                        }
                    }
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isClosing || isHandingOffToNavPush) {
                            clip = false
                            return@graphicsLayer
                        }
                        val frame = currentFrame()
                        if (frame.clipContainer) {
                            shape = AnalyticZoomCardShape(
                                rect = frame.containerRect,
                                cornerRadiusPx = frame.containerCornerRadiusPx,
                            )
                            clip = true
                        } else {
                            clip = false
                        }
                    }
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId)) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        if (isClosing) {
                            translationX = 0f
                            translationY = 0f
                            scaleX = 1f
                            scaleY = 1f
                            alpha = 1f
                            return@graphicsLayer
                        }
                        if (isHandingOffToNavPush) {
                            val p = controller.readNavPushProgress()
                            translationX = -(size.width * 0.24f) * p
                            translationY = 0f
                            scaleX = 1f
                            scaleY = 1f
                            alpha = 1f
                            return@graphicsLayer
                        }
                        val frame = currentFrame()
                        if (!frame.clipContainer) {
                            translationX = 0f
                            translationY = 0f
                            scaleX = 1f
                            scaleY = 1f
                            alpha = 1f
                        } else {
                            val effectiveScale = frame.contentScale * frame.contentZoom
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            translationX = frame.containerRect.center.x - size.width * 0.5f
                            translationY = frame.containerRect.top
                            scaleX = effectiveScale
                            scaleY = effectiveScale
                            alpha = frame.detailContentAlpha
                        }
                    }
                    .then(detailHandoffBlocker),
            ) {
                CompositionLocalProvider(LocalAlbumZoomHeroPreview provides heroPreview) {
                    content(
                        target,
                        controller.isTransitioning,
                        {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                                false
                            } else {
                                !currentFrame().isHeroArtworkVisible
                            }
                        },
                        {
                            shouldHideAlbumHeroShadow(
                                isSessionActive = controller.isSessionActive(sessionId),
                                isHandingOffToNavPush = isHandingOffToNavPush,
                                isSharedArtworkVisible = currentFrame().isSharedArtworkVisible,
                            )
                        },
                        {
                            if (!controller.isSessionActive(sessionId)) {
                                0f
                            } else if (isHandingOffToNavPush) {
                                1f
                            } else {
                                currentFrame().topChromeAlpha
                            }
                        },
                        { localRect ->
                            // localRect is measured in AlbumDetailScreen's untransformed local space
                            // (identical to this fillMaxSize host). Freeze during CLOSING/handoff so
                            // unmounting or background recording never shifts the closing target.
                            if (
                                controller.phase != JellyZoomPhase.CLOSING &&
                                !controller.isHandingOffToNavPush &&
                                !localRect.isEmpty &&
                                controller.heroArtworkBoundsInRoot != localRect
                            ) {
                                controller.heroArtworkBoundsInRoot = localRect
                            }
                        },
                    )
                }

                if (isHandingOffToNavPush) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = controller.readNavPushProgress()
                                alpha = (p * 0.16f).coerceIn(0f, 0.16f)
                            }
                            .background(Color.Black),
                    )
                }
            }
        }

        // Layer C (zIndex = 1.5f, 0 pointerInput): Visual-only top overlay with explicit sibling zIndex:
        // z=0 closingBacking -> z=0.5 static C1 -> z=1 shadow & C2 opaque 1:1 cover ->
        // z=2 C0 dynamic frame + early-clear melt -> z=3 dynamic C1 -> z=4 C3 editorial overlay.
        val sourceBorderColor = if (anchor.editorialOverlay != null) Color.Transparent else colors.artworkBorder
        val heroBorderColor = if (isPodcastTarget) colors.artworkBorder else if (effectiveCardIsLightBackdrop) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.10f)
        val heroShadowBaseAlpha = if (effectiveCardIsLightBackdrop) 0.34f else 0.42f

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
                val closingBacking = if (hasDynamicClosingCard) {
                    lerpColor(effectiveCardBackingColor, effectiveDynamicBacking ?: effectiveCardBackingColor, effectiveDynamicBlend)
                } else effectiveCardBackingColor

                // z = 0: Solid closing backing filling the lower tall-card tail beneath C2 during dynamic CLOSING.
                if (hasDynamicClosingCard) {
                    Box(
                        modifier = Modifier.fillMaxSize().zIndex(0f)
                            .graphicsLayer {
                                alpha = if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                                else currentFrame().cardBackgroundAlpha * controller.dissolveAlpha
                            }
                            .background(closingBacking),
                    )
                }

                // z = 1 (shadow): Analytical Gaussian drop shadow for static albums (suppressed on dynamic full-bleed cards).
                if (!isPodcastTarget && !hasDynamicOpeningCard && !hasDynamicClosingCard) {
                    Box(
                        modifier = Modifier.fillMaxSize().zIndex(1f).drawBehind {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) return@drawBehind
                            val frame = currentFrame()
                            val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                frame.sharedArtworkAlpha * controller.dissolveAlpha * currentDynamicHandoff().sharedCoverAlpha * (1f - effectiveDynamicBlend).coerceIn(0f, 1f)
                            } else 0f
                            if (effectiveAlpha <= 0.002f) return@drawBehind
                            val shadowStrength = computeAlbumHeroShadowStrength(controller.effectiveVisualProgress)
                            if (shadowStrength <= 0.002f) return@drawBehind
                            val artRect = resolveAlbumZoomSharedArtworkRect(frame, anchor.boundsInRoot, effectiveDynamicBlend, controller.phase)
                            val artCornerPx = resolveAlbumZoomSharedArtworkCornerPx(frame, this.density, effectiveDynamicBlend, controller.phase)
                            sharedShadowPainter.draw(
                                drawScope = this, rect = artRect, cornerRadiusPx = artCornerPx,
                                blurRadiusPx = 22.dp.toPx() * shadowStrength, offsetYPx = 10.dp.toPx() * shadowStrength,
                                alpha = heroShadowBaseAlpha * shadowStrength * effectiveAlpha,
                            )
                        },
                    )
                }

                // z = 1: Sub-layer C2 (1:1 static artwork — always 1.0f opaque under C0 during dynamic CLOSING;
                // dynamic OPENING renders C2 in Layer A beneath Layer B so text/buttons fade cleanly on top).
                if (!hasDynamicOpeningCard) {
                    Box(
                        modifier = Modifier.size(baseSizeDp).zIndex(1f)
                            .graphicsLayer {
                                if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) { alpha = 0f; return@graphicsLayer }
                                val frame = currentFrame()
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                    frame.sharedArtworkAlpha * controller.dissolveAlpha * currentDynamicHandoff().sharedCoverAlpha
                                } else 0f
                                if (effectiveAlpha <= 0.001f) {
                                    alpha = 0f
                                } else {
                                    val a = resolveAlbumZoomSharedArtworkRect(frame, anchor.boundsInRoot, effectiveDynamicBlend, controller.phase)
                                    val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                    val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                    val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                    val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                    val cornerPx = resolveAlbumZoomSharedArtworkCornerPx(frame, this.density, effectiveDynamicBlend, controller.phase)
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
                                val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                    frame.sharedArtworkAlpha * controller.dissolveAlpha * currentDynamicHandoff().sharedCoverAlpha
                                } else 0f
                                if (effectiveAlpha <= 0.001f) return@drawWithContent
                                val effectiveP = controller.effectiveVisualProgress
                                val borderT = JellyPhysics.smoothstep(effectiveP.coerceIn(0f, 1f))
                                val shadowStrength = computeAlbumHeroShadowStrength(effectiveP)
                                val resolvedBorder = lerpColor(sourceBorderColor, heroBorderColor, borderT)
                                val borderAlpha = if (isPodcastTarget) resolvedBorder.alpha * effectiveAlpha
                                else resolvedBorder.alpha * effectiveAlpha * if (anchor.editorialOverlay != null) shadowStrength else (0.35f + 0.65f * shadowStrength)
                                if (borderAlpha <= 0.001f) return@drawWithContent
                                val a = resolveAlbumZoomSharedArtworkRect(frame, anchor.boundsInRoot, effectiveDynamicBlend, controller.phase)
                                val baseW = size.width.coerceAtLeast(1f); val baseH = size.height.coerceAtLeast(1f)
                                val uScale = (maxOf(a.width, a.height) / baseW).coerceIn(0.05f, 3f)
                                val clipW = (a.width / uScale).coerceIn(1f, baseW); val clipH = (a.height / uScale).coerceIn(1f, baseH)
                                val clipLeft = (baseW - clipW) * 0.5f; val clipTop = (baseH - clipH) * 0.5f
                                val cornerPx = resolveAlbumZoomSharedArtworkCornerPx(frame, this.density, effectiveDynamicBlend, controller.phase)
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
                            Image(
                                painter = sharedCoverPainter, contentDescription = target.title, contentScale = ContentScale.Crop,
                                modifier = if (hasDynamicClosingCard) {
                                    Modifier.fillMaxSize().graphicsLayer {
                                        val blurDp = if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                                        else computeDynamicCloseCrossfadeBlurDp(currentDynamicHandoff().dynamicFrameAlpha, reduceMotion)
                                        renderEffect = if (blurDp > 0.25f) {
                                            val a = resolveAlbumZoomSharedArtworkRect(currentFrame(), anchor.boundsInRoot, effectiveDynamicBlend, controller.phase)
                                            val uScale = (maxOf(a.width, a.height) / size.width.coerceAtLeast(1f)).coerceIn(0.05f, 3f)
                                            dynamicCloseBlurPool.getOrNullForRadiusPx(blurDp.dp.toPx() / uScale)
                                        } else null
                                    }
                                } else Modifier.fillMaxSize(),
                            )
                        }
                    }
                }

                // z = 2: Sub-layer C0 (frozen paused dynamic frame + early-clearing melt overlay) over opaque C2.
                if (hasDynamicClosingCard && effectiveDynamicFrame != null) {
                    AlbumZoomDynamicTallCardBackdrop(
                        frameBitmap = effectiveDynamicFrame, edgeMargins = effectiveDynamicMargins,
                        backingColor = closingBacking, fullHeight = this@AlbumZoomTransitionHost.maxHeight, viewportAspect = fullW / fullH,
                        frameProvider = ::currentFrame, includeBacking = false,
                        modifier = Modifier.zIndex(2f).graphicsLayer {
                            val blurDp = if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                            else computeDynamicCloseCrossfadeBlurDp(currentDynamicHandoff().dynamicFrameAlpha, reduceMotion)
                            renderEffect = if (blurDp > 0.25f) dynamicCloseBlurPool.getOrNullForRadiusPx(blurDp.dp.toPx()) else null
                        },
                        frameAlphaProvider = {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                            else currentDynamicHandoff().dynamicFrameAlpha * controller.dissolveAlpha
                        },
                        meltOverlayAlphaProvider = {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) 0f
                            else currentDynamicHandoff().meltOverlayAlpha * controller.dissolveAlpha
                        },
                    )
                }

                // z = 0.5 (static, behind C2) or 3 (dynamic, above C0): Sub-layer C1 (closingDetailLayer).
                if (isClosing && isClosingDetailFadeActive) {
                    Box(
                        modifier = Modifier.fillMaxSize().zIndex(resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard))
                            .graphicsLayer {
                                if (!controller.isSessionActive(sessionId)) { alpha = 0f; return@graphicsLayer }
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
                                if (controller.isSessionActive(sessionId) && closingDetailRecorded.hasRecorded) drawLayer(closingDetailLayer)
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
                                val a = resolveAlbumZoomSharedArtworkRect(frame, anchor.boundsInRoot, effectiveDynamicBlend, controller.phase)
                                val boxW = size.width.coerceAtLeast(1f); val boxH = size.height.coerceAtLeast(1f)
                                val uScale = (a.width / boxW).coerceIn(0.05f, 3f)
                                val clipH = (a.height / uScale).coerceIn(1f, boxH); val clipTop = (boxH - clipH).coerceAtLeast(0f)
                                val cornerPx = resolveAlbumZoomSharedArtworkCornerPx(frame, this.density, effectiveDynamicBlend, controller.phase)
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
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    coordsHolder.coords = coords
                }
            }
            .pointerInput(controller) {
                val touchSlop = viewConfiguration.touchSlop
                val densityPx = density
                val velocityTracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    if (
                        !controller.isActive ||
                        controller.phase == JellyZoomPhase.CLOSING ||
                        controller.phase == JellyZoomPhase.DRAGGING ||
                        controller.isHandingOffToNavPush ||
                        currentIsBlocked()
                    ) {
                        return@awaitEachGesture
                    }
                    // Latch top-settled state strictly at touch-down: a touch starting while
                    // scrolled down or mid-bounce must never switch into dismiss upon hitting top.
                    val isAtTopAtDown = currentIsAtListTop()
                    if (!isAtTopAtDown) {
                        return@awaitEachGesture
                    }

                    val pointerId = down.id
                    val startRootPos = coordsHolder.coords?.takeIf { it.isAttached }?.localToRoot(down.position)
                        ?: down.position
                    var totalDelta = Offset.Zero
                    var dragLockOriginDelta = Offset.Zero
                    var lockedToZoomDrag = false
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, startRootPos)

                    var ended = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            val coords = coordsHolder.coords?.takeIf { it.isAttached }
                            val currentRootPos = coords?.localToRoot(change.position)
                                ?: (startRootPos + totalDelta + change.positionChange())

                            if (!change.pressed) {
                                if (lockedToZoomDrag) {
                                    change.consume()
                                    ended = true
                                    val vel = velocityTracker.calculateVelocity()
                                    controller.endCoverDrag(
                                        totalDragDeltaPx = totalDelta,
                                        velocityPxPerSec = Offset(vel.x, vel.y),
                                        densityPxPerDp = densityPx,
                                    )
                                }
                                break
                            }

                            if (!lockedToZoomDrag) {
                                if (
                                    change.isConsumed ||
                                    currentIsBlocked() ||
                                    controller.phase == JellyZoomPhase.DRAGGING ||
                                    event.changes.count { it.pressed } > 1
                                ) {
                                    break
                                }
                            }

                            val nextDelta = currentRootPos - startRootPos
                            if (nextDelta == totalDelta) continue

                            if (!lockedToZoomDrag) {
                                totalDelta = nextDelta
                                velocityTracker.addPosition(change.uptimeMillis, currentRootPos)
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
                                change.consume()
                                totalDelta = nextDelta
                                velocityTracker.addPosition(change.uptimeMillis, currentRootPos)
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
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    coordsHolder.coords = coords
                }
            }
            .pointerInput(controller) {
                val touchSlop = viewConfiguration.touchSlop
                val densityPx = density
                val velocityTracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (
                        !controller.isActive ||
                        controller.phase == JellyZoomPhase.CLOSING ||
                        controller.phase == JellyZoomPhase.DRAGGING ||
                        controller.isHandingOffToNavPush
                    ) {
                        return@awaitEachGesture
                    }
                    val isAtTopAtDown = currentIsAtListTop()
                    val pointerId = down.id
                    val startRootPos = coordsHolder.coords?.takeIf { it.isAttached }?.localToRoot(down.position)
                        ?: down.position
                    var totalDelta = Offset.Zero
                    var dragLockOriginDelta = Offset.Zero
                    var lockedToZoomDrag = false
                    var yieldedToScroll = false
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, startRootPos)

                    var ended = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            val coords = coordsHolder.coords?.takeIf { it.isAttached }
                            val currentRootPos = coords?.localToRoot(change.position)
                                ?: (startRootPos + totalDelta + change.positionChange())

                            if (!change.pressed) {
                                if (lockedToZoomDrag) {
                                    change.consume()
                                    ended = true
                                    val vel = velocityTracker.calculateVelocity()
                                    controller.endCoverDrag(
                                        totalDragDeltaPx = totalDelta,
                                        velocityPxPerSec = Offset(vel.x, vel.y),
                                        densityPxPerDp = densityPx,
                                    )
                                }
                                break
                            }

                            if (!lockedToZoomDrag && (change.isConsumed || controller.phase == JellyZoomPhase.DRAGGING)) {
                                yieldedToScroll = true
                                break
                            }

                            val nextDelta = currentRootPos - startRootPos
                            if (nextDelta == totalDelta) continue

                            if (!lockedToZoomDrag && !yieldedToScroll) {
                                totalDelta = nextDelta
                                velocityTracker.addPosition(change.uptimeMillis, currentRootPos)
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
                                change.consume()
                                totalDelta = nextDelta
                                velocityTracker.addPosition(change.uptimeMillis, currentRootPos)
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
