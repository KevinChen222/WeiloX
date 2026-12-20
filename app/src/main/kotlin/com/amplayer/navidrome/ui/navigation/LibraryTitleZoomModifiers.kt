package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize

/**
 * Records this container's unscaled 1:1 [LayoutCoordinates] into [rootRef] via a zero-`composed`
 * [Modifier.Node], allowing child title & icon anchors to resolve resting host-local bounds
 * without inverse-scale drift.
 */
fun Modifier.libraryTitleZoomCoordinateRoot(
    rootRef: LibraryTitleZoomCoordinateRootRef,
): Modifier = this then LibraryTitleZoomCoordinateRootElement(rootRef)

private data class LibraryTitleZoomCoordinateRootElement(
    val rootRef: LibraryTitleZoomCoordinateRootRef,
) : ModifierNodeElement<LibraryTitleZoomCoordinateRootNode>() {
    override fun create(): LibraryTitleZoomCoordinateRootNode =
        LibraryTitleZoomCoordinateRootNode(rootRef)

    override fun update(node: LibraryTitleZoomCoordinateRootNode) {
        node.update(rootRef)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "libraryTitleZoomCoordinateRoot"
    }
}

private class LibraryTitleZoomCoordinateRootNode(
    private var rootRef: LibraryTitleZoomCoordinateRootRef,
) : Modifier.Node(), LayoutAwareModifierNode {
    private var lastCoords: LayoutCoordinates? = null

    fun update(nextRef: LibraryTitleZoomCoordinateRootRef) {
        if (rootRef !== nextRef) {
            if (rootRef.coordinates === lastCoords) {
                rootRef.coordinates = null
            }
            rootRef = nextRef
            if (isAttached) {
                rootRef.coordinates = lastCoords?.takeIf { it.isAttached }
            }
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        rootRef.coordinates = coordinates
    }

    override fun onDetach() {
        if (rootRef.coordinates === lastCoords) {
            rootRef.coordinates = null
        }
        lastCoords = null
    }
}

/**
 * Registers a Library entry row as a title-anchored zoom source using a zero-`composed`
 * [Modifier.Node] (`LayoutAwareModifierNode` + `PointerInputModifierNode`). Caches row
 * [LayoutCoordinates] on placement with zero per-frame `boundsInRoot()` traversal during scroll
 * and pins the tapped source instance on `PointerEventType.Press`.
 */
fun Modifier.libraryTitleZoomRow(
    key: LibraryTitleZoomKey?,
    sourceId: String,
    label: String,
    textStyle: TextStyle,
    textColor: Color,
    iconVisual: LibraryTitleZoomIconVisual? = null,
    explicitParentRoute: BrowseRoute? = null,
): Modifier {
    val resolvedKey = key ?: return this
    return this then LibraryTitleZoomRowElement(
        key = resolvedKey,
        sourceId = sourceId,
        label = label,
        textStyle = textStyle,
        textColor = textColor,
        iconVisual = iconVisual,
        explicitParentRoute = explicitParentRoute,
    )
}

private data class LibraryTitleZoomRowElement(
    val key: LibraryTitleZoomKey,
    val sourceId: String,
    val label: String,
    val textStyle: TextStyle,
    val textColor: Color,
    val iconVisual: LibraryTitleZoomIconVisual?,
    val explicitParentRoute: BrowseRoute?,
) : ModifierNodeElement<LibraryTitleZoomRowNode>() {
    override fun create(): LibraryTitleZoomRowNode = LibraryTitleZoomRowNode(
        key = key,
        sourceId = sourceId,
        label = label,
        textStyle = textStyle,
        textColor = textColor,
        iconVisual = iconVisual,
        explicitParentRoute = explicitParentRoute,
    )

    override fun update(node: LibraryTitleZoomRowNode) {
        node.update(
            key = key,
            sourceId = sourceId,
            label = label,
            textStyle = textStyle,
            textColor = textColor,
            iconVisual = iconVisual,
            explicitParentRoute = explicitParentRoute,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "libraryTitleZoomRow"
        properties["key"] = key
        properties["sourceId"] = sourceId
        properties["label"] = label
    }
}

private class LibraryTitleZoomRowNode(
    private var key: LibraryTitleZoomKey,
    private var sourceId: String,
    private var label: String,
    private var textStyle: TextStyle,
    private var textColor: Color,
    private var iconVisual: LibraryTitleZoomIconVisual?,
    private var explicitParentRoute: BrowseRoute?,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    PointerInputModifierNode {

    private var registeredRegistry: LibraryTitleZoomRegistry? = null
    private var registeredKey: LibraryTitleZoomKey? = null
    private var registeredSourceId: String? = null
    private var registeredParentRoute: BrowseRoute = BrowseRoute.TabRoot
    private var lastCoordinates: LayoutCoordinates? = null

    override fun onAttach() {
        syncRegistration(coordinates = null)
    }

    override fun onDetach() {
        val oldKey = registeredKey
        val oldSourceId = registeredSourceId
        if (oldKey != null && oldSourceId != null) {
            registeredRegistry?.unregisterRow(oldKey, oldSourceId)
        }
        registeredRegistry = null
        registeredKey = null
        registeredSourceId = null
        lastCoordinates = null
    }

    fun update(
        key: LibraryTitleZoomKey,
        sourceId: String,
        label: String,
        textStyle: TextStyle,
        textColor: Color,
        iconVisual: LibraryTitleZoomIconVisual?,
        explicitParentRoute: BrowseRoute?,
    ) {
        this.key = key
        this.sourceId = sourceId
        this.label = label
        this.textStyle = textStyle
        this.textColor = textColor
        this.iconVisual = iconVisual
        this.explicitParentRoute = explicitParentRoute
        if (isAttached) {
            syncRegistration(coordinates = lastCoordinates)
        }
    }

    private fun syncRegistration(coordinates: LayoutCoordinates?) {
        val registry = currentValueOf(LocalLibraryTitleZoomRegistry)
        val parentRoute = explicitParentRoute ?: currentValueOf(LocalLibraryTitleZoomParentRoute)
        val coordRoot = currentValueOf(LocalLibraryTitleZoomCoordinateRoot)
        val topChromeKey = currentValueOf(LocalAlbumZoomTopChromeKey)

        val oldRegistry = registeredRegistry
        val oldKey = registeredKey
        val oldSourceId = registeredSourceId

        if (registry == null) {
            if (oldKey != null && oldSourceId != null) {
                oldRegistry?.unregisterRow(oldKey, oldSourceId)
            }
            registeredRegistry = null
            registeredKey = null
            registeredSourceId = null
            return
        }

        if (oldKey != null && oldSourceId != null &&
            (oldRegistry !== registry || oldKey != key || oldSourceId != sourceId)
        ) {
            oldRegistry?.unregisterRow(oldKey, oldSourceId)
        }

        registeredRegistry = registry
        registeredKey = key
        registeredSourceId = sourceId
        registeredParentRoute = parentRoute
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = key,
                parentRoute = parentRoute,
                sourceId = sourceId,
                label = label,
                textStyle = textStyle,
                textColor = textColor,
                iconVisual = iconVisual,
                topChromeKey = topChromeKey,
            ),
            rowCoordinates = coordinates,
            coordinateRoot = coordRoot,
        )
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoordinates = coordinates
        syncRegistration(coordinates)
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass == PointerEventPass.Initial && pointerEvent.type == PointerEventType.Press) {
            registeredRegistry?.selectSourceForNextTransition(
                key = key,
                parentRoute = registeredParentRoute,
                sourceId = sourceId,
            )
        }
    }

    override fun onCancelPointerInput() = Unit
}

