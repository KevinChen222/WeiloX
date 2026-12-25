package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp

/**
 * Registers a shared child element inside a source row (e.g., 48dp playlist thumbnail or tight
 * wrap-content row title) to fly inside the expanding container. Cached once per phase; zero idle layers.
 */
fun Modifier.mochiCardExpandSharedSource(
    key: MochiCardExpandKey?,
    sourceId: String,
    slot: MochiCardExpandSharedSlot,
    cornerRadius: Dp = Dp(0f),
    contentScale: ContentScale = if (slot == MochiCardExpandSharedSlot.COVER) ContentScale.Crop else ContentScale.Fit,
): Modifier {
    val resolvedKey = key ?: return this
    return this then MochiCardExpandSharedSourceElement(resolvedKey, sourceId, slot, cornerRadius, contentScale)
}

private data class MochiCardExpandSharedSourceElement(
    val key: MochiCardExpandKey,
    val sourceId: String,
    val slot: MochiCardExpandSharedSlot,
    val cornerRadius: Dp,
    val contentScale: ContentScale,
) : ModifierNodeElement<MochiCardExpandSharedSourceNode>() {
    override fun create(): MochiCardExpandSharedSourceNode =
        MochiCardExpandSharedSourceNode(key, sourceId, slot, cornerRadius, contentScale)

    override fun update(node: MochiCardExpandSharedSourceNode) {
        node.update(key, sourceId, slot, cornerRadius, contentScale)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mochiCardExpandSharedSource"
        properties["key"] = key
        properties["slot"] = slot
    }
}

