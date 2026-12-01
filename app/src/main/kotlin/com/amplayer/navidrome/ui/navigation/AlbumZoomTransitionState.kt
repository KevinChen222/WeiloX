package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.model.Album
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Optional bottom-aligned editorial caption metadata carried by portrait featured cards
 * (such as Home "为你精选" `HeroAlbumCard`) so the zoom transition smoothly cross-fades the
 * card's bottom gradient scrim, genre badge, title, subtitle, and play button instead of
 * hiding them in a single abrupt frame.
 */
@Immutable
data class AlbumZoomEditorialOverlay(
    val genreLabel: String,
    val title: String,
    val subtitle: String,
)

/**
 * Snapshot of the tapped album tile's root-space geometry on Home, Library, or Artist Detail.
 *
 * [boundsInRoot] always holds the full, unclipped artwork rectangle (`positionInRoot + size`) so
 * partially off-screen cards keep their true aspect ratio during open/close. [visibleBoundsInRoot]
 * records the ancestor-clipped visible slice (`coords.boundsInRoot()`) so interior scroll-container
 * clips (e.g. a grid below a pinned top bar) hand off cleanly without flicker.
 */
@Immutable
data class AlbumZoomAnchor(
    val sourceKey: String,
    val boundsInRoot: Rect,
    val cornerRadiusDp: Float = 12f,
    val visibleBoundsInRoot: Rect? = null,
    val editorialOverlay: AlbumZoomEditorialOverlay? = null,
)

/**
 * Zero-recomposition ref holder for a single album card's root-space artwork bounds.
 */
@Stable
class AlbumTileBoundsRef {
    var boundsInRoot: Rect? = null
    var visibleBoundsInRoot: Rect? = null
    internal var rawVisibleBoundsInRoot: Rect? = null
    internal var topOcclusionPxProvider: (() -> Float)? = null

    fun toAnchor(
        sourceKey: String,
        cornerRadiusDp: Float = 12f,
        editorialOverlay: AlbumZoomEditorialOverlay? = null,
    ): AlbumZoomAnchor? {
        val full = boundsInRoot?.takeIf { !it.isEmpty } ?: return null
        val baseVisible = rawVisibleBoundsInRoot ?: visibleBoundsInRoot
        val effectiveVisible = applyTopOcclusionToVisibleRect(
            unclippedBoundsInRoot = full,
            visibleBoundsInRoot = baseVisible,
            topOcclusionBottomPx = topOcclusionPxProvider?.invoke() ?: 0f,
        )
        return AlbumZoomAnchor(
            sourceKey = sourceKey,
            boundsInRoot = full,
            cornerRadiusDp = cornerRadiusDp,
            visibleBoundsInRoot = effectiveVisible,
            editorialOverlay = editorialOverlay,
        )
    }
}

/**
 * Provides the root-space bottom Y coordinate (`px`) of an active pinned sibling top bar
 * (such as `AmPinnedGlassTopBar`) occluding scrolling album cards beneath it.
 */
val LocalAlbumZoomTopOcclusionPx: ProvidableCompositionLocal<() -> Float> =
    compositionLocalOf { { 0f } }

internal fun applyTopOcclusionToVisibleRect(
    unclippedBoundsInRoot: Rect,
    visibleBoundsInRoot: Rect?,
    topOcclusionBottomPx: Float,
): Rect? {
    val sanitizedVisible = visibleBoundsInRoot?.takeIf { !it.isEmpty }
    val base = sanitizedVisible ?: unclippedBoundsInRoot
    if (base.isEmpty || !topOcclusionBottomPx.isFinite() || topOcclusionBottomPx <= 0f) {
        return sanitizedVisible
    }
    val clampedTop = maxOf(base.top, topOcclusionBottomPx)
    if (clampedTop <= base.top + 0.5f || clampedTop >= base.bottom - 1f) {
        return sanitizedVisible
    }
    return base.copy(top = clampedTop)
}

internal fun computeUnclippedBoundsInRoot(
    topLeft: Offset,
    bottomRight: Offset,
): Rect {
    if (
        !topLeft.x.isFinite() || !topLeft.y.isFinite() ||
        !bottomRight.x.isFinite() || !bottomRight.y.isFinite()
    ) {
        return Rect.Zero
    }
    val left = minOf(topLeft.x, bottomRight.x)
    val top = minOf(topLeft.y, bottomRight.y)
    val right = maxOf(topLeft.x, bottomRight.x)
    val bottom = maxOf(topLeft.y, bottomRight.y)
    if (right - left <= 0f || bottom - top <= 0f) return Rect.Zero
    return Rect(left = left, top = top, right = right, bottom = bottom)
}

