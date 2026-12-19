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
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.ui.HeroAlbumCardBottomBlurBackdrop
import com.amplayer.navidrome.ui.HeroAlbumCardEditorialOverlay
import com.amplayer.navidrome.ui.rememberAmbientArtwork
import com.amplayer.navidrome.ui.resolveAlbumBackdropFallback
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Mutable rounded-rectangle [Shape] paired exclusively with [AnalyticZoomCardShapePingPong].
 *
 * Intentionally omits `@Immutable` and uses reference identity (`===`) so alternating between
 * the two ping-pong instances in a dedicated `graphicsLayer` slot guarantees `oldShape != newShape`
 * whenever geometry changes (forcing Compose `OutlineResolver` to recompute the clip outline),
 * while returning the active instance when geometry is unchanged reuses the cached outline with
 * zero per-frame heap allocation.
 */
internal class MutableAnalyticZoomCardShape : Shape {
    private var left: Float = 0f
    private var top: Float = 0f
    private var right: Float = 1f
    private var bottom: Float = 1f
    private var cornerRadiusPx: Float = 0f

    fun update(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadiusPx: Float,
    ) {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
        this.cornerRadiusPx = cornerRadiusPx
    }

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

internal class AnalyticZoomCardShapePingPong {
    private val slot0 = MutableAnalyticZoomCardShape()
    private val slot1 = MutableAnalyticZoomCardShape()
    private var activeSlot: Int = 0
    private var initialized: Boolean = false
    private var cachedLeftBits: Int = 0
    private var cachedTopBits: Int = 0
    private var cachedRightBits: Int = 0
    private var cachedBottomBits: Int = 0
    private var cachedRadiusBits: Int = 0

    fun obtain(rect: Rect, cornerRadiusPx: Float): Shape =
        obtain(
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
            cornerRadiusPx = cornerRadiusPx,
        )

    fun obtain(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadiusPx: Float,
    ): Shape {
        val leftBits = left.toRawBits()
        val topBits = top.toRawBits()
        val rightBits = right.toRawBits()
        val bottomBits = bottom.toRawBits()
        val radiusBits = cornerRadiusPx.toRawBits()
        if (
            initialized &&
            cachedLeftBits == leftBits &&
            cachedTopBits == topBits &&
            cachedRightBits == rightBits &&
            cachedBottomBits == bottomBits &&
            cachedRadiusBits == radiusBits
        ) {
            return if (activeSlot == 0) slot0 else slot1
        }
        val nextSlot = if (!initialized) 0 else activeSlot xor 1
        val target = if (nextSlot == 0) slot0 else slot1
        target.update(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            cornerRadiusPx = cornerRadiusPx,
        )
        activeSlot = nextSlot
        initialized = true
        cachedLeftBits = leftBits
        cachedTopBits = topBits
        cachedRightBits = rightBits
        cachedBottomBits = bottomBits
        cachedRadiusBits = radiusBits
        return target
    }
}

/**
 * Mutable rectangular [Shape] paired exclusively with [AnalyticViewportClipShapePingPong]
 * for smooth interior scroll-container handoff (e.g., an album card partially tucked under
 * a pinned top bar inside `LazyVerticalGrid`).
 */
internal class MutableAnalyticViewportClipShape : Shape {
    private var left: Float = 0f
    private var top: Float = 0f
    private var right: Float = 1f
    private var bottom: Float = 1f

    fun update(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
    }

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        return Outline.Rectangle(Rect(left, top, left + w, top + h))
    }
}

internal class AnalyticViewportClipShapePingPong {
    private val slot0 = MutableAnalyticViewportClipShape()
    private val slot1 = MutableAnalyticViewportClipShape()
    private var activeSlot: Int = 0
    private var initialized: Boolean = false
    private var cachedLeftBits: Int = 0
    private var cachedTopBits: Int = 0
    private var cachedRightBits: Int = 0
    private var cachedBottomBits: Int = 0

    fun obtain(rect: Rect): Shape =
        obtain(
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
        )

