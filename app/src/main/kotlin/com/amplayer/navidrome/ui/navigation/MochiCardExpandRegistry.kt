package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import kotlin.math.abs

/**
 * Plain-HashMap registry for Mochi wide-card vertical list expand transitions.
 *
 * Layout coordinates and lazy [GraphicsLayer] captures live in plain maps so 120Hz scrolling
 * schedules zero recomposition; snapshot state mutations fire strictly during active flights.
 */
@Stable
class MochiCardExpandRegistry {

    internal class SourceSlot(
        val key: MochiCardExpandKey,
        val sourceId: String,
        var parentRoute: BrowseRoute,
        var cornerRadiusDp: Float,
        var containerColor: Color,
        var topChromeKey: AlbumZoomTopChromeKey?,
        var coordinates: LayoutCoordinates? = null,
        var coordinateRoot: MochiCardExpandCoordinateRootRef? = null,
        var layer: GraphicsLayer? = null,
        var recordedSize: Size = Size.Zero,
    )

    private data class SourceSlotId(val key: MochiCardExpandKey, val sourceId: String)
    private data class RetentionKey(val key: MochiCardExpandKey, val parentRoute: BrowseRoute)

    private val sourcesByKey = HashMap<MochiCardExpandKey, MutableList<SourceSlot>>()
    private val sourceById = HashMap<SourceSlotId, SourceSlot>()
    internal val sharedStore = MochiCardExpandSharedStore().apply {
        onTargetChanged = { key -> if (activeFlightKey == key) activeTargetRevision += 1 }
    }
    private val retainedByLevel = LinkedHashMap<RetentionKey, MochiCardExpandSourceHostGeometry>()
    private val topChromeBottomMap = HashMap<AlbumZoomTopChromeKey, Float>()
    private val coverPainters = HashMap<MochiCardExpandKey, Painter>()

    var activeFlightKey: MochiCardExpandKey? by mutableStateOf(null); private set
    var activeFlightParentRoute: BrowseRoute? by mutableStateOf(null); private set
    var activeFlightSourceId: String? by mutableStateOf(null); private set
    var activeFlightVersion: Int by mutableIntStateOf(0); private set
    var activeTargetRevision: Int by mutableIntStateOf(0); private set
    var capturedLayerRevision: Int by mutableIntStateOf(0); private set
    var isActiveFlightClosing: Boolean by mutableStateOf(false); private set
    var isActivePredictiveBack: Boolean by mutableStateOf(false); private set
    var activeTopChromeKey: AlbumZoomTopChromeKey? by mutableStateOf(null); private set
    var liveSourceGeometry: MochiCardExpandSourceHostGeometry? by mutableStateOf(null); private set
    var isActiveSourceAttached: Boolean by mutableStateOf(false); private set
    var isOffscreenDissolving: Boolean by mutableStateOf(false); private set
    var shouldFinishCollapseImmediately: Boolean by mutableStateOf(false); private set

    private var activeExpandFractionProvider: (() -> Float)? by mutableStateOf(null)
    private var initialFlightSource: MochiCardExpandSourceHostGeometry? = null
    private var wasSourceAttachedDuringFlight: Boolean = false
    private var activeTargetTitleIsInline: Boolean = false
    private var activeFlightStatusBarTopPx: Float = 0f
    var hasActiveSharedFlight: Boolean = false; private set

    private var pendingTapKey: MochiCardExpandKey? = null
    private var pendingTapParentRoute: BrowseRoute? = null
    private var pendingTapSourceId: String? = null
    private var suppressNextExpandFlag: Boolean = false

    internal var hostOriginInRoot: Offset = Offset.Zero
    internal var hostViewportSize: Size = Size.Zero

    val isFlightActive: Boolean get() = activeFlightKey != null
    val isTargetTitleInline: Boolean get() = activeTargetTitleIsInline
    val retainedLevelCount: Int get() = retainedByLevel.size

