package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates

/**
 * Plain-HashMap store for shared-element source/target slots inside [MochiCardExpandRegistry].
 * Keeps shared cover and shared title visibility gating decoupled from source-row lifecycle.
 */
internal class MochiCardExpandSharedStore {

    internal class SharedSourceSlot(
        val key: MochiCardExpandKey,
        val sourceId: String,
        val slot: MochiCardExpandSharedSlot,
        var cornerRadiusDp: Float,
        var contentScale: ContentScale,
        var coordinates: LayoutCoordinates? = null,
        var coordinateRoot: MochiCardExpandCoordinateRootRef? = null,
        var layer: GraphicsLayer? = null,
        var recordedSize: Size = Size.Zero,
    )

    internal class SharedTargetSlot(
        val key: MochiCardExpandKey,
        val slot: MochiCardExpandSharedSlot,
        val isInlineTopBarTitle: Boolean,
        var cornerRadiusDp: Float,
        var contentScale: ContentScale,
        var coordinates: LayoutCoordinates? = null,
        var coordinateRoot: MochiCardExpandCoordinateRootRef? = null,
        var alphaProvider: (() -> Float)? = null,
        var layer: GraphicsLayer? = null,
        var recordedSize: Size = Size.Zero,
    )

    private data class SharedSourceId(
        val key: MochiCardExpandKey,
        val sourceId: String,
        val slot: MochiCardExpandSharedSlot,
    )

    private data class SharedTargetId(
        val key: MochiCardExpandKey,
        val slot: MochiCardExpandSharedSlot,
        val isInlineTopBarTitle: Boolean,
    )

    private val sources = HashMap<SharedSourceId, SharedSourceSlot>()
    private val targets = HashMap<SharedTargetId, SharedTargetSlot>()
    internal var onTargetChanged: ((MochiCardExpandKey) -> Unit)? = null

    fun registerSource(
        key: MochiCardExpandKey,
        sourceId: String,
        slot: MochiCardExpandSharedSlot,
        cornerRadiusDp: Float,
        contentScale: ContentScale,
        coordinates: LayoutCoordinates?,
        coordinateRoot: MochiCardExpandCoordinateRootRef?,
    ): SharedSourceSlot {
        val id = SharedSourceId(key, sourceId, slot)
        val existing = sources[id]
        return if (existing != null) {
            existing.cornerRadiusDp = cornerRadiusDp
            existing.contentScale = contentScale
            if (coordinates != null) existing.coordinates = coordinates
            if (coordinateRoot != null) existing.coordinateRoot = coordinateRoot
            existing
        } else {
            SharedSourceSlot(
                key = key,
                sourceId = sourceId,
                slot = slot,
                cornerRadiusDp = cornerRadiusDp,
                contentScale = contentScale,
                coordinates = coordinates,
                coordinateRoot = coordinateRoot,
            ).also { sources[id] = it }
        }
    }

    fun unregisterSource(
        key: MochiCardExpandKey,
        sourceId: String,
        slot: MochiCardExpandSharedSlot,
    ) {
        val removed = sources.remove(SharedSourceId(key, sourceId, slot))
        removed?.coordinates = null
        removed?.coordinateRoot = null
        removed?.layer = null
    }

    fun registerTarget(
        key: MochiCardExpandKey,
        slot: MochiCardExpandSharedSlot,
        isInlineTopBarTitle: Boolean,
        cornerRadiusDp: Float,
        contentScale: ContentScale,
        coordinates: LayoutCoordinates?,
        coordinateRoot: MochiCardExpandCoordinateRootRef?,
        alphaProvider: (() -> Float)?,
    ): SharedTargetSlot {
        val id = SharedTargetId(key, slot, isInlineTopBarTitle)
        val existing = targets[id]
        val wasAttached = existing?.coordinates?.isAttached == true
        val target = if (existing != null) {
            existing.cornerRadiusDp = cornerRadiusDp
            existing.contentScale = contentScale
            if (coordinates != null) existing.coordinates = coordinates
            if (coordinateRoot != null) existing.coordinateRoot = coordinateRoot
            if (alphaProvider != null) existing.alphaProvider = alphaProvider
            existing
        } else {
            SharedTargetSlot(
                key = key,
                slot = slot,
                isInlineTopBarTitle = isInlineTopBarTitle,
                cornerRadiusDp = cornerRadiusDp,
                contentScale = contentScale,
                coordinates = coordinates,
                coordinateRoot = coordinateRoot,
                alphaProvider = alphaProvider,
            ).also { targets[id] = it }
        }
        val isNowAttached = target.coordinates?.isAttached == true
        if (!wasAttached && isNowAttached) {
            onTargetChanged?.invoke(key)
        }
        return target
    }

