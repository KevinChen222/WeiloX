package com.amplayer.navidrome.ui.navigation

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.CompositingStrategy as GraphicsCompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Tracks a Home / Library / Artist album card's root-space coordinates passively in [boundsRef]
 * via a zero-`composed {}` [Modifier.Node] (`LayoutAwareModifierNode` + `DrawModifierNode`) and
 * suppresses ONLY the source card's draw while [LocalAlbumZoomController] owns the shared zoom
 * transition for [sourceKey] — eliminating per-card `composed {}`, `DisposableEffect`,
 * `onGloballyPositioned`, and idle `graphicsLayer` allocations during 120Hz scrolling.
 */
fun Modifier.albumZoomSourceArtwork(
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
): Modifier = this then AlbumZoomSourceArtworkElement(
    sourceKey = sourceKey,
    boundsRef = boundsRef,
)

private data class AlbumZoomSourceArtworkElement(
    val sourceKey: String,
    val boundsRef: AlbumTileBoundsRef,
) : ModifierNodeElement<AlbumZoomSourceArtworkNode>() {
    override fun create(): AlbumZoomSourceArtworkNode = AlbumZoomSourceArtworkNode(
        sourceKey = sourceKey,
        boundsRef = boundsRef,
    )

    override fun update(node: AlbumZoomSourceArtworkNode) {
        node.update(sourceKey = sourceKey, boundsRef = boundsRef)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "albumZoomSourceArtwork"
        properties["sourceKey"] = sourceKey
    }
}