private class MochiCardExpandSharedSourceNode(
    private var key: MochiCardExpandKey,
    private var sourceId: String,
    private var slot: MochiCardExpandSharedSlot,
    private var cornerRadius: Dp,
    private var contentScale: ContentScale,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode {

    private var registry: MochiCardExpandRegistry? = null
    private var registeredKey: MochiCardExpandKey? = null
    private var registeredSourceId: String? = null
    private var registeredSlot: MochiCardExpandSharedSlot = slot
    private var slotRef: MochiCardExpandSharedStore.SharedSourceSlot? = null
    private var lastCoords: LayoutCoordinates? = null
    private var layer: GraphicsLayer? = null
    private var recordedVersion: Int = -1
    private var recordedPhase: Int = -1
    private var recordedSize: Size = Size.Unspecified

    override fun onAttach() = sync(null)

    override fun onDetach() {
        releaseLayer()
        unregisterPrevious()
        lastCoords = null
    }

    fun update(
        key: MochiCardExpandKey,
        sourceId: String,
        slot: MochiCardExpandSharedSlot,
        cornerRadius: Dp,
        contentScale: ContentScale,
    ) {
        val changed = this.key != key || this.sourceId != sourceId || this.slot != slot
        this.key = key
        this.sourceId = sourceId
        this.slot = slot
        this.cornerRadius = cornerRadius
        this.contentScale = contentScale
        if (changed) resetRecording()
        if (isAttached) sync(lastCoords)
    }

    private fun unregisterPrevious() {
        val oldKey = registeredKey
        val oldId = registeredSourceId
        if (oldKey != null && oldId != null) registry?.sharedStore?.unregisterSource(oldKey, oldId, registeredSlot)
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
        recordedSize = Size.Unspecified
    }

    private fun sync(coordinates: LayoutCoordinates?) {
        val nextRegistry = currentValueOf(LocalMochiCardExpandRegistry)
        val coordRoot = currentValueOf(LocalMochiCardExpandCoordinateRoot)
        if (nextRegistry == null) {
            unregisterPrevious()
            return
        }
        if (registeredKey != null && registeredSourceId != null &&
            (registry !== nextRegistry || registeredKey != key || registeredSourceId != sourceId || registeredSlot != slot)
        ) {
            unregisterPrevious()
        }
        registry = nextRegistry
        registeredKey = key
        registeredSourceId = sourceId
        registeredSlot = slot
        val safeCorner = if (cornerRadius.value.isFinite()) cornerRadius.value.coerceAtLeast(0f) else 0f
        slotRef = nextRegistry.sharedStore.registerSource(
            key = key,
            sourceId = sourceId,
            slot = slot,
            cornerRadiusDp = safeCorner,
            contentScale = contentScale,
            coordinates = coordinates,
            coordinateRoot = coordRoot,
        ).also { s ->
            s.layer = layer
            if (recordedSize != Size.Unspecified) s.recordedSize = recordedSize
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        sync(coordinates)
    }

    override fun ContentDrawScope.draw() {
        val reg = registry ?: currentValueOf(LocalMochiCardExpandRegistry)
        if (reg == null || !reg.isSharedFlightActiveForSource(key, sourceId, slot)) {
            if (layer != null) releaseLayer()
            drawContent()
            return
        }
        if (size.width < 1f || size.height < 1f) {
            resetRecording()
            return
        }
        val version = reg.activeFlightVersion
        val phase = if (reg.isActiveFlightClosing) 1 else 0
        val existing = layer
        if (existing != null && recordedVersion == version && recordedPhase == phase && recordedSize == size) {
            return
        }
        val targetLayer = existing ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        targetLayer.compositingStrategy = CompositingStrategy.Offscreen
        targetLayer.record { this@draw.drawContent() }
        recordedVersion = version
        recordedPhase = phase
        recordedSize = size
        slotRef?.layer = targetLayer
        slotRef?.recordedSize = size
        reg.notifyLayerCaptured()
    }
}

/**
 * Registers a destination page's shared target (e.g., 220dp playlist hero cover, large title, or
 * collapsed inline top-bar title). Suppresses in-place draw during flight (including during
 * `closingLayer` capture) so zero duplicate title or cover ever renders.
 */
fun Modifier.mochiCardExpandSharedTarget(
    slot: MochiCardExpandSharedSlot,
    cornerRadius: Dp = Dp(0f),
    contentScale: ContentScale = if (slot == MochiCardExpandSharedSlot.COVER) ContentScale.Crop else ContentScale.Fit,
    isInlineTopBarTitle: Boolean = false,
    alphaProvider: (() -> Float)? = null,
    explicitKey: MochiCardExpandKey? = null,
): Modifier = this then MochiCardExpandSharedTargetElement(
    slot, cornerRadius, contentScale, isInlineTopBarTitle, alphaProvider, explicitKey,
)

private data class MochiCardExpandSharedTargetElement(
    val slot: MochiCardExpandSharedSlot,
    val cornerRadius: Dp,
    val contentScale: ContentScale,
    val isInlineTopBarTitle: Boolean,
    val alphaProvider: (() -> Float)?,
    val explicitKey: MochiCardExpandKey?,
) : ModifierNodeElement<MochiCardExpandSharedTargetNode>() {
    override fun create(): MochiCardExpandSharedTargetNode = MochiCardExpandSharedTargetNode(
        slot, cornerRadius, contentScale, isInlineTopBarTitle, alphaProvider, explicitKey,
    )

    override fun update(node: MochiCardExpandSharedTargetNode) {
        node.update(slot, cornerRadius, contentScale, isInlineTopBarTitle, alphaProvider, explicitKey)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mochiCardExpandSharedTarget"
        properties["slot"] = slot
        properties["isInlineTopBarTitle"] = isInlineTopBarTitle
    }
}

private class MochiCardExpandSharedTargetNode(
    private var slot: MochiCardExpandSharedSlot,
    private var cornerRadius: Dp,
    private var contentScale: ContentScale,
    private var isInlineTopBarTitle: Boolean,
    private var alphaProvider: (() -> Float)?,
    private var explicitKey: MochiCardExpandKey?,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode {

    private var registry: MochiCardExpandRegistry? = null
    private var registeredKey: MochiCardExpandKey? = null
    private var registeredSlot: MochiCardExpandSharedSlot = slot
    private var registeredInline: Boolean = isInlineTopBarTitle
    private var slotRef: MochiCardExpandSharedStore.SharedTargetSlot? = null
    private var lastCoords: LayoutCoordinates? = null
    private var layer: GraphicsLayer? = null
    private var recordedVersion: Int = -1
    private var recordedPhase: Int = -1
    private var recordedSize: Size = Size.Unspecified

    override fun onAttach() = sync(null)

    override fun onDetach() {
        releaseLayer()
        unregisterPrevious()
        lastCoords = null
    }

    fun update(
        slot: MochiCardExpandSharedSlot,
        cornerRadius: Dp,
        contentScale: ContentScale,
        isInlineTopBarTitle: Boolean,
        alphaProvider: (() -> Float)?,
        explicitKey: MochiCardExpandKey?,
    ) {
        val changed = this.slot != slot || this.isInlineTopBarTitle != isInlineTopBarTitle ||
            this.explicitKey != explicitKey
        this.slot = slot
        this.cornerRadius = cornerRadius
        this.contentScale = contentScale
        this.isInlineTopBarTitle = isInlineTopBarTitle
        this.alphaProvider = alphaProvider
        this.explicitKey = explicitKey
        if (changed) resetRecording()
        if (isAttached) sync(lastCoords)
    }

    private fun unregisterPrevious() {
        val oldKey = registeredKey
        if (oldKey != null) registry?.sharedStore?.unregisterTarget(oldKey, registeredSlot, registeredInline, lastCoords)
        slotRef = null
        registeredKey = null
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
        recordedSize = Size.Unspecified
    }

    private fun sync(coordinates: LayoutCoordinates?) {
        val nextRegistry = currentValueOf(LocalMochiCardExpandRegistry)
        val resolvedKey = explicitKey ?: currentValueOf(LocalMochiCardExpandActiveDestinationKey)
        val coordRoot = currentValueOf(LocalMochiCardExpandCoordinateRoot)
        if (nextRegistry == null || resolvedKey == null) {
            unregisterPrevious()
            return
        }
        if (registeredKey != null &&
            (registry !== nextRegistry || registeredKey != resolvedKey ||
                registeredSlot != slot || registeredInline != isInlineTopBarTitle)
        ) {
            unregisterPrevious()
        }
        registry = nextRegistry
        registeredKey = resolvedKey
        registeredSlot = slot
        registeredInline = isInlineTopBarTitle
        val safeCorner = if (cornerRadius.value.isFinite()) cornerRadius.value.coerceAtLeast(0f) else 0f
        slotRef = nextRegistry.sharedStore.registerTarget(
            key = resolvedKey,
            slot = slot,
            isInlineTopBarTitle = isInlineTopBarTitle,
            cornerRadiusDp = safeCorner,
            contentScale = contentScale,
            coordinates = coordinates,
            coordinateRoot = coordRoot,
            alphaProvider = alphaProvider,
        ).also { s ->
            s.layer = layer
            if (recordedSize != Size.Unspecified) s.recordedSize = recordedSize
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        sync(coordinates)
    }

    override fun ContentDrawScope.draw() {
        val reg = registry ?: currentValueOf(LocalMochiCardExpandRegistry)
        val resolvedKey = registeredKey ?: explicitKey ?: currentValueOf(LocalMochiCardExpandActiveDestinationKey)
        if (reg == null || resolvedKey == null ||
            !reg.isSharedFlightActiveForTarget(resolvedKey, slot, isInlineTopBarTitle)
        ) {
            if (layer != null) releaseLayer()
            drawContent()
            return
        }
        if (size.width < 1f || size.height < 1f) {
            resetRecording()
            return
        }
        val version = reg.activeFlightVersion
        val phase = if (reg.isActiveFlightClosing) 1 else 0
        val existing = layer
        if (existing != null && recordedVersion == version && recordedPhase == phase && recordedSize == size) {
            return
        }
        val targetLayer = existing ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        targetLayer.compositingStrategy = CompositingStrategy.Offscreen
        targetLayer.record { this@draw.drawContent() }
        recordedVersion = version
        recordedPhase = phase
        recordedSize = size
        slotRef?.layer = targetLayer
        slotRef?.recordedSize = size
        reg.notifyLayerCaptured()
    }
}