internal fun LayoutCoordinates.unclippedBoundsInRoot(): Rect {
    val w = size.width.toFloat()
    val h = size.height.toFloat()
    if (w <= 0f || h <= 0f) return Rect.Zero
    return computeUnclippedBoundsInRoot(
        topLeft = localToRoot(Offset.Zero),
        bottomRight = localToRoot(Offset(w, h)),
    )
}

internal fun shouldUseScrolledHeroClose(
    phase: JellyZoomPhase,
    isHeroArtworkComposed: Boolean,
    heroArtworkBounds: Rect?,
    viewportHeightPx: Float,
    visibleTopBoundaryPx: Float,
): Boolean {
    if (phase == JellyZoomPhase.OPENING) return false
    if (!isHeroArtworkComposed) return true
    val hero = heroArtworkBounds?.takeIf { !it.isEmpty } ?: return false
    val topBoundary = if (visibleTopBoundaryPx.isFinite()) visibleTopBoundaryPx.coerceAtLeast(0f) else 0f
    val bottomBoundary = if (viewportHeightPx.isFinite()) viewportHeightPx.coerceAtLeast(1f) else Float.MAX_VALUE
    return hero.top < topBoundary - 1f || hero.bottom > bottomBoundary + 1f
}

/**
 * Provides the active [AlbumZoomController] to Home, Artist Detail, and Album Detail screens
 * without passing extra boilerplate through unrelated intermediate hosts.
 */
val LocalAlbumZoomController: ProvidableCompositionLocal<AlbumZoomController?> =
    compositionLocalOf { null }

/**
 * 120Hz zero-recomposition state controller driving source-tile <-> full-screen Album zoom
 * transitions, interactive 2D cover-area swipe-to-dismiss, and fling-overshoot curved return.
 */