private class AlbumZoomSourceArtworkNode(
    private var sourceKey: String,
    private var boundsRef: AlbumTileBoundsRef,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode {

    private var registeredKey: String? = null
    private var registeredController: AlbumZoomController? = null
    private val liveBoundsResolver: () -> AlbumZoomLiveAnchorSnapshot? = {
        val controller = registeredController
        if (controller != null) {
            computeLiveRestingSnapshot(controller, boundsRef.coordinates)
        } else {
            null
        }
    }

    override fun onAttach() {
        syncBinding()
    }

    override fun onDetach() {
        boundsRef.coordinates = null
        boundsRef.topChromeKey = null
        registeredKey?.let { key ->
            registeredController?.unregisterSourceLiveBoundsResolver(key, liveBoundsResolver)
            registeredController?.onSourceArtworkDisposed(key)
        }
        registeredKey = null
        registeredController = null
    }

    fun update(sourceKey: String, boundsRef: AlbumTileBoundsRef) {
        val oldBoundsRef = this.boundsRef
        this.sourceKey = sourceKey
        this.boundsRef = boundsRef
        if (oldBoundsRef !== boundsRef) {
            oldBoundsRef.coordinates = null
            oldBoundsRef.topChromeKey = null
        }
        if (isAttached) {
            syncBinding()
        }
    }

    private fun syncBinding(): AlbumZoomController? {
        val controller = currentValueOf(LocalAlbumZoomController)
        boundsRef.topOcclusionPxProvider = currentValueOf(LocalAlbumZoomTopOcclusionPx)
        boundsRef.topChromeKey = currentValueOf(LocalAlbumZoomTopChromeKey)
        if (registeredKey != sourceKey || registeredController !== controller) {
            registeredKey?.let { oldKey ->
                registeredController?.unregisterSourceLiveBoundsResolver(oldKey, liveBoundsResolver)
                registeredController?.onSourceArtworkDisposed(oldKey)
            }
            registeredKey = sourceKey
            registeredController = controller
            controller?.registerSourceLiveBoundsResolver(sourceKey, liveBoundsResolver)
            controller?.onSourceArtworkComposed(sourceKey)
        }
        return controller
    }

    private fun computeLiveRestingSnapshot(
        controller: AlbumZoomController,
        coordinates: LayoutCoordinates?,
    ): AlbumZoomLiveAnchorSnapshot? {
        val coords = coordinates?.takeIf { it.isAttached } ?: return null
        val unclipped = coords.unclippedBoundsInRoot()
        if (unclipped.isEmpty) return null
        val rawVisible = coords.boundsInRoot().takeIf { !it.isEmpty }
        // Layer 0 is depth-scaled during the zoom, so live coordinates arrive scaled around the
        // stage pivot: undo it exactly before storing/forwarding the resting source geometry.
        val scale = controller.currentUnderlayScale
        val pivot = controller.underlayPivotInRoot
        val restingUnclipped = unscaleRectAroundPivot(unclipped, pivot, scale)
        val restingRawVisible = rawVisible?.let { unscaleRectAroundPivot(it, pivot, scale) }
        val effectiveVisible = applyTopOcclusionToVisibleRect(
            unclippedBoundsInRoot = restingUnclipped,
            visibleBoundsInRoot = restingRawVisible,
            topOcclusionBottomPx = boundsRef.topOcclusionPxProvider?.invoke() ?: 0f,
        )
        boundsRef.boundsInRoot = restingUnclipped
        boundsRef.rawVisibleBoundsInRoot = restingRawVisible
        boundsRef.visibleBoundsInRoot = effectiveVisible
        return AlbumZoomLiveAnchorSnapshot(
            boundsInRoot = restingUnclipped,
            visibleBoundsInRoot = effectiveVisible,
        )
    }

    private fun updateLiveZoomBoundsIfActive(
        controller: AlbumZoomController?,
        coordinates: LayoutCoordinates?,
    ) {
        if (controller == null || !controller.isTrackingSourceBounds(sourceKey)) return
        val snapshot = computeLiveRestingSnapshot(controller, coordinates) ?: return
        controller.updateLiveSourceBounds(
            sourceKey = sourceKey,
            boundsInRoot = snapshot.boundsInRoot,
            visibleBoundsInRoot = snapshot.visibleBoundsInRoot,
        )
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        boundsRef.coordinates = coordinates
        val controller = syncBinding()
        updateLiveZoomBoundsIfActive(controller, coordinates)
    }

    override fun ContentDrawScope.draw() {
        val controller = registeredController ?: currentValueOf(LocalAlbumZoomController)
        if (controller != null && controller.isTrackingSourceBounds(sourceKey)) {
            updateLiveZoomBoundsIfActive(controller, boundsRef.coordinates)
        }
        if (controller?.isSourceHidden(sourceKey) != true) {
            drawContent()
        }
    }
}

/**
 * Wraps a browse screen's floating top chrome (`AmTopProgressiveScrim` plus floating `<` / inline
 * title / `排序` / `[ ☆ | ••• ]` / server pill / avatar controls) so that:
 * - While idle or scrolling (`shouldProxySourceTopChrome == false`), records into a hardware
 *   [GraphicsLayer] (`drawContent()` runs once) and immediately blits it via `drawLayer` so a
 *   pristine, artwork-refracted snapshot is ALREADY warm before any tap (0-frame Open blackout).
 * - While an album zoom launched from this screen is active (`shouldProxySourceTopChrome == true`),
 *   suppresses drawing on Layer 0 (`0x + 1x = 1.0x`, zero double-blend) and re-records `chromeLayer`
 *   live from `topBarBackdrop` whenever the proxied top chrome is visible (`proxyAlpha > 0.001f`)
 *   and motion or scrolling is active, skipping work completely while `p >= 0.44` or settled.
 */
fun Modifier.albumZoomSourceTopChrome(
    key: AlbumZoomTopChromeKey,
): Modifier = composed {
    val anchorRegistry = LocalAnchorCardRegistry.current
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val zoomController = LocalAlbumZoomController.current ?: return@composed this
    val chromeLayer = rememberGraphicsLayer()
    val chromeState = remember(chromeLayer) { AlbumZoomSourceTopChromeState(chromeLayer) }
    DisposableEffect(zoomController, key, chromeState) {
        zoomController.registerSourceTopChrome(key, chromeState)
        onDispose {
            chromeState.hasRecorded = false
            chromeState.recordedSize = IntSize.Zero
            zoomController.unregisterSourceTopChrome(key, chromeState)
        }
    }
    this
        .onGloballyPositioned { coords ->
            if (coords.isAttached) {
                val rawPos = coords.positionInRoot()
                val pos = if (anchorRegistry != null && abs(anchorRegistry.currentUnderlayScale - 1f) > 1e-4f) {
                    unscalePointAroundPivot(rawPos, anchorRegistry.underlayPivotInRoot, anchorRegistry.currentUnderlayScale)
                } else {
                    unscalePointAroundPivot(rawPos, zoomController.underlayPivotInRoot, zoomController.currentUnderlayScale)
                }
                if (pos.x.isFinite() && pos.y.isFinite() &&
                    (abs(chromeState.originInRoot.x - pos.x) > 0.5f || abs(chromeState.originInRoot.y - pos.y) > 0.5f)
                ) chromeState.originInRoot = pos
            }
        }
        .drawWithCache {
            val widthPx = size.width.roundToInt(); val heightPx = size.height.roundToInt(); val currentSize = IntSize(widthPx, heightPx)
            onDrawWithContent {
                val mochiReg = mochiCardRegistry
                if (mochiReg != null && mochiReg.shouldProxyTopChrome(key)) {
                    if (mochiReg.currentTopChromeAlpha() <= 0.001f) return@onDrawWithContent
                    if (widthPx > 0 && heightPx > 0) {
                        if (!chromeState.hasRecorded || chromeState.recordedSize != currentSize) {
                            chromeLayer.record(size = currentSize) { this@onDrawWithContent.drawContent() }
                            chromeState.recordedSize = currentSize; chromeState.hasRecorded = true
                        }
                        return@onDrawWithContent
                    }
                }
                val registry = anchorRegistry
                if (registry != null && registry.shouldProxyTopChrome(key)) {
                    if (registry.currentTopChromeAlpha() <= 0.001f) return@onDrawWithContent
                    registry.observeTopChromeMotionFrame()
                    if (widthPx > 0 && heightPx > 0) {
                        chromeLayer.record(size = currentSize) { this@onDrawWithContent.drawContent() }
                        chromeState.recordedSize = currentSize
                        if (!chromeState.hasRecorded) chromeState.hasRecorded = true
                        return@onDrawWithContent
                    }
                }
                if (!zoomController.shouldProxySourceTopChrome(key)) {
                    if (widthPx > 0 && heightPx > 0) {
                        chromeLayer.record(size = currentSize) { this@onDrawWithContent.drawContent() }
                        chromeState.recordedSize = currentSize
                        if (!chromeState.hasRecorded) chromeState.hasRecorded = true
                        val bottomInRoot = Snapshot.withoutReadObservation { chromeState.originInRoot.y } + heightPx.toFloat()
                        anchorRegistry?.updateTopChromeBottom(key = key, bottomInRoot = bottomInRoot)
                        mochiCardRegistry?.updateTopChromeBottom(key = key, bottomInRoot = bottomInRoot)
                        drawLayer(chromeLayer)
                    } else drawContent()
                    return@onDrawWithContent
                }
                if (zoomController.currentSourceTopChromeAlpha() <= 0.001f) return@onDrawWithContent
                val isTransitioning = zoomController.isTransitioning
                val isBackdropFrozen = zoomController.shouldFreezeSourceTopChromeBackdrop(key)
                if (isTransitioning && !isBackdropFrozen) {
                    @Suppress("UNUSED_VARIABLE") val observedOffset = zoomController.offsetPx
                    @Suppress("UNUSED_VARIABLE") val observedPainter = zoomController.activeCoverPainter
                    @Suppress("UNUSED_VARIABLE") val observedHeroBounds = zoomController.heroArtworkBoundsInRoot
                }
                if (shouldReRecordProxiedTopChrome(
                        chromeState.hasRecorded, chromeState.recordedSize, currentSize,
                        zoomController.hasActiveSourceScrolled(), isTransitioning, isBackdropFrozen,
                    )
                ) {
                    chromeLayer.record(size = currentSize) { this@onDrawWithContent.drawContent() }
                    chromeState.recordedSize = currentSize
                    if (!chromeState.hasRecorded) chromeState.hasRecorded = true
                }
            }
        }
}

internal const val ALBUM_ZOOM_UNDERLAY_BLUR_DOWNSAMPLE: Int = 4
internal const val ALBUM_ZOOM_HIDE_UNDERLAY_OCCLUSION_PROGRESS: Float = 0.995f

internal fun computeAlbumZoomUnderlayBlurLowRadiusPx(
    densityPxPerDp: Float,
    maxBlurDp: Float = ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP,
    downsample: Int = ALBUM_ZOOM_UNDERLAY_BLUR_DOWNSAMPLE,
): Float {
    val d = if (densityPxPerDp.isFinite() && densityPxPerDp > 0f) densityPxPerDp else 1f
    val r = (if (maxBlurDp.isFinite()) maxBlurDp.coerceAtLeast(0f) else 0f) * d
    val k = downsample.coerceIn(1, 8)
    if (k <= 1) return r.coerceAtLeast(0.5f)
    val sigma = 0.57735f * r + 0.5f
    val interp = k / 2.45f
    val lowSigma = sqrt((sigma * sigma - interp * interp).coerceAtLeast(0f)) / k
    return ((lowSigma - 0.5f) / 0.57735f).coerceAtLeast(0.5f)
}

internal fun computeAlbumZoomUnderlayBlurOverlayAlpha(
    effectiveBlurDp: Float,
    isUserScrolling: Boolean,
    maxBlurDp: Float = ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP,
): Float {
    if (isUserScrolling || !effectiveBlurDp.isFinite() || !maxBlurDp.isFinite() || maxBlurDp <= 0.001f) return 0f
    val t = (effectiveBlurDp / maxBlurDp).coerceIn(0f, 1f)
    return if (t <= 0.005f) 0f else (t * t * (3f - 2f * t)).coerceIn(0f, 1f)
}

internal fun shouldHideOccludedBrowseUnderlayOnCloseLaunch(
    isActive: Boolean, phase: JellyZoomPhase, hasActiveDynamicClosingCard: Boolean,
    isHandingOffToNavPush: Boolean, isOffscreenDissolving: Boolean, isUserScrolling: Boolean,
    progress: Float, dissolveAlpha: Float, retiringUnderlayFactor: Float, offsetPx: Offset,
): Boolean = isActive && phase == JellyZoomPhase.CLOSING && hasActiveDynamicClosingCard &&
    !isHandingOffToNavPush && !isOffscreenDissolving && !isUserScrolling &&
    progress.isFinite() && progress >= ALBUM_ZOOM_HIDE_UNDERLAY_OCCLUSION_PROGRESS &&
    dissolveAlpha.isFinite() && dissolveAlpha >= 0.99f &&
    (!retiringUnderlayFactor.isFinite() || retiringUnderlayFactor <= 0.001f) &&
    offsetPx.x.isFinite() && offsetPx.y.isFinite() && abs(offsetPx.x) <= 0.5f && abs(offsetPx.y) <= 0.5f

internal fun shouldRecordAlbumZoomUnderlayBlurSnapshot(
    isBlurActive: Boolean, hasBlurEffect: Boolean, currentSize: IntSize,
    hasRecorded: Boolean, recordedSize: IntSize, recordedContentKey: Any?, effectiveKey: Any?,
): Boolean = isBlurActive && hasBlurEffect && currentSize.width > 1 && currentSize.height > 1 &&
    (!hasRecorded || recordedSize != currentSize || recordedContentKey != effectiveKey)

internal fun shouldPreWarmAlbumZoomUnderlayBlur(
    supportsBlur: Boolean, isActive: Boolean, phase: JellyZoomPhase, hasPredictiveBackPreCapturedFrame: Boolean,
    isHandingOffToNavPush: Boolean, isOffscreenDissolving: Boolean, isUserScrolling: Boolean,
    progress: Float, dissolveAlpha: Float,
): Boolean = supportsBlur && isActive && phase == JellyZoomPhase.SETTLED && hasPredictiveBackPreCapturedFrame &&
    !isHandingOffToNavPush && !isOffscreenDissolving && !isUserScrolling &&
    progress.isFinite() && progress >= 0.99f && dissolveAlpha.isFinite() && dissolveAlpha >= 0.99f

internal fun shouldRetainAlbumZoomUnderlayBlurSnapshot(
    isBlurActive: Boolean, isPreWarm: Boolean, supportsBlur: Boolean, isActive: Boolean,
    phase: JellyZoomPhase, isUserScrolling: Boolean, progress: Float,
): Boolean = isBlurActive || isPreWarm || (
    supportsBlur && isActive && phase == JellyZoomPhase.CLOSING && !isUserScrolling && progress.isFinite() && progress >= 0.90f
)

@Stable
private class AlbumZoomUnderlayBlurState {
    var hasRecorded: Boolean by mutableStateOf(false)
    var recordedSize: IntSize = IntSize.Zero; var recordedLowSize: IntSize = IntSize.Zero; var recordedContentKey: Any? = null
}

/**
 * Single-capture `1/4x` cached underlay blur overlay for Layer 0 during [AlbumZoom] flights:
 * pre-warms during predictive-back lead-in, retains across Commit Frame 0 -> Frame 1, and
 * crossfades via `ModulateAlpha` (0 `1080x2340` Offscreen FBOs, 0 `RenderEffect` on replay).
 */
@Composable
internal fun AlbumZoomUnderlayBlurOverlay(
    albumZoomController: AlbumZoomController, reduceMotion: Boolean,
    isUserScrollingProvider: () -> Boolean, contentKey: Any?,
    modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit,
) {
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !reduceMotion
    val density = LocalDensity.current
    val blurEffect = remember(density.density, supportsBlur) {
        if (!supportsBlur) null
        else computeAlbumZoomUnderlayBlurLowRadiusPx(density.density).let { low -> BlurEffect(low, low, TileMode.Clamp) }
    }
    val blurState = remember { AlbumZoomUnderlayBlurState() }
    val innerLayer = rememberGraphicsLayer()
    val outerLayer = rememberGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val isBlurActive by remember(albumZoomController, supportsBlur, reduceMotion) {
        derivedStateOf {
            if (!supportsBlur || isUserScrollingProvider()) false
            else computeEffectiveAlbumZoomUnderlayBlurDp(
                albumZoomController.isActive, albumZoomController.phase, albumZoomController.isHandingOffToNavPush,
                albumZoomController.effectiveVisualProgress, albumZoomController.dissolveAlpha, reduceMotion,
                albumZoomController.maxRetiringUnderlayFactor, albumZoomController.isOffscreenDissolving, albumZoomController.offsetPx,
            ) > 0.05f
        }
    }
    val isPreWarm by remember(albumZoomController, supportsBlur) {
        derivedStateOf {
            shouldPreWarmAlbumZoomUnderlayBlur(
                supportsBlur, albumZoomController.isActive, albumZoomController.phase,
                albumZoomController.hasPredictiveBackPreCapturedFrame, albumZoomController.isHandingOffToNavPush,
                albumZoomController.isOffscreenDissolving, isUserScrollingProvider(),
                albumZoomController.effectiveVisualProgress, albumZoomController.dissolveAlpha,
            )
        }
    }
    val shouldRetain by remember(albumZoomController, supportsBlur) {
        derivedStateOf {
            shouldRetainAlbumZoomUnderlayBlurSnapshot(
                isBlurActive, isPreWarm, supportsBlur, albumZoomController.isActive,
                albumZoomController.phase, isUserScrollingProvider(), albumZoomController.effectiveVisualProgress,
            )
        }
    }
    val effectiveKey = contentKey to albumZoomController.openSessionId
    SideEffect {
        if (!shouldRetain || blurState.recordedContentKey != effectiveKey) {
            blurState.hasRecorded = false; blurState.recordedSize = IntSize.Zero
            blurState.recordedLowSize = IntSize.Zero; blurState.recordedContentKey = effectiveKey
            if (!shouldRetain && innerLayer.renderEffect != null) innerLayer.renderEffect = null
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize().drawWithCache {
                val w = size.width.roundToInt(); val h = size.height.roundToInt(); val currentSize = IntSize(w, h)
                onDrawWithContent {
                    drawContent()
                    val alreadyRecorded = Snapshot.withoutReadObservation { blurState.hasRecorded }
                    if (shouldRecordAlbumZoomUnderlayBlurSnapshot(
                            isBlurActive || isPreWarm, blurEffect != null, currentSize, alreadyRecorded,
                            blurState.recordedSize, blurState.recordedContentKey, effectiveKey,
                        )
                    ) {
                        val k = ALBUM_ZOOM_UNDERLAY_BLUR_DOWNSAMPLE.toFloat()
                        val lowSize = IntSize(ceil(w / k).toInt().coerceAtLeast(1), ceil(h / k).toInt().coerceAtLeast(1))
                        val sx = lowSize.width.toFloat() / w.toFloat(); val sy = lowSize.height.toFloat() / h.toFloat()
                        innerLayer.renderEffect = blurEffect
                        innerLayer.record(size = lowSize) { scale(sx, sy, pivot = Offset.Zero) { this@onDrawWithContent.drawContent() } }
                        outerLayer.record(size = lowSize) { drawLayer(innerLayer) }
                        blurState.recordedSize = currentSize; blurState.recordedLowSize = lowSize
                        blurState.recordedContentKey = effectiveKey; blurState.hasRecorded = true
                    }
                }
            },
            content = content,
        )
        if (shouldRetain) {
            Box(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = GraphicsCompositingStrategy.ModulateAlpha
                    alpha = if (isPreWarm) 1f else {
                        val blurDp = computeEffectiveAlbumZoomUnderlayBlurDp(
                            albumZoomController.isActive, albumZoomController.phase, albumZoomController.isHandingOffToNavPush,
                            albumZoomController.effectiveVisualProgress, albumZoomController.dissolveAlpha, reduceMotion,
                            albumZoomController.maxRetiringUnderlayFactor, albumZoomController.isOffscreenDissolving, albumZoomController.offsetPx,
                        )
                        computeAlbumZoomUnderlayBlurOverlayAlpha(blurDp, isUserScrollingProvider())
                    }
                }.drawBehind {
                    val low = blurState.recordedLowSize
                    if (blurState.hasRecorded && low.width > 0 && low.height > 0) {
                        scale(size.width / low.width.toFloat(), size.height / low.height.toFloat(), pivot = Offset.Zero) { drawLayer(outerLayer) }
                    }
                },
            )
        }
    }
}
