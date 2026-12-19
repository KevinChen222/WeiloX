package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Preferred vertical placement direction relative to [LiquidMenuAnchor.anchorBoundsInRoot].
 */
@Immutable
enum class LiquidMenuVerticalPreference {
    /** Default: open below anchor when room permits, flipping above only when room below is insufficient. */
    PREFER_BELOW,

    /** Open above anchor when room permits (e.g., Now Playing title/artist Go-To popover), flipping below near top edge. */
    PREFER_ABOVE,
}

/**
 * Anchor geometry and visual preferences for a Liquid Menu popover.
 *
 * Domain-agnostic so context menus, toolbar dropdowns, and inline anchored popovers
 * (such as Now Playing song/artist Go-To capsules) share the same placement and morph contract.
 */
@Immutable
data class LiquidMenuAnchor(
    val anchorBoundsInRoot: Rect? = null,
    val anchorYFraction: Float = 0.5f,
    val preferredWidthDp: Float = DEFAULT_PREFERRED_WIDTH_DP,
    val cornerRadiusDp: Float = DEFAULT_CORNER_RADIUS_DP,
    val horizontalMarginDp: Float = DEFAULT_HORIZONTAL_MARGIN_DP,
    val verticalEdgeInsetDp: Float = DEFAULT_VERTICAL_EDGE_INSET_DP,
    val anchorGapDp: Float = DEFAULT_ANCHOR_GAP_DP,
    val anchorId: String? = null,
    val verticalPreference: LiquidMenuVerticalPreference = LiquidMenuVerticalPreference.PREFER_BELOW,
    val hideTriggerSource: Boolean = true,
) {
    companion object {
        const val DEFAULT_PREFERRED_WIDTH_DP: Float = 236f
        const val DEFAULT_CORNER_RADIUS_DP: Float = 32f
        const val DEFAULT_INNER_INSET_DP: Float = 10f
        const val DEFAULT_CONCENTRIC_INNER_CORNER_RADIUS_DP: Float = 22f
        const val DEFAULT_HORIZONTAL_MARGIN_DP: Float = 14f
        const val DEFAULT_VERTICAL_EDGE_INSET_DP: Float = 16f
        const val DEFAULT_ANCHOR_GAP_DP: Float = 0f
    }
}

/**
 * Computed viewport-clamped placement of a Liquid Menu panel in root pixel coordinates.
 */
@Immutable
data class LiquidMenuPlacement(
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val opensAbove: Boolean,
    val anchorOriginXFraction: Float,
    val anchorOriginYFraction: Float,
) {
    val rightPx: Float
        get() = leftPx + widthPx

    val bottomPx: Float
        get() = topPx + heightPx

    val boundsInRoot: Rect
        get() = Rect(left = leftPx, top = topPx, right = rightPx, bottom = bottomPx)
}

/**
 * Which edge of the menu container is currently undergoing rubberband overscroll stretch.
 */
@Immutable
enum class LiquidMenuPullEdge {
    NONE,
    TOP,
    BOTTOM,
}

/**
 * Logical hit-target geometry registered by a menu row or quick-action tile.
 *
 * [boundsInContainer] is expressed in the panel's untransformed local coordinate space so
 * container rubberband stretch and spring scaling never cause hit-test jitter.
 */
@Immutable
data class LiquidMenuTarget(
    val id: String,
    val boundsInContainer: Rect,
    val cornerRadiusPx: Float,
    val isEnabled: Boolean = true,
) {
    fun containsLocal(pointInContainer: Offset): Boolean {
        if (!isEnabled || boundsInContainer.isEmpty) return false
        return pointInContainer.x >= boundsInContainer.left &&
            pointInContainer.x <= boundsInContainer.right &&
            pointInContainer.y >= boundsInContainer.top &&
            pointInContainer.y <= boundsInContainer.bottom
    }
}

/**
 * Registry of untransformed logical hit-targets inside an active Liquid Menu panel.
 *
 * Hit-testing subtracts the untransformed panel origin ([panelOriginInRoot]) from root pointer
 * coordinates rather than querying transformed child `LayoutCoordinates`, keeping selection
 * rock-steady while the container stretches or bounces.
 */
@Stable
class LiquidMenuTargetRegistry {
    private val _targets = mutableStateMapOf<String, LiquidMenuTarget>()
    private val registeredNodes = LinkedHashMap<String, RegisteredTargetNode>()