    fun selectSourceForNextTransition(key: MochiCardExpandKey, parentRoute: BrowseRoute, sourceId: String) {
        suppressNextExpandFlag = false
        pendingTapKey = key
        pendingTapParentRoute = parentRoute
        pendingTapSourceId = sourceId
    }

    fun suppressNextExpand() { suppressNextExpandFlag = true; clearPendingTap() }

    fun clearPendingTap(key: MochiCardExpandKey? = null) {
        if (key == null || pendingTapKey == key) { pendingTapKey = null; pendingTapParentRoute = null; pendingTapSourceId = null }
    }

    fun updateTopChromeBottom(key: AlbumZoomTopChromeKey, bottomInRoot: Float) {
        if (bottomInRoot.isFinite() && bottomInRoot > 0f) topChromeBottomMap[key] = bottomInRoot
    }

    fun resolveTopChromeBottomInHost(key: AlbumZoomTopChromeKey?, originInRoot: Offset = hostOriginInRoot): Float {
        val raw = key?.let { topChromeBottomMap[it] } ?: return 0f
        return if (raw.isFinite() && originInRoot.y.isFinite()) (raw - originInRoot.y).coerceAtLeast(0f) else 0f
    }

    fun updateCoverPainter(key: MochiCardExpandKey, painter: Painter?) {
        if (painter != null) coverPainters[key] = painter else if (activeFlightKey != key) coverPainters.remove(key)
    }

    fun resolveCoverPainter(key: MochiCardExpandKey): Painter? = coverPainters[key]

    internal fun registerOrUpdateSource(
        key: MochiCardExpandKey,
        sourceId: String,
        parentRoute: BrowseRoute,
        cornerRadiusDp: Float,
        containerColor: Color,
        topChromeKey: AlbumZoomTopChromeKey?,
        coordinates: LayoutCoordinates?,
        coordinateRoot: MochiCardExpandCoordinateRootRef?,
    ): SourceSlot {
        val id = SourceSlotId(key, sourceId)
        val existing = sourceById[id]
        val slot = if (existing != null) {
            existing.parentRoute = parentRoute
            existing.cornerRadiusDp = cornerRadiusDp
            existing.containerColor = containerColor
            existing.topChromeKey = topChromeKey
            if (coordinates != null) existing.coordinates = coordinates
            if (coordinateRoot != null) existing.coordinateRoot = coordinateRoot
            existing
        } else {
            SourceSlot(key, sourceId, parentRoute, cornerRadiusDp, containerColor, topChromeKey, coordinates, coordinateRoot)
                .also { created ->
                    sourceById[id] = created
                    sourcesByKey.getOrPut(key) { ArrayList(2) }.add(created)
                }
        }
        if (isActiveFlightSource(key, sourceId) && slot.coordinates?.isAttached == true) {
            isActiveSourceAttached = true
            wasSourceAttachedDuringFlight = true
            refreshLiveSourceSlot(slot)
        }
        return slot
    }

    internal fun unregisterSource(key: MochiCardExpandKey, sourceId: String) {
        val removed = sourceById.remove(SourceSlotId(key, sourceId)) ?: return
        removed.coordinates = null
        removed.coordinateRoot = null
        removed.layer = null
        sourcesByKey[key]?.let { list ->
            list.removeAll { it === removed }
            if (list.isEmpty()) sourcesByKey.remove(key)
        }
        if (isActiveFlightSource(key, sourceId)) {
            isActiveSourceAttached = false
            if (isActiveFlightClosing && wasSourceAttachedDuringFlight && !isOffscreenDissolving) {
                isOffscreenDissolving = true
            }
        }
    }

    fun isActiveFlightSource(key: MochiCardExpandKey, sourceId: String): Boolean {
        if (activeFlightKey != key) return false
        val pinned = activeFlightSourceId
        return pinned == null || pinned == sourceId
    }

    fun shouldHideSourceRow(key: MochiCardExpandKey, sourceId: String): Boolean =
        isActiveFlightSource(key, sourceId) && !isOffscreenDissolving

