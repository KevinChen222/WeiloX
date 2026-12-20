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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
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
 * Snapshot of a demoted / superseded `CLOSING` flight that keeps shrinking into its source card
 * in parallel with a newly opened session, so switching albums mid-close never snap-cuts the
 * previous cover. Mutable spring state lives in this flight's own [Animatable]s so it is fully
 * independent of the active controller session.
 */
@Stable
internal class AlbumZoomRetiringFlight(
    val id: Long,
    val target: AlbumZoomTarget,
    val anchor: AlbumZoomAnchor,
    val coverPainter: Painter?,
    val cardBackingColor: Color,
    val isLightBackdrop: Boolean,
    val heroArtworkBoundsInRoot: Rect?,
    val closingOriginRect: Rect?,
    val closingOriginCornerPx: Float?,
    val closingFromScrolledHero: Boolean,
    val closingFromMidOpen: Boolean,
    val progressAnim: Animatable<Float, *>,
    val offsetXAnim: Animatable<Float, *>,
    val offsetYAnim: Animatable<Float, *>,
    val dissolveAlphaAnim: Animatable<Float, *>,
    initialLiveBoundsInRoot: Rect?,
    initialLiveVisibleBoundsInRoot: Rect?,
) {
    val album: Album?
        get() = (target as? AlbumZoomTarget.AlbumTarget)?.album

    var liveBoundsInRoot: Rect? by mutableStateOf(initialLiveBoundsInRoot)
    var liveVisibleBoundsInRoot: Rect? by mutableStateOf(initialLiveVisibleBoundsInRoot)
    var isOffscreenDissolving: Boolean by mutableStateOf(false)
    internal var job: Job? = null
    internal var dissolveJob: Job? = null
    internal val frameMemo = AlbumZoomController.AlbumZoomFrameMemo()

    val progress: Float
        get() = progressAnim.value

    val offsetPx: Offset
        get() = Offset(offsetXAnim.value, offsetYAnim.value)

    val dissolveAlpha: Float
        get() = if (isOffscreenDissolving) dissolveAlphaAnim.value.coerceIn(0f, 1f) else 1f

    fun resolvedBoundsInRoot(): Rect =
        liveBoundsInRoot?.takeIf { !it.isEmpty } ?: anchor.boundsInRoot

    fun resolvedVisibleBoundsInRoot(): Rect? =
        liveVisibleBoundsInRoot?.takeIf { !it.isEmpty }
            ?: anchor.visibleBoundsInRoot?.takeIf { !it.isEmpty }
}

/**
 * Host-local geometry shared by the active session frame and every retiring flight frame.
 */
