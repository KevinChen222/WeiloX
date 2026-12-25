package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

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
                val pos = if (
                    anchorRegistry != null &&
                    kotlin.math.abs(anchorRegistry.currentUnderlayScale - 1f) > 1e-4f
                ) {
                    unscalePointAroundPivot(
                        point = rawPos,
                        pivot = anchorRegistry.underlayPivotInRoot,
                        scale = anchorRegistry.currentUnderlayScale,
                    )
                } else {
                    unscalePointAroundPivot(
                        point = rawPos,
                        pivot = zoomController.underlayPivotInRoot,
                        scale = zoomController.currentUnderlayScale,
                    )
                }
                if (pos.x.isFinite() && pos.y.isFinite() && chromeState.originInRoot != pos) {
                    chromeState.originInRoot = pos
                }
            }
        }
        .drawWithCache {
            val widthPx = size.width.roundToInt()
            val heightPx = size.height.roundToInt()
            val currentSize = IntSize(widthPx, heightPx)
            onDrawWithContent {
                val mochiReg = mochiCardRegistry
                if (mochiReg != null && mochiReg.shouldProxyTopChrome(key)) {
                    if (mochiReg.currentTopChromeAlpha() <= 0.001f) {
                        return@onDrawWithContent
                    }
                    if (widthPx > 0 && heightPx > 0) {
                        if (!chromeState.hasRecorded || chromeState.recordedSize != currentSize) {
                            chromeLayer.record(size = currentSize) {
                                this@onDrawWithContent.drawContent()
                            }
                            chromeState.recordedSize = currentSize
                            chromeState.hasRecorded = true
                        }
                        return@onDrawWithContent
                    }
                }
                val registry = anchorRegistry
                if (registry != null && registry.shouldProxyTopChrome(key)) {
                    val proxyAlpha = registry.currentTopChromeAlpha()
                    if (proxyAlpha <= 0.001f) {
                        return@onDrawWithContent
                    }
                    registry.observeTopChromeMotionFrame()
                    if (widthPx > 0 && heightPx > 0) {
                        chromeLayer.record(size = currentSize) {
                            this@onDrawWithContent.drawContent()
                        }
                        chromeState.recordedSize = currentSize
                        if (!chromeState.hasRecorded) {
                            chromeState.hasRecorded = true
                        }
                        return@onDrawWithContent
                    }
                }
                if (!zoomController.shouldProxySourceTopChrome(key)) {
                    if (widthPx > 0 && heightPx > 0) {
                        chromeLayer.record(size = currentSize) {
                            this@onDrawWithContent.drawContent()
                        }
                        chromeState.recordedSize = currentSize
                        if (!chromeState.hasRecorded) {
                            chromeState.hasRecorded = true
                        }
                        val bottomInRoot = chromeState.originInRoot.y + heightPx.toFloat()
                        anchorRegistry?.updateTopChromeBottom(key = key, bottomInRoot = bottomInRoot)
                        mochiCardRegistry?.updateTopChromeBottom(key = key, bottomInRoot = bottomInRoot)
                        drawLayer(chromeLayer)
                    } else {
                        drawContent()
                    }
                    return@onDrawWithContent
                }
                val proxyAlpha = zoomController.currentSourceTopChromeAlpha()
                if (proxyAlpha <= 0.001f) {
                    return@onDrawWithContent
                }
                val isTransitioning = zoomController.isTransitioning
                if (isTransitioning) {
                    // Observe fling-return offset, async painter arrival, and hero measurement so
                    // proxied chrome re-records whenever the live patched cover updates top blur.
                    @Suppress("UNUSED_VARIABLE")
                    val observedOffset = zoomController.offsetPx
                    @Suppress("UNUSED_VARIABLE")
                    val observedPainter = zoomController.activeCoverPainter
                    @Suppress("UNUSED_VARIABLE")
                    val observedHeroBounds = zoomController.heroArtworkBoundsInRoot
                }
                if (
                    shouldReRecordProxiedTopChrome(
                        hasRecorded = chromeState.hasRecorded,
                        recordedSize = chromeState.recordedSize,
                        currentSize = currentSize,
                        hasScrolledSource = zoomController.hasActiveSourceScrolled(),
                        isTransitioning = isTransitioning,
                    )
                ) {
                    chromeLayer.record(size = currentSize) {
                        this@onDrawWithContent.drawContent()
                    }
                    chromeState.recordedSize = currentSize
                    if (!chromeState.hasRecorded) {
                        chromeState.hasRecorded = true
                    }
                }
            }
        }
}