    fun isSharedFlightActiveForSource(key: MochiCardExpandKey, sourceId: String, slot: MochiCardExpandSharedSlot): Boolean {
        if (!isActiveFlightSource(key, sourceId) || isOffscreenDissolving) return false
        // Subscribe source draw nodes to late target mount/unmount during active flights only.
        if (activeTargetRevision < 0) return false
        return sharedStore.hasActiveTarget(
            key, slot, activeTargetTitleIsInline, isActiveFlightClosing, activeFlightStatusBarTopPx, hostOriginInRoot, hostViewportSize,
        )
    }

    fun isSharedFlightActiveForTarget(key: MochiCardExpandKey, slot: MochiCardExpandSharedSlot, isInlineTopBarTitle: Boolean): Boolean {
        if (activeFlightKey != key || isOffscreenDissolving) return false
        val sourceId = activeFlightSourceId ?: return false
        if (!sharedStore.hasSource(key, sourceId, slot)) return false
        if (slot == MochiCardExpandSharedSlot.TITLE) return activeTargetTitleIsInline == isInlineTopBarTitle
        return sharedStore.hasActiveTarget(key, slot, activeTargetTitleIsInline, isActiveFlightClosing, activeFlightStatusBarTopPx, hostOriginInRoot, hostViewportSize)
    }

    fun hasSourceFor(key: MochiCardExpandKey, expectedParentRoute: BrowseRoute): Boolean {
        val list = sourcesByKey[key]
        if (list != null && list.any { mochiCardExpandParentMatches(it.parentRoute, expectedParentRoute) && it.coordinates?.isAttached == true }) {
            return true
        }
        return findRetained(key, expectedParentRoute) != null
    }

    fun observeFlightExpandFraction(): Float = activeExpandFractionProvider?.invoke() ?: 0f

    fun hasActiveSourceScrolled(): Boolean {
        val init = initialFlightSource?.rowRectInHost ?: return false
        val live = liveSourceGeometry?.rowRectInHost ?: return false
        return abs(live.left - init.left) > 1f || abs(live.top - init.top) > 1f ||
            abs(live.right - init.right) > 1f || abs(live.bottom - init.bottom) > 1f
    }

    fun shouldProxyTopChrome(key: AlbumZoomTopChromeKey): Boolean {
        if (activeTopChromeKey != key || isOffscreenDissolving) return false
        val base = initialFlightSource ?: return false
        if (isLiveTargetOffscreen(base)) return false
        val topChromeBottom = resolveTopChromeBottomInHost(key)
        return topChromeBottom > 0f && resolveLiveSourceGeometry(base).rowRectInHost.top < topChromeBottom + 4f
    }

    fun currentTopChromeAlpha(): Float =
        if (activeTopChromeKey == null) 0f else 1f - MochiCardExpandMath.smoothstep(0f, MochiCardExpandMath.OCCLUDER_FADE_TO, observeFlightExpandFraction())

    fun beginFlight(
        source: MochiCardExpandSourceHostGeometry,
        isClosing: Boolean,
        readExpandFraction: () -> Float,
        statusBarTopPx: Float = 0f,
    ) {
        activeFlightVersion += 1
        activeFlightKey = source.key
        activeFlightParentRoute = source.parentRoute
        activeFlightSourceId = source.sourceId
        isActiveFlightClosing = isClosing
        isActivePredictiveBack = false
        activeTopChromeKey = source.topChromeKey
        activeExpandFractionProvider = readExpandFraction
        initialFlightSource = source
        liveSourceGeometry = source
        pendingTapKey = null
        pendingTapParentRoute = null
        pendingTapSourceId = null
        suppressNextExpandFlag = false
        isOffscreenDissolving = false
        shouldFinishCollapseImmediately = false
        activeFlightStatusBarTopPx = statusBarTopPx
        activeTargetTitleIsInline = isClosing && sharedStore.shouldUseInlineTargetTitle(source.key, statusBarTopPx, hostOriginInRoot, hostViewportSize)
        hasActiveSharedFlight = isClosing && sharedStore.hasAnyActiveTarget(source.key, activeTargetTitleIsInline, true, statusBarTopPx, hostOriginInRoot, hostViewportSize)

        val attached = sourceById[SourceSlotId(source.key, source.sourceId)]?.coordinates?.isAttached == true
        isActiveSourceAttached = attached
        wasSourceAttachedDuringFlight = attached
        if (!isClosing) {
            retainedByLevel[RetentionKey(source.key, source.parentRoute)] = source
            trimRetentionOverflow()
        }
    }