@Stable
class AlbumZoomController(
    private val scope: CoroutineScope,
    internal var timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
) {
    private val progressAnim = Animatable(0f)
    private val offsetXAnim = Animatable(0f)
    private val offsetYAnim = Animatable(0f)

    private var transitionEpoch: Long = 0L
    private var activeJob: Job? = null

    var activeAlbum: Album? by mutableStateOf(null)
        private set

    var activeAnchor: AlbumZoomAnchor? by mutableStateOf(null)
        private set

    /** Live unclipped root-space bounds reported by the active source card's `albumZoomSourceArtwork`. */
    var liveActiveAnchorBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    /** Live ancestor-clipped visible bounds reported by the active source card. */
    var liveActiveAnchorVisibleBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    var phase: JellyZoomPhase by mutableStateOf(JellyZoomPhase.SETTLED)
        private set

    var settledHandoffLatched: Boolean by mutableStateOf(false)
        private set

    /** Live root-space hero artwork rect reported by the hosted [AlbumDetailScreen]. */
    var heroArtworkBoundsInRoot: Rect? by mutableStateOf(null)
        internal set

    /** Monotonically incremented per [open] call so `album_hero` composition tracking resets cleanly. */
    var openSessionId: Long by mutableStateOf(0L)
        private set

    /** True while `AlbumDetailScreen`'s `item(key = "album_hero")` is currently in composition. */
    internal var isHeroArtworkComposed: Boolean = false
        private set

    /** Latched on [dismissWithSpring] when the detail hero cover is scrolled out of or occluded by the top bar. */
    var closingFromScrolledHero: Boolean by mutableStateOf(false)
        private set

    /** Latched on [dismissWithSpring] when back is pressed mid-flight during OPENING for exact C0 reversal. */
    var closingFromMidOpen: Boolean by mutableStateOf(false)
        private set

    /** Exact dragged card rect captured at finger-lift for C0/C1-continuous fling dismiss. */
    var closingOriginRect: Rect? by mutableStateOf(null)
        private set

    /** Exact dragged card corner radius captured at finger-lift for C0-continuous fling dismiss. */
    var closingOriginCornerPx: Float? by mutableStateOf(null)
        private set

    /** Host layout metrics updated in-place by [AlbumZoomTransitionHost] (0 recompositions). */
    internal var hostViewportSize: Size = Size.Zero
    internal var hostOriginInRoot: Offset = Offset.Zero
    internal var screenCornerRadiusPx: Float = 0f
    internal var heroVisibleTopBoundaryPx: Float = 0f

    internal fun setHeroArtworkComposed(composed: Boolean) {
        isHeroArtworkComposed = composed
    }

    val progress: Float
        get() = progressAnim.value

    val offsetPx: Offset
        get() = Offset(offsetXAnim.value, offsetYAnim.value)

    val isActive: Boolean by derivedStateOf {
        activeAlbum != null && activeAnchor != null
    }

    /** True while the zoom card is flying or being dragged (gates heavy nested backdrop blurs). */
    val isTransitioning: Boolean by derivedStateOf {
        isActive && (!settledHandoffLatched || phase != JellyZoomPhase.SETTLED)
    }

    /** True while a closing flight is still visibly mid-air; releases early near settle to avoid touch lockout. */
    val shouldBlockUnderlyingTouchesWhileClosing: Boolean by derivedStateOf {
        JellyZoomTransitionMath.shouldBlockUnderlyingTouches(
            phase = phase,
            rawProgress = progressAnim.value,
            offsetPx = Offset(offsetXAnim.value, offsetYAnim.value),
        )
    }

    /**
     * Source card key whose artwork should stay hidden (`alpha = 0f`) while the zoom overlay owns
     * the shared album cover. Read inside `graphicsLayer` on source cards for 0 recompositions.
     */
    val hiddenSourceKey: String?
        get() = if (isActive) activeAnchor?.sourceKey else null

    /** Returns the latest live unclipped root-space bounds for [anchor], falling back to its open-time snapshot. */
    fun resolvedAnchorBoundsInRoot(anchor: AlbumZoomAnchor): Rect =
        liveActiveAnchorBoundsInRoot?.takeIf { !it.isEmpty } ?: anchor.boundsInRoot

    /** Returns the latest live ancestor-clipped visible bounds for [anchor], if any. */
    fun resolvedAnchorVisibleBoundsInRoot(anchor: AlbumZoomAnchor): Rect? =
        liveActiveAnchorVisibleBoundsInRoot?.takeIf { !it.isEmpty }
            ?: anchor.visibleBoundsInRoot?.takeIf { !it.isEmpty }

    /**
     * Tracks live unclipped & visible root-space bounds reported by `Modifier.albumZoomSourceArtwork`
     * for the active album card so closing always converges onto its true un-squished on-screen
     * geometry. If the user begins scrolling the underlying list during the final micro-tail of
     * `CLOSING`, hands control immediately to the real scrolling card so the cover never freezes.
     */
    internal fun updateLiveSourceBounds(
        sourceKey: String,
        boundsInRoot: Rect,
        visibleBoundsInRoot: Rect? = null,
    ) {
        val current = activeAnchor ?: return
        if (current.sourceKey != sourceKey) return
        if (boundsInRoot.isEmpty || !boundsInRoot.left.isFinite() || !boundsInRoot.top.isFinite()) return

        val sanitizedVisible = visibleBoundsInRoot?.takeIf {
            !it.isEmpty && it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite()
        }
        val prev = liveActiveAnchorBoundsInRoot ?: current.boundsInRoot
        val prevVisible = liveActiveAnchorVisibleBoundsInRoot ?: current.visibleBoundsInRoot
        val fullDelta = maxOf(
            abs(boundsInRoot.left - prev.left),
            abs(boundsInRoot.top - prev.top),
            abs(boundsInRoot.right - prev.right),
            abs(boundsInRoot.bottom - prev.bottom),
        )
        val visibleDelta = when {
            sanitizedVisible == null && prevVisible == null -> 0f
            sanitizedVisible == null || prevVisible == null -> Float.MAX_VALUE
            else -> maxOf(
                abs(sanitizedVisible.left - prevVisible.left),
                abs(sanitizedVisible.top - prevVisible.top),
                abs(sanitizedVisible.right - prevVisible.right),
                abs(sanitizedVisible.bottom - prevVisible.bottom),
            )
        }
        if (maxOf(fullDelta, visibleDelta) < 0.75f) return

        if (fullDelta >= 0.75f && phase == JellyZoomPhase.CLOSING && !shouldBlockUnderlyingTouchesWhileClosing) {
            dismissImmediately()
            return
        }

        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        val intersectsViewport = vw <= 1f || vh <= 1f || (
            boundsInRoot.right > hostOriginInRoot.x &&
                boundsInRoot.left < hostOriginInRoot.x + vw &&
                boundsInRoot.bottom > hostOriginInRoot.y &&
                boundsInRoot.top < hostOriginInRoot.y + vh
            )
        if (intersectsViewport) {
            liveActiveAnchorBoundsInRoot = boundsInRoot
            liveActiveAnchorVisibleBoundsInRoot = sanitizedVisible
        }
    }

    fun open(
        album: Album,
        anchor: AlbumZoomAnchor,
    ) {
        if (anchor.boundsInRoot.isEmpty) return
        val myEpoch = ++transitionEpoch
        activeJob?.cancel()
        openSessionId += 1L
        isHeroArtworkComposed = false
        closingFromScrolledHero = false
        closingFromMidOpen = false
        heroArtworkBoundsInRoot = null
        liveActiveAnchorBoundsInRoot = null
        liveActiveAnchorVisibleBoundsInRoot = null
        closingOriginRect = null
        closingOriginCornerPx = null
        activeAlbum = album
        activeAnchor = anchor
        settledHandoffLatched = false
        phase = JellyZoomPhase.OPENING

        activeJob = scope.launch {
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            // Let AlbumDetailScreen finish initial composition & layout offscreen on Frame 0
            // before starting the 120Hz zoom spring so Frame 0 never stutters.
            withFrameNanos { }
            if (myEpoch != transitionEpoch) return@launch
            val spec = JellyZoomTransitionMath.OpenProfile.toSpringSpec(timeScale)
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = spec,
            ) {
                if (
                    myEpoch == transitionEpoch &&
                    value >= JellyZoomTransitionMath.SETTLED_HANDOFF_PROGRESS &&
                    abs(velocity) <= 0.45f
                ) {
                    settledHandoffLatched = true
                }
            }
            if (myEpoch == transitionEpoch) {
                progressAnim.snapTo(1f)
                settledHandoffLatched = true
                phase = JellyZoomPhase.SETTLED
            }
        }
    }

    /**
     * Normal zoom collapse triggered by top-left `<` back button or system edge-swipe back.
     */
    fun dismissWithSpring() {
        if (!isActive) return
        if (phase == JellyZoomPhase.CLOSING) return
        val myEpoch = ++transitionEpoch
        activeJob?.cancel()
        closingFromMidOpen = phase == JellyZoomPhase.OPENING && progressAnim.value < 0.99f
        closingFromScrolledHero = shouldUseScrolledHeroClose(
            phase = phase,
            isHeroArtworkComposed = isHeroArtworkComposed,
            heroArtworkBounds = heroArtworkBoundsInRoot,
            viewportHeightPx = hostViewportSize.height,
            visibleTopBoundaryPx = heroVisibleTopBoundaryPx,
        )
        closingOriginRect = null
        closingOriginCornerPx = null
        settledHandoffLatched = false
        phase = JellyZoomPhase.CLOSING

        activeJob = scope.launch {
            runClosingSpringsWithEarlySettle(
                myEpoch = myEpoch,
                initialVelocity = Offset.Zero,
            )
        }
    }

    fun beginCoverDrag() {
        if (!isActive) return
        transitionEpoch += 1
        activeJob?.cancel()
        activeJob = null
        closingFromScrolledHero = false
        closingFromMidOpen = false
        closingOriginRect = null
        closingOriginCornerPx = null
        settledHandoffLatched = false
        phase = JellyZoomPhase.DRAGGING
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.stop()
            offsetXAnim.stop()
            offsetYAnim.stop()
        }
    }

    fun updateCoverDrag(
        totalDragDeltaPx: Offset,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ) {
        if (!isActive || phase != JellyZoomPhase.DRAGGING) return
        val drag = JellyZoomTransitionMath.computeInteractiveDrag(
            dragDeltaPx = totalDragDeltaPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
        )
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(drag.progress)
            offsetXAnim.snapTo(drag.offsetPx.x)
            offsetYAnim.snapTo(drag.offsetPx.y)
        }
    }

    fun endCoverDrag(
        totalDragDeltaPx: Offset,
        velocityPxPerSec: Offset,
        densityPxPerDp: Float,
    ) {
        if (!isActive) return
        val myEpoch = ++transitionEpoch
        activeJob?.cancel()
        val shouldDismiss = JellyZoomTransitionMath.shouldCommitDismiss(
            dragDeltaPx = totalDragDeltaPx,
            velocityPxPerSec = velocityPxPerSec,
            densityPxPerDp = densityPxPerDp,
        )
        if (shouldDismiss) {
            val anchor = activeAnchor
            val fullW = hostViewportSize.width.coerceAtLeast(1f)
            val fullH = hostViewportSize.height.coerceAtLeast(1f)
            val dp = densityPxPerDp.coerceAtLeast(1f)
            val clampedVel = JellyZoomTransitionMath.clampFlingVelocity(
                velocityPxPerSec = velocityPxPerSec,
                densityPxPerDp = densityPxPerDp,
            )

            // Snapshot the exact live DRAGGING container rect & corner radius so switching from
            // DRAGGING -> CLOSING has 0.000px position/size jump and 100% C1 velocity continuity.
            val currentP = progressAnim.value.coerceIn(0f, 1f)
            val currentOffset = Offset(offsetXAnim.value, offsetYAnim.value)
            val sourceInHost = anchor?.let {
                val liveBounds = resolvedAnchorBoundsInRoot(it)
                Rect(
                    left = liveBounds.left - hostOriginInRoot.x,
                    top = liveBounds.top - hostOriginInRoot.y,
                    right = liveBounds.right - hostOriginInRoot.x,
                    bottom = liveBounds.bottom - hostOriginInRoot.y,
                )
            }
            val startOffsetX: Float
            val startOffsetY: Float
            if (anchor != null && sourceInHost != null && hostViewportSize.width > 1f && hostViewportSize.height > 1f) {
                val fullRect = Rect(0f, 0f, fullW, fullH)
                val heroRect = heroArtworkBoundsInRoot?.takeIf { !it.isEmpty } ?: fullRect
                val releaseFrame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = currentP,
                    offsetPx = currentOffset,
                    phase = JellyZoomPhase.DRAGGING,
                    sourceArtworkRect = sourceInHost,
                    fullViewportRect = fullRect,
                    targetHeroArtworkRect = heroRect,
                    sourceCornerDp = anchor.cornerRadiusDp,
                    screenCornerRadiusPx = screenCornerRadiusPx.takeIf { it > 0f } ?: (36f * dp),
                    densityPxPerDp = dp,
                    settledHandoffLatched = false,
                )
                closingOriginRect = releaseFrame.containerRect
                closingOriginCornerPx = releaseFrame.containerCornerRadiusPx
                startOffsetX = releaseFrame.containerRect.center.x - sourceInHost.center.x
                startOffsetY = releaseFrame.containerRect.center.y - sourceInHost.center.y
            } else {
                closingOriginRect = null
                closingOriginCornerPx = null
                startOffsetX = currentOffset.x
                startOffsetY = currentOffset.y
            }

            closingFromScrolledHero = false
            closingFromMidOpen = false
            settledHandoffLatched = false
            phase = JellyZoomPhase.CLOSING
            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                if (closingOriginRect != null) {
                    progressAnim.snapTo(1f)
                    offsetXAnim.snapTo(startOffsetX)
                    offsetYAnim.snapTo(startOffsetY)
                }
                runClosingSpringsWithEarlySettle(
                    myEpoch = myEpoch,
                    initialVelocity = clampedVel,
                )
            }
        } else {
            // Stay in drag-geometry CANCELING phase so releasing a short drag never pops size/position.
            closingOriginRect = null
            closingOriginCornerPx = null
            phase = JellyZoomPhase.CANCELING
            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val cancelSpec = JellyZoomTransitionMath.CancelReturnProfile.toSpringSpec(timeScale)
                coroutineScope {
                    launch { progressAnim.animateTo(1f, animationSpec = cancelSpec) }
                    launch { offsetXAnim.animateTo(0f, animationSpec = cancelSpec) }
                    launch { offsetYAnim.animateTo(0f, animationSpec = cancelSpec) }
                }
                if (myEpoch == transitionEpoch) {
                    progressAnim.snapTo(1f)
                    offsetXAnim.snapTo(0f)
                    offsetYAnim.snapTo(0f)
                    settledHandoffLatched = true
                    phase = JellyZoomPhase.SETTLED
                }
            }
        }
    }

    /**
     * Immediately clears the zoom overlay (e.g., tab switch, server switch, or navigating deeper
     * to an Artist / Go-To target).
     */
    fun dismissImmediately() {
        transitionEpoch += 1
        activeJob?.cancel()
        activeJob = null
        clearState()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
        }
    }

    private suspend fun runClosingSpringsWithEarlySettle(
        myEpoch: Long,
        initialVelocity: Offset,
    ) {
        val closeSpec = JellyZoomTransitionMath.CloseProfile.toSpringSpec(timeScale)
        val offsetSpec = JellyZoomTransitionMath.FlingReturnOffsetProfile.toSpringSpec(timeScale)
        var settledEarly = false

        coroutineScope {
            val closeGroupJob = launch {
                fun checkEarlySettle() {
                    if (
                        !settledEarly &&
                        myEpoch == transitionEpoch &&
                        JellyZoomTransitionMath.isCloseVisuallySettled(
                            rawProgress = progressAnim.value,
                            offsetPx = Offset(offsetXAnim.value, offsetYAnim.value),
                        )
                    ) {
                        settledEarly = true
                        clearState()
                        this@launch.cancel()
                    }
                }

                launch {
                    progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = closeSpec,
                    ) {
                        checkEarlySettle()
                    }
                }
                launch {
                    offsetXAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = offsetSpec,
                        initialVelocity = initialVelocity.x,
                    ) {
                        checkEarlySettle()
                    }
                }
                launch {
                    offsetYAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = offsetSpec,
                        initialVelocity = initialVelocity.y,
                    ) {
                        checkEarlySettle()
                    }
                }
            }
            closeGroupJob.join()
        }

        if (myEpoch == transitionEpoch) {
            if (!settledEarly) {
                clearState()
            }
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
        }
    }

    private fun clearState() {
        activeAlbum = null
        activeAnchor = null
        liveActiveAnchorBoundsInRoot = null
        liveActiveAnchorVisibleBoundsInRoot = null
        heroArtworkBoundsInRoot = null
        isHeroArtworkComposed = false
        closingFromScrolledHero = false
        closingFromMidOpen = false
        closingOriginRect = null
        closingOriginCornerPx = null
        settledHandoffLatched = false
        phase = JellyZoomPhase.SETTLED
    }
}