    fun unregisterTarget(
        key: MochiCardExpandKey,
        slot: MochiCardExpandSharedSlot,
        isInlineTopBarTitle: Boolean,
        expectedCoords: LayoutCoordinates?,
    ) {
        val id = SharedTargetId(key, slot, isInlineTopBarTitle)
        val existing = targets[id] ?: return
        if (expectedCoords == null || existing.coordinates === expectedCoords) {
            val wasAttached = existing.coordinates?.isAttached == true
            existing.coordinates = null
            existing.coordinateRoot = null
            existing.layer = null
            targets.remove(id)
            if (wasAttached) {
                onTargetChanged?.invoke(key)
            }
        }
    }

    fun hasSource(key: MochiCardExpandKey, sourceId: String, slot: MochiCardExpandSharedSlot): Boolean =
        sources[SharedSourceId(key, sourceId, slot)] != null

    fun hasActiveTarget(
        key: MochiCardExpandKey,
        slot: MochiCardExpandSharedSlot,
        activeTargetTitleIsInline: Boolean,
        isClosing: Boolean,
        statusBarTopPx: Float,
        hostOriginInRoot: Offset,
        hostViewportSize: Size,
    ): Boolean {
        if (slot == MochiCardExpandSharedSlot.TITLE) {
            return targets[SharedTargetId(key, slot, activeTargetTitleIsInline)]?.coordinates?.isAttached == true ||
                targets[SharedTargetId(key, slot, false)]?.coordinates?.isAttached == true ||
                targets[SharedTargetId(key, slot, true)]?.coordinates?.isAttached == true
        }
        val target = targets[SharedTargetId(key, slot, false)] ?: return false
        if (!isClosing) return true
        return isTargetCoverVisible(target, isClosing, statusBarTopPx, hostOriginInRoot, hostViewportSize)
    }

    fun hasAnyActiveTarget(
        key: MochiCardExpandKey,
        activeTargetTitleIsInline: Boolean,
        isClosing: Boolean,
        statusBarTopPx: Float,
        hostOriginInRoot: Offset,
        hostViewportSize: Size,
    ): Boolean =
        hasActiveTarget(
            key, MochiCardExpandSharedSlot.COVER, activeTargetTitleIsInline, isClosing,
            statusBarTopPx, hostOriginInRoot, hostViewportSize,
        ) || hasActiveTarget(
            key, MochiCardExpandSharedSlot.TITLE, activeTargetTitleIsInline, isClosing,
            statusBarTopPx, hostOriginInRoot, hostViewportSize,
        )

    fun activePair(
        key: MochiCardExpandKey,
        sourceId: String,
        slot: MochiCardExpandSharedSlot,
        activeTargetTitleIsInline: Boolean,
        isClosing: Boolean,
        statusBarTopPx: Float,
        hostOriginInRoot: Offset,
        hostViewportSize: Size,
    ): Pair<SharedSourceSlot, SharedTargetSlot>? {
        val from = sources[SharedSourceId(key, sourceId, slot)] ?: return null
        val to = resolveActiveTarget(
            key = key,
            slot = slot,
            activeTargetTitleIsInline = activeTargetTitleIsInline,
            isClosing = isClosing,
            statusBarTopPx = statusBarTopPx,
            hostOriginInRoot = hostOriginInRoot,
            hostViewportSize = hostViewportSize,
        ) ?: return null
        return from to to
    }

