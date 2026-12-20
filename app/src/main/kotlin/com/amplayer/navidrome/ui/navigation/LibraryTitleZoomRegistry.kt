package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.TextStyle
import kotlin.math.abs

/**
 * Unscaled layer-local coordinate root holder placed INSIDE a transition layer's `graphicsLayer`
 * so source and destination title nodes can resolve pixel-exact 1:1 resting rects via
 * `localBoundingBoxOf(..., clipBounds = false)` without inverse-scale rounding error.
 */
@Stable
class LibraryTitleZoomCoordinateRootRef {
    var coordinates: LayoutCoordinates? = null
}

/** Provides the shared [LibraryTitleZoomRegistry] down the browse & modal trees. */
val LocalLibraryTitleZoomRegistry: ProvidableCompositionLocal<LibraryTitleZoomRegistry?> =
    staticCompositionLocalOf { null }

/** Provides the current screen's owning [BrowseRoute] so source rows tag their parent level. */
val LocalLibraryTitleZoomParentRoute: ProvidableCompositionLocal<BrowseRoute> =
    compositionLocalOf { BrowseRoute.TabRoot }

/** Provides the current destination sub-page's [LibraryTitleZoomKey] to its large/inline titles. */
val LocalLibraryTitleZoomActiveDestinationKey: ProvidableCompositionLocal<LibraryTitleZoomKey?> =
    compositionLocalOf { null }

/** Provides the enclosing layer's unscaled 1:1 [LibraryTitleZoomCoordinateRootRef]. */
val LocalLibraryTitleZoomCoordinateRoot: ProvidableCompositionLocal<LibraryTitleZoomCoordinateRootRef?> =
    staticCompositionLocalOf { null }

/**
 * Multi-level shared-element title-zoom registry coordinating Library Home, Library sub-lists,
 * nested sub-lists (Genres -> Genre Detail, Local Folder Browser nested directories), and the
 * Library Downloads entry.
 *
 * Layout coordinates are stored in plain [HashMap]s so 120Hz scrolling triggers zero recomposition;
 * snapshot state updates fire strictly during active flights.
 */
@Stable
class LibraryTitleZoomRegistry {

    internal class LiveSourceSlot(
        var payload: LibraryTitleZoomSourcePayload,
        var rowCoordinates: LayoutCoordinates? = null,
        var coordinateRoot: LibraryTitleZoomCoordinateRootRef? = null,
    )

    internal class LiveTargetSlot(
        val key: LibraryTitleZoomKey,
        var largeTitleLabel: String = "",
        var largeTitleStyle: TextStyle = TextStyle.Default,
        var largeTitleColor: Color = Color.Unspecified,
        var largeTitleCoordinates: LayoutCoordinates? = null,
        var largeTitleAlphaProvider: (() -> Float)? = null,
        var largeTitleCoordinateRoot: LibraryTitleZoomCoordinateRootRef? = null,
        var inlineTitleLabel: String = "",
        var inlineTitleStyle: TextStyle = TextStyle.Default,
        var inlineTitleColor: Color = Color.Unspecified,
        var inlineTitleCoordinates: LayoutCoordinates? = null,
        var inlineTitleCoordinateRoot: LibraryTitleZoomCoordinateRootRef? = null,
    )

    private data class SourceSlotId(
        val key: LibraryTitleZoomKey,
        val sourceId: String,
    )

    private data class RetentionKey(
        val key: LibraryTitleZoomKey,
        val parentRoute: BrowseRoute,
    )

    private data class RetainedSourceSnapshot(
        val geometry: LibraryTitleZoomSourceHostGeometry,
    )

    private val liveSourcesByKey = HashMap<LibraryTitleZoomKey, MutableList<LiveSourceSlot>>()
    private val liveSlotById = HashMap<SourceSlotId, LiveSourceSlot>()
    private val labelCoordsById = HashMap<SourceSlotId, LayoutCoordinates>()
    private val iconCoordsById = HashMap<SourceSlotId, LayoutCoordinates>()
    private val liveTargetsByKey = HashMap<LibraryTitleZoomKey, LiveTargetSlot>()
    private val retainedByLevel = LinkedHashMap<RetentionKey, RetainedSourceSnapshot>()
    private val topChromeBottomMap = HashMap<AlbumZoomTopChromeKey, Float>()

    var activeFlightKey: LibraryTitleZoomKey? by mutableStateOf(null)
        private set

    var activeFlightParentRoute: BrowseRoute? by mutableStateOf(null)
        private set