/**
 * Tracks a row's title text [LayoutCoordinates] and suppresses ONLY the title text's draw while
 * [LocalLibraryTitleZoomRegistry] is flying that exact row's shared title. Zero `composed`,
 * zero idle `graphicsLayer`, zero per-frame coordinate walks when idle.
 */
fun Modifier.libraryTitleZoomLabel(
    key: LibraryTitleZoomKey?,
    sourceId: String,
): Modifier {
    val resolvedKey = key ?: return this
    return this then LibraryTitleZoomPartElement(
        key = resolvedKey,
        sourceId = sourceId,
        isIcon = false,
    )
}

/**
 * Tracks a row's leading icon [LayoutCoordinates] and suppresses ONLY the icon's draw while
 * [LocalLibraryTitleZoomRegistry] is flying that exact row's icon alongside its title.
 */
fun Modifier.libraryTitleZoomIcon(
    key: LibraryTitleZoomKey?,
    sourceId: String,
): Modifier {
    val resolvedKey = key ?: return this
    return this then LibraryTitleZoomPartElement(
        key = resolvedKey,
        sourceId = sourceId,
        isIcon = true,
    )
}

private data class LibraryTitleZoomPartElement(
    val key: LibraryTitleZoomKey,
    val sourceId: String,
    val isIcon: Boolean,
) : ModifierNodeElement<LibraryTitleZoomPartNode>() {
    override fun create(): LibraryTitleZoomPartNode = LibraryTitleZoomPartNode(
        key = key,
        sourceId = sourceId,
        isIcon = isIcon,
    )

    override fun update(node: LibraryTitleZoomPartNode) {
        node.update(key = key, sourceId = sourceId, isIcon = isIcon)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = if (isIcon) "libraryTitleZoomIcon" else "libraryTitleZoomLabel"
        properties["key"] = key
        properties["sourceId"] = sourceId
    }
}