    /** Untransformed top-left origin of the logical target container in root coordinates. */
    var panelOriginInRoot: Offset = Offset.Zero

    /** Untransformed logical size of the target container in pixels. */
    var panelWidthPx: Float = 0f
    var panelHeightPx: Float = 0f

    /** Display density (`px/dp`) for scaling internal gap-bridging radii during continuous drag. */
    var densityPx: Float = DEFAULT_DENSITY_PX

    /** Reference layout coordinates of the untransformed container for accurate local box conversion. */
    internal var containerCoordinates: LayoutCoordinates? = null
        private set

    private var lastContainerSize: IntSize = IntSize.Zero

    val targets: Map<String, LiquidMenuTarget>
        get() = _targets

    val panelBoundsInRoot: Rect
        get() = if (panelWidthPx > 0f && panelHeightPx > 0f) {
            Rect(
                left = panelOriginInRoot.x,
                top = panelOriginInRoot.y,
                right = panelOriginInRoot.x + panelWidthPx,
                bottom = panelOriginInRoot.y + panelHeightPx,
            )
        } else {
            Rect.Zero
        }

    fun updatePanelFrame(
        originInRoot: Offset,
        widthPx: Float,
        heightPx: Float,
        density: Float = densityPx,
    ) {
        panelOriginInRoot = originInRoot
        panelWidthPx = widthPx.coerceAtLeast(0f)
        panelHeightPx = heightPx.coerceAtLeast(0f)
        if (density.isFinite() && density > 0f) {
            densityPx = density
        }
    }

    /**
     * Attaches the untransformed target container's [LayoutCoordinates] (called from `onPlaced`,
     * top-down before children) and immediately recomputes any already-registered child target
     * bounds so animated droplet `graphicsLayer` scales can never bake into logical hit rects.
     */
    fun setContainerCoordinates(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val sizeChanged = coords.size != lastContainerSize
        containerCoordinates = coords
        lastContainerSize = coords.size
        if (registeredNodes.isNotEmpty() && (sizeChanged || _targets.size < registeredNodes.size)) {
            val iterator = registeredNodes.entries.iterator()
            while (iterator.hasNext()) {
                val (id, node) = iterator.next()
                if (!node.coordinates.isAttached) {
                    iterator.remove()
                    continue
                }
                val resolved = resolveTargetFromContainer(
                    id = id,
                    containerCoords = coords,
                    childCoords = node.coordinates,
                    explicitCornerRadiusPx = node.explicitCornerRadiusPx,
                    enabled = node.enabled,
                )
                if (resolved != null && _targets[id] != resolved) {
                    _targets[id] = resolved
                    targetsMutationVersion++
                }
            }
        }
    }

    internal var targetsMutationVersion: Int = 0
        private set

    private var cachedBandsVersion: Int = -1
    private var cachedBandsDensityBits: Int = 0
    private var cachedHorizontalBands: List<LiquidMenuSlidingLensMath.HorizontalBand> = emptyList()

    internal fun obtainHorizontalBands(safeDensity: Float): List<LiquidMenuSlidingLensMath.HorizontalBand> {
        val densityBits = safeDensity.toRawBits()
        if (cachedBandsVersion == targetsMutationVersion && cachedBandsDensityBits == densityBits) {
            return cachedHorizontalBands
        }
        val built = LiquidMenuSlidingLensMath.buildHorizontalBands(_targets.values, safeDensity)
        cachedBandsVersion = targetsMutationVersion
        cachedBandsDensityBits = densityBits
        cachedHorizontalBands = built
        return built
    }

    internal fun registerLayoutNode(
        id: String,
        childCoords: LayoutCoordinates,
        explicitCornerRadiusPx: Float?,
        enabled: Boolean,
    ) {
        if (!childCoords.isAttached) return
        registeredNodes[id] = RegisteredTargetNode(
            coordinates = childCoords,
            explicitCornerRadiusPx = explicitCornerRadiusPx,
            enabled = enabled,
        )
        val containerCoords = containerCoordinates
        if (containerCoords != null && containerCoords.isAttached) {
            val resolved = resolveTargetFromContainer(
                id = id,
                containerCoords = containerCoords,
                childCoords = childCoords,
                explicitCornerRadiusPx = explicitCornerRadiusPx,
                enabled = enabled,
            )
            if (resolved != null && _targets[id] != resolved) {
                _targets[id] = resolved
                targetsMutationVersion++
            }
        }
    }

