package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.dp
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
    private var pendingInitialProgress by mutableFloatStateOf(0f)
    private var pendingInitialOffsetX by mutableFloatStateOf(0f)
    private var pendingInitialOffsetY by mutableFloatStateOf(0f)
    private var pendingInitialOffset: Offset
        get() = Offset(pendingInitialOffsetX, pendingInitialOffsetY)
        set(value) {
            pendingInitialOffsetX = value.x
            pendingInitialOffsetY = value.y
        }
    private var activeJob: Job? = null
    private var dragSnapJob: Job? = null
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
    internal var densityPxPerDp: Float = 1f

    /** True while [AlbumZoomTransitionHost] is mounted in the tree and able to replay Layer D. */
    internal var isHostComposed: Boolean by mutableStateOf(false)

    /**
     * Active decoded cover painter published by [AlbumZoomTransitionHost] for the current zoom
     * session (cleared on [clearState]) so source top-bar `LiquidBackdrop`s can patch the blanked
     * card slot strictly inside their offscreen `GraphicsLayer` with zero white-hole refraction.
     */
    internal var activeCoverPainter: Painter? by mutableStateOf(null)

    private val backdropPatchClipPath = Path()

    /** Live already-decoded painters registered by mounted source cards (cleared on dispose). */
    private val sourceCoverPainters = HashMap<String, Painter>()

    /** Live top-chrome proxy layers registered by mounted source browse screens (cleared on dispose). */
    private val sourceTopChromes = HashMap<AlbumZoomTopChromeKey, AlbumZoomSourceTopChromeState>()
    private var sourceTopChromeVersion: Int by mutableIntStateOf(0)

    internal fun registerSourceCoverPainter(sourceKey: String, painter: Painter?) {
        if (painter == null) {
            sourceCoverPainters.remove(sourceKey)
        } else {
            sourceCoverPainters[sourceKey] = painter
        }
    }

    internal fun resolveSourceCoverPainter(sourceKey: String): Painter? =
        sourceCoverPainters[sourceKey]

    internal fun registerSourceTopChrome(
        key: AlbumZoomTopChromeKey,
        state: AlbumZoomSourceTopChromeState,
    ) {
        sourceTopChromes[key] = state
        sourceTopChromeVersion += 1
    }

    internal fun unregisterSourceTopChrome(
        key: AlbumZoomTopChromeKey,
        state: AlbumZoomSourceTopChromeState,
    ) {
        if (sourceTopChromes[key] === state) {
            sourceTopChromes.remove(key)
            sourceTopChromeVersion += 1
        }
    }

    internal fun resolveSourceTopChrome(key: AlbumZoomTopChromeKey): AlbumZoomSourceTopChromeState? {
        // Read snapshot version so Layer D invalidates cleanly when a source top chrome attaches/disposes.
        @Suppress("UNUSED_VARIABLE")
        val version = sourceTopChromeVersion
        return sourceTopChromes[key]
    }

    /**
     * True during the initial `OPENING` flight launched directly from a lifted long-press
     * floating preview card (whose origin differs from the underlying source slot).
     */
    internal val isOpeningFromFloatingPreview: Boolean
        get() = isActive &&
            phase == JellyZoomPhase.OPENING &&
            !reversingFromTightClose &&
            activeAnchor?.openingBoundsInRoot != null

    /**
     * Draw-phase Snapshot-backed predicate: returns `true` iff [key]'s source top chrome should be
     * suppressed on Layer 0 and proxied into [AlbumZoomTransitionHost] Layer D (`zIndex = 1.8f`).
     * Short-circuits on [isActive] while idle so resting/scrolling Layer 0 never observes [progress].
     */
    internal fun shouldProxySourceTopChrome(key: AlbumZoomTopChromeKey): Boolean =
        isHostComposed &&
            isActive &&
            !isHandingOffToNavPush &&
            !isOpeningFromFloatingPreview &&
            activeAnchor?.topChromeKey === key

    /** Draw-phase Snapshot-backed opacity for the proxied source top chrome in Layer D. */
    internal fun currentSourceTopChromeAlpha(): Float =
        if (isOpeningFromFloatingPreview) {
            0f
        } else {
            computeZoomSourceTopChromeAlpha(
                phase = phase,
                progress = progress,
                settledHandoffLatched = settledHandoffLatched,
                isHandingOffToNavPush = isHandingOffToNavPush,
                isOffscreenDissolving = isOffscreenDissolving,
                dissolveAlpha = dissolveAlpha,
            )
        }

    /** Snapshot-backed check for whether the user scrolled Layer 0 since the active zoom opened. */
    internal fun hasActiveSourceScrolled(): Boolean =
        hasSourceAnchorScrolled(
            initialBoundsInRoot = activeAnchor?.boundsInRoot,
            liveBoundsInRoot = liveActiveAnchorBoundsInRoot,
        )

    /**
     * Draw-phase Snapshot-backed gate telling a source screen's local top-bar `LiquidBackdrop`
     * to freeze its recorded `GraphicsLayer` while proxied and un-scrolled, so `hiddenSourceKey`
     * blanking the tapped card never mutates the live `RenderNode` behind `<`, `排序`, or `[☆|•••]`.
     */
    fun shouldFreezeSourceTopChromeBackdrop(key: AlbumZoomTopChromeKey): Boolean =
        shouldProxySourceTopChrome(key) && !hasActiveSourceScrolled()

    /**
     * Draw-phase Snapshot-backed gate deciding whether a source screen's local top-bar
     * `LiquidBackdrop` should patch the blanked source card slot with [activeCoverPainter] inside
     * its offscreen `GraphicsLayer` (never on the main screen) so floating glass controls keep
     * exact artwork refraction across Open Frame 0, Open/Close fades, and Close Landing.
     */
    fun shouldPatchSourceTopChromeBackdrop(key: AlbumZoomTopChromeKey): Boolean =
        shouldProxySourceTopChrome(key) &&
            hiddenSourceKey != null &&
            currentSourceTopChromeAlpha() > 0.001f

    /**
     * Draws [activeCoverPainter] with exact `ContentScale.Crop` & rounded corner clip directly
     * into the source screen's offscreen `LiquidBackdrop` `GraphicsLayer` at the live blanked card
     * slot rect (`resolvedAnchorBoundsInRoot - backdropOriginInRoot`).
     */
    fun drawPatchedSourceArtworkInBackdrop(
        key: AlbumZoomTopChromeKey,
        backdropOriginInRoot: Offset,
        drawScope: DrawScope,
    ) {
        if (!shouldPatchSourceTopChromeBackdrop(key)) return
        val anchor = activeAnchor ?: return
        val painter = activeCoverPainter ?: resolveSourceCoverPainter(anchor.sourceKey) ?: return
        val liveBounds = resolvedAnchorBoundsInRoot(anchor)
        if (liveBounds.isEmpty) return
        val left = liveBounds.left - backdropOriginInRoot.x
        val top = liveBounds.top - backdropOriginInRoot.y
        val right = liveBounds.right - backdropOriginInRoot.x
        val bottom = liveBounds.bottom - backdropOriginInRoot.y
        val dstW = right - left
        val dstH = bottom - top
        if (dstW <= 0.5f || dstH <= 0.5f) return
        if (bottom <= 0f || top >= drawScope.size.height || right <= 0f || left >= drawScope.size.width) {
            return
        }
        val cornerPx = with(drawScope) { anchor.cornerRadiusDp.coerceAtLeast(0f).dp.toPx() }
            .coerceIn(0f, minOf(dstW, dstH) * 0.5f)
        backdropPatchClipPath.reset()
        backdropPatchClipPath.addRoundRect(
            RoundRect(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            ),
        )
        val srcSize = painter.intrinsicSize
        val drawW: Float
        val drawH: Float
        if (srcSize.isSpecified && srcSize.width > 0f && srcSize.height > 0f) {
            val scale = maxOf(dstW / srcSize.width, dstH / srcSize.height)
            drawW = srcSize.width * scale
            drawH = srcSize.height * scale
        } else {
            drawW = dstW
            drawH = dstH
        }
        val dx = left + (dstW - drawW) * 0.5f
        val dy = top + (dstH - drawH) * 0.5f
        drawScope.clipPath(backdropPatchClipPath) {
            translate(left = dx, top = dy) {
                with(painter) {
                    draw(size = Size(drawW, drawH))
                }
            }
        }
    }

    internal fun setHeroArtworkComposed(composed: Boolean) {
        isHeroArtworkComposed = composed
    }

    internal fun onSourceArtworkComposed(sourceKey: String) {
        if (activeAnchor?.sourceKey == sourceKey) {
            isSourceArtworkComposed = true
        }
    }

    internal fun onSourceArtworkDisposed(sourceKey: String) {
        sourceCoverPainters.remove(sourceKey)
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
        dragSnapJob?.cancel()
        dragSnapJob = null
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
        activeCoverPainter = null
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
        coroutineScope {
            if (abs(offsetXAnim.value) > 0.01f) {
                launch { offsetXAnim.animateTo(0f, animationSpec = spec) }
            }
            if (abs(offsetYAnim.value) > 0.01f) {
                launch { offsetYAnim.animateTo(0f, animationSpec = spec) }
            }
            launch {
                progressAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = spec,
                ) {
                    if (
                        myEpoch == transitionEpoch &&
                        value >= JellyZoomTransitionMath.SETTLED_HANDOFF_PROGRESS &&
                        abs(velocity) <= 0.45f &&
                        abs(offsetXAnim.value) <= 1f &&
                        abs(offsetYAnim.value) <= 1f
                    ) {
                        settledHandoffLatched = true
                    }
                }
            }
        }
        if (myEpoch == transitionEpoch) {
            pendingInitialProgress = 1f
            pendingInitialOffset = Offset.Zero
            closingOriginRect = null
            closingOriginCornerPx = null
            progressAnim.snapTo(1f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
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

        val anchor = activeAnchor
        val previewMidOpenPair = if (
            wasOpening &&
            !wasReversingTight &&
            currentP < 0.99f &&
            hostViewportSize.width > 1f &&
            hostViewportSize.height > 1f &&
            anchor != null
        ) {
            anchor.openingBoundsInRoot?.takeIf { !it.isEmpty }?.let { anchor to it }
        } else {
            null
        }

        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null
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
        val startProgress: Float
        val startOffset: Offset
        if (previewMidOpenPair != null) {
            val (midOpenAnchor, openingOrigin) = previewMidOpenPair
            val fullRect = Rect(0f, 0f, hostViewportSize.width, hostViewportSize.height)
            val openingInHost = Rect(
                left = openingOrigin.left - hostOriginInRoot.x,
                top = openingOrigin.top - hostOriginInRoot.y,
                right = openingOrigin.right - hostOriginInRoot.x,
                bottom = openingOrigin.bottom - hostOriginInRoot.y,
            )
            val liveGridBounds = resolvedAnchorBoundsInRoot(midOpenAnchor)
            val gridInHost = Rect(
                left = liveGridBounds.left - hostOriginInRoot.x,
                top = liveGridBounds.top - hostOriginInRoot.y,
                right = liveGridBounds.right - hostOriginInRoot.x,
                bottom = liveGridBounds.bottom - hostOriginInRoot.y,
            )
            val heroRect = heroArtworkBoundsInRoot?.takeIf { !it.isEmpty } ?: fullRect
            val dp = densityPxPerDp.coerceAtLeast(1f)
            val midOpenFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = currentP,
                offsetPx = currentOff,
                phase = JellyZoomPhase.OPENING,
                sourceArtworkRect = openingInHost,
                fullViewportRect = fullRect,
                targetHeroArtworkRect = heroRect,
                sourceCornerDp = midOpenAnchor.openingCornerRadiusDp ?: midOpenAnchor.cornerRadiusDp,
                screenCornerRadiusPx = screenCornerRadiusPx.takeIf { it > 0f } ?: (36f * dp),
                densityPxPerDp = dp,
                settledHandoffLatched = false,
            )
            closingFromMidOpen = false
            closingOriginRect = midOpenFrame.containerRect
            closingOriginCornerPx = midOpenFrame.containerCornerRadiusPx
            startProgress = 1f
            startOffset = Offset(
                x = midOpenFrame.containerRect.center.x - gridInHost.center.x,
                y = midOpenFrame.containerRect.center.y - gridInHost.center.y,
            )
        } else {
            closingFromMidOpen = wasOpening && !wasReversingTight && currentP < 0.99f
            closingOriginRect = null
            closingOriginCornerPx = null
            startProgress = currentP
            startOffset = currentOff
        }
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
                initialVelocity = Offset.Zero,
            )
        }
    }

    fun canBeginCoverDrag(): Boolean =
        isActive &&
            phase != JellyZoomPhase.CLOSING &&
            phase != JellyZoomPhase.DRAGGING &&
            navPushHandoffTargetEntryId == null &&
            (phase != JellyZoomPhase.OPENING || progress >= MIN_OPENING_DRAG_TAKEOVER_PROGRESS)

    fun beginCoverDrag(): Boolean {
        if (!canBeginCoverDrag()) return false
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dragSnapJob?.cancel()
        dragSnapJob = null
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
        dragSnapJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            progressAnim.snapTo(currentP)
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            offsetXAnim.snapTo(currentOff.x)
            offsetYAnim.snapTo(currentOff.y)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch && phase == JellyZoomPhase.DRAGGING) {
                activeAnimationEpoch = myEpoch
            }
        }
        return true
    }

    fun updateCoverDrag(
        totalDragDeltaPx: Offset,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ) {
        if (!isActive || phase != JellyZoomPhase.DRAGGING) return
        val myEpoch = transitionEpoch
        val drag = JellyZoomTransitionMath.computeInteractiveDrag(
            dragDeltaPx = totalDragDeltaPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
        )
        pendingInitialProgress = drag.progress
        pendingInitialOffset = drag.offsetPx
        dragSnapJob?.cancel()
        dragSnapJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            progressAnim.snapTo(drag.progress)
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            offsetXAnim.snapTo(drag.offsetPx.x)
            offsetYAnim.snapTo(drag.offsetPx.y)
            if (myEpoch == transitionEpoch && phase == JellyZoomPhase.DRAGGING) {
                activeAnimationEpoch = myEpoch
            }
        }
    }

    fun endCoverDrag(
        totalDragDeltaPx: Offset,
        velocityPxPerSec: Offset,
        densityPxPerDp: Float,
    ) {
        if (!isActive || phase != JellyZoomPhase.DRAGGING || navPushHandoffTargetEntryId != null) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOffset = offsetPx
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dragSnapJob?.cancel()
        dragSnapJob = null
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
                    pendingInitialProgress = 1f
                    pendingInitialOffset = Offset.Zero
                    closingOriginRect = null
                    closingOriginCornerPx = null
                    progressAnim.snapTo(1f)
                    offsetXAnim.snapTo(0f)
                    offsetYAnim.snapTo(0f)
                    dissolveAlphaAnim.snapTo(1f)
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
        dragSnapJob?.cancel()
        dragSnapJob = null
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
        dragSnapJob?.cancel()
        dragSnapJob = null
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
        activeCoverPainter = null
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
        internal const val MIN_OPENING_DRAG_TAKEOVER_PROGRESS: Float = 0.35f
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