private class LibraryTitleZoomPartNode(
    private var key: LibraryTitleZoomKey,
    private var sourceId: String,
    private var isIcon: Boolean,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode {

    private var registeredRegistry: LibraryTitleZoomRegistry? = null
    private var registeredKey: LibraryTitleZoomKey? = null
    private var registeredSourceId: String? = null
    private var registeredIsIcon: Boolean = isIcon
    private var lastCoords: LayoutCoordinates? = null

    override fun onDetach() {
        clearPrevious()
        lastCoords = null
    }

    fun update(key: LibraryTitleZoomKey, sourceId: String, isIcon: Boolean) {
        val identityChanged = this.key != key || this.sourceId != sourceId || this.isIcon != isIcon
        if (identityChanged) {
            clearPrevious()
        }
        this.key = key
        this.sourceId = sourceId
        this.isIcon = isIcon
        if (isAttached) {
            lastCoords?.takeIf { it.isAttached }?.let(::publishCoordinates)
        }
    }

    private fun clearPrevious() {
        val oldReg = registeredRegistry
        val oldKey = registeredKey
        val oldId = registeredSourceId
        if (oldReg != null && oldKey != null && oldId != null) {
            if (registeredIsIcon) {
                oldReg.clearIconCoordinates(oldKey, oldId, expectedCoords = lastCoords)
            } else {
                oldReg.clearLabelCoordinates(oldKey, oldId, expectedCoords = lastCoords)
            }
        }
        registeredRegistry = null
        registeredKey = null
        registeredSourceId = null
    }

    private fun publishCoordinates(coordinates: LayoutCoordinates) {
        val registry = currentValueOf(LocalLibraryTitleZoomRegistry)
        if (registry == null) {
            clearPrevious()
            return
        }
        val coordRoot = currentValueOf(LocalLibraryTitleZoomCoordinateRoot)
        if (registeredRegistry !== registry ||
            registeredKey != key ||
            registeredSourceId != sourceId ||
            registeredIsIcon != isIcon
        ) {
            clearPrevious()
        }
        registeredRegistry = registry
        registeredKey = key
        registeredSourceId = sourceId
        registeredIsIcon = isIcon
        if (isIcon) {
            registry.updateIconCoordinates(key, sourceId, coordinates, coordRoot)
        } else {
            registry.updateLabelCoordinates(key, sourceId, coordinates, coordRoot)
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        publishCoordinates(coordinates)
    }

    override fun ContentDrawScope.draw() {
        val registry = registeredRegistry ?: currentValueOf(LocalLibraryTitleZoomRegistry)
        if (registry == null || !registry.isActiveFlightSource(key, sourceId)) {
            drawContent()
            return
        }
        registry.refreshLiveSourceIfActive(key, sourceId)
        if (!registry.shouldHideSourceTitleOrIcon(key, sourceId)) {
            drawContent()
        }
    }
}

/**
 * Smoothly fades a clicked row's trailing accessories (count, badge, chevron, row subtitle) during
 * that row's active title-zoom flight so no orphaned badge/chevron lingers on the emptied row slot,
 * while incurring zero `graphicsLayer` or `saveLayer` cost when idle.
 */
fun Modifier.libraryTitleZoomAccessory(
    key: LibraryTitleZoomKey?,
    sourceId: String,
): Modifier {
    val resolvedKey = key ?: return this
    return this then LibraryTitleZoomAccessoryElement(key = resolvedKey, sourceId = sourceId)
}

private data class LibraryTitleZoomAccessoryElement(
    val key: LibraryTitleZoomKey,
    val sourceId: String,
) : ModifierNodeElement<LibraryTitleZoomAccessoryNode>() {
    override fun create(): LibraryTitleZoomAccessoryNode =
        LibraryTitleZoomAccessoryNode(key = key, sourceId = sourceId)

    override fun update(node: LibraryTitleZoomAccessoryNode) {
        node.key = key
        node.sourceId = sourceId
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "libraryTitleZoomAccessory"
        properties["key"] = key
        properties["sourceId"] = sourceId
    }
}

private class LibraryTitleZoomAccessoryNode(
    var key: LibraryTitleZoomKey,
    var sourceId: String,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    DrawModifierNode {

    private var fadePaint: Paint? = null

    override fun onDetach() {
        fadePaint = null
    }

    override fun ContentDrawScope.draw() {
        val registry = currentValueOf(LocalLibraryTitleZoomRegistry)
        if (registry == null || !registry.isActiveFlightSource(key, sourceId)) {
            drawContent()
            return
        }
        val alpha = registry.readSourceAccessoryAlpha(key, sourceId)
        when {
            alpha <= 0.001f -> Unit
            alpha >= 0.999f -> drawContent()
            else -> {
                val paint = fadePaint ?: Paint().also { fadePaint = it }
                paint.alpha = alpha
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
                try {
                    drawContent()
                } finally {
                    drawContext.canvas.restore()
                }
            }
        }
    }
}

/**
 * Registers a destination sub-page's large title (or collapsed inline top-bar title) as the
 * title-zoom target and suppresses its draw while [LocalLibraryTitleZoomRegistry] owns the flying
 * shared title (including during `closingLayer` snapshot capture so zero duplicate titles appear).
 */
fun Modifier.libraryTitleZoomTargetTitle(
    label: String,
    textStyle: TextStyle,
    textColor: Color,
    isInline: Boolean = false,
    alphaProvider: (() -> Float)? = null,
    explicitKey: LibraryTitleZoomKey? = null,
): Modifier = this then LibraryTitleZoomTargetTitleElement(
    label = label,
    textStyle = textStyle,
    textColor = textColor,
    isInline = isInline,
    alphaProvider = alphaProvider,
    explicitKey = explicitKey,
)

private data class LibraryTitleZoomTargetTitleElement(
    val label: String,
    val textStyle: TextStyle,
    val textColor: Color,
    val isInline: Boolean,
    val alphaProvider: (() -> Float)?,
    val explicitKey: LibraryTitleZoomKey?,
) : ModifierNodeElement<LibraryTitleZoomTargetTitleNode>() {
    override fun create(): LibraryTitleZoomTargetTitleNode = LibraryTitleZoomTargetTitleNode(
        label = label,
        textStyle = textStyle,
        textColor = textColor,
        isInline = isInline,
        alphaProvider = alphaProvider,
        explicitKey = explicitKey,
    )

    override fun update(node: LibraryTitleZoomTargetTitleNode) {
        node.update(
            label = label,
            textStyle = textStyle,
            textColor = textColor,
            isInline = isInline,
            alphaProvider = alphaProvider,
            explicitKey = explicitKey,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "libraryTitleZoomTargetTitle"
        properties["label"] = label
        properties["isInline"] = isInline
        properties["explicitKey"] = explicitKey
    }
}

private class LibraryTitleZoomTargetTitleNode(
    private var label: String,
    private var textStyle: TextStyle,
    private var textColor: Color,
    private var isInline: Boolean,
    private var alphaProvider: (() -> Float)?,
    private var explicitKey: LibraryTitleZoomKey?,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode {

    private var registeredRegistry: LibraryTitleZoomRegistry? = null
    private var registeredKey: LibraryTitleZoomKey? = null
    private var registeredIsInline: Boolean = isInline
    private var lastCoords: LayoutCoordinates? = null

    override fun onDetach() {
        clearPrevious()
        lastCoords = null
    }

    fun update(
        label: String,
        textStyle: TextStyle,
        textColor: Color,
        isInline: Boolean,
        alphaProvider: (() -> Float)?,
        explicitKey: LibraryTitleZoomKey?,
    ) {
        this.label = label
        this.textStyle = textStyle
        this.textColor = textColor
        this.isInline = isInline
        this.alphaProvider = alphaProvider
        this.explicitKey = explicitKey
        if (isAttached) {
            syncTarget(lastCoords)
        }
    }

    private fun clearPrevious() {
        val oldReg = registeredRegistry
        val oldKey = registeredKey
        if (oldReg != null && oldKey != null) {
            oldReg.unregisterTargetTitle(
                key = oldKey,
                isInline = registeredIsInline,
                coordinates = lastCoords,
            )
        }
        registeredRegistry = null
        registeredKey = null
    }

    private fun syncTarget(coordinates: LayoutCoordinates?) {
        val registry = currentValueOf(LocalLibraryTitleZoomRegistry)
        val resolvedKey = explicitKey ?: currentValueOf(LocalLibraryTitleZoomActiveDestinationKey)
        if (registry == null || resolvedKey == null) {
            clearPrevious()
            return
        }
        if (registeredRegistry !== registry ||
            registeredKey != resolvedKey ||
            registeredIsInline != isInline
        ) {
            clearPrevious()
        }
        registeredRegistry = registry
        registeredKey = resolvedKey
        registeredIsInline = isInline
        registry.registerOrUpdateTargetTitle(
            key = resolvedKey,
            isInline = isInline,
            label = label,
            textStyle = textStyle,
            textColor = textColor,
            coordinates = coordinates,
            alphaProvider = alphaProvider,
            coordinateRoot = currentValueOf(LocalLibraryTitleZoomCoordinateRoot),
        )
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoords = coordinates
        syncTarget(coordinates)
    }

    override fun ContentDrawScope.draw() {
        val registry = registeredRegistry ?: currentValueOf(LocalLibraryTitleZoomRegistry)
        val resolvedKey = registeredKey ?: explicitKey ?: currentValueOf(LocalLibraryTitleZoomActiveDestinationKey)
        if (registry != null && resolvedKey != null && registry.shouldHideTargetTitle(resolvedKey, isInline)) {
            return
        }
        drawContent()
    }
}