    fun register(target: LiquidMenuTarget) {
        if (_targets[target.id] != target) {
            _targets[target.id] = target
            targetsMutationVersion++
        }
    }

    fun unregister(id: String) {
        registeredNodes.remove(id)
        if (_targets.remove(id) != null) {
            targetsMutationVersion++
        }
    }

    fun clear() {
        registeredNodes.clear()
        if (_targets.isNotEmpty()) {
            _targets.clear()
            targetsMutationVersion++
        }
        containerCoordinates = null
        lastContainerSize = IntSize.Zero
    }

    fun get(id: String): LiquidMenuTarget? = _targets[id]

    /**
     * Resolves the enabled [LiquidMenuTarget] under [pointInRoot] using untransformed logical
     * coordinates. Returns `null` when the pointer is outside all enabled targets.
     */
    fun hitTestInRoot(pointInRoot: Offset): LiquidMenuTarget? {
        if (!pointInRoot.x.isFinite() || !pointInRoot.y.isFinite()) return null
        val localPoint = pointInRoot - panelOriginInRoot
        return hitTestLocal(localPoint)
    }

    /**
     * Resolves the enabled [LiquidMenuTarget] at [pointInContainer] in untransformed panel space.
     */
    fun hitTestLocal(pointInContainer: Offset): LiquidMenuTarget? {
        if (!pointInContainer.x.isFinite() || !pointInContainer.y.isFinite()) return null
        for (target in _targets.values) {
            if (target.containsLocal(pointInContainer)) {
                return target
            }
        }
        return null
    }

    /**
     * Drag-scrubbing hit-test in root coordinates that bridges narrow internal dividers, quick-strip
     * gutters, and inner horizontal padding so dragging continuously across options never drops
     * hover to `null`, while strictly rejecting disabled rows, non-interactive headers, and points
     * outside the interactive targets envelope.
     */
    fun hitTestForDragInRoot(
        pointInRoot: Offset,
        bridgeRadiusPx: Float = DEFAULT_DRAG_BRIDGE_RADIUS_DP * densityPx,
    ): LiquidMenuTarget? {
        if (!pointInRoot.x.isFinite() || !pointInRoot.y.isFinite()) return null
        val localPoint = pointInRoot - panelOriginInRoot
        return hitTestForDragLocal(localPoint, bridgeRadiusPx)
    }

    /**
     * Drag-scrubbing hit-test in untransformed panel-local coordinates.
     */
    fun hitTestForDragLocal(
        pointInContainer: Offset,
        bridgeRadiusPx: Float = DEFAULT_DRAG_BRIDGE_RADIUS_DP * densityPx,
    ): LiquidMenuTarget? {
        if (!pointInContainer.x.isFinite() || !pointInContainer.y.isFinite()) return null

        // Fast path: exact enabled target hit.
        for (target in _targets.values) {
            if (target.containsLocal(pointInContainer)) {
                return target
            }
        }

        // Explicitly reject disabled targets so dragging over a disabled row never selects a neighbor.
        for (target in _targets.values) {
            val rect = target.boundsInContainer
            if (!target.isEnabled && !rect.isEmpty &&
                pointInContainer.x >= rect.left &&
                pointInContainer.x <= rect.right &&
                pointInContainer.y >= rect.top &&
                pointInContainer.y <= rect.bottom
            ) {
                return null
            }
        }

        val safeDensity = if (densityPx.isFinite() && densityPx > 0f) densityPx else DEFAULT_DENSITY_PX
        val safeBridgeRadius = if (bridgeRadiusPx.isFinite()) bridgeRadiusPx.coerceAtLeast(0f) else 0f
        if (safeBridgeRadius <= 0f) return null

        var minLeft = Float.POSITIVE_INFINITY
        var minTop = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY
        for (target in _targets.values) {
            val rect = target.boundsInContainer
            if (!target.isEnabled || rect.isEmpty) continue
            if (rect.left < minLeft) minLeft = rect.left
            if (rect.top < minTop) minTop = rect.top
            if (rect.right > maxRight) maxRight = rect.right
            if (rect.bottom > maxBottom) maxBottom = rect.bottom
        }
        if (!minLeft.isFinite()) return null

        // Stay strictly within the vertical span of enabled targets (excludes non-interactive headers
        // above or blank margins/outside below) while bridging inner horizontal panel padding.
        val sideTolerance = if (panelWidthPx > 0f) {
            maxOf(minLeft, panelWidthPx - maxRight).coerceIn(0f, 12f * safeDensity)
        } else {
            8f * safeDensity
        }
        if (pointInContainer.y < minTop ||
            pointInContainer.y > maxBottom ||
            pointInContainer.x < minLeft - sideTolerance ||
            pointInContainer.x > maxRight + sideTolerance
        ) {
            return null
        }

        val maxDistSq = safeBridgeRadius * safeBridgeRadius
        var bestTarget: LiquidMenuTarget? = null
        var bestDistSq = Float.POSITIVE_INFINITY
        for (target in _targets.values) {
            val rect = target.boundsInContainer
            if (!target.isEnabled || rect.isEmpty) continue
            val clampedX = pointInContainer.x.coerceIn(rect.left, rect.right)
            val clampedY = pointInContainer.y.coerceIn(rect.top, rect.bottom)
            val dx = pointInContainer.x - clampedX
            val dy = pointInContainer.y - clampedY
            val distSq = dx * dx + dy * dy
            if (distSq <= maxDistSq && distSq < bestDistSq) {
                bestDistSq = distSq
                bestTarget = target
            }
        }
        return bestTarget
    }