    var activeFlightSourceId: String? by mutableStateOf(null)
        private set

    var isActiveFlightClosing: Boolean by mutableStateOf(false)
        private set

    var activeFlightHidesInlineTarget: Boolean by mutableStateOf(false)
        private set

    var liveSourceGeometry: LibraryTitleZoomSourceHostGeometry? by mutableStateOf(null)
        private set

    var liveTargetGeometry: LibraryTitleZoomTargetHostGeometry? by mutableStateOf(null)
        private set

    var isActiveSourceAttached: Boolean by mutableStateOf(false)
        private set

    var isOffscreenDissolving: Boolean by mutableStateOf(false)
        private set

    var shouldFinishCollapseImmediately: Boolean by mutableStateOf(false)
        private set

    private var activeExpandFractionProvider: (() -> Float)? by mutableStateOf(null)
    private var initialFlightSourceGeometry: LibraryTitleZoomSourceHostGeometry? = null
    private var wasSourceAttachedDuringFlight: Boolean = false

    private var pendingTapKey: LibraryTitleZoomKey? = null
    private var pendingTapParentRoute: BrowseRoute? = null
    private var pendingTapSourceId: String? = null

    /** Host metrics kept in plain fields so layout updates never recompose observers. */
    internal var hostOriginInRoot: Offset = Offset.Zero
    internal var hostViewportSize: Size = Size.Zero
    internal var currentUnderlayScale: Float = 1f
    internal var underlayPivotInRoot: Offset = Offset.Zero

    val isFlightActive: Boolean
        get() = activeFlightKey != null

    val retainedLevelCount: Int
        get() = retainedByLevel.size

    fun selectSourceForNextTransition(
        key: LibraryTitleZoomKey,
        parentRoute: BrowseRoute,
        sourceId: String,
    ) {
        pendingTapKey = key
        pendingTapParentRoute = parentRoute
        pendingTapSourceId = sourceId
    }

    fun clearPendingTap(key: LibraryTitleZoomKey? = null) {
        if (key == null || pendingTapKey == key) {
            pendingTapKey = null
            pendingTapParentRoute = null
            pendingTapSourceId = null
        }
    }

    fun hasPendingTapFor(key: LibraryTitleZoomKey): Boolean = pendingTapKey == key

    fun updateTopChromeBottom(key: AlbumZoomTopChromeKey, bottomInRoot: Float) {
        if (bottomInRoot.isFinite() && bottomInRoot > 0f) {
            topChromeBottomMap[key] = bottomInRoot
        }
    }

    fun resolveTopChromeBottomInHost(
        topChromeKey: AlbumZoomTopChromeKey?,
        hostOriginInRoot: Offset = this.hostOriginInRoot,
    ): Float {
        val rawBottom = topChromeKey?.let { topChromeBottomMap[it] } ?: return 0f
        if (!rawBottom.isFinite() || !hostOriginInRoot.y.isFinite()) return 0f
        return (rawBottom - hostOriginInRoot.y).coerceAtLeast(0f)
    }

    internal fun registerOrUpdateRow(
        payload: LibraryTitleZoomSourcePayload,
        rowCoordinates: LayoutCoordinates?,
        coordinateRoot: LibraryTitleZoomCoordinateRootRef?,
    ): LiveSourceSlot {
        val slotId = SourceSlotId(payload.key, payload.sourceId)
        val existing = liveSlotById[slotId]
        val slot = if (existing != null) {
            existing.payload = payload
            if (rowCoordinates != null) existing.rowCoordinates = rowCoordinates
            if (coordinateRoot != null) existing.coordinateRoot = coordinateRoot
            existing
        } else {
            LiveSourceSlot(
                payload = payload,
                rowCoordinates = rowCoordinates,
                coordinateRoot = coordinateRoot,
            ).also { created ->
                liveSlotById[slotId] = created
                val list = liveSourcesByKey.getOrPut(payload.key) { ArrayList(2) }
                list.add(created)
            }
        }
        if (isActiveFlightSource(payload.key, payload.sourceId)) {
            val attached = labelCoordsById[slotId]?.isAttached == true || slot.rowCoordinates?.isAttached == true
            if (attached) {
                isActiveSourceAttached = true
                wasSourceAttachedDuringFlight = true
                refreshLiveSourceSlotBounds(slot)
            }
        }
        return slot
    }