    fun obtain(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): Shape {
        val leftBits = left.toRawBits()
        val topBits = top.toRawBits()
        val rightBits = right.toRawBits()
        val bottomBits = bottom.toRawBits()
        if (
            initialized &&
            cachedLeftBits == leftBits &&
            cachedTopBits == topBits &&
            cachedRightBits == rightBits &&
            cachedBottomBits == bottomBits
        ) {
            return if (activeSlot == 0) slot0 else slot1
        }
        val nextSlot = if (!initialized) 0 else activeSlot xor 1
        val target = if (nextSlot == 0) slot0 else slot1
        target.update(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
        )
        activeSlot = nextSlot
        initialized = true
        cachedLeftBits = leftBits
        cachedTopBits = topBits
        cachedRightBits = rightBits
        cachedBottomBits = bottomBits
        return target
    }
}

internal data class AlbumZoomHeroPreview(val coverKey: String, val painter: Painter?)

internal val LocalAlbumZoomHeroPreview = compositionLocalOf<AlbumZoomHeroPreview?> { null }

private class ClosingDetailRecordState {
    var hasRecorded: Boolean = false
    var recordedSize: IntSize = IntSize.Zero
}

private data class MatchedAlbumCacheEntry(
    val key: MemoryCache.Key,
    val bitmap: android.graphics.Bitmap,
)

