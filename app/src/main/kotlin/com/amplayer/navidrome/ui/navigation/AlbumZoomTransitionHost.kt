package com.amplayer.navidrome.ui.navigation

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.ui.HeroAlbumCardEditorialOverlay
import com.amplayer.navidrome.ui.rememberAmbientArtwork
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Hardware analytic rounded-rectangle clip (`Outline.Rounded`) for the zooming album card.
 * Avoids per-frame `ContinuousRoundedRectangle` Path allocation and stencil masks for 120Hz low heat.
 */
@Immutable
private class AnalyticZoomCardShape(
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
        val r = cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
        return if (r <= 0.5f) {
            Outline.Rectangle(Rect(rect.left, rect.top, rect.left + w, rect.top + h))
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

/**
 * Hardware analytic rectangular clip for smooth interior scroll-container handoff
 * (e.g., an album card partially tucked under a pinned top bar inside `LazyVerticalGrid`).
 */
@Immutable
private class AnalyticViewportClipShape(
    private val rect: Rect,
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

private class ZoomFrameMemo {
    private var lastP: Float = Float.NaN
    private var lastOffset: Offset = Offset.Unspecified
    private var lastPhase: JellyZoomPhase? = null
    private var lastLatched: Boolean = false
    private var lastSource: Rect? = null
    private var lastSourceVisible: Rect? = null
    private var lastHero: Rect? = null
    private var lastFull: Rect? = null
    private var lastClosingOrigin: Rect? = null
    private var lastClosingCorner: Float? = null
    private var lastClosingFromScrolledHero: Boolean = false
    private var lastClosingFromMidOpen: Boolean = false
    private var cached: JellyZoomFrame? = null

    fun getOrCompute(
        p: Float,
        offset: Offset,
        phase: JellyZoomPhase,
        latched: Boolean,
        source: Rect,
        sourceVisible: Rect?,
        hero: Rect,
        full: Rect,
        closingOrigin: Rect?,
        closingCorner: Float?,
        closingFromScrolledHero: Boolean,
        closingFromMidOpen: Boolean,
        compute: () -> JellyZoomFrame,
    ): JellyZoomFrame {
        val prev = cached
        if (
            prev != null &&
            p == lastP &&
            offset == lastOffset &&
            phase == lastPhase &&
            latched == lastLatched &&
            source == lastSource &&
            sourceVisible == lastSourceVisible &&
            hero == lastHero &&
            full == lastFull &&
            closingOrigin == lastClosingOrigin &&
            closingCorner == lastClosingCorner &&
            closingFromScrolledHero == lastClosingFromScrolledHero &&
            closingFromMidOpen == lastClosingFromMidOpen
        ) {
            return prev
        }
        val next = compute()
        lastP = p
        lastOffset = offset
        lastPhase = phase
        lastLatched = latched
        lastSource = source
        lastSourceVisible = sourceVisible
        lastHero = hero
        lastFull = full
        lastClosingOrigin = closingOrigin
        lastClosingCorner = closingCorner
        lastClosingFromScrolledHero = closingFromScrolledHero
        lastClosingFromMidOpen = closingFromMidOpen
        cached = next
        return next
    }
}

/**
 * Overlay host mounted inside Layer 0 (`SignedInBrowseHost`, directly beneath `AppShellBottomDockHost`)
 * so the Bottom Tab Bar & MiniPlayer remain on top while Album Detail blooms out of the tapped
 * Home / Artist album card and contracts back into it on cover-swipe, fling-return, or back navigation.
 */
@Composable
internal fun AlbumZoomTransitionHost(
    controller: AlbumZoomController,
    modifier: Modifier = Modifier,
    content: @Composable (
        album: Album,
        isZoomTransitioning: Boolean,
        hideHeroArtworkProvider: () -> Boolean,
        topChromeAlphaProvider: () -> Float,
        onHeroArtworkBoundsChanged: (Rect) -> Unit,
    ) -> Unit,
) {
    val album = controller.activeAlbum
    val anchor = controller.activeAnchor
    if (album == null || anchor == null) return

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

    val zoomAmbient = rememberAmbientArtwork(
        serverId = album.serverId,
        coverArtId = album.coverArtId,
        isOledMode = colors.isOled,
        isDarkTheme = colors.isDark,
        prewarmFluidTexture = false,
    )

    val coverArtId = album.coverArtId
    val placeholderRequest = remember(context, album.serverId, coverArtId) {
        coverArtId?.let { id ->
            val memCache = SingletonImageLoader.get(context).memoryCache
            val gridReq = SubsonicCoverRequest(album.serverId, id, CoverArtTier.GRID_400)
            val detailReq = SubsonicCoverRequest(album.serverId, id, CoverArtTier.DETAIL_640)
            val chosen = if (memCache?.get(MemoryCache.Key(detailReq.stableCacheKey)) != null) {
                detailReq
            } else {
                gridReq
            }
            chosen.toCoilImageRequest(context = context, crossfadeMillis = 0)
        }
    }
    val detailRequest = remember(context, album.serverId, coverArtId) {
        coverArtId?.let { id ->
            val gridKey = SubsonicCoverRequest(album.serverId, id, CoverArtTier.GRID_400).stableCacheKey
            SubsonicCoverRequest(album.serverId, id, CoverArtTier.DETAIL_640)
                .toCoilImageRequest(context = context, crossfadeMillis = 0)
                .newBuilder()
                .placeholderMemoryCacheKey(gridKey)
                .build()
        }
    }

    var hostOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    val frameMemo = remember { ZoomFrameMemo() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    hostOriginInRoot = coords.positionInRoot()
                }
            },
    ) {
        val fullW = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val fullH = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
        val fullRect = Rect(0f, 0f, fullW, fullH)
        val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
        // Matches AlbumDetailScreen's floating top controls: statusBars + 6dp offset + 44dp height = 50dp.
        val heroVisibleTopBoundaryPx = statusBarTopPx + with(density) { 50.dp.toPx() }

        SideEffect {
            controller.hostViewportSize = Size(fullW, fullH)
            controller.hostOriginInRoot = hostOriginInRoot
            controller.screenCornerRadiusPx = screenCornerRadiusPx
            controller.heroVisibleTopBoundaryPx = heroVisibleTopBoundaryPx
        }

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
        val measuredHeroRect = controller.heroArtworkBoundsInRoot?.takeIf { !it.isEmpty }
            ?: defaultHeroRect

        fun currentFrame(): JellyZoomFrame {
            // Read live unclipped & visible anchor bounds inside draw/layer phase for
            // zero-recomposition tracking if the underlying list shifts during open/close.
            val liveAnchorBounds = controller.resolvedAnchorBoundsInRoot(anchor)
            val liveSourceRect = Rect(
                left = liveAnchorBounds.left - hostOriginInRoot.x,
                top = liveAnchorBounds.top - hostOriginInRoot.y,
                right = liveAnchorBounds.right - hostOriginInRoot.x,
                bottom = liveAnchorBounds.bottom - hostOriginInRoot.y,
            )
            val liveSourceVisibleRect = controller.resolvedAnchorVisibleBoundsInRoot(anchor)?.let { visible ->
                Rect(
                    left = visible.left - hostOriginInRoot.x,
                    top = visible.top - hostOriginInRoot.y,
                    right = visible.right - hostOriginInRoot.x,
                    bottom = visible.bottom - hostOriginInRoot.y,
                )
            }
            return frameMemo.getOrCompute(
                p = controller.progress,
                offset = controller.offsetPx,
                phase = controller.phase,
                latched = controller.settledHandoffLatched,
                source = liveSourceRect,
                sourceVisible = liveSourceVisibleRect,
                hero = measuredHeroRect,
                full = fullRect,
                closingOrigin = controller.closingOriginRect,
                closingCorner = controller.closingOriginCornerPx,
                closingFromScrolledHero = controller.closingFromScrolledHero,
                closingFromMidOpen = controller.closingFromMidOpen,
            ) {
                JellyZoomTransitionMath.computeFrame(
                    rawProgress = controller.progress,
                    offsetPx = controller.offsetPx,
                    phase = controller.phase,
                    sourceArtworkRect = liveSourceRect,
                    fullViewportRect = fullRect,
                    targetHeroArtworkRect = measuredHeroRect,
                    sourceCornerDp = anchor.cornerRadiusDp,
                    screenCornerRadiusPx = screenCornerRadiusPx,
                    densityPxPerDp = density.density,
                    settledHandoffLatched = controller.settledHandoffLatched,
                    closingOriginRect = controller.closingOriginRect,
                    closingOriginCornerPx = controller.closingOriginCornerPx,
                    sourceVisibleRect = liveSourceVisibleRect,
                    closingFromScrolledHero = controller.closingFromScrolledHero,
                    closingFromMidOpen = controller.closingFromMidOpen,
                )
            }
        }

        // Layer 1: Subtle backdrop dim scrim over the stationary underlying Home / Artist screen
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = currentFrame().backdropScrimAlpha
                }
                .background(Color.Black),
        )

        // Block stray taps from hitting underlying Home/Artist cards while mid-air closing,
        // releasing early during the final sub-pixel settle for zero touch lockout.
        val closingPointerGuard = if (controller.shouldBlockUnderlyingTouchesWhileClosing) {
            Modifier.pointerInput(Unit) {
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

        // Outer rectangular viewport clip for smooth handoff with inner scrollable containers
        // (active only near p = 0 when the source tile was partially clipped inside the viewport).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val clipRect = currentFrame().viewportClipRect
                    if (clipRect != null) {
                        shape = AnalyticViewportClipShape(clipRect)
                        clip = true
                    } else {
                        clip = false
                    }
                },
        ) {
        // Layer 2: Hardware analytic rounded-rect clipped zooming card container
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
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
                .then(closingPointerGuard),
        ) {
            // Seamless full-bleed album gradient backing so the zooming card never reveals a dark
            // gap below the uniformly scaled AlbumDetailScreen during mid-flight aspect morphing.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val frame = currentFrame()
                        alpha = if (frame.clipContainer) frame.cardBackgroundAlpha else 0f
                    },
            ) {
                AmImmersiveColorBackdrop(
                    palette = zoomAmbient.palette,
                    isDarkTheme = colors.isDark,
                    isOledMode = colors.isOled,
                    modifier = Modifier.fillMaxSize(),
                ) {}
            }

            // Hosted AlbumDetailScreen scaled uniformly anchored to top-center of containerRect
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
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
                    },
            ) {
                content(
                    album,
                    controller.isTransitioning,
                    { !currentFrame().isHeroArtworkVisible },
                    { currentFrame().topChromeAlpha },
                    { localRect ->
                        // localRect is measured in AlbumDetailScreen's untransformed local space
                        // (identical to this fillMaxSize host), so it is exact even on Frame 0.
                        if (!localRect.isEmpty && controller.heroArtworkBoundsInRoot != localRect) {
                            controller.heroArtworkBoundsInRoot = localRect
                        }
                    },
                )
            }

            // Layer 3: Shared morphing Album Cover bridging sourceRect <-> heroRect.
            // Uniform scale + centered analytic rounded-rect clip keeps portrait sources (such as
            // Home "为你精选" 272×320dp cards) 1:1 center-cropped with zero aspect-ratio stretch.
            // Match exact source card border (none on HeroAlbumCard; artworkBorder on square tiles)
            // and blend smoothly into hero border so final handoff has zero outline flash.
            val baseSizeDp = with(density) { measuredHeroRect.width.coerceAtLeast(1f).toDp() }
            val sourceBorderColor = if (anchor.editorialOverlay != null) {
                Color.Transparent
            } else {
                colors.artworkBorder
            }
            val heroBorderColor = if (zoomAmbient.palette.albumBackdrop?.isLightBackdrop == true) {
                Color.Black.copy(alpha = 0.05f)
            } else {
                Color.White.copy(alpha = 0.10f)
            }
            Box(
                modifier = Modifier
                    .size(baseSizeDp)
                    .graphicsLayer {
                        val frame = currentFrame()
                        val effectiveAlpha = if (frame.isSharedArtworkVisible) frame.sharedArtworkAlpha else 0f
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
                                rect = Rect(
                                    left = clipLeft,
                                    top = clipTop,
                                    right = clipLeft + clipW,
                                    bottom = clipTop + clipH,
                                ),
                                cornerRadiusPx = preScaleCornerPx,
                            )
                            clip = true
                            alpha = effectiveAlpha
                        }
                    }
                    .background(colors.artworkPlaceholder)
                    .drawWithContent {
                        drawContent()
                        val frame = currentFrame()
                        val effectiveAlpha = if (frame.isSharedArtworkVisible) frame.sharedArtworkAlpha else 0f
                        if (effectiveAlpha <= 0.001f) return@drawWithContent
                        val borderT = JellyPhysics.smoothstep(controller.progress.coerceIn(0f, 1f))
                        val resolvedBorder = lerpColor(sourceBorderColor, heroBorderColor, borderT)
                        if (resolvedBorder.alpha <= 0.001f) return@drawWithContent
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
                            color = resolvedBorder.copy(alpha = resolvedBorder.alpha * effectiveAlpha),
                            topLeft = Offset(clipLeft, clipTop),
                            size = Size(clipW, clipH),
                            cornerRadius = CornerRadius(preScaleCornerPx, preScaleCornerPx),
                            style = Stroke(width = 1.dp.toPx() / uScale),
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(baseSizeDp * 0.42f),
                )
                if (placeholderRequest != null) {
                    AsyncImage(
                        model = placeholderRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (detailRequest != null) {
                    AsyncImage(
                        model = detailRequest,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Layer 3b: Optional pixel-parity editorial overlay (e.g. Home "为你精选" HeroAlbumCard)
            // laid out at the source card's exact unscaled dp dimensions so Frame 0 has zero font
            // scale jump or line-wrap reflow, smoothly fading out on open and back in on landing.
            val editorialOverlay = anchor.editorialOverlay
            if (editorialOverlay != null) {
                val overlayWidthDp = with(density) { anchor.boundsInRoot.width.coerceAtLeast(1f).toDp() }
                val overlayHeightDp = with(density) { anchor.boundsInRoot.height.coerceAtLeast(1f).toDp() }
                Box(
                    modifier = Modifier
                        .size(width = overlayWidthDp, height = overlayHeightDp)
                        .graphicsLayer {
                            val frame = currentFrame()
                            val overlayAlpha = if (frame.isSharedArtworkVisible) frame.sourceOverlayAlpha else 0f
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
                                    rect = Rect(
                                        left = 0f,
                                        top = clipTop,
                                        right = boxW,
                                        bottom = boxH,
                                    ),
                                    cornerRadiusPx = preScaleCornerPx,
                                )
                                clip = true
                                alpha = overlayAlpha
                            }
                        },
                ) {
                    HeroAlbumCardEditorialOverlay(
                        overlay = editorialOverlay,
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
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!controller.isActive || controller.phase == JellyZoomPhase.CLOSING) {
                        return@awaitEachGesture
                    }
                    val pointerId = down.id
                    val startRootPos = coordsHolder.coords?.takeIf { it.isAttached }?.localToRoot(down.position)
                        ?: down.position
                    var totalDelta = Offset.Zero
                    var lockedToZoomDrag = false
                    var yieldedToScroll = false
                    val velocityTracker = VelocityTracker()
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
                                        !currentIsAtListTop()
                                    if (isPureUpwardScroll || isDownwardWhileScrolled) {
                                        yieldedToScroll = true
                                    } else {
                                        lockedToZoomDrag = true
                                        change.consume()
                                        controller.beginCoverDrag()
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
                                totalDragDeltaPx = totalDelta,
                                velocityPxPerSec = Offset.Zero,
                                densityPxPerDp = densityPx,
                            )
                        }
                    }
                }
            }
    }
}
