package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import kotlin.math.hypot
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

private fun rectMaxDelta(a: Rect, b: Rect): Float = maxOf(
    abs(a.left - b.left),
    abs(a.top - b.top),
    abs(a.right - b.right),
    abs(a.bottom - b.bottom),
)

private fun optionalRectMaxDelta(a: Rect?, b: Rect?): Float = when {
    a == null && b == null -> 0f
    a == null || b == null -> Float.MAX_VALUE
    else -> rectMaxDelta(a, b)
}

/**
 * Provides the active [AlbumZoomController] to Home, Artist Detail, and Album Detail screens
 * without passing extra boilerplate through unrelated intermediate hosts.
 */
val LocalAlbumZoomController: ProvidableCompositionLocal<AlbumZoomController?> =
    compositionLocalOf { null }

/**
 * 120Hz zero-recomposition state controller driving source-tile <-> full-screen Album zoom
 * transitions, interactive 2D cover-area swipe-to-dismiss, fling-overshoot curved return,
 * interruptible closing (instant scrolling & opening another/same album mid-close), and
 * zero-flash parallax push handoff when navigating from a zoomed album to an artist page.
 */
@Stable
class AlbumZoomController(
    private val scope: CoroutineScope,
    internal var timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    private val awaitNextFrame: suspend () -> Unit = { withFrameNanos { } },
) {
    private val progressAnim = Animatable(0f)
    private val offsetXAnim = Animatable(0f)
    private val offsetYAnim = Animatable(0f)
    private val dissolveAlphaAnim = Animatable(1f)

    private var transitionEpoch by mutableLongStateOf(0L)
    private var activeAnimationEpoch by mutableLongStateOf(0L)
    private var pendingInitialProgress: Float = 0f
    private var pendingInitialOffset: Offset = Offset.Zero
    private var activeJob: Job? = null
    private var dissolveJob: Job? = null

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

    /** Monotonically incremented per fresh [open] session so hosted detail/image slots reset cleanly. */
    var openSessionId: Long by mutableLongStateOf(0L)
        private set

    /** True while `AlbumDetailScreen`'s `item(key = "album_hero")` is currently in composition. */
    internal var isHeroArtworkComposed: Boolean = false
        private set

    /** Tracks whether the source album card in Layer 0 is still mounted (false once recycled). */
    internal var isSourceArtworkComposed: Boolean = true
        private set

    /** Latched on [dismissWithSpring] when the detail hero cover is scrolled out of or occluded by the top bar. */
    var closingFromScrolledHero: Boolean by mutableStateOf(false)
        private set

    /** Latched on [dismissWithSpring] when back is pressed mid-flight during OPENING for exact C0 reversal. */
    var closingFromMidOpen: Boolean by mutableStateOf(false)
        private set

    /** Latched on [open] when re-opening the same album mid-flight during a tight normal close. */
    var reversingFromTightClose: Boolean by mutableStateOf(false)
        private set

    /** True while a closing flight is dissolving smoothly because its source card scrolled off-screen or recycled. */
    var isOffscreenDissolving: Boolean by mutableStateOf(false)
        private set

    /** Exact dragged card rect captured at finger-lift for C0/C1-continuous fling dismiss. */
    var closingOriginRect: Rect? by mutableStateOf(null)
        private set

    /** Exact dragged card corner radius captured at finger-lift for C0-continuous fling dismiss. */
    var closingOriginCornerPx: Float? by mutableStateOf(null)
        private set

    /**
     * Non-null while this live settled zoomed album is serving as the outgoing parallax sheet
     * underneath an incoming `IosParallaxNavHost` PUSH transition (e.g. zoomed Album -> Artist).
     */
    var navPushHandoffTargetEntryId: Long? by mutableStateOf(null)
        private set

    /** Live 120Hz progress provider wired by [IosParallaxNavHost] for parallax push handoff. */
    internal var navPushProgressProvider: (() -> Float)? by mutableStateOf(null)

    /** Host layout metrics updated in-place by [AlbumZoomTransitionHost] (0 recompositions). */
    internal var hostViewportSize: Size = Size.Zero
    internal var hostOriginInRoot: Offset = Offset.Zero
    internal var screenCornerRadiusPx: Float = 0f
    internal var heroVisibleTopBoundaryPx: Float = 0f

    internal fun setHeroArtworkComposed(composed: Boolean) {
        isHeroArtworkComposed = composed
    }

    internal fun onSourceArtworkComposed(sourceKey: String) {
        if (activeAnchor?.sourceKey == sourceKey) {
            isSourceArtworkComposed = true
        }
    }

    internal fun onSourceArtworkDisposed(sourceKey: String) {
        val current = activeAnchor ?: return
        if (current.sourceKey != sourceKey) return
        isSourceArtworkComposed = false
        if (phase == JellyZoomPhase.CLOSING) {
            beginOffscreenDissolve()
        }
    }

    val progress: Float
        get() = if (activeAnimationEpoch == transitionEpoch) {
            progressAnim.value
        } else {
            pendingInitialProgress
        }

    val offsetPx: Offset
        get() = if (activeAnimationEpoch == transitionEpoch) {
            Offset(offsetXAnim.value, offsetYAnim.value)
        } else {
            pendingInitialOffset
        }

    val dissolveAlpha: Float
        get() = if (isOffscreenDissolving) dissolveAlphaAnim.value.coerceIn(0f, 1f) else 1f

    val isActive: Boolean by derivedStateOf {
        activeAlbum != null && activeAnchor != null
    }

    val isHandingOffToNavPush: Boolean by derivedStateOf {
        isActive && navPushHandoffTargetEntryId != null
    }

    /** True while Back should dismiss this zoomed album rather than popping the underlying nav stack. */
    val isBlockingBackNavigation: Boolean by derivedStateOf {
        isActive && phase != JellyZoomPhase.CLOSING && navPushHandoffTargetEntryId == null
    }

    /** True while the zoom card is flying or being dragged (gates heavy nested backdrop blurs). */
    val isTransitioning: Boolean by derivedStateOf {
        isActive &&
            navPushHandoffTargetEntryId == null &&
            (!settledHandoffLatched || phase != JellyZoomPhase.SETTLED)
    }

    /**
     * True during the early portion of `CLOSING` while `detailContentAlpha > 0f`. Once false,
     * the hosted `AlbumDetailScreen` unmounts cleanly with zero visual pop while the shared cover
     * finishes shrinking into its slot.
     */
    val isClosingDetailFadeActive: Boolean by derivedStateOf {
        isActive &&
            phase == JellyZoomPhase.CLOSING &&
            !isOffscreenDissolving &&
            JellyZoomTransitionMath.isClosingDetailContentVisible(
                rawProgress = progress,
                hasClosingOriginRect = closingOriginRect != null,
                closingFromScrolledHero = closingFromScrolledHero,
                closingFromMidOpen = closingFromMidOpen,
            )
    }

    /**
     * Closing overlay is non-blocking from Frame 0 so Layer 0 underneath stays immediately
     * scrollable and clickable before the shrink animation completes.
     */
    val shouldBlockUnderlyingTouchesWhileClosing: Boolean
        get() = false

    /**
     * Source card key whose artwork should stay hidden (`alpha = 0f`) while the zoom overlay owns
     * the shared album cover. Read inside `graphicsLayer` on source cards for 0 recompositions.
     */
    val hiddenSourceKey: String?
        get() = if (isActive && !isOffscreenDissolving && navPushHandoffTargetEntryId == null) {
            activeAnchor?.sourceKey
        } else {
            null
        }

    /**
     * Draw-phase atomic guard checked inside [AlbumZoomTransitionHost] `graphicsLayer` blocks so
     * clearing or superseding a session hides stale overlay layers in the exact same draw frame
     * that [hiddenSourceKey] releases the source card.
     */
    fun isSessionActive(sessionId: Long): Boolean =
        isActive && openSessionId == sessionId

    fun readNavPushProgress(): Float =
        if (isHandingOffToNavPush) {
            navPushProgressProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
        } else {
            0f
        }

    /** Returns the latest live unclipped root-space bounds for [anchor], falling back to its open-time snapshot. */
    fun resolvedAnchorBoundsInRoot(anchor: AlbumZoomAnchor): Rect =
        liveActiveAnchorBoundsInRoot?.takeIf { !it.isEmpty } ?: anchor.boundsInRoot

    /** Returns the latest live ancestor-clipped visible bounds for [anchor], if any. */
    fun resolvedAnchorVisibleBoundsInRoot(anchor: AlbumZoomAnchor): Rect? =
        liveActiveAnchorVisibleBoundsInRoot?.takeIf { !it.isEmpty }
            ?: anchor.visibleBoundsInRoot?.takeIf { !it.isEmpty }

    /**
     * Tracks live unclipped & visible root-space bounds reported by `Modifier.albumZoomSourceArtwork`
     * for the active album card so closing always converges seamlessly onto its live moving slot
     * even while the user scrolls Layer 0 underneath. If the card scrolls completely out of the
     * viewport during `CLOSING`, transitions smoothly into an off-edge dissolve instead of freezing
     * over a different card.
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
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        val hasViewport = vw > 1f && vh > 1f
        val intersectsViewport = !hasViewport || (
            boundsInRoot.right > hostOriginInRoot.x + 1f &&
                boundsInRoot.left < hostOriginInRoot.x + vw - 1f &&
                boundsInRoot.bottom > hostOriginInRoot.y + 1f &&
                boundsInRoot.top < hostOriginInRoot.y + vh - 1f
            )

        if (phase == JellyZoomPhase.CLOSING) {
            val prev = liveActiveAnchorBoundsInRoot ?: current.boundsInRoot
            val prevVisible = liveActiveAnchorVisibleBoundsInRoot ?: current.visibleBoundsInRoot
            val effectiveVisible = if (intersectsViewport) sanitizedVisible else null
            if (rectMaxDelta(boundsInRoot, prev) >= 0.5f || optionalRectMaxDelta(effectiveVisible, prevVisible) >= 0.5f) {
                liveActiveAnchorBoundsInRoot = boundsInRoot
                liveActiveAnchorVisibleBoundsInRoot = effectiveVisible
            }
            if (!intersectsViewport) {
                beginOffscreenDissolve()
                return
            }
            if (isOffscreenDissolving) {
                // Source card scrolled back into viewport while dissolving -> hand off immediately
                // to the live visible card so duplicate covers never coexist.
                dismissImmediately()
            }
            return
        }

        val prev = liveActiveAnchorBoundsInRoot ?: current.boundsInRoot
        val prevVisible = liveActiveAnchorVisibleBoundsInRoot ?: current.visibleBoundsInRoot
        if (maxOf(rectMaxDelta(boundsInRoot, prev), optionalRectMaxDelta(sanitizedVisible, prevVisible)) < 0.75f) {
            return
        }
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
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val detailStillMounted = isClosingDetailFadeActive
        val canReverseSameClosingAlbum = isActive &&
            phase == JellyZoomPhase.CLOSING &&
            !isOffscreenDissolving &&
            navPushHandoffTargetEntryId == null &&
            activeAlbum?.serverId == album.serverId &&
            activeAlbum?.id == album.id &&
            activeAnchor?.sourceKey == anchor.sourceKey &&
            !closingFromScrolledHero &&
            closingOriginRect == null &&
            abs(currentOff.x) < 1f &&
            abs(currentOff.y) < 1f &&
            currentP in 0.02f..0.98f

        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dissolveJob?.cancel()
        dissolveJob = null

        if (canReverseSameClosingAlbum) {
            if (!detailStillMounted) {
                openSessionId += 1L
                isHeroArtworkComposed = false
            }
            reversingFromTightClose = !closingFromMidOpen
            closingFromMidOpen = false
            closingFromScrolledHero = false
            closingOriginRect = null
            closingOriginCornerPx = null
            isOffscreenDissolving = false
            isSourceArtworkComposed = true
            liveActiveAnchorBoundsInRoot = null
            liveActiveAnchorVisibleBoundsInRoot = null
            activeAlbum = album
            activeAnchor = anchor
            pendingInitialProgress = currentP
            pendingInitialOffset = Offset.Zero
            settledHandoffLatched = false
            phase = JellyZoomPhase.OPENING

            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(currentP)
                offsetXAnim.snapTo(0f)
                offsetYAnim.snapTo(0f)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
                if (!detailStillMounted) {
                    awaitNextFrame()
                    if (myEpoch != transitionEpoch) return@launch
                }
                animateOpenToSettled(myEpoch)
            }
            return
        }

        openSessionId += 1L
        isHeroArtworkComposed = false
        isSourceArtworkComposed = true
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        navPushHandoffTargetEntryId = null
        heroArtworkBoundsInRoot = null
        liveActiveAnchorBoundsInRoot = null
        liveActiveAnchorVisibleBoundsInRoot = null
        closingOriginRect = null
        closingOriginCornerPx = null
        pendingInitialProgress = 0f
        pendingInitialOffset = Offset.Zero
        activeAlbum = album
        activeAnchor = anchor
        settledHandoffLatched = false
        phase = JellyZoomPhase.OPENING

        activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch != transitionEpoch) return@launch
            activeAnimationEpoch = myEpoch
            // Let AlbumDetailScreen finish initial composition & layout offscreen on Frame 0
            // before starting the 120Hz zoom spring so Frame 0 never stutters.
            awaitNextFrame()
            if (myEpoch != transitionEpoch) return@launch
            animateOpenToSettled(myEpoch)
        }
    }

    private suspend fun animateOpenToSettled(myEpoch: Long) {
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
            reversingFromTightClose = false
            settledHandoffLatched = true
            phase = JellyZoomPhase.SETTLED
        }
    }

    /**
     * Normal zoom collapse triggered by top-left `<` back button or system edge-swipe back.
     */
    fun dismissWithSpring() {
        if (!isActive) return
        if (phase == JellyZoomPhase.CLOSING || navPushHandoffTargetEntryId != null) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val wasOpening = phase == JellyZoomPhase.OPENING
        val wasReversingTight = reversingFromTightClose

        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dissolveJob?.cancel()
        dissolveJob = null
        closingFromMidOpen = wasOpening && !wasReversingTight && currentP < 0.99f
        reversingFromTightClose = false
        closingFromScrolledHero = if (wasOpening) {
            false
        } else {
            shouldUseScrolledHeroClose(
                phase = phase,
                isHeroArtworkComposed = isHeroArtworkComposed,
                heroArtworkBounds = heroArtworkBoundsInRoot,
                viewportHeightPx = hostViewportSize.height,
                visibleTopBoundaryPx = heroVisibleTopBoundaryPx,
            )
        }
        closingOriginRect = null
        closingOriginCornerPx = null
        isOffscreenDissolving = false
        pendingInitialProgress = currentP
        pendingInitialOffset = currentOff
        settledHandoffLatched = false
        phase = JellyZoomPhase.CLOSING

        activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(currentP)
            offsetXAnim.snapTo(currentOff.x)
            offsetYAnim.snapTo(currentOff.y)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch != transitionEpoch) return@launch
            activeAnimationEpoch = myEpoch
            if (!isSourceArtworkComposed) {
                beginOffscreenDissolve()
            }
            runClosingSpringsWithEarlySettle(
                myEpoch = myEpoch,
                initialVelocity = Offset.Zero,
            )
        }
    }

    fun beginCoverDrag() {
        if (!isActive || navPushHandoffTargetEntryId != null) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        closingOriginRect = null
        closingOriginCornerPx = null
        pendingInitialProgress = currentP
        pendingInitialOffset = currentOff
        settledHandoffLatched = false
        phase = JellyZoomPhase.DRAGGING
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.stop()
            offsetXAnim.stop()
            offsetYAnim.stop()
            progressAnim.snapTo(currentP)
            offsetXAnim.snapTo(currentOff.x)
            offsetYAnim.snapTo(currentOff.y)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch) {
                activeAnimationEpoch = myEpoch
            }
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
        pendingInitialProgress = drag.progress
        pendingInitialOffset = drag.offsetPx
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
        if (!isActive || navPushHandoffTargetEntryId != null) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOffset = offsetPx
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dissolveJob?.cancel()
        dissolveJob = null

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

            val startProgress = if (closingOriginRect != null) 1f else currentP
            val startOffset = Offset(startOffsetX, startOffsetY)
            closingFromScrolledHero = false
            closingFromMidOpen = false
            reversingFromTightClose = false
            isOffscreenDissolving = false
            pendingInitialProgress = startProgress
            pendingInitialOffset = startOffset
            settledHandoffLatched = false
            phase = JellyZoomPhase.CLOSING
            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(startProgress)
                offsetXAnim.snapTo(startOffset.x)
                offsetYAnim.snapTo(startOffset.y)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
                if (!isSourceArtworkComposed) {
                    beginOffscreenDissolve()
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
            reversingFromTightClose = false
            isOffscreenDissolving = false
            pendingInitialProgress = currentP
            pendingInitialOffset = currentOffset
            phase = JellyZoomPhase.CANCELING
            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(currentP)
                offsetXAnim.snapTo(currentOffset.x)
                offsetYAnim.snapTo(currentOffset.y)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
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
     * Keeps the live settled zoomed `AlbumDetailScreen` mounted as the outgoing parallax sheet
     * (`translationX = 0% -> -24%` + dim scrim) while `IosParallaxNavHost` slides a pushed route
     * (such as `ArtistDetail`) directly over it with zero flash back to the previous page.
     */
    fun beginNavPushHandoff(targetEntryId: Long) {
        if (!isActive) return
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        closingOriginRect = null
        closingOriginCornerPx = null
        pendingInitialProgress = 1f
        pendingInitialOffset = Offset.Zero
        settledHandoffLatched = true
        phase = JellyZoomPhase.SETTLED
        navPushHandoffTargetEntryId = targetEntryId
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(1f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch) {
                activeAnimationEpoch = myEpoch
            }
        }
    }

    /**
     * Completes an active parallax push handoff once the incoming route has covered the screen
     * (or if the push was interrupted by another navigation).
     */
    fun completeNavPushHandoff(targetEntryId: Long? = null) {
        val currentTarget = navPushHandoffTargetEntryId ?: return
        if (targetEntryId != null && currentTarget != targetEntryId) return
        dismissImmediately()
    }

    /**
     * Immediately clears the zoom overlay (e.g., tab switch, server switch, or route change).
     */
    fun dismissImmediately() {
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        pendingInitialProgress = 0f
        pendingInitialOffset = Offset.Zero
        clearState()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch) {
                activeAnimationEpoch = myEpoch
            }
        }
    }

    private fun beginOffscreenDissolve() {
        if (!isActive || phase != JellyZoomPhase.CLOSING || isOffscreenDissolving) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        if (currentP <= 0.02f && hypot(currentOff.x, currentOff.y) <= 4f) {
            dismissImmediately()
            return
        }
        val myEpoch = transitionEpoch
        isOffscreenDissolving = true
        dissolveJob?.cancel()
        dissolveJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dissolveAlphaAnim.snapTo(1f)
            val safeScale = if (timeScale.isFinite()) timeScale.coerceAtLeast(0.1f) else 1f
            val durationMs = (OFFSCREEN_DISSOLVE_DURATION_MS / safeScale).toInt().coerceIn(60, 420)
            dissolveAlphaAnim.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = durationMs,
                    easing = FastOutSlowInEasing,
                ),
            )
            if (myEpoch == transitionEpoch) {
                dismissImmediately()
            }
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
            dissolveJob?.cancel()
            dissolveJob = null
            if (!settledEarly) {
                clearState()
            }
            pendingInitialProgress = 0f
            pendingInitialOffset = Offset.Zero
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            activeAnimationEpoch = myEpoch
        }
    }

    private fun clearState() {
        activeAlbum = null
        activeAnchor = null
        liveActiveAnchorBoundsInRoot = null
        liveActiveAnchorVisibleBoundsInRoot = null
        heroArtworkBoundsInRoot = null
        isHeroArtworkComposed = false
        isSourceArtworkComposed = true
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        closingOriginRect = null
        closingOriginCornerPx = null
        navPushHandoffTargetEntryId = null
        settledHandoffLatched = false
        phase = JellyZoomPhase.SETTLED
    }

    companion object {
        internal const val OFFSCREEN_DISSOLVE_DURATION_MS: Float = 95f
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
    DisposableEffect(zoomController, sourceKey) {
        zoomController?.onSourceArtworkComposed(sourceKey)
        onDispose {
            zoomController?.onSourceArtworkDisposed(sourceKey)
        }
    }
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