private fun resolveAlbumMemoryCacheEntry(
    context: android.content.Context,
    album: Album,
): MatchedAlbumCacheEntry? = runCatching {
    val memCache = SingletonImageLoader.get(context).memoryCache ?: return null
    val candidates = listOfNotNull(
        SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640)?.stableCacheKey,
        SubsonicCoverRequest.from(album, CoverArtTier.GRID_400)?.stableCacheKey,
        SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240)?.stableCacheKey,
    )
    if (candidates.isEmpty()) return null
    for (candidate in candidates) {
        val exactKey = MemoryCache.Key(candidate)
        val exactImg = memCache[exactKey]?.image ?: continue
        val bmp = exactImg.toBitmap()
        if (!bmp.isRecycled) return MatchedAlbumCacheEntry(exactKey, bmp)
    }
    val matchedKey = resolvePreferredMemoryCacheKey(
        candidateKeys = candidates,
        availableKeys = memCache.keys,
        keyNameOf = { it.key },
        isExactEmptyExtras = { it.extras.isEmpty() },
        pixelAreaOf = { key ->
            val img = memCache[key]?.image
            if (img != null) img.width.toLong() * img.height.toLong() else -1L
        },
    ) ?: return null
    val bmp = memCache[matchedKey]?.image?.toBitmap() ?: return null
    if (bmp.isRecycled) null else MatchedAlbumCacheEntry(matchedKey, bmp)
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
        album: Album,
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
    // statusBars + 74dp top offset until onHeroArtworkBoundsChanged reports measured bounds.
    val defaultHeroSizePx = (fullW * 0.677f).coerceIn(
        with(density) { 240.dp.toPx() },
        with(density) { 304.dp.toPx() },
    )
    val defaultHeroTopPx = statusBarTopPx + with(density) { 74.dp.toPx() }
    val defaultHeroRect = Rect(
        left = (fullW - defaultHeroSizePx) * 0.5f,
        top = defaultHeroTopPx,
        right = (fullW + defaultHeroSizePx) * 0.5f,
        bottom = defaultHeroTopPx + defaultHeroSizePx,
    )

    SideEffect {
        controller.hostViewportSize = Size(fullW, fullH)
        controller.hostOriginInRoot = hostOriginInRoot
        controller.screenCornerRadiusPx = screenCornerRadiusPx
        controller.heroVisibleTopBoundaryPx = heroVisibleTopBoundaryPx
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
            val retiringHeroRect = flight.heroArtworkBoundsInRoot ?: defaultHeroRect
            val retiringBaseSizeDp = with(density) {
                retiringHeroRect.width.coerceAtLeast(1f).toDp()
            }
            val retiringCoverPainter = flight.coverPainter
            val retiringCardBackingColor = flight.cardBackingColor
            val retiringSourceBorderColor = if (flight.anchor.editorialOverlay != null) {
                Color.Transparent
            } else {
                colors.artworkBorder
            }
            val retiringHeroBorderColor = if (flight.isLightBackdrop) {
                Color.Black.copy(alpha = 0.05f)
            } else {
                Color.White.copy(alpha = 0.10f)
            }

            val retiringViewportClipShape = remember { AnalyticViewportClipShapePingPong() }
            val retiringBackingCardShape = remember { AnalyticZoomCardShapePingPong() }
            val retiringContainerCardShape = remember { AnalyticZoomCardShapePingPong() }
            val retiringArtworkCardShape = remember { AnalyticZoomCardShapePingPong() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0.25f)
                    .clipToBounds()
                    .graphicsLayer {
                        val clipRect = currentRetiringFrame().viewportClipRect
                        if (clipRect != null) {
                            shape = retiringViewportClipShape.obtain(clipRect)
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
                                shape = retiringBackingCardShape.obtain(
                                    rect = frame.containerRect,
                                    cornerRadiusPx = frame.containerCornerRadiusPx,
                                )
                                clip = true
                                alpha = backingAlpha
                            }
                        }
                        .then(
                            if (retiringCardBackingColor.alpha > 0.001f) {
                                Modifier.background(retiringCardBackingColor)
                            } else {
                                Modifier
                            },
                        ),
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val frame = currentRetiringFrame()
                            if (frame.clipContainer) {
                                shape = retiringContainerCardShape.obtain(
                                    rect = frame.containerRect,
                                    cornerRadiusPx = frame.containerCornerRadiusPx,
                                )
                                clip = true
                            } else {
                                clip = false
                            }
                        },
                ) {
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
                                val shadowStrength = computeAlbumHeroShadowStrength(flight.progress)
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
                                    shape = retiringArtworkCardShape.obtain(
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
                                val borderT = JellyPhysics.smoothstep(flight.progress.coerceIn(0f, 1f))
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
                                    style = Stroke(width = 0.5.dp.toPx() / uScale),
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (retiringCoverPainter == null) {
                            Image(
                                painter = rememberVectorPainter(AmIcons.MusicNote),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(retiringBaseSizeDp * 0.42f),
                            )
                        } else {
                            Image(
                                painter = retiringCoverPainter,
                                contentDescription = flight.album.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    val editorialOverlay = flight.anchor.editorialOverlay
                    if (editorialOverlay != null) {
                        val retiringOverlayCardShape = remember { AnalyticZoomCardShapePingPong() }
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
                                        shape = retiringOverlayCardShape.obtain(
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

    val album = controller.activeAlbum
    val anchor = controller.activeAnchor
    if (album == null || anchor == null) return

    val sessionId = controller.openSessionId

    key(sessionId) {
        val zoomAmbient = rememberAmbientArtwork(
            serverId = album.serverId,
            coverArtId = album.coverArtId,
            isOledMode = colors.isOled,
            isDarkTheme = colors.isDark,
            prewarmFluidTexture = false,
        )
        val zoomAlbumBackdrop = remember(zoomAmbient.palette, colors.isDark, colors.bgCanvas) {
            resolveAlbumBackdropFallback(
                palette = zoomAmbient.palette,
                isDarkTheme = colors.isDark,
                lightFallbackColor = colors.bgCanvas,
            )
        }

        val matchedCacheEntry = remember(context, album) {
            resolveAlbumMemoryCacheEntry(context = context, album = album)
        }
        val originalCover = remember(album) { SubsonicCoverRequest.from(album, CoverArtTier.ORIGINAL) }
        val syncCachedCoverPainter: Painter? = remember(context, matchedCacheEntry, anchor.sourceKey, originalCover) {
            val fromCache = matchedCacheEntry?.bitmap
                ?.takeUnless { it.isRecycled }
                ?.let { BitmapPainter(it.asImageBitmap()) }
            fromCache ?: controller.resolveSourceCoverPainter(anchor.sourceKey)
                ?: originalCover?.cachedHeroPreview(context)?.asPainter(context)
        }
        val placeholderRequest = remember(context, originalCover, syncCachedCoverPainter) {
            if (syncCachedCoverPainter == null) {
                originalCover?.copy(tier = CoverArtTier.GRID_400)
                    ?.toCoilImageRequest(context = context, crossfadeMillis = 0)
            } else {
                null
            }
        }
        val detailRequest = remember(context, originalCover, matchedCacheEntry) {
            val detailCover = originalCover?.copy(tier = CoverArtTier.DETAIL_640)
            // A synchronous 640 painter already satisfies the host's detail preview request.
            detailCover?.takeUnless { it.stableCacheKey == matchedCacheEntry?.key?.key }
                ?.toCoilImageRequest(context = context, crossfadeMillis = 0)
        }
        val loadedPreviewPainter = if (placeholderRequest != null) {
            val state by rememberAsyncImagePainter(placeholderRequest, contentScale = ContentScale.Crop)
                .state.collectAsState()
            (state as? AsyncImagePainter.State.Success)?.painter
        } else {
            syncCachedCoverPainter
        }
        val loadedDetailPainter = if (detailRequest != null) {
            val state by rememberAsyncImagePainter(detailRequest, contentScale = ContentScale.Crop)
                .state.collectAsState()
            (state as? AsyncImagePainter.State.Success)?.painter
        } else {
            null
        }
        // Both layers use the same decoded artwork until the hero's original is available.
        val sharedCoverPainter = loadedDetailPainter ?: loadedPreviewPainter
        val heroPreview = originalCover?.let { AlbumZoomHeroPreview(it.stableCacheKey, sharedCoverPainter) }
        SideEffect {
            if (
                controller.isSessionActive(sessionId) &&
                sharedCoverPainter != null &&
                controller.activeCoverPainter !== sharedCoverPainter
            ) {
                controller.activeCoverPainter = sharedCoverPainter
            }
            if (controller.isSessionActive(sessionId)) {
                controller.activeCardBackingColor = zoomAlbumBackdrop.backgroundColor
                controller.activeCardIsLightBackdrop = zoomAlbumBackdrop.isLightBackdrop
            }
        }
        val sharedShadowPainter = remember { AmGaussianShadowPainter() }

        val closingDetailLayer = rememberGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
        val closingDetailRecorded = remember { ClosingDetailRecordState() }

        val measuredHeroRect = controller.heroArtworkBoundsInRoot?.takeIf { !it.isEmpty }
            ?: defaultHeroRect

        val resolvedOpeningScrimAlpha = anchor.openingScrimAlpha
            ?: resolveAmContextMenuPreviewScrimAlpha(colors.isDark)

        fun currentFrame(): JellyZoomFrame =
            controller.resolveCurrentFrame(openingScrimAlpha = resolvedOpeningScrimAlpha)
                ?: JellyZoomTransitionMath.computeFrame(
                    rawProgress = controller.progress,
                    offsetPx = controller.offsetPx,
                    phase = controller.phase,
                    sourceArtworkRect = Rect.Zero,
                    fullViewportRect = fullRect,
                    targetHeroArtworkRect = measuredHeroRect,
                    sourceCornerDp = anchor.cornerRadiusDp,
                    screenCornerRadiusPx = screenCornerRadiusPx,
                    densityPxPerDp = density.density,
                )

        val isClosing = controller.phase == JellyZoomPhase.CLOSING
        val isHandingOffToNavPush = controller.isHandingOffToNavPush
        val isClosingDetailFadeActive = controller.isClosingDetailFadeActive
        val shouldMountDetailContent = !isClosing || isClosingDetailFadeActive
        SideEffect {
            if (!isClosing) {
                closingDetailRecorded.hasRecorded = false
                closingDetailRecorded.recordedSize = IntSize.Zero
            }
        }

        // Layer A (zIndex = 0.5f, 0 pointerInput): Backdrop dim scrim + clipped full-bleed album
        // gradient backing beneath the detail screen and shared cover.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0.5f)
                .clipToBounds(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                            alpha = 0f
                        } else {
                            alpha = currentFrame().backdropScrimAlpha * controller.dissolveAlpha
                        }
                    }
                    .background(Color.Black),
            )

            val layerAViewportClipShape = remember { AnalyticViewportClipShapePingPong() }
            val layerABackingCardShape = remember { AnalyticZoomCardShapePingPong() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                            clip = false
                            alpha = 0f
                            return@graphicsLayer
                        }
                        val clipRect = currentFrame().viewportClipRect
                        if (clipRect != null) {
                            shape = layerAViewportClipShape.obtain(clipRect)
                            clip = true
                        } else {
                            clip = false
                        }
                        alpha = 1f
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                                clip = false
                                alpha = 0f
                                return@graphicsLayer
                            }
                            val frame = currentFrame()
                            val backingAlpha = if (frame.clipContainer) {
                                frame.cardBackgroundAlpha * controller.dissolveAlpha
                            } else {
                                0f
                            }
                            if (backingAlpha <= 0.001f) {
                                clip = false
                                alpha = 0f
                            } else {
                                shape = layerABackingCardShape.obtain(
                                    rect = frame.containerRect,
                                    cornerRadiusPx = frame.containerCornerRadiusPx,
                                )
                                clip = true
                                alpha = backingAlpha
                            }
                        },
                ) {
                    AmImmersiveColorBackdrop(
                        palette = zoomAmbient.palette,
                        albumBackdrop = zoomAlbumBackdrop,
                        isDarkTheme = colors.isDark,
                        isOledMode = colors.isOled,
                        modifier = Modifier.fillMaxSize(),
                    ) {}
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
            val layerBViewportClipShape = remember { AnalyticViewportClipShapePingPong() }
            val layerBContainerCardShape = remember { AnalyticZoomCardShapePingPong() }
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
                    .clipToBounds()
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isClosing || isHandingOffToNavPush) {
                            clip = false
                            return@graphicsLayer
                        }
                        val clipRect = currentFrame().viewportClipRect
                        if (clipRect != null) {
                            shape = layerBViewportClipShape.obtain(clipRect)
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
                            shape = layerBContainerCardShape.obtain(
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
                    .drawWithCache {
                        val widthPx = size.width.roundToInt()
                        val heightPx = size.height.roundToInt()
                        val currentSize = IntSize(widthPx, heightPx)
                        onDrawWithContent {
                            if (!controller.isSessionActive(sessionId)) return@onDrawWithContent
                            if (isClosing) {
                                if (
                                    widthPx > 0 &&
                                    heightPx > 0 &&
                                    (
                                        !closingDetailRecorded.hasRecorded ||
                                            closingDetailRecorded.recordedSize != currentSize
                                        )
                                ) {
                                    closingDetailLayer.record(size = currentSize) {
                                        this@onDrawWithContent.drawContent()
                                    }
                                    closingDetailRecorded.hasRecorded = true
                                    closingDetailRecorded.recordedSize = currentSize
                                }
                            } else {
                                closingDetailRecorded.hasRecorded = false
                                closingDetailRecorded.recordedSize = IntSize.Zero
                                drawContent()
                            }
                        }
                    }
                    .then(detailHandoffBlocker),
            ) {
                CompositionLocalProvider(LocalAlbumZoomHeroPreview provides heroPreview) {
                    content(
                        album,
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

        // Layer C (zIndex = 1.5f, 0 pointerInput): Visual-only top overlay drawing the recorded
        // fading detail layer during early CLOSING + the shared morphing album cover + optional
        // portrait editorial overlay. Contains zero PointerInputModifierNodes for instant pass-through.
        val baseSizeDp = with(density) { measuredHeroRect.width.coerceAtLeast(1f).toDp() }
        val sourceBorderColor = if (anchor.editorialOverlay != null) {
            Color.Transparent
        } else {
            colors.artworkBorder
        }
        val heroBorderColor = if (zoomAlbumBackdrop.isLightBackdrop) {
            Color.Black.copy(alpha = 0.05f)
        } else {
            Color.White.copy(alpha = 0.10f)
        }
        val heroShadowBaseAlpha = if (zoomAlbumBackdrop.isLightBackdrop) {
            0.34f
        } else {
            0.42f
        }

        val layerCViewportClipShape = remember { AnalyticViewportClipShapePingPong() }
        val layerCContainerCardShape = remember { AnalyticZoomCardShapePingPong() }
        val layerCArtworkCardShape = remember { AnalyticZoomCardShapePingPong() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(1.5f)
                .clipToBounds()
                .graphicsLayer {
                    if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                        clip = false
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val clipRect = currentFrame().viewportClipRect
                    if (clipRect != null) {
                        shape = layerCViewportClipShape.obtain(clipRect)
                        clip = true
                    } else {
                        clip = false
                    }
                    alpha = 1f
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                            clip = false
                            alpha = 0f
                            return@graphicsLayer
                        }
                        val frame = currentFrame()
                        if (frame.clipContainer) {
                            shape = layerCContainerCardShape.obtain(
                                rect = frame.containerRect,
                                cornerRadiusPx = frame.containerCornerRadiusPx,
                            )
                            clip = true
                        } else {
                            clip = false
                        }
                        alpha = 1f
                    },
            ) {
                // Sub-layer C1: Replays closingDetailLayer recorded in this same frame by Layer B
                // at zIndex = -1f, preserving smooth detail fade with 0 pointer interception.
                if (isClosing && isClosingDetailFadeActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (!controller.isSessionActive(sessionId)) {
                                    alpha = 0f
                                    return@graphicsLayer
                                }
                                val frame = currentFrame()
                                val detailAlpha = frame.detailContentAlpha * controller.dissolveAlpha
                                if (detailAlpha <= 0.001f) {
                                    alpha = 0f
                                } else {
                                    val effectiveScale = frame.contentScale * frame.contentZoom
                                    transformOrigin = TransformOrigin(0.5f, 0f)
                                    translationX = frame.containerRect.center.x - size.width * 0.5f
                                    translationY = frame.containerRect.top
                                    scaleX = effectiveScale
                                    scaleY = effectiveScale
                                    alpha = detailAlpha
                                }
                            }
                            .drawBehind {
                                if (
                                    controller.isSessionActive(sessionId) &&
                                    closingDetailRecorded.hasRecorded &&
                                    currentFrame().detailContentAlpha > 0.001f
                                ) {
                                    drawLayer(closingDetailLayer)
                                }
                            },
                    )
                }

                // Sub-layer C2a: Analytical Gaussian drop shadow synchronized with the flying
                // cover's live rect & zoom progress so shadow blooms smoothly during OPENING and
                // hands off pixel-identically to AlbumDetailScreen's settled hero shadow.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                                return@drawBehind
                            }
                            val frame = currentFrame()
                            val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                frame.sharedArtworkAlpha * controller.dissolveAlpha
                            } else {
                                0f
                            }
                            if (effectiveAlpha <= 0.002f) return@drawBehind
                            val shadowStrength = computeAlbumHeroShadowStrength(controller.progress)
                            if (shadowStrength <= 0.002f) return@drawBehind
                            sharedShadowPainter.draw(
                                drawScope = this,
                                rect = frame.artworkRect,
                                cornerRadiusPx = frame.artworkCornerDp.dp.toPx(),
                                blurRadiusPx = 22.dp.toPx() * shadowStrength,
                                offsetYPx = 10.dp.toPx() * shadowStrength,
                                alpha = heroShadowBaseAlpha * shadowStrength * effectiveAlpha,
                            )
                        },
                )

                // Sub-layer C2: Shared morphing Album Cover bridging sourceRect <-> heroRect.
                Box(
                    modifier = Modifier
                        .size(baseSizeDp)
                        .graphicsLayer {
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                                alpha = 0f
                                return@graphicsLayer
                            }
                            val frame = currentFrame()
                            val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                frame.sharedArtworkAlpha * controller.dissolveAlpha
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
                                shape = layerCArtworkCardShape.obtain(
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
                            if (sharedCoverPainter == null) {
                                Modifier.background(colors.artworkPlaceholder)
                            } else {
                                Modifier
                            },
                        )
                        .drawWithContent {
                            drawContent()
                            if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) return@drawWithContent
                            val frame = currentFrame()
                            val effectiveAlpha = if (frame.isSharedArtworkVisible) {
                                frame.sharedArtworkAlpha * controller.dissolveAlpha
                            } else {
                                0f
                            }
                            if (effectiveAlpha <= 0.001f) return@drawWithContent
                            val borderT = JellyPhysics.smoothstep(controller.progress.coerceIn(0f, 1f))
                            val shadowStrength = computeAlbumHeroShadowStrength(controller.progress)
                            val resolvedBorder = lerpColor(sourceBorderColor, heroBorderColor, borderT)
                            val borderAlpha = resolvedBorder.alpha * effectiveAlpha *
                                if (anchor.editorialOverlay != null) shadowStrength else (0.35f + 0.65f * shadowStrength)
                            if (borderAlpha <= 0.001f) return@drawWithContent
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
                            drawRoundRect(
                                color = resolvedBorder.copy(alpha = borderAlpha),
                                topLeft = Offset(clipLeft, clipTop),
                                size = Size(clipW, clipH),
                                cornerRadius = CornerRadius(preScaleCornerPx, preScaleCornerPx),
                                style = Stroke(width = 0.5.dp.toPx() / uScale),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (sharedCoverPainter == null) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.MusicNote),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelTertiary),
                            modifier = Modifier.size(baseSizeDp * 0.42f),
                        )
                    } else {
                        Image(
                            painter = sharedCoverPainter,
                            contentDescription = album.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                // Sub-layer C3: Shared pixel-parity editorial + bottom Gaussian blur overlay
                // (e.g. Home HeroAlbumCard) fading smoothly out on OPENING (0..0.44) and back in on
                // CLOSING (0.44..0) so HeroAlbumCard opens and lands with zero blur flash or pop.
                val editorialOverlay = anchor.editorialOverlay
                if (editorialOverlay != null) {
                    val layerCOverlayCardShape = remember { AnalyticZoomCardShapePingPong() }
                    val overlayWidthDp = with(density) { anchor.boundsInRoot.width.coerceAtLeast(1f).toDp() }
                    val overlayHeightDp = with(density) { anchor.boundsInRoot.height.coerceAtLeast(1f).toDp() }
                    val overlayBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 4, stepPx = 2f)
                    val overlayBottomBlurEffect = remember(overlayBlurPool, density) {
                        overlayBlurPool.getOrNullForRadiusPx(
                            with(density) {
                                (HERO_EDITORIAL_BLUR_RADIUS_DP * HERO_EDITORIAL_BLUR_DOWNSCALE).toPx()
                            },
                        )
                    }
                    val overlayBlurPainter = sharedCoverPainter
                    Box(
                        modifier = Modifier
                            .size(width = overlayWidthDp, height = overlayHeightDp)
                            .graphicsLayer {
                                if (!controller.isSessionActive(sessionId) || isHandingOffToNavPush) {
                                    alpha = 0f
                                    return@graphicsLayer
                                }
                                val frame = currentFrame()
                                val overlayAlpha = if (frame.isSharedArtworkVisible) {
                                    frame.sourceOverlayAlpha * controller.dissolveAlpha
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
                                    shape = layerCOverlayCardShape.obtain(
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
                        if (overlayBottomBlurEffect != null && overlayBlurPainter != null) {
                            HeroAlbumCardBottomBlurBackdrop(
                                painter = overlayBlurPainter,
                                blurEffect = overlayBottomBlurEffect,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        HeroAlbumCardEditorialOverlay(
                            overlay = editorialOverlay,
                            hasBlurBackdrop = overlayBottomBlurEffect != null && overlayBlurPainter != null,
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
                                            change.consume()
                                            controller.updateCoverDrag(
                                                totalDragDeltaPx = totalDelta,
                                                viewportWidthPx = currentViewportWidthPx(),
                                                viewportHeightPx = currentViewportHeightPx(),
                                            )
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
                                    totalDragDeltaPx = totalDelta,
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
                                        change.consume()
                                        controller.updateCoverDrag(
                                            totalDragDeltaPx = totalDelta,
                                            viewportWidthPx = currentViewportWidthPx(),
                                            viewportHeightPx = currentViewportHeightPx(),
                                        )
                                    }
                                }
                            } else if (lockedToZoomDrag) {
                                change.consume()
                                totalDelta = nextDelta
                                velocityTracker.addPosition(change.uptimeMillis, currentRootPos)
                                controller.updateCoverDrag(
                                    totalDragDeltaPx = totalDelta,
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