    companion object {
        const val DEFAULT_DENSITY_PX: Float = 3f
        const val DEFAULT_DRAG_BRIDGE_RADIUS_DP: Float = 24f
    }

    private fun resolveTargetFromContainer(
        id: String,
        containerCoords: LayoutCoordinates,
        childCoords: LayoutCoordinates,
        explicitCornerRadiusPx: Float?,
        enabled: Boolean,
    ): LiquidMenuTarget? {
        val boundsInContainer = runCatching {
            containerCoords.localBoundingBoxOf(childCoords, clipBounds = false)
        }.getOrNull() ?: return null
        if (boundsInContainer.isEmpty) return null
        val radiusPx = explicitCornerRadiusPx?.coerceIn(0f, boundsInContainer.minDimension * 0.5f)
            ?: (boundsInContainer.height * 0.5f)
        return LiquidMenuTarget(
            id = id,
            boundsInContainer = boundsInContainer,
            cornerRadiusPx = radiusPx,
            isEnabled = enabled,
        )
    }

    private data class RegisteredTargetNode(
        val coordinates: LayoutCoordinates,
        val explicitCornerRadiusPx: Float?,
        val enabled: Boolean,
    )
}

val LocalLiquidMenuTargetRegistry: ProvidableCompositionLocal<LiquidMenuTargetRegistry?> =
    compositionLocalOf { null }

@Composable
fun rememberLiquidMenuTargetRegistry(): LiquidMenuTargetRegistry =
    remember { LiquidMenuTargetRegistry() }

/**
 * Registers a composable row or quick-action tile as a hit-testable sliding-pill target inside the
 * enclosing [LiquidMenuTargetRegistry].
 *
 * @param id Unique stable identifier for the action/tile.
 * @param cornerRadius Corner radius for the sliding highlight pill when hovering this target.
 *   Pass [Dp.Unspecified] to automatically use a full capsule radius (`height / 2`).
 * @param enabled Whether the target can be hovered and committed.
 */
@Composable
fun Modifier.liquidMenuTarget(
    id: String,
    cornerRadius: Dp = Dp.Unspecified,
    enabled: Boolean = true,
): Modifier {
    val registry = LocalLiquidMenuTargetRegistry.current ?: return this
    val density = LocalDensity.current

    DisposableEffect(registry, id) {
        onDispose {
            registry.unregister(id)
        }
    }

    return this.onPlaced { coords ->
        if (!coords.isAttached) return@onPlaced
        val explicitRadiusPx = if (cornerRadius != Dp.Unspecified) {
            with(density) { cornerRadius.toPx() }
        } else {
            null
        }
        registry.registerLayoutNode(
            id = id,
            childCoords = coords,
            explicitCornerRadiusPx = explicitRadiusPx,
            enabled = enabled,
        )
    }
}