    internal fun updateLabelCoordinates(
        key: LibraryTitleZoomKey,
        sourceId: String,
        coordinates: LayoutCoordinates?,
        coordinateRoot: LibraryTitleZoomCoordinateRootRef?,
    ) {
        val slotId = SourceSlotId(key, sourceId)
        if (coordinates != null) {
            labelCoordsById[slotId] = coordinates
        } else {
            labelCoordsById.remove(slotId)
        }
        val slot = liveSlotById[slotId] ?: return
        if (coordinateRoot != null) {
            slot.coordinateRoot = coordinateRoot
        }
        if (coordinates?.isAttached == true && isActiveFlightSource(key, sourceId)) {
            isActiveSourceAttached = true
            wasSourceAttachedDuringFlight = true
            refreshLiveSourceSlotBounds(slot)
        }
    }

    internal fun updateIconCoordinates(
        key: LibraryTitleZoomKey,
        sourceId: String,
        coordinates: LayoutCoordinates?,
        coordinateRoot: LibraryTitleZoomCoordinateRootRef?,
    ) {
        val slotId = SourceSlotId(key, sourceId)
        if (coordinates != null) {
            iconCoordsById[slotId] = coordinates
        } else {
            iconCoordsById.remove(slotId)
        }
        val slot = liveSlotById[slotId] ?: return
        if (coordinateRoot != null) {
            slot.coordinateRoot = coordinateRoot
        }
        if (coordinates?.isAttached == true && isActiveFlightSource(key, sourceId)) {
            refreshLiveSourceSlotBounds(slot)
        }
    }

    internal fun unregisterRow(key: LibraryTitleZoomKey, sourceId: String) {
        val slotId = SourceSlotId(key, sourceId)
        val removed = liveSlotById.remove(slotId) ?: return
        removed.rowCoordinates = null
        removed.coordinateRoot = null
        val list = liveSourcesByKey[key]
        if (list != null) {
            list.removeAll { it === removed }
            if (list.isEmpty()) {
                liveSourcesByKey.remove(key)
            }
        }
        if (isActiveFlightSource(key, sourceId)) {
            isActiveSourceAttached = false
            if (isActiveFlightClosing && wasSourceAttachedDuringFlight && !isOffscreenDissolving) {
                isOffscreenDissolving = true
            }
        }
    }

    internal fun clearLabelCoordinates(
        key: LibraryTitleZoomKey,
        sourceId: String,
        expectedCoords: LayoutCoordinates? = null,
    ) {
        val slotId = SourceSlotId(key, sourceId)
        val current = labelCoordsById[slotId]
        if (expectedCoords == null || current === expectedCoords) {
            labelCoordsById.remove(slotId)
        }
        val slot = liveSlotById[slotId]
        if (isActiveFlightSource(key, sourceId) &&
            labelCoordsById[slotId]?.isAttached != true &&
            slot?.rowCoordinates?.isAttached != true
        ) {
            isActiveSourceAttached = false
            if (isActiveFlightClosing && wasSourceAttachedDuringFlight && !isOffscreenDissolving) {
                isOffscreenDissolving = true
            }
        }
    }

    internal fun clearIconCoordinates(
        key: LibraryTitleZoomKey,
        sourceId: String,
        expectedCoords: LayoutCoordinates? = null,
    ) {
        val slotId = SourceSlotId(key, sourceId)
        val current = iconCoordsById[slotId]
        if (expectedCoords == null || current === expectedCoords) {
            iconCoordsById.remove(slotId)
        }
    }

    internal fun registerOrUpdateTargetTitle(
        key: LibraryTitleZoomKey,
        isInline: Boolean,
        label: String,
        textStyle: TextStyle,
        textColor: Color,
        coordinates: LayoutCoordinates?,
        alphaProvider: (() -> Float)?,
        coordinateRoot: LibraryTitleZoomCoordinateRootRef?,
    ) {
        val slot = liveTargetsByKey.getOrPut(key) { LiveTargetSlot(key = key) }
        if (isInline) {
            slot.inlineTitleLabel = label
            slot.inlineTitleStyle = textStyle
            slot.inlineTitleColor = textColor
            if (coordinates != null) slot.inlineTitleCoordinates = coordinates
            if (coordinateRoot != null) slot.inlineTitleCoordinateRoot = coordinateRoot
        } else {
            slot.largeTitleLabel = label
            slot.largeTitleStyle = textStyle
            slot.largeTitleColor = textColor
            if (coordinates != null) slot.largeTitleCoordinates = coordinates
            if (alphaProvider != null) slot.largeTitleAlphaProvider = alphaProvider
            if (coordinateRoot != null) slot.largeTitleCoordinateRoot = coordinateRoot
        }
        // During OPEN, refresh liveTargetGeometry as soon as the incoming page measures its large title.
        if (!isInline && activeFlightKey == key && !isActiveFlightClosing && coordinates?.isAttached == true) {
            resolveTargetInHost(
                key = key,
                hostOriginInRoot = hostOriginInRoot,
                hostWidthPx = hostViewportSize.width,
                hostHeightPx = hostViewportSize.height,
                preferVisibleForClose = false,
            )?.let { measured ->
                if (!isTargetRectClose(liveTargetGeometry?.titleRectInHost, measured.titleRectInHost) ||
                    liveTargetGeometry?.label != measured.label
                ) {
                    liveTargetGeometry = measured
                }
            }
        }
    }