    fun setPredictiveBackActive(active: Boolean) {
        isActivePredictiveBack = active
    }

    fun clearFlight(clearAllRetained: Boolean = false, expectedFlightVersion: Int? = null) {
        if (expectedFlightVersion != null && activeFlightVersion != expectedFlightVersion) {
            if (clearAllRetained) {
                retainedByLevel.clear()
                clearPendingTap()
                suppressNextExpandFlag = false
            }
            return
        }
        val finishedKey = activeFlightKey
        val finishedParent = activeFlightParentRoute
        val wasClosing = isActiveFlightClosing
        activeFlightKey = null
        activeFlightParentRoute = null
        activeFlightSourceId = null
        isActiveFlightClosing = false
        isActivePredictiveBack = false
        activeTopChromeKey = null
        activeExpandFractionProvider = null
        initialFlightSource = null
        liveSourceGeometry = null
        isActiveSourceAttached = false
        wasSourceAttachedDuringFlight = false
        isOffscreenDissolving = false
        shouldFinishCollapseImmediately = false
        activeTargetTitleIsInline = false; activeFlightStatusBarTopPx = 0f; hasActiveSharedFlight = false
        if (clearAllRetained) {
            retainedByLevel.clear()
            clearPendingTap()
            suppressNextExpandFlag = false
        } else if (wasClosing && finishedKey != null && finishedParent != null) {
            retainedByLevel.remove(RetentionKey(finishedKey, finishedParent))
        }
    }