    fun shouldUseInlineTargetTitle(
        key: MochiCardExpandKey,
        statusBarTopPx: Float,
        hostOriginInRoot: Offset,
        hostViewportSize: Size,
    ): Boolean {
        val large = targets[SharedTargetId(key, MochiCardExpandSharedSlot.TITLE, false)]
        val inline = targets[SharedTargetId(key, MochiCardExpandSharedSlot.TITLE, true)]
        if (inline?.coordinates?.isAttached != true) return false
        if (large?.coordinates?.isAttached != true) return true
        val largeRect = resolveRect(large.coordinates, large.coordinateRoot, hostOriginInRoot) ?: return true
        val alpha = large.alphaProvider?.invoke()?.takeIf { it.isFinite() } ?: 1f
        val visible = alpha >= 0.5f &&
            largeRect.bottom > statusBarTopPx + 4f &&
            (hostViewportSize.height <= 1f || largeRect.top < hostViewportSize.height)
        return !visible
    }

    fun resolveSourceRect(slot: SharedSourceSlot, hostOriginInRoot: Offset): Rect? =
        resolveRect(slot.coordinates, slot.coordinateRoot, hostOriginInRoot)

    fun resolveTargetRect(slot: SharedTargetSlot, hostOriginInRoot: Offset): Rect? =
        resolveRect(slot.coordinates, slot.coordinateRoot, hostOriginInRoot)

    private fun resolveActiveTarget(
        key: MochiCardExpandKey,
        slot: MochiCardExpandSharedSlot,
        activeTargetTitleIsInline: Boolean,
        isClosing: Boolean,
        statusBarTopPx: Float,
        hostOriginInRoot: Offset,
        hostViewportSize: Size,
    ): SharedTargetSlot? {
        if (slot == MochiCardExpandSharedSlot.TITLE) {
            val preferred = targets[SharedTargetId(key, slot, activeTargetTitleIsInline)]
            if (preferred?.coordinates?.isAttached == true) return preferred
            val large = targets[SharedTargetId(key, slot, false)]
            if (large?.coordinates?.isAttached == true) return large
            return targets[SharedTargetId(key, slot, true)]?.takeIf { it.coordinates?.isAttached == true }
        }
        val cover = targets[SharedTargetId(key, slot, false)] ?: return null
        return if (isTargetCoverVisible(cover, isClosing, statusBarTopPx, hostOriginInRoot, hostViewportSize)) {
            cover
        } else {
            null
        }
    }

    private fun isTargetCoverVisible(
        target: SharedTargetSlot,
        isClosing: Boolean,
        statusBarTopPx: Float,
        hostOriginInRoot: Offset,
        hostViewportSize: Size,
    ): Boolean {
        val rect = resolveRect(target.coordinates, target.coordinateRoot, hostOriginInRoot) ?: return false
        if (isClosing && rect.top < statusBarTopPx - 8f) return false
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        return if (vw > 1f && vh > 1f) {
            rect.right > 1f && rect.left < vw - 1f && rect.bottom > 1f && rect.top < vh - 1f
        } else {
            rect.bottom > 8f
        }
    }

    private fun resolveRect(
        coords: LayoutCoordinates?,
        coordinateRoot: MochiCardExpandCoordinateRootRef?,
        hostOriginInRoot: Offset,
    ): Rect? {
        val attached = coords?.takeIf { it.isAttached } ?: return null
        val root = coordinateRoot?.coordinates?.takeIf { it.isAttached }
        if (root != null) {
            val local = root.localBoundingBoxOf(attached, clipBounds = false)
            if (isValidRect(local)) return local
        }
        val inRoot = attached.unclippedBoundsInRoot()
        if (!isValidRect(inRoot)) return null
        return Rect(
            left = inRoot.left - hostOriginInRoot.x,
            top = inRoot.top - hostOriginInRoot.y,
            right = inRoot.right - hostOriginInRoot.x,
            bottom = inRoot.bottom - hostOriginInRoot.y,
        )
    }

    private fun isValidRect(r: Rect): Boolean =
        r.left.isFinite() && r.top.isFinite() && r.right.isFinite() && r.bottom.isFinite() &&
            r.width >= 1f && r.height >= 1f
}