private data class AlbumZoomHostFrameGeometry(
    val fullRect: Rect,
    val fallbackHeroRect: Rect,
    val screenCornerPx: Float,
    val densityPxPerDp: Float,
)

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
    private var dissolveJob: Job? = null

    var activeTarget: AlbumZoomTarget? by mutableStateOf(null)
        private set

    val activeAlbum: Album?
        get() = (activeTarget as? AlbumZoomTarget.AlbumTarget)?.album

    val activePodcast: Podcast?
        get() = (activeTarget as? AlbumZoomTarget.PodcastTarget)?.podcast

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
    internal var defaultHeroBoundsInHost: Rect = Rect.Zero

    /**
     * Latest non-snapshot (0-recomposition) depth scale applied to the Layer-0 browse stage and the
     * root-space pivot it scales around, so live source bounds can be un-scaled back to rest.
     */
    internal var currentUnderlayScale: Float = 1f
    internal var underlayPivotInRoot: Offset = Offset.Zero
    private val frameMemo = AlbumZoomFrameMemo()

    /** Backing color captured from the active session's card, carried across demotions. */
    internal var activeCardBackingColor: Color by mutableStateOf(Color.Transparent)

    /** Whether the active session's card sits on a light backdrop. */
    internal var activeCardIsLightBackdrop: Boolean by mutableStateOf(false)

    private var nextRetiringFlightId: Long = 1L

    /** Parallel `CLOSING` flights still shrinking back into their source cards (oldest first). */
    internal var retiringFlights: List<AlbumZoomRetiringFlight> by mutableStateOf(emptyList())
        private set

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
    internal fun shouldProxySourceTopChrome(key: AlbumZoomTopChromeKey): Boolean {
        if (
            !isHostComposed ||
            !isActive ||
            isHandingOffToNavPush ||
            isOpeningFromFloatingPreview ||
            activeAnchor?.topChromeKey != key
        ) {
            return false
        }
        val chromeState = sourceTopChromes[key]
        if (chromeState != null && chromeState.hasRecorded && chromeState.recordedSize.height > 0) {
            val anchor = activeAnchor ?: return false
            val topChromeBottomInRoot = chromeState.originInRoot.y + chromeState.recordedSize.height
            val liveBounds = resolvedAnchorBoundsInRoot(anchor)
            if (liveBounds.top >= topChromeBottomInRoot + 4f) {
                return false
            }
        }
        return true
    }

    /** Draw-phase Snapshot-backed opacity for the proxied source top chrome in Layer D. */
    internal fun currentSourceTopChromeAlpha(): Float =
        if (isOpeningFromFloatingPreview) {
            0f
        } else {
            computeZoomSourceTopChromeAlpha(
                phase = phase,
                progress = effectiveVisualProgress,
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
            currentSourceTopChromeAlpha() > 0.001f &&
            (
                hiddenSourceKey != null ||
                    retiringFlights.any { !it.isOffscreenDissolving && it.anchor.topChromeKey == key }
                )

    /**
     * Unified draw-phase single source of truth returning the memoized [JellyZoomFrame] for the
     * active zoom session, shared between [AlbumZoomTransitionHost] (Layers A/B/C) and
     * [drawPatchedSourceArtworkInBackdrop] so Layer C and top progressive blur track identical
     * live artwork geometry, corners, clips, and alpha across all phases.
     */
    internal fun resolveCurrentFrame(
        openingScrimAlpha: Float = activeAnchor?.openingScrimAlpha ?: 0f,
    ): JellyZoomFrame? {
        val anchor = activeAnchor ?: return null
        val geometry = resolveHostFrameGeometry() ?: return null
        val useOpeningOrigin = isOpeningFromFloatingPreview
        val liveAnchorBounds = if (useOpeningOrigin) {
            anchor.openingBoundsInRoot ?: resolvedAnchorBoundsInRoot(anchor)
        } else {
            resolvedAnchorBoundsInRoot(anchor)
        }
        if (liveAnchorBounds.isEmpty) return null
        val measuredHeroRect = heroArtworkBoundsInRoot?.takeIf { !it.isEmpty } ?: geometry.fallbackHeroRect
        val effectiveSourceCornerDp = if (useOpeningOrigin) {
            anchor.openingCornerRadiusDp ?: anchor.cornerRadiusDp
        } else {
            anchor.cornerRadiusDp
        }
        val effectiveOpeningScrim = if (useOpeningOrigin) {
            anchor.openingScrimAlpha ?: openingScrimAlpha
        } else {
            0f
        }
        return resolveFrameFor(
            geometry = geometry,
            p = progress,
            offset = offsetPx,
            phase = phase,
            latched = settledHandoffLatched,
            handoff = isHandingOffToNavPush,
            useOpeningOrigin = useOpeningOrigin,
            openingScrimAlpha = effectiveOpeningScrim,
            heroRect = measuredHeroRect,
            sourceBoundsInRoot = liveAnchorBounds,
            sourceVisibleBoundsInRoot = resolvedAnchorVisibleBoundsInRoot(anchor),
            sourceCornerDp = effectiveSourceCornerDp,
            closingOriginRect = closingOriginRect,
            closingOriginCornerPx = closingOriginCornerPx,
            closingFromScrolledHero = closingFromScrolledHero,
            closingFromMidOpen = closingFromMidOpen,
            reversingFromTightClose = reversingFromTightClose,
            memo = frameMemo,
        )
    }

    /**
     * Draw-phase frame for a parallel [AlbumZoomRetiringFlight] using its own spring state while
     * sharing the active host viewport / origin / density metrics.
     */
    internal fun resolveRetiringFrame(flight: AlbumZoomRetiringFlight): JellyZoomFrame? {
        val geometry = resolveHostFrameGeometry() ?: return null
        val sourceBounds = flight.resolvedBoundsInRoot()
        if (sourceBounds.isEmpty) return null
        return resolveFrameFor(
            geometry = geometry,
            p = flight.progress,
            offset = flight.offsetPx,
            phase = JellyZoomPhase.CLOSING,
            latched = false,
            handoff = false,
            useOpeningOrigin = false,
            openingScrimAlpha = 0f,
            heroRect = flight.heroArtworkBoundsInRoot?.takeIf { !it.isEmpty } ?: geometry.fallbackHeroRect,
            sourceBoundsInRoot = sourceBounds,
            sourceVisibleBoundsInRoot = flight.resolvedVisibleBoundsInRoot(),
            sourceCornerDp = flight.anchor.cornerRadiusDp,
            closingOriginRect = flight.closingOriginRect,
            closingOriginCornerPx = flight.closingOriginCornerPx,
            closingFromScrolledHero = flight.closingFromScrolledHero,
            closingFromMidOpen = flight.closingFromMidOpen,
            reversingFromTightClose = false,
            memo = flight.frameMemo,
        )
    }

    private fun resolveHostFrameGeometry(): AlbumZoomHostFrameGeometry? {
        val fullW = hostViewportSize.width
        val fullH = hostViewportSize.height
        if (!fullW.isFinite() || !fullH.isFinite() || fullW <= 0f || fullH <= 0f) {
            return null
        }
        val dp = if (densityPxPerDp.isFinite() && densityPxPerDp > 0f) densityPxPerDp else 1f
        val effectiveScreenCornerPx = if (screenCornerRadiusPx.isFinite() && screenCornerRadiusPx > 0f) {
            screenCornerRadiusPx
        } else {
            36f * dp
        }
        val fallbackHeroRect = defaultHeroBoundsInHost.takeIf { !it.isEmpty } ?: run {
            val defaultHeroSizePx = (fullW * 0.677f).coerceIn(240f * dp, 304f * dp)
            val estimatedStatusBarTopPx = (heroVisibleTopBoundaryPx - 50f * dp).coerceAtLeast(0f)
            val defaultHeroTopPx = estimatedStatusBarTopPx + 74f * dp
            Rect(
                left = (fullW - defaultHeroSizePx) * 0.5f,
                top = defaultHeroTopPx,
                right = (fullW + defaultHeroSizePx) * 0.5f,
                bottom = defaultHeroTopPx + defaultHeroSizePx,
            )
        }
        return AlbumZoomHostFrameGeometry(
            fullRect = Rect(0f, 0f, fullW, fullH),
            fallbackHeroRect = fallbackHeroRect,
            screenCornerPx = effectiveScreenCornerPx,
            densityPxPerDp = dp,
        )
    }

    private fun resolveFrameFor(
        geometry: AlbumZoomHostFrameGeometry,
        p: Float,
        offset: Offset,
        phase: JellyZoomPhase,
        latched: Boolean,
        handoff: Boolean,
        useOpeningOrigin: Boolean,
        openingScrimAlpha: Float,
        heroRect: Rect,
        sourceBoundsInRoot: Rect,
        sourceVisibleBoundsInRoot: Rect?,
        sourceCornerDp: Float,
        closingOriginRect: Rect?,
        closingOriginCornerPx: Float?,
        closingFromScrolledHero: Boolean,
        closingFromMidOpen: Boolean,
        reversingFromTightClose: Boolean,
        memo: AlbumZoomFrameMemo,
    ): JellyZoomFrame? {
        val fullRect = geometry.fullRect
        val dp = geometry.densityPxPerDp
        val liveSourceRect = Rect(
            left = sourceBoundsInRoot.left - hostOriginInRoot.x,
            top = sourceBoundsInRoot.top - hostOriginInRoot.y,
            right = sourceBoundsInRoot.right - hostOriginInRoot.x,
            bottom = sourceBoundsInRoot.bottom - hostOriginInRoot.y,
        )
        val liveSourceVisibleRect = if (useOpeningOrigin) {
            null
        } else {
            sourceVisibleBoundsInRoot?.let { visible ->
                Rect(
                    left = visible.left - hostOriginInRoot.x,
                    top = visible.top - hostOriginInRoot.y,
                    right = visible.right - hostOriginInRoot.x,
                    bottom = visible.bottom - hostOriginInRoot.y,
                )
            }
        }
        return memo.getOrCompute(
            p = p,
            offset = offset,
            phase = phase,
            latched = latched,
            source = liveSourceRect,
            sourceVisible = liveSourceVisibleRect,
            hero = heroRect,
            full = fullRect,
            closingOrigin = closingOriginRect,
            closingCorner = closingOriginCornerPx,
            closingFromScrolledHero = closingFromScrolledHero,
            closingFromMidOpen = closingFromMidOpen,
            reversingFromTightClose = reversingFromTightClose,
            sourceCornerDp = sourceCornerDp,
            screenCornerPx = geometry.screenCornerPx,
            densityPxPerDp = dp,
            isHandingOffToNavPush = handoff,
            isOpeningFromFloatingPreview = useOpeningOrigin,
            openingScrimAlpha = openingScrimAlpha,
        ) {
            val rawFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = offset,
                phase = phase,
                sourceArtworkRect = liveSourceRect,
                fullViewportRect = fullRect,
                targetHeroArtworkRect = heroRect,
                sourceCornerDp = sourceCornerDp,
                screenCornerRadiusPx = geometry.screenCornerPx,
                densityPxPerDp = dp,
                settledHandoffLatched = latched,
                closingOriginRect = closingOriginRect,
                closingOriginCornerPx = closingOriginCornerPx,
                sourceVisibleRect = liveSourceVisibleRect,
                closingFromScrolledHero = closingFromScrolledHero,
                closingFromMidOpen = closingFromMidOpen,
                reversingFromTightClose = reversingFromTightClose,
            )
            refineZoomFrameForHost(
                baseFrame = rawFrame,
                phase = phase,
                rawProgress = p,
                offsetPx = offset,
                sourceRect = liveSourceRect,
                heroRect = heroRect,
                fullRect = fullRect,
                closingOriginRect = closingOriginRect,
                closingOriginCornerPx = closingOriginCornerPx,
                sourceCornerDp = sourceCornerDp,
                targetHeroCornerDp = JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP,
                densityPxPerDp = dp,
                settledHandoffLatched = latched,
                isHandingOffToNavPush = handoff,
                isOpeningFromFloatingPreview = useOpeningOrigin,
                openingScrimAlpha = openingScrimAlpha,
            )
        }
    }

    /**
     * Draws [activeCoverPainter] with exact `ContentScale.Crop`, rounded corner clip, alpha, and
     * viewport clip directly into the source screen's offscreen `LiquidBackdrop` `GraphicsLayer`
     * at the LIVE flying `frame.artworkRect` (not the stationary resting card slot), so
     * `AmTopProgressiveScrim` never pre-loads a blurred cover before the closing cover arrives.
     */
    fun drawPatchedSourceArtworkInBackdrop(
        key: AlbumZoomTopChromeKey,
        backdropOriginInRoot: Offset,
        drawScope: DrawScope,
    ) {
        if (!shouldPatchSourceTopChromeBackdrop(key)) return
        // Retiring flights draw first so the active session's artwork always wins the top blend.
        retiringFlights.forEach { flight ->
            if (flight.isOffscreenDissolving || flight.anchor.topChromeKey != key) return@forEach
            val painter = flight.coverPainter ?: resolveSourceCoverPainter(flight.anchor.sourceKey) ?: return@forEach
            val frame = resolveRetiringFrame(flight) ?: return@forEach
            drawPatchedArtwork(
                frame = frame,
                painter = painter,
                anchor = flight.anchor,
                dissolveAlpha = flight.dissolveAlpha,
                backdropOriginInRoot = backdropOriginInRoot,
                drawScope = drawScope,
            )
        }
        val anchor = activeAnchor ?: return
        val painter = activeCoverPainter ?: resolveSourceCoverPainter(anchor.sourceKey) ?: return
        val frame = resolveCurrentFrame()
        drawPatchedArtwork(
            frame = frame,
            painter = painter,
            anchor = anchor,
            dissolveAlpha = dissolveAlpha,
            backdropOriginInRoot = backdropOriginInRoot,
            drawScope = drawScope,
        )
    }

    private fun drawPatchedArtwork(
        frame: JellyZoomFrame?,
        painter: Painter,
        anchor: AlbumZoomAnchor,
        dissolveAlpha: Float,
        backdropOriginInRoot: Offset,
        drawScope: DrawScope,
    ) {
        val placement = if (frame != null) {
            resolveBackdropPatchPlacement(
                frame = frame,
                hostOriginInRoot = hostOriginInRoot,
                backdropOriginInRoot = backdropOriginInRoot,
                backdropSize = drawScope.size,
                dissolveAlpha = dissolveAlpha,
            ) ?: return
        } else {
            val liveBounds = resolvedAnchorBoundsInRoot(anchor)
            if (liveBounds.isEmpty) return
            val left = liveBounds.left - backdropOriginInRoot.x
            val top = liveBounds.top - backdropOriginInRoot.y
            val right = liveBounds.right - backdropOriginInRoot.x
            val bottom = liveBounds.bottom - backdropOriginInRoot.y
            val dstW = right - left
            val dstH = bottom - top
            val effectiveAlpha = dissolveAlpha.coerceIn(0f, 1f)
            if (dstW <= 0.5f || dstH <= 0.5f || effectiveAlpha <= 0.001f) return
            if (bottom <= 0f || top >= drawScope.size.height || right <= 0f || left >= drawScope.size.width) {
                return
            }
            BackdropPatchPlacement(
                artworkBoundsInBackdrop = Rect(left = left, top = top, right = right, bottom = bottom),
                cornerDp = anchor.cornerRadiusDp.coerceAtLeast(0f),
                alpha = effectiveAlpha,
                viewportClipInBackdrop = null,
            )
        }
        val bounds = placement.artworkBoundsInBackdrop
        val dstW = bounds.width
        val dstH = bounds.height
        val cornerPx = with(drawScope) { placement.cornerDp.coerceAtLeast(0f).dp.toPx() }
            .coerceIn(0f, minOf(dstW, dstH) * 0.5f)
        backdropPatchClipPath.reset()
        backdropPatchClipPath.addRoundRect(
            RoundRect(
                left = bounds.left,
                top = bounds.top,
                right = bounds.right,
                bottom = bounds.bottom,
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
        val dx = bounds.left + (dstW - drawW) * 0.5f
        val dy = bounds.top + (dstH - drawH) * 0.5f
        val clip = placement.viewportClipInBackdrop
        if (clip != null) {
            drawScope.clipRect(
                left = clip.left,
                top = clip.top,
                right = clip.right,
                bottom = clip.bottom,
            ) {
                drawPatchedPainter(
                    painter = painter,
                    dx = dx,
                    dy = dy,
                    drawW = drawW,
                    drawH = drawH,
                    alpha = placement.alpha,
                )
            }
        } else {
            drawScope.drawPatchedPainter(
                painter = painter,
                dx = dx,
                dy = dy,
                drawW = drawW,
                drawH = drawH,
                alpha = placement.alpha,
            )
        }
    }

    private fun DrawScope.drawPatchedPainter(
        painter: Painter,
        dx: Float,
        dy: Float,
        drawW: Float,
        drawH: Float,
        alpha: Float,
    ) {
        clipPath(backdropPatchClipPath) {
            translate(left = dx, top = dy) {
                with(painter) {
                    draw(size = Size(drawW, drawH), alpha = alpha)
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
        val current = activeAnchor
        if (current != null && current.sourceKey == sourceKey) {
            isSourceArtworkComposed = false
            if (phase == JellyZoomPhase.CLOSING) {
                beginOffscreenDissolve()
            }
        }
        retiringFlights
            .filter { it.anchor.sourceKey == sourceKey }
            .forEach { beginRetiringOffscreenDissolve(it) }
    }

    val progress: Float
        get() = if (activeAnimationEpoch == transitionEpoch) {
            progressAnim.value
        } else {
            pendingInitialProgress
        }

    /**
     * Unified `[0, 1]` visual scale progress that remains C0-continuous across `DRAGGING -> CLOSING`
     * finger-lift handoffs by mapping the `1 -> 0` drag-dismiss spring into `releaseScale -> 0`.
     */
    val effectiveVisualProgress: Float
        get() = computeDragDismissEffectiveProgress(
            phase = phase,
            rawProgress = progress,
            closingOriginRect = closingOriginRect,
            fullViewportWidthPx = hostViewportSize.width,
        )

    internal fun resolveRetiringEffectiveVisualProgress(flight: AlbumZoomRetiringFlight): Float =
        computeDragDismissEffectiveProgress(
            phase = JellyZoomPhase.CLOSING,
            rawProgress = flight.progress,
            closingOriginRect = flight.closingOriginRect,
            fullViewportWidthPx = hostViewportSize.width,
        )

    val offsetPx: Offset
        get() = if (activeAnimationEpoch == transitionEpoch) {
            Offset(offsetXAnim.value, offsetYAnim.value)
        } else {
            pendingInitialOffset
        }

    val dissolveAlpha: Float
        get() = if (isOffscreenDissolving) dissolveAlphaAnim.value.coerceIn(0f, 1f) else 1f

    val isActive: Boolean by derivedStateOf {
        activeTarget != null && activeAnchor != null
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
        if (!isActive || phase != JellyZoomPhase.CLOSING || isOffscreenDissolving) {
            false
        } else if (closingOriginRect != null) {
            computeAlbumDetailContentAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = effectiveVisualProgress,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
                baseDetailAlpha = 1f,
            ) > 0.001f
        } else {
            JellyZoomTransitionMath.isClosingDetailContentVisible(
                rawProgress = progress,
                hasClosingOriginRect = false,
                closingFromScrolledHero = closingFromScrolledHero,
                closingFromMidOpen = closingFromMidOpen,
            )
        }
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
     * Draw-phase predicate: true while [sourceKey]'s artwork is owned by the active session or by
     * any parallel retiring closing flight that has not started dissolving yet.
     */
    fun isSourceHidden(sourceKey: String): Boolean =
        hiddenSourceKey == sourceKey ||
            retiringFlights.any { !it.isOffscreenDissolving && it.anchor.sourceKey == sourceKey }

    /** True while [sourceKey]'s live root bounds should keep feeding the zoom controller. */
    fun isTrackingSourceBounds(sourceKey: String): Boolean =
        (isActive && activeAnchor?.sourceKey == sourceKey) ||
            retiringFlights.any { it.anchor.sourceKey == sourceKey }

    /** Strongest `effectiveVisualProgress * dissolveAlpha` across retiring flights, for Layer-0 depth. */
    val maxRetiringEffectiveVisualProgress: Float
        get() = retiringFlights.maxOfOrNull {
            resolveRetiringEffectiveVisualProgress(it) * it.dissolveAlpha
        } ?: 0f

    /** Strongest effective underlay factor across all retiring flights, for Layer-0 underlay depth. */
    val maxRetiringUnderlayFactor: Float
        get() = maxRetiringEffectiveVisualProgress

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
        val current = activeAnchor
        if (current != null && current.sourceKey == sourceKey) {
            updateActiveLiveSourceBounds(current, boundsInRoot, visibleBoundsInRoot)
        }
        updateRetiringLiveSourceBounds(sourceKey, boundsInRoot, visibleBoundsInRoot)
    }

    private fun updateActiveLiveSourceBounds(
        current: AlbumZoomAnchor,
        boundsInRoot: Rect,
        visibleBoundsInRoot: Rect?,
    ) {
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

    private fun updateRetiringLiveSourceBounds(
        sourceKey: String,
        boundsInRoot: Rect,
        visibleBoundsInRoot: Rect?,
    ) {
        val matching = retiringFlights.filter { it.anchor.sourceKey == sourceKey }
        if (matching.isEmpty()) return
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

        for (flight in matching) {
            if (!intersectsViewport) {
                beginRetiringOffscreenDissolve(flight)
                continue
            }
            if (flight.isOffscreenDissolving) {
                // Scrolled back into view while dissolving -> drop the ghost immediately so the
                // live source card and the retiring cover never coexist.
                flight.job?.cancel()
                flight.dissolveJob?.cancel()
                removeRetiringFlight(flight)
                continue
            }
            val prev = flight.liveBoundsInRoot ?: flight.anchor.boundsInRoot
            val prevVisible = flight.liveVisibleBoundsInRoot ?: flight.anchor.visibleBoundsInRoot
            if (
                rectMaxDelta(boundsInRoot, prev) >= 0.5f ||
                optionalRectMaxDelta(sanitizedVisible, prevVisible) >= 0.5f
            ) {
                flight.liveBoundsInRoot = boundsInRoot
                flight.liveVisibleBoundsInRoot = sanitizedVisible
            }
        }
    }

    fun open(
        album: Album,
        anchor: AlbumZoomAnchor,
    ) {
        openTarget(target = AlbumZoomTarget.AlbumTarget(album), anchor = anchor)
    }

    fun openPodcast(
        podcast: Podcast,
        anchor: AlbumZoomAnchor,
        fallbackServerId: ServerId? = null,
    ) {
        openTarget(
            target = AlbumZoomTarget.PodcastTarget(
                podcast = podcast,
                fallbackServerId = fallbackServerId,
            ),
            anchor = anchor,
        )
    }

    fun openTarget(
        target: AlbumZoomTarget,
        anchor: AlbumZoomAnchor,
    ) {
        if (anchor.boundsInRoot.isEmpty) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val detailStillMounted = isClosingDetailFadeActive
        val canReverseSameClosingTarget = isActive &&
            phase == JellyZoomPhase.CLOSING &&
            !isOffscreenDissolving &&
            navPushHandoffTargetEntryId == null &&
            activeTarget?.targetKey == target.targetKey &&
            activeAnchor?.sourceKey == anchor.sourceKey &&
            !closingFromScrolledHero &&
            closingOriginRect == null &&
            abs(currentOff.x) < 1f &&
            abs(currentOff.y) < 1f &&
            currentP in 0.02f..0.98f

        val pickedRetiring = retiringFlights.lastOrNull {
            it.anchor.sourceKey == anchor.sourceKey &&
                it.target.targetKey == target.targetKey &&
                !it.isOffscreenDissolving
        }
        if (
            isActive &&
            phase == JellyZoomPhase.CLOSING &&
            !isOffscreenDissolving &&
            navPushHandoffTargetEntryId == null &&
            activeAnchor?.sourceKey != anchor.sourceKey
        ) {
            demoteActiveClosingToRetiring()
        }

        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dissolveJob?.cancel()
        dissolveJob = null

        if (canReverseSameClosingTarget) {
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
            activeTarget = target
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

        if (pickedRetiring != null) {
            retiringFlights = retiringFlights.filterNot { it === pickedRetiring }
            pickedRetiring.job?.cancel()
            pickedRetiring.dissolveJob?.cancel()

            openSessionId += 1L
            activeCoverPainter = pickedRetiring.coverPainter
            activeCardBackingColor = pickedRetiring.cardBackingColor
            activeCardIsLightBackdrop = pickedRetiring.isLightBackdrop
            isHeroArtworkComposed = false
            isSourceArtworkComposed = true
            closingFromScrolledHero = false
            closingFromMidOpen = false
            reversingFromTightClose = !pickedRetiring.closingFromMidOpen &&
                pickedRetiring.closingOriginRect == null &&
                abs(pickedRetiring.offsetPx.x) < 1f &&
                abs(pickedRetiring.offsetPx.y) < 1f
            isOffscreenDissolving = false
            navPushHandoffTargetEntryId = null
            heroArtworkBoundsInRoot = pickedRetiring.heroArtworkBoundsInRoot
            liveActiveAnchorBoundsInRoot = pickedRetiring.liveBoundsInRoot
            liveActiveAnchorVisibleBoundsInRoot = pickedRetiring.liveVisibleBoundsInRoot
            closingOriginRect = null
            closingOriginCornerPx = null
            val pickedP = resolveRetiringEffectiveVisualProgress(pickedRetiring)
            val pickedOff = pickedRetiring.offsetPx
            pendingInitialProgress = pickedP
            pendingInitialOffset = pickedOff
            activeTarget = target
            activeAnchor = anchor
            settledHandoffLatched = false
            phase = JellyZoomPhase.OPENING

            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(pickedP)
                offsetXAnim.snapTo(pickedOff.x)
                offsetYAnim.snapTo(pickedOff.y)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
                awaitNextFrame()
                if (myEpoch != transitionEpoch) return@launch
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
        activeTarget = target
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
            // Let the hosted detail screen finish initial composition & layout offscreen on Frame 0
            // before starting the 120Hz zoom spring so Frame 0 never stutters.
            awaitNextFrame()
            if (myEpoch != transitionEpoch) return@launch
            animateOpenToSettled(myEpoch)
        }
    }

    /**
     * Demotes the live `CLOSING` session into an independent [AlbumZoomRetiringFlight] so a new
     * session can start immediately while the previous cover keeps shrinking in parallel with
     * C0/C1 continuity (same position, same spring velocities).
     */
    private fun demoteActiveClosingToRetiring() {
        if (!isActive || phase != JellyZoomPhase.CLOSING || isOffscreenDissolving) return
        if (navPushHandoffTargetEntryId != null) return
        val curTarget = activeTarget ?: return
        val curAnchor = activeAnchor ?: return
        val curP = progress.coerceIn(0f, 1f)
        val curOff = offsetPx
        if (JellyZoomTransitionMath.isCloseVisuallySettled(curP, curOff)) return

        val initPVel = if (activeAnimationEpoch == transitionEpoch) progressAnim.velocity else 0f
        val initOffVel = if (activeAnimationEpoch == transitionEpoch) {
            Offset(offsetXAnim.velocity, offsetYAnim.velocity)
        } else {
            Offset.Zero
        }

        val flight = AlbumZoomRetiringFlight(
            id = nextRetiringFlightId++,
            target = curTarget,
            anchor = curAnchor,
            coverPainter = activeCoverPainter ?: resolveSourceCoverPainter(curAnchor.sourceKey),
            cardBackingColor = activeCardBackingColor,
            isLightBackdrop = activeCardIsLightBackdrop,
            heroArtworkBoundsInRoot = heroArtworkBoundsInRoot,
            closingOriginRect = closingOriginRect,
            closingOriginCornerPx = closingOriginCornerPx,
            closingFromScrolledHero = closingFromScrolledHero,
            closingFromMidOpen = closingFromMidOpen,
            progressAnim = Animatable(curP),
            offsetXAnim = Animatable(curOff.x),
            offsetYAnim = Animatable(curOff.y),
            dissolveAlphaAnim = Animatable(1f),
            initialLiveBoundsInRoot = liveActiveAnchorBoundsInRoot,
            initialLiveVisibleBoundsInRoot = liveActiveAnchorVisibleBoundsInRoot,
        )
        if (retiringFlights.size >= MAX_RETIRING_FLIGHTS) {
            val oldest = retiringFlights.first()
            oldest.job?.cancel()
            oldest.job = null
            oldest.dissolveJob?.cancel()
            oldest.dissolveJob = null
            retiringFlights = retiringFlights.drop(1)
        }
        retiringFlights = retiringFlights + flight

        flight.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val closeSpec = JellyZoomTransitionMath.CloseProfile.toSpringSpec(timeScale)
            val offsetSpec = JellyZoomTransitionMath.FlingReturnOffsetProfile.toSpringSpec(timeScale)
            var settledEarly = false
            fun checkEarlySettle() {
                if (settledEarly) return
                if (
                    JellyZoomTransitionMath.isCloseVisuallySettled(
                        rawProgress = flight.progressAnim.value,
                        offsetPx = Offset(flight.offsetXAnim.value, flight.offsetYAnim.value),
                    )
                ) {
                    settledEarly = true
                    this@launch.cancel()
                }
            }
            try {
                coroutineScope {
                    launch {
                        flight.progressAnim.animateTo(
                            targetValue = 0f,
                            animationSpec = closeSpec,
                            initialVelocity = initPVel,
                        ) { checkEarlySettle() }
                    }
                    launch {
                        flight.offsetXAnim.animateTo(
                            targetValue = 0f,
                            animationSpec = offsetSpec,
                            initialVelocity = initOffVel.x,
                        ) { checkEarlySettle() }
                    }
                    launch {
                        flight.offsetYAnim.animateTo(
                            targetValue = 0f,
                            animationSpec = offsetSpec,
                            initialVelocity = initOffVel.y,
                        ) { checkEarlySettle() }
                    }
                }
            } finally {
                removeRetiringFlight(flight)
                flight.dissolveJob?.cancel()
                flight.dissolveJob = null
            }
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
        return true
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
                closingOriginCornerPx = computeDragStartCornerRadiusPx(
                    phase = JellyZoomPhase.DRAGGING,
                    rawProgress = currentP,
                    offsetPx = currentOffset,
                    baseCornerRadiusPx = releaseFrame.containerCornerRadiusPx,
                    densityPxPerDp = dp,
                )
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
        clearRetiringFlights()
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

    /**
     * Starts (or restarts) the off-edge dissolve for a retiring flight whose source card scrolled
     * out of the viewport or was recycled, mirroring the active session's offscreen dissolve.
     */
    private fun beginRetiringOffscreenDissolve(flight: AlbumZoomRetiringFlight) {
        if (flight.isOffscreenDissolving) return
        if (retiringFlights.none { it === flight }) return
        if (flight.progress <= 0.02f && hypot(flight.offsetPx.x, flight.offsetPx.y) <= 4f) {
            flight.job?.cancel()
            flight.job = null
            removeRetiringFlight(flight)
            return
        }
        flight.isOffscreenDissolving = true
        flight.dissolveJob?.cancel()
        flight.dissolveJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            flight.dissolveAlphaAnim.snapTo(1f)
            val safeScale = if (timeScale.isFinite()) timeScale.coerceAtLeast(0.1f) else 1f
            val durationMs = (OFFSCREEN_DISSOLVE_DURATION_MS / safeScale).toInt().coerceIn(60, 420)
            flight.dissolveAlphaAnim.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = durationMs,
                    easing = FastOutSlowInEasing,
                ),
            )
            flight.job?.cancel()
            flight.job = null
            removeRetiringFlight(flight)
        }
    }

    private fun removeRetiringFlight(flight: AlbumZoomRetiringFlight) {
        if (retiringFlights.none { it === flight }) return
        retiringFlights = retiringFlights.filterNot { it === flight }
    }

    private fun clearRetiringFlights() {
        val flights = retiringFlights
        if (flights.isEmpty()) return
        retiringFlights = emptyList()
        flights.forEach { flight ->
            flight.job?.cancel()
            flight.job = null
            flight.dissolveJob?.cancel()
            flight.dissolveJob = null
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
        activeTarget = null
        activeAnchor = null
        activeCoverPainter = null
        activeCardBackingColor = Color.Transparent
        activeCardIsLightBackdrop = false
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
        frameMemo.clear()
        phase = JellyZoomPhase.SETTLED
    }

    internal class AlbumZoomFrameMemo {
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
        private var lastReversingFromTightClose: Boolean = false
        private var lastSourceCornerDp: Float = Float.NaN
        private var lastScreenCornerPx: Float = Float.NaN
        private var lastDensityPxPerDp: Float = Float.NaN
        private var lastHandingOffToNavPush: Boolean = false
        private var lastOpeningFromFloatingPreview: Boolean = false
        private var lastOpeningScrimAlpha: Float = Float.NaN
        private var cached: JellyZoomFrame? = null

        fun clear() {
            cached = null
        }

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
            reversingFromTightClose: Boolean,
            sourceCornerDp: Float,
            screenCornerPx: Float,
            densityPxPerDp: Float,
            isHandingOffToNavPush: Boolean,
            isOpeningFromFloatingPreview: Boolean,
            openingScrimAlpha: Float,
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
                closingFromMidOpen == lastClosingFromMidOpen &&
                reversingFromTightClose == lastReversingFromTightClose &&
                sourceCornerDp == lastSourceCornerDp &&
                screenCornerPx == lastScreenCornerPx &&
                densityPxPerDp == lastDensityPxPerDp &&
                isHandingOffToNavPush == lastHandingOffToNavPush &&
                isOpeningFromFloatingPreview == lastOpeningFromFloatingPreview &&
                openingScrimAlpha == lastOpeningScrimAlpha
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
            lastReversingFromTightClose = reversingFromTightClose
            lastSourceCornerDp = sourceCornerDp
            lastScreenCornerPx = screenCornerPx
            lastDensityPxPerDp = densityPxPerDp
            lastHandingOffToNavPush = isHandingOffToNavPush
            lastOpeningFromFloatingPreview = isOpeningFromFloatingPreview
            lastOpeningScrimAlpha = openingScrimAlpha
            cached = next
            return next
        }
    }

    companion object {
        internal const val OFFSCREEN_DISSOLVE_DURATION_MS: Float = 95f
        internal const val MIN_OPENING_DRAG_TAKEOVER_PROGRESS: Float = 0.35f
        internal const val MAX_RETIRING_FLIGHTS: Int = 3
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