    internal fun unregisterTargetTitle(
        key: LibraryTitleZoomKey,
        isInline: Boolean,
        coordinates: LayoutCoordinates?,
    ) {
        val slot = liveTargetsByKey[key] ?: return
        if (isInline) {
            if (coordinates == null || slot.inlineTitleCoordinates === coordinates) {
                slot.inlineTitleCoordinates = null
                slot.inlineTitleCoordinateRoot = null
            }
        } else {
            if (coordinates == null || slot.largeTitleCoordinates === coordinates) {
                slot.largeTitleCoordinates = null
                slot.largeTitleAlphaProvider = null
                slot.largeTitleCoordinateRoot = null
            }
        }
        if (slot.largeTitleCoordinates == null && slot.inlineTitleCoordinates == null) {
            liveTargetsByKey.remove(key)
        }
    }

    fun isActiveFlightSource(key: LibraryTitleZoomKey, sourceId: String): Boolean {
        if (activeFlightKey != key) return false
        val pinned = activeFlightSourceId
        return pinned == null || pinned == sourceId
    }

    fun shouldHideSourceTitleOrIcon(key: LibraryTitleZoomKey, sourceId: String): Boolean {
        if (!isActiveFlightSource(key, sourceId)) return false
        if (isOffscreenDissolving) return false
        return true
    }

    fun readSourceAccessoryAlpha(key: LibraryTitleZoomKey, sourceId: String): Float {
        if (!isActiveFlightSource(key, sourceId)) return 1f
        if (isOffscreenDissolving) return 1f
        val readExpand = activeExpandFractionProvider ?: return 1f
        return LibraryTitleZoomMath.sourceRowAccessoryAlpha(readExpand())
    }

    fun shouldHideTargetTitle(key: LibraryTitleZoomKey, isInline: Boolean): Boolean {
        if (activeFlightKey != key) return false
        return activeFlightHidesInlineTarget == isInline
    }

    fun observeFlightExpandFraction(): Float = activeExpandFractionProvider?.invoke() ?: 0f

    fun hasActiveSourceScrolled(): Boolean {
        val initial = initialFlightSourceGeometry?.titleRectInHost ?: return false
        val live = liveSourceGeometry?.titleRectInHost ?: return false
        return abs(live.left - initial.left) > 1f ||
            abs(live.top - initial.top) > 1f ||
            abs(live.right - initial.right) > 1f ||
            abs(live.bottom - initial.bottom) > 1f
    }

    fun beginFlight(
        source: LibraryTitleZoomSourceHostGeometry,
        target: LibraryTitleZoomTargetHostGeometry?,
        isClosing: Boolean,
        readExpandFraction: () -> Float,
    ) {
        val key = source.payload.key
        val parentRoute = source.payload.parentRoute
        val sourceId = source.payload.sourceId
        activeFlightKey = key
        activeFlightParentRoute = parentRoute
        activeFlightSourceId = sourceId
        isActiveFlightClosing = isClosing
        activeFlightHidesInlineTarget = isClosing && target?.isInlineTopBarTitle == true
        activeExpandFractionProvider = readExpandFraction
        initialFlightSourceGeometry = source
        liveSourceGeometry = source
        liveTargetGeometry = target
        pendingTapKey = null
        pendingTapParentRoute = null
        pendingTapSourceId = null
        isOffscreenDissolving = false
        shouldFinishCollapseImmediately = false

        val slotId = SourceSlotId(key, sourceId)
        val liveSlot = liveSlotById[slotId]
        val attachedNow = labelCoordsById[slotId]?.isAttached == true ||
            liveSlot?.rowCoordinates?.isAttached == true
        isActiveSourceAttached = attachedNow
        wasSourceAttachedDuringFlight = attachedNow

        if (!isClosing) {
            retainedByLevel[RetentionKey(key, parentRoute)] = RetainedSourceSnapshot(geometry = source)
            trimRetentionOverflow()
        }
    }