@Composable
fun rememberAlbumZoomController(): AlbumZoomController {
    val scope = rememberCoroutineScope()
    val timeScale = LocalJellyTimeScale.current
    return remember(scope) {
        AlbumZoomController(
            scope = scope,
            timeScale = timeScale,
        )
    }.also {
        it.timeScale = timeScale
    }
}

/**
 * Tracks a Home / Library / Artist album card's unclipped root-space artwork bounds (plus its
 * ancestor-clipped visible rect) in [boundsRef] and hides ONLY the artwork (`alpha = 0f` in GPU
 * draw phase, zero recompositions) while [LocalAlbumZoomController] owns the shared zoom transition
 * for [sourceKey].
 */
fun Modifier.albumZoomSourceArtwork(
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
): Modifier = composed {
    val zoomController = LocalAlbumZoomController.current
    val topOcclusionProvider = LocalAlbumZoomTopOcclusionPx.current
    boundsRef.topOcclusionPxProvider = topOcclusionProvider
    this
        .onGloballyPositioned { coords ->
            if (coords.isAttached) {
                val unclipped = coords.unclippedBoundsInRoot()
                val rawVisible = coords.boundsInRoot().takeIf { !it.isEmpty }
                if (!unclipped.isEmpty) {
                    val effectiveVisible = applyTopOcclusionToVisibleRect(
                        unclippedBoundsInRoot = unclipped,
                        visibleBoundsInRoot = rawVisible,
                        topOcclusionBottomPx = topOcclusionProvider(),
                    )
                    boundsRef.boundsInRoot = unclipped
                    boundsRef.rawVisibleBoundsInRoot = rawVisible
                    boundsRef.visibleBoundsInRoot = effectiveVisible
                    zoomController?.updateLiveSourceBounds(
                        sourceKey = sourceKey,
                        boundsInRoot = unclipped,
                        visibleBoundsInRoot = effectiveVisible,
                    )
                }
            }
        }
        .graphicsLayer {
            alpha = if (zoomController?.hiddenSourceKey == sourceKey) 0f else 1f
        }
}
