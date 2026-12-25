package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize

/** Records a layer's unscaled 1:1 [LayoutCoordinates] into [rootRef] via a zero-`composed` node. */
fun Modifier.mochiCardExpandCoordinateRoot(
    rootRef: MochiCardExpandCoordinateRootRef,
): Modifier = this then MochiCardExpandCoordRootElement(rootRef)

private data class MochiCardExpandCoordRootElement(
    val rootRef: MochiCardExpandCoordinateRootRef,
) : ModifierNodeElement<MochiCardExpandCoordRootNode>() {
    override fun create(): MochiCardExpandCoordRootNode = MochiCardExpandCoordRootNode(rootRef)
    override fun update(node: MochiCardExpandCoordRootNode) {
        node.update(rootRef)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "mochiCardExpandCoordinateRoot"
    }
}

private class MochiCardExpandCoordRootNode(
    private var rootRef: MochiCardExpandCoordinateRootRef,
) : Modifier.Node(), LayoutAwareModifierNode {
    private var lastCoords: LayoutCoordinates? = null

    fun update(next: MochiCardExpandCoordinateRootRef) {
        if (rootRef !== next) {
            if (rootRef.coordinates === lastCoords) rootRef.coordinates = null
            rootRef = next
            if (isAttached) rootRef.coordinates = lastCoords?.takeIf { it.isAttached }
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        rootRef.coordinates = coordinates
    }

    override fun onDetach() {
        if (rootRef.coordinates === lastCoords) rootRef.coordinates = null
        lastCoords = null
    }
}

/**
 * Registers a vertical list row as a Mochi wide-card expand source.
 *
 * Uses a zero-`composed` [Modifier.Node] with zero idle [GraphicsLayer] allocations: when a flight
 * begins, records the row ONCE per `(size, flightVersion, phase)` into an `Offscreen` layer and
 * suppresses in-place drawing so the expanding container renders the exact captured pixels.
 */
fun Modifier.mochiCardExpandSource(
    key: MochiCardExpandKey?,
    sourceId: String,
    cornerRadius: Dp,
    containerColor: Color,
    explicitParentRoute: BrowseRoute? = null,
): Modifier {
    val resolvedKey = key ?: return this
    return this then MochiCardExpandSourceElement(
        key = resolvedKey,
        sourceId = sourceId,
        cornerRadius = cornerRadius,
        containerColor = containerColor,
        explicitParentRoute = explicitParentRoute,
    )
}

private data class MochiCardExpandSourceElement(
    val key: MochiCardExpandKey,
    val sourceId: String,
    val cornerRadius: Dp,
    val containerColor: Color,
    val explicitParentRoute: BrowseRoute?,
) : ModifierNodeElement<MochiCardExpandSourceNode>() {
    override fun create(): MochiCardExpandSourceNode = MochiCardExpandSourceNode(
        key = key,
        sourceId = sourceId,
        cornerRadius = cornerRadius,
        containerColor = containerColor,
        explicitParentRoute = explicitParentRoute,
    )

    override fun update(node: MochiCardExpandSourceNode) {
        node.update(key, sourceId, cornerRadius, containerColor, explicitParentRoute)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mochiCardExpandSource"
        properties["key"] = key
        properties["sourceId"] = sourceId
    }
}

private class MochiCardExpandSourceNode(
    private var key: MochiCardExpandKey,
    private var sourceId: String,
    private var cornerRadius: Dp,
    private var containerColor: Color,
    private var explicitParentRoute: BrowseRoute?,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode,
    PointerInputModifierNode {

    private var registry: MochiCardExpandRegistry? = null
    private var registeredKey: MochiCardExpandKey? = null
    private var registeredSourceId: String? = null
    private var registeredParentRoute: BrowseRoute = BrowseRoute.TabRoot
    private var slotRef: MochiCardExpandRegistry.SourceSlot? = null
    private var lastCoords: LayoutCoordinates? = null
    private var layer: GraphicsLayer? = null
    private var recordedVersion: Int = -1
    private var recordedPhase: Int = -1
    private var recordedTargetRevision: Int = -1
    private var recordedSize: Size = Size.Unspecified

    override fun onAttach() {
        sync(coordinates = null)
    }

    override fun onDetach() {
        releaseLayer()
        unregisterPrevious()
        lastCoords = null
    }

    fun update(
        key: MochiCardExpandKey,
        sourceId: String,
        cornerRadius: Dp,
        containerColor: Color,
        explicitParentRoute: BrowseRoute?,
    ) {
        val changed = this.key != key || this.sourceId != sourceId ||
            this.cornerRadius != cornerRadius || this.containerColor != containerColor
        this.key = key
        this.sourceId = sourceId
        this.cornerRadius = cornerRadius
        this.containerColor = containerColor
        this.explicitParentRoute = explicitParentRoute
        if (changed) resetRecording()
        if (isAttached) sync(lastCoords)
    }

    private fun unregisterPrevious() {
        val oldKey = registeredKey
        val oldId = registeredSourceId
        if (oldKey != null && oldId != null) registry?.unregisterSource(oldKey, oldId)
        slotRef = null
        registeredKey = null
        registeredSourceId = null
        registry = null
    }

    private fun releaseLayer() {
        layer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        layer = null
        slotRef?.layer = null
        slotRef?.recordedSize = Size.Zero
        resetRecording()
    }

    private fun resetRecording() {
        recordedVersion = -1
        recordedPhase = -1
        recordedTargetRevision = -1
        recordedSize = Size.Unspecified
    }

    private fun sync(coordinates: LayoutCoordinates?) {
        val nextRegistry = currentValueOf(LocalMochiCardExpandRegistry)
        val parentRoute = explicitParentRoute ?: currentValueOf(LocalMochiCardExpandParentRoute)
        val coordRoot = currentValueOf(LocalMochiCardExpandCoordinateRoot)
        val topChromeKey = currentValueOf(LocalAlbumZoomTopChromeKey)
        if (nextRegistry == null) {
            unregisterPrevious()
            return
        }
        if (registeredKey != null && registeredSourceId != null &&
            (registry !== nextRegistry || registeredKey != key || registeredSourceId != sourceId)
        ) {
            unregisterPrevious()
        }
        registry = nextRegistry
        registeredKey = key
        registeredSourceId = sourceId
        registeredParentRoute = parentRoute
        val safeCorner = if (cornerRadius.value.isFinite()) cornerRadius.value.coerceAtLeast(0f) else 0f
        slotRef = nextRegistry.registerOrUpdateSource(
            key = key,
            sourceId = sourceId,
            parentRoute = parentRoute,
            cornerRadiusDp = safeCorner,
            containerColor = containerColor,
            topChromeKey = topChromeKey,
            coordinates = coordinates,
            coordinateRoot = coordRoot,
        ).also { slot ->
            slot.layer = layer
            if (recordedSize != Size.Unspecified) slot.recordedSize = recordedSize
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        sync(coordinates)
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass == PointerEventPass.Initial && pointerEvent.type == PointerEventType.Press) {
            registry?.selectSourceForNextTransition(key, registeredParentRoute, sourceId)
        }
    }

    override fun onCancelPointerInput() = Unit

    override fun ContentDrawScope.draw() {
        val reg = registry ?: currentValueOf(LocalMochiCardExpandRegistry)
        if (reg == null || !reg.isActiveFlightSource(key, sourceId)) {
            if (layer != null) releaseLayer()
            drawContent()
            return
        }
        reg.refreshLiveSourceIfActive(key, sourceId)
        if (!reg.shouldHideSourceRow(key, sourceId)) {
            drawContent()
            return
        }
        if (size.width < 1f || size.height < 1f) {
            resetRecording()
            return
        }
        val version = reg.activeFlightVersion
        val targetRev = reg.activeTargetRevision
        val sharedMask = (if (reg.isSharedFlightActiveForSource(key, sourceId, MochiCardExpandSharedSlot.COVER)) 4 else 0) or
            (if (reg.isSharedFlightActiveForSource(key, sourceId, MochiCardExpandSharedSlot.TITLE)) 8 else 0)
        val phase = (if (reg.isActiveFlightClosing) 1 else 0) or (if (reg.isActivePredictiveBack) 2 else 0) or sharedMask
        val existing = layer
        if (existing != null && recordedVersion == version && recordedPhase == phase &&
            recordedTargetRevision == targetRev && recordedSize == size
        ) {
            return
        }
        val targetLayer = existing ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        targetLayer.compositingStrategy = CompositingStrategy.Offscreen
        targetLayer.record { this@draw.drawContent() }
        recordedVersion = version
        recordedPhase = phase
        recordedTargetRevision = targetRev
        recordedSize = size
        slotRef?.layer = targetLayer
        slotRef?.recordedSize = size
        reg.notifyLayerCaptured()
    }
}