    fun clearFlight(clearAllRetained: Boolean = false) {
        val finishedKey = activeFlightKey
        val finishedParent = activeFlightParentRoute
        val wasClosing = isActiveFlightClosing
        activeFlightKey = null
        activeFlightParentRoute = null
        activeFlightSourceId = null
        isActiveFlightClosing = false
        activeFlightHidesInlineTarget = false
        activeExpandFractionProvider = null
        initialFlightSourceGeometry = null
        liveSourceGeometry = null
        liveTargetGeometry = null
        isActiveSourceAttached = false
        wasSourceAttachedDuringFlight = false
        isOffscreenDissolving = false
        shouldFinishCollapseImmediately = false
        currentUnderlayScale = 1f

        if (clearAllRetained) {
            retainedByLevel.clear()
            clearPendingTap()
        } else if (wasClosing && finishedKey != null && finishedParent != null) {
            retainedByLevel.remove(RetentionKey(finishedKey, finishedParent))
        }
    }

    /**
     * Retains only anchors whose owning parent route is still present in [activeStackRoutes],
     * preventing stale snapshots from lingering after multi-level pop-to-root or breadcrumb jumps.
     */
    fun pruneRetainedOutsideRoutes(activeStackRoutes: Set<BrowseRoute>) {
        if (retainedByLevel.isEmpty()) return
        val iterator = retainedByLevel.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val key = entry.key.key
            val parent = entry.key.parentRoute
            if (key == LibraryTitleZoomKey.Downloads) continue
            if (key == activeFlightKey && parent == activeFlightParentRoute) continue
            val matchesAny = activeStackRoutes.any { route ->
                libraryTitleZoomParentMatches(parent, route)
            }
            if (!matchesAny) {
                iterator.remove()
            }
        }
    }

    fun triggerOffscreenDissolveIfNeeded() {
        if (!isActiveFlightClosing || isOffscreenDissolving) return
        isOffscreenDissolving = true
    }

    fun resolveLiveSourceGeometry(
        fallback: LibraryTitleZoomSourceHostGeometry,
    ): LibraryTitleZoomSourceHostGeometry {
        val live = liveSourceGeometry
        return if (
            live != null &&
            live.payload.key == fallback.payload.key &&
            live.payload.sourceId == fallback.payload.sourceId
        ) {
            live
        } else {
            fallback
        }
    }

    fun resolveLiveTargetGeometry(
        fallback: LibraryTitleZoomTargetHostGeometry,
    ): LibraryTitleZoomTargetHostGeometry {
        val live = liveTargetGeometry
        return if (live != null && live.key == fallback.key) {
            live
        } else {
            fallback
        }
    }

    fun isLiveTargetOffscreen(fallback: LibraryTitleZoomSourceHostGeometry): Boolean {
        val key = fallback.payload.key
        if (activeFlightKey != key) return false
        if (isOffscreenDissolving) return true
        if (wasSourceAttachedDuringFlight && !isActiveSourceAttached) return true
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        if (!vw.isFinite() || !vh.isFinite() || vw <= 1f || vh <= 1f) return false
        val rect = resolveLiveSourceGeometry(fallback).titleRectInHost
        return rect.right <= 1f || rect.left >= vw - 1f || rect.bottom <= 1f || rect.top >= vh - 1f
    }

    /**
     * Resolves the host-local source geometry for [key] on [expectedParentRoute].
     *
     * Prefers live attached coordinates on the matching parent route (ensuring scrolled rows always
     * resolve their exact current coordinates), and falls back to the multi-level retained snapshot
     * when returning from a child route whose parent has not yet remounted.
     */
    fun resolveSourceInHost(
        key: LibraryTitleZoomKey,
        expectedParentRoute: BrowseRoute,
        hostOriginInRoot: Offset,
        hostWidthPx: Float,
        hostHeightPx: Float,
        requirePendingTap: Boolean = false,
    ): LibraryTitleZoomSourceHostGeometry? {
        if (!isValidHostMetrics(hostOriginInRoot, hostWidthPx, hostHeightPx)) return null
        if (requirePendingTap && pendingTapKey != key) return null

        val preferredSourceId = when {
            pendingTapKey == key && libraryTitleZoomParentMatches(pendingTapParentRoute, expectedParentRoute) ->
                pendingTapSourceId
            activeFlightKey == key && libraryTitleZoomParentMatches(activeFlightParentRoute, expectedParentRoute) ->
                activeFlightSourceId
            else -> findRetained(key, expectedParentRoute)?.geometry?.payload?.sourceId
        }

        val liveList = liveSourcesByKey[key]
        if (!liveList.isNullOrEmpty()) {
            var hasAnyMatchingAttached = false
            var preferredCandidate: LibraryTitleZoomSourceHostGeometry? = null
            var bestCandidate: LibraryTitleZoomSourceHostGeometry? = null
            var bestVisibleArea = -1f

            for (i in 0 until liveList.size) {
                val slot = liveList[i]
                if (!libraryTitleZoomParentMatches(slot.payload.parentRoute, expectedParentRoute)) {
                    continue
                }
                val slotId = SourceSlotId(slot.payload.key, slot.payload.sourceId)
                val titleCoords = labelCoordsById[slotId]?.takeIf { it.isAttached }
                val rowCoords = slot.rowCoordinates?.takeIf { it.isAttached }
                if (titleCoords == null && rowCoords == null) continue
                hasAnyMatchingAttached = true

                val measured = measureSlotInHost(
                    slot = slot,
                    hostOriginInRoot = hostOriginInRoot,
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                ) ?: continue

                if (preferredSourceId != null && slot.payload.sourceId == preferredSourceId) {
                    preferredCandidate = measured
                    break
                }
                val visibleArea = computeVisibleArea(measured.titleRectInHost, hostWidthPx, hostHeightPx)
                if (bestCandidate == null || visibleArea > bestVisibleArea + 1f) {
                    bestCandidate = measured
                    bestVisibleArea = visibleArea
                }
            }

            val winner = preferredCandidate ?: bestCandidate
            if (winner != null) {
                return winner
            }
            if (hasAnyMatchingAttached) {
                // Source row is attached on the matching parent route, but scrolled fully off-screen.
                return null
            }
        }

        // Parent screen is unmounted (e.g., initiating Close before Layer 0 remounts): use retained snapshot.
        val retained = findRetained(key, expectedParentRoute)?.geometry ?: return null
        return if (intersectsViewport(retained.titleRectInHost, hostWidthPx, hostHeightPx)) {
            retained
        } else {
            null
        }
    }

    /**
     * Resolves the destination title geometry for [key] in host coordinates.
     *
     * When [preferVisibleForClose] is `true` and the destination page was scrolled down so its
     * large title collapsed (`alpha < 0.5f` or scrolled above status bar), automatically resolves
     * the centered inline top-bar title so the closing flight starts from the visible title.
     */
    fun resolveTargetInHost(
        key: LibraryTitleZoomKey,
        hostOriginInRoot: Offset,
        hostWidthPx: Float,
        hostHeightPx: Float,
        preferVisibleForClose: Boolean = true,
        statusBarTopPx: Float = 0f,
    ): LibraryTitleZoomTargetHostGeometry? {
        if (!isValidHostMetrics(hostOriginInRoot, hostWidthPx, hostHeightPx)) return null
        val slot = liveTargetsByKey[key] ?: return null

        val largeRect = slot.largeTitleCoordinates
            ?.takeIf { it.isAttached }
            ?.let { coords ->
                resolveRectInHost(
                    coords = coords,
                    coordinateRoot = slot.largeTitleCoordinateRoot,
                    hostOriginInRoot = hostOriginInRoot,
                    unscaleWithUnderlay = false,
                )
            }
            ?.takeIf(::isValidTextRect)

        val inlineRect = slot.inlineTitleCoordinates
            ?.takeIf { it.isAttached }
            ?.let { coords ->
                resolveRectInHost(
                    coords = coords,
                    coordinateRoot = slot.inlineTitleCoordinateRoot,
                    hostOriginInRoot = hostOriginInRoot,
                    unscaleWithUnderlay = false,
                )
            }
            ?.takeIf(::isValidTextRect)

        val largeAlpha = slot.largeTitleAlphaProvider?.invoke()?.takeIf { it.isFinite() } ?: 1f
        val isLargeVisuallyDominant = largeRect != null &&
            largeAlpha >= 0.5f &&
            largeRect.bottom > statusBarTopPx + 4f &&
            largeRect.top < hostHeightPx

        if (preferVisibleForClose && !isLargeVisuallyDominant && inlineRect != null) {
            return LibraryTitleZoomTargetHostGeometry(
                key = key,
                label = slot.inlineTitleLabel.ifBlank { slot.largeTitleLabel },
                titleRectInHost = inlineRect,
                textStyle = slot.inlineTitleStyle,
                textColor = slot.inlineTitleColor,
                isInlineTopBarTitle = true,
            )
        }

        if (largeRect != null) {
            return LibraryTitleZoomTargetHostGeometry(
                key = key,
                label = slot.largeTitleLabel,
                titleRectInHost = largeRect,
                textStyle = slot.largeTitleStyle,
                textColor = slot.largeTitleColor,
                isInlineTopBarTitle = false,
            )
        }

        if (inlineRect != null) {
            return LibraryTitleZoomTargetHostGeometry(
                key = key,
                label = slot.inlineTitleLabel,
                titleRectInHost = inlineRect,
                textStyle = slot.inlineTitleStyle,
                textColor = slot.inlineTitleColor,
                isInlineTopBarTitle = true,
            )
        }

        return null
    }

    internal fun refreshLiveSourceIfActive(key: LibraryTitleZoomKey, sourceId: String) {
        if (!isActiveFlightSource(key, sourceId)) return
        val slot = liveSlotById[SourceSlotId(key, sourceId)] ?: return
        refreshLiveSourceSlotBounds(slot)
    }

    private fun refreshLiveSourceSlotBounds(slot: LiveSourceSlot) {
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        if (!isValidHostMetrics(hostOriginInRoot, vw, vh)) return

        val measured = measureSlotInHostRaw(slot, hostOriginInRoot) ?: return
        val inViewport = intersectsViewport(measured.titleRectInHost, vw, vh)

        isActiveSourceAttached = true
        wasSourceAttachedDuringFlight = true

        if (isActiveFlightClosing) {
            if (!inViewport) {
                isOffscreenDissolving = true
                return
            }
            if (isOffscreenDissolving) {
                shouldFinishCollapseImmediately = true
                return
            }
        }

        val prev = liveSourceGeometry
        if (prev != null &&
            prev.payload.key == measured.payload.key &&
            prev.payload.sourceId == measured.payload.sourceId &&
            isTargetRectClose(prev.titleRectInHost, measured.titleRectInHost) &&
            isTargetRectClose(prev.iconRectInHost, measured.iconRectInHost) &&
            isTargetRectClose(prev.rowRectInHost, measured.rowRectInHost)
        ) {
            return
        }
        liveSourceGeometry = measured
    }

    private fun measureSlotInHost(
        slot: LiveSourceSlot,
        hostOriginInRoot: Offset,
        hostWidthPx: Float,
        hostHeightPx: Float,
    ): LibraryTitleZoomSourceHostGeometry? {
        val raw = measureSlotInHostRaw(slot, hostOriginInRoot) ?: return null
        return if (intersectsViewport(raw.titleRectInHost, hostWidthPx, hostHeightPx)) {
            raw
        } else {
            null
        }
    }

    private fun measureSlotInHostRaw(
        slot: LiveSourceSlot,
        hostOriginInRoot: Offset,
    ): LibraryTitleZoomSourceHostGeometry? {
        val slotId = SourceSlotId(slot.payload.key, slot.payload.sourceId)
        val titleCoords = labelCoordsById[slotId]?.takeIf { it.isAttached }
        val rowCoords = slot.rowCoordinates?.takeIf { it.isAttached }
        val iconCoords = iconCoordsById[slotId]?.takeIf { it.isAttached }

        val rowRect = rowCoords?.let {
            resolveRectInHost(
                coords = it,
                coordinateRoot = slot.coordinateRoot,
                hostOriginInRoot = hostOriginInRoot,
                unscaleWithUnderlay = true,
            )
        }?.takeIf(::isValidTextRect)

        val titleRect = titleCoords?.let {
            resolveRectInHost(
                coords = it,
                coordinateRoot = slot.coordinateRoot,
                hostOriginInRoot = hostOriginInRoot,
                unscaleWithUnderlay = true,
            )
        }?.takeIf(::isValidTextRect) ?: rowRect ?: return null

        val iconRect = iconCoords?.let {
            resolveRectInHost(
                coords = it,
                coordinateRoot = slot.coordinateRoot,
                hostOriginInRoot = hostOriginInRoot,
                unscaleWithUnderlay = true,
            )
        }?.takeIf(::isValidTextRect)

        val topChromeBottomInHost = resolveTopChromeBottomInHost(
            topChromeKey = slot.payload.topChromeKey,
            hostOriginInRoot = hostOriginInRoot,
        )

        return LibraryTitleZoomSourceHostGeometry(
            payload = slot.payload,
            titleRectInHost = titleRect,
            iconRectInHost = iconRect,
            rowRectInHost = rowRect ?: titleRect,
            topChromeBottomInHostPx = topChromeBottomInHost,
        )
    }

    private fun resolveRectInHost(
        coords: LayoutCoordinates,
        coordinateRoot: LibraryTitleZoomCoordinateRootRef?,
        hostOriginInRoot: Offset,
        unscaleWithUnderlay: Boolean,
    ): Rect {
        val rootCoords = coordinateRoot?.coordinates?.takeIf { it.isAttached }
        if (rootCoords != null) {
            val local = runCatching {
                rootCoords.localBoundingBoxOf(coords, clipBounds = false)
            }.getOrNull()
            if (local != null && isValidTextRect(local)) {
                return local
            }
        }
        val rawInRoot = coords.unclippedBoundsInRoot()
        val restingInRoot = if (unscaleWithUnderlay && abs(currentUnderlayScale - 1f) > 1e-4f) {
            unscaleRectAroundPivot(rawInRoot, underlayPivotInRoot, currentUnderlayScale)
        } else {
            rawInRoot
        }
        return Rect(
            left = restingInRoot.left - hostOriginInRoot.x,
            top = restingInRoot.top - hostOriginInRoot.y,
            right = restingInRoot.right - hostOriginInRoot.x,
            bottom = restingInRoot.bottom - hostOriginInRoot.y,
        )
    }

    private fun findRetained(
        key: LibraryTitleZoomKey,
        expectedParentRoute: BrowseRoute,
    ): RetainedSourceSnapshot? {
        retainedByLevel[RetentionKey(key, expectedParentRoute)]?.let { return it }
        for ((retKey, snapshot) in retainedByLevel) {
            if (retKey.key == key && libraryTitleZoomParentMatches(retKey.parentRoute, expectedParentRoute)) {
                return snapshot
            }
        }
        return null
    }

    private fun trimRetentionOverflow() {
        while (retainedByLevel.size > MAX_RETAINED_LEVELS) {
            val eldest = retainedByLevel.keys.firstOrNull {
                it.key != activeFlightKey || it.parentRoute != activeFlightParentRoute
            } ?: break
            retainedByLevel.remove(eldest)
        }
    }

    private fun isValidHostMetrics(origin: Offset, width: Float, height: Float): Boolean =
        origin.x.isFinite() &&
            origin.y.isFinite() &&
            width.isFinite() &&
            height.isFinite() &&
            width > 1f &&
            height > 1f

    private fun isValidTextRect(rect: Rect): Boolean =
        rect.left.isFinite() &&
            rect.top.isFinite() &&
            rect.right.isFinite() &&
            rect.bottom.isFinite() &&
            rect.width >= MIN_ELEMENT_SIZE_PX &&
            rect.height >= MIN_ELEMENT_SIZE_PX

    private fun intersectsViewport(rect: Rect, width: Float, height: Float): Boolean =
        rect.right > 1f && rect.left < width - 1f && rect.bottom > 1f && rect.top < height - 1f

    private fun computeVisibleArea(rect: Rect, width: Float, height: Float): Float {
        val visibleW = (minOf(rect.right, width) - maxOf(rect.left, 0f)).coerceAtLeast(0f)
        val visibleH = (minOf(rect.bottom, height) - maxOf(rect.top, 0f)).coerceAtLeast(0f)
        return visibleW * visibleH
    }

    private fun isTargetRectClose(a: Rect?, b: Rect?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        return abs(a.left - b.left) <= BOUNDS_EPSILON_PX &&
            abs(a.top - b.top) <= BOUNDS_EPSILON_PX &&
            abs(a.right - b.right) <= BOUNDS_EPSILON_PX &&
            abs(a.bottom - b.bottom) <= BOUNDS_EPSILON_PX
    }

    private companion object {
        const val MIN_ELEMENT_SIZE_PX = 4f
        const val BOUNDS_EPSILON_PX = 0.5f
        const val MAX_RETAINED_LEVELS = 16
    }
}