    fun pruneRetainedOutsideRoutes(activeStackRoutes: Set<BrowseRoute>) {
        if (retainedByLevel.isEmpty()) return
        val iter = retainedByLevel.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val key = entry.key.key
            val parent = entry.key.parentRoute
            if (key == MochiCardExpandKey.Downloads) continue
            if (key == activeFlightKey && parent == activeFlightParentRoute) continue
            if (activeStackRoutes.none { mochiCardExpandParentMatches(parent, it) }) iter.remove()
        }
    }

    fun triggerOffscreenDissolveIfNeeded() {
        if (isActiveFlightClosing && !isOffscreenDissolving) isOffscreenDissolving = true
    }

    fun resolveLiveSourceGeometry(fallback: MochiCardExpandSourceHostGeometry): MochiCardExpandSourceHostGeometry {
        val live = liveSourceGeometry
        return if (live != null && live.key == fallback.key && live.sourceId == fallback.sourceId) live else fallback
    }

    fun isLiveTargetOffscreen(fallback: MochiCardExpandSourceHostGeometry): Boolean {
        if (activeFlightKey != fallback.key) return false
        if (isOffscreenDissolving) return true
        if (wasSourceAttachedDuringFlight && !isActiveSourceAttached) return true
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        if (!vw.isFinite() || !vh.isFinite() || vw <= 1f || vh <= 1f) return false
        val r = resolveLiveSourceGeometry(fallback).rowRectInHost
        return r.right <= 1f || r.left >= vw - 1f || r.bottom <= 1f || r.top >= vh - 1f
    }

    fun resolveSourceInHost(
        key: MochiCardExpandKey,
        expectedParentRoute: BrowseRoute,
        hostOriginInRoot: Offset,
        hostWidthPx: Float,
        hostHeightPx: Float,
        requirePendingTap: Boolean = false,
    ): MochiCardExpandSourceHostGeometry? {
        if (!isValidHost(hostOriginInRoot, hostWidthPx, hostHeightPx)) return null
        if (suppressNextExpandFlag) {
            suppressNextExpandFlag = false
            return null
        }
        if (requirePendingTap && pendingTapKey != key) return null

        val preferredSourceId = when {
            pendingTapKey == key && mochiCardExpandParentMatches(pendingTapParentRoute, expectedParentRoute) -> pendingTapSourceId
            activeFlightKey == key && mochiCardExpandParentMatches(activeFlightParentRoute, expectedParentRoute) -> activeFlightSourceId
            else -> findRetained(key, expectedParentRoute)?.sourceId
        }

        val liveList = sourcesByKey[key]
        if (!liveList.isNullOrEmpty()) {
            var hasMatchingAttached = false
            var preferred: MochiCardExpandSourceHostGeometry? = null
            var best: MochiCardExpandSourceHostGeometry? = null
            var bestArea = -1f
            for (i in 0 until liveList.size) {
                val slot = liveList[i]
                if (!mochiCardExpandParentMatches(slot.parentRoute, expectedParentRoute)) continue
                if (slot.coordinates?.isAttached != true) continue
                hasMatchingAttached = true
                val measured = measureSourceSlot(slot, hostOriginInRoot) ?: continue
                if (!intersectsViewport(measured.rowRectInHost, hostWidthPx, hostHeightPx)) continue
                if (preferredSourceId != null && slot.sourceId == preferredSourceId) {
                    preferred = measured
                    break
                }
                val area = visibleArea(measured.rowRectInHost, hostWidthPx, hostHeightPx)
                if (best == null || area > bestArea + 1f) {
                    best = measured
                    bestArea = area
                }
            }
            val winner = preferred ?: best
            if (winner != null) return winner
            if (hasMatchingAttached) return null
        }

        val retained = findRetained(key, expectedParentRoute) ?: return null
        return retained.takeIf { intersectsViewport(it.rowRectInHost, hostWidthPx, hostHeightPx) }
    }

    internal fun notifyLayerCaptured() { if (activeFlightKey != null) capturedLayerRevision += 1 }
    internal fun hasCapturedActiveSourceLayer(): Boolean {
        val k = activeFlightKey ?: return false; val id = activeFlightSourceId ?: return false
        return capturedLayerRevision >= 0 && activeSourceLayer(k, id) != null
    }
    internal fun hasActiveSharedFlightFor(key: MochiCardExpandKey, sourceId: String): Boolean =
        hasActiveSharedFlight && (sharedStore.hasSource(key, sourceId, MochiCardExpandSharedSlot.COVER) || sharedStore.hasSource(key, sourceId, MochiCardExpandSharedSlot.TITLE))
    internal fun activeSourceLayer(key: MochiCardExpandKey, sourceId: String): Pair<GraphicsLayer, Size>? {
        val slot = sourceById[SourceSlotId(key, sourceId)] ?: return null; val layer = slot.layer ?: return null
        return if (slot.recordedSize.width > 0.5f && slot.recordedSize.height > 0.5f) layer to slot.recordedSize else null
    }

    internal fun activeSharedPair(
        key: MochiCardExpandKey,
        sourceId: String,
        slot: MochiCardExpandSharedSlot,
        statusBarTopPx: Float,
    ) = sharedStore.activePair(
        key, sourceId, slot, activeTargetTitleIsInline, isActiveFlightClosing, statusBarTopPx, hostOriginInRoot, hostViewportSize,
    )

    internal fun resolveSharedSourceRectInHost(slot: MochiCardExpandSharedStore.SharedSourceSlot): Rect? =
        sharedStore.resolveSourceRect(slot, hostOriginInRoot)

    internal fun resolveSharedTargetRectInHost(slot: MochiCardExpandSharedStore.SharedTargetSlot): Rect? =
        sharedStore.resolveTargetRect(slot, hostOriginInRoot)

    internal fun refreshLiveSourceIfActive(key: MochiCardExpandKey, sourceId: String) {
        if (isActiveFlightSource(key, sourceId)) {
            sourceById[SourceSlotId(key, sourceId)]?.let(::refreshLiveSourceSlot)
        }
    }

    private fun refreshLiveSourceSlot(slot: SourceSlot) {
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        if (!isValidHost(hostOriginInRoot, vw, vh)) return
        val measured = measureSourceSlot(slot, hostOriginInRoot) ?: return
        val inView = intersectsViewport(measured.rowRectInHost, vw, vh)
        isActiveSourceAttached = true
        wasSourceAttachedDuringFlight = true
        if (isActiveFlightClosing) {
            if (!inView) {
                isOffscreenDissolving = true
                return
            }
            if (isOffscreenDissolving) {
                shouldFinishCollapseImmediately = true
                return
            }
        }
        val prev = liveSourceGeometry
        if (prev != null && prev.key == measured.key && prev.sourceId == measured.sourceId &&
            rectsClose(prev.rowRectInHost, measured.rowRectInHost)
        ) {
            return
        }
        liveSourceGeometry = measured
    }

    private fun measureSourceSlot(slot: SourceSlot, originInRoot: Offset): MochiCardExpandSourceHostGeometry? {
        val coords = slot.coordinates?.takeIf { it.isAttached } ?: return null
        val root = slot.coordinateRoot?.coordinates?.takeIf { it.isAttached }
        val rowRect = if (root != null) {
            root.localBoundingBoxOf(coords, clipBounds = false).takeIf(::isValidRect)
        } else {
            null
        } ?: coords.unclippedBoundsInRoot().takeIf(::isValidRect)?.let { r ->
            Rect(r.left - originInRoot.x, r.top - originInRoot.y, r.right - originInRoot.x, r.bottom - originInRoot.y)
        } ?: return null
        return MochiCardExpandSourceHostGeometry(
            key = slot.key,
            parentRoute = slot.parentRoute,
            sourceId = slot.sourceId,
            rowRectInHost = rowRect,
            cornerRadiusDp = slot.cornerRadiusDp,
            containerColor = slot.containerColor,
            topChromeKey = slot.topChromeKey,
            topChromeBottomInHostPx = resolveTopChromeBottomInHost(slot.topChromeKey, originInRoot),
        )
    }

    private fun findRetained(key: MochiCardExpandKey, expectedParentRoute: BrowseRoute): MochiCardExpandSourceHostGeometry? {
        retainedByLevel[RetentionKey(key, expectedParentRoute)]?.let { return it }
        for ((retKey, snapshot) in retainedByLevel) {
            if (retKey.key == key && mochiCardExpandParentMatches(retKey.parentRoute, expectedParentRoute)) return snapshot
        }
        return null
    }

    private fun trimRetentionOverflow() {
        while (retainedByLevel.size > MAX_RETAINED_LEVELS) {
            val eldest = retainedByLevel.keys.firstOrNull {
                it.key != activeFlightKey && it.key != MochiCardExpandKey.Downloads
            } ?: break
            retainedByLevel.remove(eldest)
        }
    }

    private fun isValidHost(origin: Offset, w: Float, h: Float): Boolean =
        origin.x.isFinite() && origin.y.isFinite() && w.isFinite() && h.isFinite() && w > 1f && h > 1f

    private fun isValidRect(r: Rect): Boolean =
        r.left.isFinite() && r.top.isFinite() && r.right.isFinite() && r.bottom.isFinite() &&
            r.width >= 1f && r.height >= 1f

    private fun intersectsViewport(r: Rect, w: Float, h: Float): Boolean =
        r.right > 1f && r.left < w - 1f && r.bottom > 1f && r.top < h - 1f

    private fun visibleArea(r: Rect, w: Float, h: Float): Float =
        (minOf(r.right, w) - maxOf(r.left, 0f)).coerceAtLeast(0f) *
            (minOf(r.bottom, h) - maxOf(r.top, 0f)).coerceAtLeast(0f)

    private fun rectsClose(a: Rect, b: Rect): Boolean =
        abs(a.left - b.left) <= 0.5f && abs(a.top - b.top) <= 0.5f &&
            abs(a.right - b.right) <= 0.5f && abs(a.bottom - b.bottom) <= 0.5f

    private companion object {
        const val MAX_RETAINED_LEVELS = 24
    }
}
