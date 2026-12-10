// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package ui.feice.mochi.basic

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.anim.MochiMotions
import ui.feice.mochi.anim.awaitFrameSettle
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.anim.rememberFramePeriodNanos
import ui.feice.mochi.basic.menu.AlwaysFreezeBackdrop
import ui.feice.mochi.basic.menu.DropdownFrame
import ui.feice.mochi.basic.menu.LiquidPanelGlass
import ui.feice.mochi.basic.menu.MochiCoverDismissPolicy
import ui.feice.mochi.basic.menu.MochiReopenSuppression
import ui.feice.mochi.basic.menu.MorphCloseSeconds
import ui.feice.mochi.basic.menu.MorphFrame
import ui.feice.mochi.basic.menu.MorphOpenSeconds
import ui.feice.mochi.basic.menu.PanelClipShapeCache
import ui.feice.mochi.basic.menu.computeCompensatedCornerRadiusPx
import ui.feice.mochi.basic.menu.morphClose
import ui.feice.mochi.basic.menu.morphOpen
import ui.feice.mochi.basic.menu.morphReopenProgress
import ui.feice.mochi.basic.menu.round
import ui.feice.mochi.basic.menu.towardButtonResist
import ui.feice.mochi.basic.menu.unionWith
import ui.feice.mochi.basic.parts.MochiGlyphs
import ui.feice.mochi.effect.elastic.rememberMochiRubberBandState
import ui.feice.mochi.effect.elastic.rubberStretched
import ui.feice.mochi.effect.glass.GlassFill
import ui.feice.mochi.effect.glass.GlassMotionWhile
import ui.feice.mochi.effect.glass.GlassRole
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.MochiGlassContent
import ui.feice.mochi.effect.glass.engine.QuantizedRoundedShapeCache
import ui.feice.mochi.effect.glass.glassOn
import ui.feice.mochi.effect.glass.overlayBackdropSource
import ui.feice.mochi.effect.glass.rememberGlassFill
import ui.feice.mochi.effect.glow.MochiGlowDefaults
import ui.feice.mochi.effect.glow.MochiGlowSpec
import ui.feice.mochi.effect.glow.drawGlow
import ui.feice.mochi.effect.glow.rememberMochiGlowState
import ui.feice.mochi.overlay.InWindowOverlay
import ui.feice.mochi.shape.G2PathCache
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiGlassDefaults
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.MochiHapticProfile
import ui.feice.mochi.utils.MochiHaptics
import ui.feice.mochi.utils.smoothstep
import ui.feice.mochi.utils.windowOriginOnScreen

private const val AnchoredMenuScreenMarginDp = 12f
private const val AnchoredMenuInsetDp = 10f
private const val AnchoredMenuRubberMaxDp = 72f
private const val AnchoredMenuDragBridgeRadiusDp = 20f
private const val AnchoredMenuItemPressScale = 0.96f
private const val AnchoredMenuItemFollowDp = 3f
private const val AnchoredMenuTriggerHandoffProgress = 0.04f
private const val AnchoredMenuScrubReadyProgress = 0.42f
private const val DefaultSpatialBaselineStiffness = 380f

/**
 * Top quick-action tile rendered in a 3-column horizontal strip at the top of [MochiAnchoredMenuOverlay].
 */
@Immutable
public data class MochiQuickAction(
    public val id: String,
    public val label: String,
    public val icon: ImageVector,
    public val activeTint: Color? = null,
    public val destructive: Boolean = false,
    public val enabled: Boolean = true,
    public val testTag: String? = null,
    public val onClick: () -> Unit,
)

/**
 * Rich menu row item rendered inside [MochiAnchoredMenuOverlay].
 */
@Immutable
public data class MochiAnchoredMenuItem(
    public val id: String,
    public val label: String,
    public val subtitle: String? = null,
    public val icon: ImageVector? = null,
    public val trailingIcon: ImageVector? = null,
    public val checked: Boolean = false,
    public val destructive: Boolean = false,
    public val enabled: Boolean = true,
    public val showChevron: Boolean = false,
    public val activeTint: Color? = null,
    public val groupIndex: Int = 0,
    public val testTag: String? = null,
    public val onClick: () -> Unit,
)

/**
 * Placement output computed for [MochiAnchoredMenuOverlay] in overlay-local pixels.
 */
@Immutable
internal data class AnchoredMenuPlacement(
    val rect: Rect,
    val upward: Boolean,
)

/**
 * Pure, unit-testable placement math for [MochiAnchoredMenuOverlay], supporting both
 * [MochiOpenMode.Cover] (flush over anchor) and [MochiOpenMode.Detach] (offset by [anchorGapPx]),
 * plus [preferAbove] flip preference and viewport safe-area clamping.
 */
internal fun computeAnchoredMenuPlacement(
    anchor: Rect,
    container: Size,
    panelWidthPx: Float,
    contentHeightPx: Float,
    maxHeightPx: Float,
    openMode: MochiOpenMode,
    align: MochiAlign,
    anchorGapPx: Float,
    preferAbove: Boolean,
    marginPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
): AnchoredMenuPlacement {
    val maxW = (container.width - marginPx * 2f).coerceAtLeast(1f)
    val w = min(panelWidthPx.coerceAtLeast(1f), maxW)
    val ceilY = safeTopPx + marginPx
    val floorY = (container.height - safeBottomPx - marginPx).coerceAtLeast(ceilY + 1f)
    val maxAvailableH = (floorY - ceilY).coerceAtLeast(1f)
    val wantedH = min(contentHeightPx.coerceAtLeast(1f), min(maxHeightPx.coerceAtLeast(1f), maxAvailableH))

    val cover = openMode == MochiOpenMode.Cover
    val gap = if (cover) 0f else anchorGapPx.coerceAtLeast(0f)
    val roomBelow = if (cover) floorY - anchor.top else floorY - anchor.bottom - gap
    val roomAbove = if (cover) anchor.bottom - ceilY else anchor.top - gap - ceilY

    val upward = if (preferAbove) {
        !(roomAbove < wantedH && roomBelow > roomAbove)
    } else {
        roomBelow < wantedH && roomAbove > roomBelow
    }

    val chosenRoom = if (upward) roomAbove else roomBelow
    val h = min(wantedH, chosenRoom.coerceAtLeast(min(wantedH, maxAvailableH)))

    var left = when (align) {
        MochiAlign.Start -> anchor.left
        MochiAlign.Center -> anchor.center.x - w * 0.5f
        MochiAlign.End -> anchor.right - w
    }
    left = left.coerceIn(marginPx, max(marginPx, container.width - marginPx - w))

    var top = when {
        cover && upward -> anchor.bottom - h
        cover -> anchor.top
        upward -> anchor.top - gap - h
        else -> anchor.bottom + gap
    }
    top = top.coerceIn(ceilY, max(ceilY, floorY - h))

    return AnchoredMenuPlacement(
        rect = Rect(left, top, left + w, top + h),
        upward = upward,
    )
}

/**
 * Registered hit-target entry inside [MochiMenuTargetRegistry] in untransformed content coordinates.
 */
@Immutable
internal data class MochiMenuTargetEntry(
    val key: String,
    val boundsInContent: Rect,
    val cornerRadiusPx: Float,
    val enabled: Boolean,
    val onSelect: () -> Unit,
) {
    fun contains(pointInContent: Offset): Boolean {
        if (!enabled || boundsInContent.isEmpty) return false
        return pointInContent.x >= boundsInContent.left &&
            pointInContent.x <= boundsInContent.right &&
            pointInContent.y >= boundsInContent.top &&
            pointInContent.y <= boundsInContent.bottom
    }
}

/**
 * Untransformed target registry supporting quick-action tiles, menu items, and custom menu rows
 * inside [MochiAnchoredMenuOverlay].
 */
@Stable
internal class MochiMenuTargetRegistry {
    private val _entries = mutableStateMapOf<String, MochiMenuTargetEntry>()
    private val nodes = LinkedHashMap<String, RegisteredNode>()

    internal var contentCoordinates: LayoutCoordinates? = null
        private set

    var panelWidthPx: Float = 0f
    var densityPx: Float = 3f

    val entries: Map<String, MochiMenuTargetEntry>
        get() = _entries

    fun get(key: String): MochiMenuTargetEntry? = _entries[key]

    fun setContentCoordinates(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        contentCoordinates = coords
        if (nodes.isNotEmpty()) {
            val iter = nodes.entries.iterator()
            while (iter.hasNext()) {
                val (key, node) = iter.next()
                if (!node.coords.isAttached) {
                    iter.remove()
                    continue
                }
                val entry = resolveEntry(key, coords, node)
                if (entry != null && _entries[key] != entry) {
                    _entries[key] = entry
                }
            }
        }
    }

    fun registerNode(
        key: String,
        coords: LayoutCoordinates,
        explicitCornerRadiusPx: Float?,
        enabled: Boolean,
        onSelect: () -> Unit,
    ) {
        if (!coords.isAttached) return
        val node = RegisteredNode(coords, explicitCornerRadiusPx, enabled, onSelect)
        nodes[key] = node
        val container = contentCoordinates
        if (container != null && container.isAttached) {
            val entry = resolveEntry(key, container, node)
            if (entry != null && _entries[key] != entry) {
                _entries[key] = entry
            }
        }
    }

    fun unregister(key: String) {
        nodes.remove(key)
        _entries.remove(key)
    }

    fun clear() {
        nodes.clear()
        _entries.clear()
        contentCoordinates = null
    }

    fun hitTest(pointInContent: Offset): MochiMenuTargetEntry? {
        if (!pointInContent.x.isFinite() || !pointInContent.y.isFinite()) return null
        for (entry in _entries.values) {
            if (entry.contains(pointInContent)) return entry
        }
        return null
    }

    fun hitTestForDrag(
        pointInContent: Offset,
        bridgeRadiusPx: Float = AnchoredMenuDragBridgeRadiusDp * densityPx,
    ): MochiMenuTargetEntry? {
        if (!pointInContent.x.isFinite() || !pointInContent.y.isFinite()) return null
        hitTest(pointInContent)?.let { return it }

        // Never jump across a disabled item onto its neighbor.
        for (entry in _entries.values) {
            val r = entry.boundsInContent
            if (!entry.enabled && !r.isEmpty &&
                pointInContent.x >= r.left && pointInContent.x <= r.right &&
                pointInContent.y >= r.top && pointInContent.y <= r.bottom
            ) {
                return null
            }
        }

        val safeRadius = if (bridgeRadiusPx.isFinite()) bridgeRadiusPx.coerceAtLeast(0f) else 0f
        if (safeRadius <= 0f) return null

        var minLeft = Float.POSITIVE_INFINITY
        var minTop = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY
        for (entry in _entries.values) {
            val r = entry.boundsInContent
            if (!entry.enabled || r.isEmpty) continue
            if (r.left < minLeft) minLeft = r.left
            if (r.top < minTop) minTop = r.top
            if (r.right > maxRight) maxRight = r.right
            if (r.bottom > maxBottom) maxBottom = r.bottom
        }
        if (!minLeft.isFinite()) return null

        val sideTol = if (panelWidthPx > 0f) {
            max(minLeft, panelWidthPx - maxRight).coerceIn(0f, 12f * densityPx)
        } else {
            8f * densityPx
        }
        if (pointInContent.y < minTop || pointInContent.y > maxBottom ||
            pointInContent.x < minLeft - sideTol || pointInContent.x > maxRight + sideTol
        ) {
            return null
        }

        val maxDistSq = safeRadius * safeRadius
        var best: MochiMenuTargetEntry? = null
        var bestDistSq = Float.POSITIVE_INFINITY
        for (entry in _entries.values) {
            val r = entry.boundsInContent
            if (!entry.enabled || r.isEmpty) continue
            val cx = pointInContent.x.coerceIn(r.left, r.right)
            val cy = pointInContent.y.coerceIn(r.top, r.bottom)
            val dx = pointInContent.x - cx
            val dy = pointInContent.y - cy
            val distSq = dx * dx + dy * dy
            if (distSq <= maxDistSq && distSq < bestDistSq) {
                bestDistSq = distSq
                best = entry
            }
        }
        return best
    }

    private fun resolveEntry(
        key: String,
        containerCoords: LayoutCoordinates,
        node: RegisteredNode,
    ): MochiMenuTargetEntry? {
        val bounds = runCatching {
            containerCoords.localBoundingBoxOf(node.coords, clipBounds = false)
        }.getOrNull() ?: return null
        if (bounds.isEmpty) return null
        val radiusPx = node.explicitCornerRadiusPx?.coerceIn(0f, bounds.minDimension * 0.5f)
            ?: min(bounds.height * 0.5f, 22f * densityPx)
        return MochiMenuTargetEntry(
            key = key,
            boundsInContent = bounds,
            cornerRadiusPx = radiusPx,
            enabled = node.enabled,
            onSelect = node.onSelect,
        )
    }

    private data class RegisteredNode(
        val coords: LayoutCoordinates,
        val explicitCornerRadiusPx: Float?,
        val enabled: Boolean,
        val onSelect: () -> Unit,
    )
}

internal val LocalMochiMenuTargetRegistry: ProvidableCompositionLocal<MochiMenuTargetRegistry?> =
    compositionLocalOf { null }

/**
 * Scope passed to [MochiAnchoredMenuOverlay]'s `customContent` slot.
 *
 * Reads `hoveredTargetKey` lazily via provider so menus that don't inspect hover state inside
 * `customContent` incur zero recompositions during 120Hz drag-select scrubbing.
 */
@Stable
public class MochiAnchoredMenuScope internal constructor(
    private val hoveredTargetKeyProvider: () -> String?,
    public val isDarkSurface: Boolean,
    public val dismiss: () -> Unit,
) {
    public val hoveredTargetKey: String?
        get() = hoveredTargetKeyProvider()
}

/**
 * Registers a composable row or tile inside [MochiAnchoredMenuOverlay]'s `customContent` slot so
 * it participates in Mochi's dual-spring trailing highlight pill, fingertip glow, and continuous
 * drag-to-select handoff.
 */
@Composable
public fun Modifier.mochiMenuTarget(
    key: String,
    enabled: Boolean = true,
    cornerRadius: Dp = Dp.Unspecified,
    onSelect: () -> Unit,
): Modifier {
    val registry = LocalMochiMenuTargetRegistry.current ?: return this
    val density = LocalDensity.current
    val currentOnSelect by rememberUpdatedState(onSelect)

    DisposableEffect(registry, key) {
        onDispose { registry.unregister(key) }
    }

    return this.onPlaced { coords ->
        if (!coords.isAttached) return@onPlaced
        val radiusPx = if (cornerRadius != Dp.Unspecified) {
            with(density) { cornerRadius.toPx() }
        } else {
            null
        }
        registry.registerNode(
            key = key,
            coords = coords,
            explicitCornerRadiusPx = radiusPx,
            enabled = enabled,
            onSelect = { currentOnSelect() },
        )
    }
}

/**
 * State and external zero-lift drag-to-select controller for [MochiAnchoredMenuOverlay].
 *
 * Allows long-press / press-drag triggers (such as song rows, album cards, or the MiniPlayer bar)
 * to stream live window pointer coordinates straight into an opening Mochi menu without lifting
 * the finger, while exposing [isOverlayMounted], [isTriggerHidden], and [morphProgress] so source
 * triggers can hide cleanly while covered.
 */
@Stable
public class MochiAnchoredMenuController {
    /** True while the overlay is mounted (opening, settled open, or closing morph). */
    public var isOverlayMounted: Boolean by mutableStateOf(false)
        internal set

    /** True when the Cover-mode morph has covered its anchor and the trigger should hide (`alpha = 0f`). */
    public var isTriggerHidden: Boolean by mutableStateOf(false)
        internal set

    /** Current morph openness progress in `0f..1f`. */
    public var morphProgress: Float by mutableFloatStateOf(0f)
        internal set

    /** Key of the currently hovered menu target, or `null`. */
    public var hoveredTargetKey: String? by mutableStateOf(null)
        internal set

    /** True while an external trigger is actively streaming drag-select coordinates. */
    public var isExternalDragging: Boolean by mutableStateOf(false)
        internal set

    internal var externalDragOriginInWindow: Offset? by mutableStateOf(null)
    internal var externalPointerInWindow: Offset? by mutableStateOf(null)
    internal var externalMovedBeyondThreshold: Boolean by mutableStateOf(false)
    internal var isMenuReadyForScrub: Boolean by mutableStateOf(false)

    internal var onEvaluateExternalPointer: ((Offset, Boolean) -> String?)? = null
    internal var onCommitExternalTarget: ((String) -> Unit)? = null
    internal var onExternalReleaseOutside: (() -> Unit)? = null

    /**
     * Begins an external zero-lift press-drag-select session in Android Window coordinates.
     */
    public fun startExternalDrag(
        pointerInWindow: Offset,
        movedBeyondThreshold: Boolean = false,
    ) {
        if (!pointerInWindow.x.isFinite() || !pointerInWindow.y.isFinite()) return
        isExternalDragging = true
        externalDragOriginInWindow = pointerInWindow
        externalPointerInWindow = pointerInWindow
        externalMovedBeyondThreshold = movedBeyondThreshold
        refreshExternalHover()
    }

    /**
     * Streams a live window-coordinate pointer position during an external drag session.
     */
    public fun updateExternalDrag(
        pointerInWindow: Offset,
        dragThresholdPx: Float = 0f,
    ) {
        if (!isExternalDragging) return
        if (!pointerInWindow.x.isFinite() || !pointerInWindow.y.isFinite()) return
        externalPointerInWindow = pointerInWindow
        val origin = externalDragOriginInWindow
        if (!externalMovedBeyondThreshold && origin != null) {
            val safeThreshold = if (dragThresholdPx.isFinite()) dragThresholdPx.coerceAtLeast(0f) else 0f
            if ((pointerInWindow - origin).getDistance() >= safeThreshold) {
                externalMovedBeyondThreshold = true
            }
        }
        refreshExternalHover()
    }

    /**
     * Completes an active external drag session on finger up.
     *
     * Returns `true` when an enabled target was committed, or `false` when the menu stayed open
     * (lifted in place without dragging) or released outside all targets.
     */
    public fun finishExternalDrag(
        finalPointerInWindow: Offset? = null,
        dismissIfReleasedOutside: Boolean = false,
    ): Boolean {
        if (!isExternalDragging) return false
        if (finalPointerInWindow != null &&
            finalPointerInWindow.x.isFinite() &&
            finalPointerInWindow.y.isFinite()
        ) {
            externalPointerInWindow = finalPointerInWindow
            refreshExternalHover()
        }
        val targetKey = if (isMenuReadyForScrub) hoveredTargetKey else null
        val didMove = externalMovedBeyondThreshold
        clearExternalDrag()

        if (targetKey != null && didMove) {
            onCommitExternalTarget?.invoke(targetKey)
            return true
        }
        if (didMove && dismissIfReleasedOutside) {
            onExternalReleaseOutside?.invoke()
        }
        return false
    }

    /** Cancels an active external drag session without committing any item. */
    public fun cancelExternalDrag() {
        clearExternalDrag()
    }

    /** Returns `true` when [anchorBoundsInWindow] is currently inside the 280ms reopen-suppression window. */
    public fun isReopenSuppressed(anchorBoundsInWindow: Rect?): Boolean =
        MochiReopenSuppression.isSuppressed(anchorBoundsInWindow)

    /** Records a reopen-suppression window for [anchorBoundsInWindow]. */
    public fun recordDismiss(anchorBoundsInWindow: Rect?) {
        MochiReopenSuppression.recordDismiss(anchorBoundsInWindow)
    }

    internal fun refreshExternalHover() {
        val ptr = externalPointerInWindow
        if (!isExternalDragging || ptr == null || !isMenuReadyForScrub) {
            if (isExternalDragging) hoveredTargetKey = null
            return
        }
        val hit = onEvaluateExternalPointer?.invoke(ptr, externalMovedBeyondThreshold)
        hoveredTargetKey = hit
        if (hit != null) {
            externalMovedBeyondThreshold = true
        }
    }

    private fun clearExternalDrag() {
        isExternalDragging = false
        externalDragOriginInWindow = null
        externalPointerInWindow = null
        externalMovedBeyondThreshold = false
        hoveredTargetKey = null
    }
}

/** Remembers a [MochiAnchoredMenuController] for driving [MochiAnchoredMenuOverlay]. */
@Composable
public fun rememberMochiAnchoredMenuController(): MochiAnchoredMenuController =
    remember { MochiAnchoredMenuController() }

/**
 * Unified Liquid Glass anchored menu overlay powered by Mochi's `DropdownMorph`, `LiquidPanelGlass`,
 * `MochiRubberBand`, G2 continuous squircle, dual-spring trailing highlight pill, fingertip glow,
 * and Cover-mode anti-misclick guard.
 *
 * Supports:
 * - [MochiOpenMode.Cover] (flush over trigger button with compact-anchor anti-misclick guard) and
 *   [MochiOpenMode.Detach] (non-overlapping popover separated by [anchorGap]).
 * - Optional [headerContent], 3-column [quickActions], grouped [items], or arbitrary [customContent]
 *   with [Modifier.mochiMenuTarget] drag-select registration.
 * - Zero-lift external press-drag handoff via [controller].
 * - Live zero-duplicate-recording backdrop via [externalBackdrop] or `ProvideMochiExternalBackdrop`,
 *   with [isDarkSurfaceOverride] for dark artwork / immersive media surfaces even in Light mode.
 */
@Composable
public fun MochiAnchoredMenuOverlay(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    anchorBoundsInWindow: Rect? = null,
    anchorYFraction: Float = 0.5f,
    openMode: MochiOpenMode = MochiOpenMode.Cover,
    align: MochiAlign = MochiAlign.End,
    anchorGap: Dp = 0.dp,
    preferAbove: Boolean = false,
    panelWidth: Dp = 244.dp,
    maxHeight: Dp = 520.dp,
    panelCornerRadius: Dp = 32.dp,
    externalBackdrop: MochiBackdrop? = null,
    isDarkSurfaceOverride: Boolean? = null,
    scrimColor: Color = Color.Transparent,
    controller: MochiAnchoredMenuController = rememberMochiAnchoredMenuController(),
    autoDismissOnSelect: Boolean = true,
    dismissDelayMillis: Long = 100L,
    immediateDismissEpoch: Long = 0L,
    headerContent: (@Composable () -> Unit)? = null,
    quickActions: List<MochiQuickAction> = emptyList(),
    items: List<MochiAnchoredMenuItem> = emptyList(),
    onMorphProgress: ((Float) -> Unit)? = null,
    onCollapseFinished: (() -> Unit)? = null,
    scrimTestTag: String? = null,
    panelTestTag: String? = null,
    customContent: (@Composable MochiAnchoredMenuScope.() -> Unit)? = null,
) {
    val progress = remember { Animatable(0f) }
    var overlayVisible by remember { mutableStateOf(false) }
    var closeFrom by remember { mutableStateOf<Float?>(null) }
    var measured by remember { mutableStateOf(false) }
    var lastAnchorBounds by remember { mutableStateOf(anchorBoundsInWindow) }
    if (visible && anchorBoundsInWindow != null && !anchorBoundsInWindow.isEmpty) {
        lastAnchorBounds = anchorBoundsInWindow
    } else if (visible && anchorBoundsInWindow == null) {
        lastAnchorBounds = null
    }

    val reduceMotion = mochiReduceMotion()
    val framePeriod = rememberFramePeriodNanos()
    val currentVisible by rememberUpdatedState(visible)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentOnMorphProgress by rememberUpdatedState(onMorphProgress)
    val currentOnCollapseFinished by rememberUpdatedState(onCollapseFinished)

    // Scale morph duration cleanly when Debug Motion Lab adjusts MochiTheme.motionScheme stiffness.
    val motionStiffness = (MochiTheme.motionScheme.defaultSpatial as? SpringSpec<*>)?.stiffness ?: DefaultSpatialBaselineStiffness
    val timeScale = remember(motionStiffness) {
        sqrt((motionStiffness / DefaultSpatialBaselineStiffness).coerceIn(0.01f, 4f))
    }

    var lastImmediateEpoch by remember { mutableLongStateOf(immediateDismissEpoch) }
    if (immediateDismissEpoch != lastImmediateEpoch) {
        lastImmediateEpoch = immediateDismissEpoch
        if (!visible && overlayVisible) {
            overlayVisible = false
            measured = false
            closeFrom = null
            controller.isOverlayMounted = false
            controller.isTriggerHidden = false
            controller.morphProgress = 0f
            controller.isMenuReadyForScrub = false
            controller.cancelExternalDrag()
            currentOnMorphProgress?.invoke(0f)
            currentOnCollapseFinished?.invoke()
        }
    }

    LaunchedEffect(immediateDismissEpoch) {
        if (immediateDismissEpoch != 0L && !currentVisible && progress.value > 0f) {
            progress.snapTo(0f)
        }
    }

    LaunchedEffect(visible, reduceMotion, timeScale) {
        if (visible) {
            if (reduceMotion) {
                closeFrom = null
                overlayVisible = true
                controller.isOverlayMounted = true
                progress.snapTo(1f)
                return@LaunchedEffect
            }
            val closing = closeFrom
            if (closing != null && progress.value > 0f) {
                progress.snapTo(morphReopenProgress(closing, progress.value))
            }
            closeFrom = null
            val fresh = !overlayVisible
            overlayVisible = true
            controller.isOverlayMounted = true
            if (fresh) {
                snapshotFlow { measured }.first { it }
                awaitFrameSettle(framePeriod)
            }
            val ms = ((MorphOpenSeconds * 1000f * (1f - progress.value)) / timeScale).toInt().coerceAtLeast(1)
            progress.animateTo(1f, tween(ms, easing = LinearEasing))
        } else if (overlayVisible) {
            controller.cancelExternalDrag()
            controller.isMenuReadyForScrub = false
            if (reduceMotion) {
                closeFrom = null
                progress.snapTo(0f)
                overlayVisible = false
                measured = false
                controller.isOverlayMounted = false
                controller.isTriggerHidden = false
                controller.morphProgress = 0f
                currentOnMorphProgress?.invoke(0f)
                currentOnCollapseFinished?.invoke()
                return@LaunchedEffect
            }
            closeFrom = progress.value.coerceAtLeast(1e-3f)
            val ms = ((MorphCloseSeconds * 1000f) / timeScale).toInt().coerceAtLeast(1)
            progress.animateTo(0f, tween(ms, easing = LinearEasing))
            overlayVisible = false
            measured = false
            closeFrom = null
            controller.isOverlayMounted = false
            controller.isTriggerHidden = false
            controller.morphProgress = 0f
            currentOnMorphProgress?.invoke(0f)
            currentOnCollapseFinished?.invoke()
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.isOverlayMounted = false
            controller.isTriggerHidden = false
            controller.morphProgress = 0f
            controller.isMenuReadyForScrub = false
            controller.cancelExternalDrag()
        }
    }

    BackHandler(enabled = visible) {
        MochiReopenSuppression.recordDismiss(lastAnchorBounds)
        currentOnDismiss()
    }

    if (!overlayVisible) return

    val needsBackdrop = externalBackdrop != null || glassOn(GlassRole.Menu) || glassOn(GlassRole.Control)
    InWindowOverlay(
        leaving = { !currentVisible },
        needsBackdrop = needsBackdrop,
    ) {
        AnchoredMenuOverlaySurface(
            modifier = modifier,
            visible = visible,
            progress = progress,
            closeFromProvider = { closeFrom },
            anchorBoundsInWindow = lastAnchorBounds,
            anchorYFraction = anchorYFraction,
            openMode = openMode,
            align = align,
            anchorGap = anchorGap,
            preferAbove = preferAbove,
            panelWidth = panelWidth,
            maxHeight = maxHeight,
            panelCornerRadius = panelCornerRadius,
            externalBackdrop = externalBackdrop,
            isDarkSurfaceOverride = isDarkSurfaceOverride,
            scrimColor = scrimColor,
            controller = controller,
            autoDismissOnSelect = autoDismissOnSelect,
            dismissDelayMillis = dismissDelayMillis,
            headerContent = headerContent,
            quickActions = quickActions,
            items = items,
            scrimTestTag = scrimTestTag,
            panelTestTag = panelTestTag,
            customContent = customContent,
            onMeasured = { measured = true },
            onMorphProgress = { p -> currentOnMorphProgress?.invoke(p) },
            onDismissRequest = { currentOnDismiss() },
        )
    }
}

@Composable
private fun AnchoredMenuOverlaySurface(
    modifier: Modifier,
    visible: Boolean,
    progress: Animatable<Float, *>,
    closeFromProvider: () -> Float?,
    anchorBoundsInWindow: Rect?,
    anchorYFraction: Float,
    openMode: MochiOpenMode,
    align: MochiAlign,
    anchorGap: Dp,
    preferAbove: Boolean,
    panelWidth: Dp,
    maxHeight: Dp,
    panelCornerRadius: Dp,
    externalBackdrop: MochiBackdrop?,
    isDarkSurfaceOverride: Boolean?,
    scrimColor: Color,
    controller: MochiAnchoredMenuController,
    autoDismissOnSelect: Boolean,
    dismissDelayMillis: Long,
    headerContent: (@Composable () -> Unit)?,
    quickActions: List<MochiQuickAction>,
    items: List<MochiAnchoredMenuItem>,
    scrimTestTag: String?,
    panelTestTag: String?,
    customContent: (@Composable MochiAnchoredMenuScope.() -> Unit)?,
    onMeasured: () -> Unit,
    onMorphProgress: (Float) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val dens = density.density
    val reduceMotion = mochiReduceMotion()
    val scope = rememberCoroutineScope()
    val haptics = remember(view) { MochiHaptics(view, MochiHapticProfile.IosLike) }
    val resolvedDark = isDarkSurfaceOverride ?: MochiTheme.colorScheme.isDark
    val cover = openMode == MochiOpenMode.Cover
    val scrollState = rememberScrollState()
    val targetRegistry = remember { MochiMenuTargetRegistry() }
    val clipShapeCache = remember { PanelClipShapeCache() }

    var overlayPosInWindow by remember { mutableStateOf<Offset?>(null) }
    var overlayOriginOnScreen by remember { mutableStateOf<Offset?>(null) }
    var containerSize by remember { mutableStateOf(Size.Zero) }
    var measuredContentHeight by remember { mutableFloatStateOf(0f) }
    var internalPointerOnScreen by remember { mutableStateOf<Offset?>(null) }
    var closingScheduled by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) closingScheduled = false
    }

    val currentVisible by rememberUpdatedState(visible)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentAnchorInWindow by rememberUpdatedState(anchorBoundsInWindow)
    val currentAutoDismiss by rememberUpdatedState(autoDismissOnSelect)
    val currentDismissDelay by rememberUpdatedState(dismissDelayMillis)

    val dismissWithSuppression: () -> Unit = remember {
        {
            MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
            if (currentVisible) {
                currentOnDismiss()
            }
        }
    }

    val commitTargetByKey: (String, Boolean) -> Unit = remember {
        { key, allowAutoDismiss ->
            val entry = targetRegistry.get(key)
            if (entry != null && entry.enabled && !closingScheduled) {
                haptics.confirm()
                entry.onSelect()
                if (allowAutoDismiss && currentAutoDismiss) {
                    closingScheduled = true
                    MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
                    scope.launch {
                        if (!reduceMotion && currentDismissDelay > 0L) {
                            delay(currentDismissDelay)
                        }
                        if (currentVisible) {
                            currentOnDismiss()
                        }
                    }
                }
            }
        }
    }

    // Active pointer in screen coordinates (either internal panel drag or external trigger drag).
    val activePointerOnScreen: () -> Offset? = {
        internalPointerOnScreen ?: controller.externalPointerInWindow?.let { ext ->
            ext + view.windowOriginOnScreen()
        }
    }

    var latestTargetOnScreen by remember { mutableStateOf(Rect.Zero) }
    var latestUpward by remember { mutableStateOf(false) }

    val rubber = rememberMochiRubberBandState(
        pointer = activePointerOnScreen,
        bounds = { latestTargetOnScreen },
        maxPull = AnchoredMenuRubberMaxDp.dp,
        adjust = { towardButtonResist(it, latestUpward) },
    )

    // Haptic tick when hovered target changes.
    LaunchedEffect(controller) {
        snapshotFlow { controller.hoveredTargetKey }.distinctUntilChanged().collect { key ->
            if (key != null) haptics.tick()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val posWin = coords.positionInWindow()
                    overlayPosInWindow = posWin
                    overlayOriginOnScreen = posWin + view.windowOriginOnScreen()
                    containerSize = coords.size.toSize()
                }
            },
    ) {
        // Layer 0: Sibling full-screen dismiss scrim behind the panel (never intercepts panel touches).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    if (scrimColor.alpha > 0f) {
                        drawRect(scrimColor, alpha = smoothstep(0f, 0.4f, progress.value))
                    }
                }
                .then(
                    if (scrimTestTag != null) {
                        Modifier.testTag(scrimTestTag)
                    } else {
                        Modifier
                    },
                )
                .semantics {
                    onClick {
                        dismissWithSuppression()
                        true
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        down.consume()
                        val wasVisible = currentVisible
                        if (wasVisible) {
                            dismissWithSuppression()
                        } else {
                            MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                                if (event.changes.none { it.pressed }) break
                            }
                        } finally {
                            if (wasVisible) {
                                MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
                            }
                        }
                    }
                },
        )

        val posWin = overlayPosInWindow ?: return@Box
        val originScreen = overlayOriginOnScreen ?: return@Box
        if (containerSize == Size.Zero) return@Box

        val safeTop = WindowInsets.statusBars.getTop(density).toFloat()
        val safeBottom = WindowInsets.navigationBars.getBottom(density).toFloat()
        val marginPx = with(density) { AnchoredMenuScreenMarginDp.dp.toPx() }
        val gapPx = with(density) { anchorGap.toPx() }
        val panelWidthPx = with(density) { panelWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }
        val cornerPx = with(density) { panelCornerRadius.toPx() }

        val physicalAnchorInOverlay = anchorBoundsInWindow
            ?.takeIf { !it.isEmpty }
            ?.translate(-posWin.x, -posWin.y)

        val effectiveAnchor = physicalAnchorInOverlay ?: run {
            val cx = containerSize.width * 0.5f
            val cy = (containerSize.height * anchorYFraction.coerceIn(0.1f, 0.9f))
                .coerceIn(safeTop + marginPx + 24f, max(safeTop + marginPx + 24f, containerSize.height - safeBottom - marginPx - 24f))
            val half = 24f * dens
            Rect(cx - half, cy - half, cx + half, cy + half)
        }
        val effectiveAlign = if (physicalAnchorInOverlay == null) MochiAlign.Center else align

        val estimatedHeightPx = if (measuredContentHeight > 0f) {
            measuredContentHeight
        } else {
            val quickH = if (quickActions.isNotEmpty()) 80f * dens else 0f
            val itemsH = items.size * 46f * dens
            val headerH = if (headerContent != null) 64f * dens else 0f
            val fallback = (quickH + itemsH + headerH + 24f * dens).coerceIn(120f * dens, maxHeightPx)
            fallback
        }

        val placement = computeAnchoredMenuPlacement(
            anchor = effectiveAnchor,
            container = containerSize,
            panelWidthPx = panelWidthPx,
            contentHeightPx = estimatedHeightPx,
            maxHeightPx = maxHeightPx,
            openMode = openMode,
            align = effectiveAlign,
            anchorGapPx = gapPx,
            preferAbove = preferAbove,
            marginPx = marginPx,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
        )
        val target = placement.rect
        val upward = placement.upward

        SideEffect {
            latestTargetOnScreen = target.translate(originScreen)
            latestUpward = upward
            targetRegistry.panelWidthPx = target.width
            targetRegistry.densityPx = dens
        }

        // Resolve live glass fill: explicit externalBackdrop wins, else Mochi's bridged overlay source.
        val menuGlassMaterial = MochiTheme.materials.menuGlass
        val effectiveGlassSource = externalBackdrop?.source ?: overlayBackdropSource()
        val glassFill: GlassFill? = if (glassOn(GlassRole.Menu) && effectiveGlassSource != null) {
            rememberGlassFill(
                material = remember(menuGlassMaterial) {
                    menuGlassMaterial?.let { if (it.adaptive) it.copy(adaptive = false) else it }
                },
                source = effectiveGlassSource,
            )
        } else {
            null
        }

        if (glassFill != null) {
            AnchoredMenuGlassMotion(progress)
        }

        val morphState = remember(effectiveAnchor, target, cornerPx, dens, openMode, reduceMotion) {
            derivedStateOf {
                val v = progress.value
                if (reduceMotion) {
                    val c = v.coerceIn(0f, 1f)
                    return@derivedStateOf MorphFrame(
                        platter = target,
                        radius = cornerPx,
                        droplet = effectiveAnchor,
                        blend = 0f,
                        settled = c,
                        reveal = c,
                        blur = 0f,
                        contentScale = 1f,
                        glyphAlpha = 1f - c,
                        glyphBlur = 0f,
                        absorbed = 1f - c,
                    )
                }
                val from = closeFromProvider()
                val detach = !cover
                if (from == null) {
                    morphOpen(v.coerceIn(0f, 1f) * MorphOpenSeconds, effectiveAnchor, target, cornerPx, dens, detach = detach)
                } else {
                    val t = (1f - v / from).coerceIn(0f, 1f) * MorphCloseSeconds
                    morphClose(
                        t = t,
                        startT = if (from >= 1f) null else from * MorphOpenSeconds,
                        anchor = effectiveAnchor,
                        card = target,
                        cardRadius = cornerPx,
                        density = dens,
                        detach = detach,
                    )
                }
            }
        }

        val elastic = if (reduceMotion) 0f else 1f
        val frameState = remember(target, cornerPx, elastic, morphState) {
            derivedStateOf {
                val m = morphState.value
                val k = m.settled * elastic
                val stretched = m.platter.rubberStretched(Offset(rubber.pull.x * k, rubber.pull.y * k))
                val pill = min(m.droplet.width, m.droplet.height) * 0.5f
                DropdownFrame(
                    button = m.droplet,
                    buttonRadius = pill,
                    panel = stretched,
                    panelRadius = m.radius,
                    fuse = m.blend,
                    blend = 1f,
                    scale = 1f,
                    cover = 0f,
                )
            }
        }
        val frame = { frameState.value }

        // Propagate morph progress, scrub-readiness, and trigger-handoff visibility to controller.
        val currentTarget by rememberUpdatedState(target)
        val currentPhysicalAnchor by rememberUpdatedState(physicalAnchorInOverlay)
        val currentCover by rememberUpdatedState(cover)
        val currentPosWin by rememberUpdatedState(posWin)
        val currentOriginScreen by rememberUpdatedState(originScreen)
        val currentHasCustomContent by rememberUpdatedState(customContent != null)

        LaunchedEffect(progress, controller) {
            snapshotFlow { morphState.value.settled }.collect { settled ->
                controller.morphProgress = settled
                onMorphProgress(settled)
                val overlapsAnchor = currentPhysicalAnchor?.let { !it.isEmpty && currentTarget.overlaps(it) } == true
                controller.isTriggerHidden = currentCover && overlapsAnchor && settled > AnchoredMenuTriggerHandoffProgress
                val ready = currentVisible && settled >= AnchoredMenuScrubReadyProgress
                if (controller.isMenuReadyForScrub != ready) {
                    controller.isMenuReadyForScrub = ready
                    if (ready) {
                        controller.refreshExternalHover()
                    } else if (controller.isExternalDragging) {
                        controller.hoveredTargetKey = null
                    }
                }
            }
        }

        // Bind external drag evaluation & commit handlers to controller.
        DisposableEffect(controller, targetRegistry, scrollState) {
            controller.onEvaluateExternalPointer = { ptrInWindow, movedBeyond ->
                val ptrInOverlay = ptrInWindow - currentPosWin
                val reserved = MochiCoverDismissPolicy.resolveReservedAnchorRect(
                    cover = currentCover,
                    anchorRect = currentPhysicalAnchor,
                    panelWidthPx = currentTarget.width,
                )
                if (!movedBeyond && MochiCoverDismissPolicy.isPointInsideRect(ptrInOverlay, reserved)) {
                    null
                } else {
                    val pointInPanel = ptrInOverlay - currentTarget.topLeft
                    val pointInContent = Offset(pointInPanel.x, pointInPanel.y + scrollState.value.toFloat())
                    targetRegistry.hitTestForDrag(pointInContent)?.key
                }
            }
            controller.onCommitExternalTarget = { key ->
                val isBuiltIn = key.startsWith("quick:") || key.startsWith("item:")
                commitTargetByKey(key, isBuiltIn)
            }
            controller.onExternalReleaseOutside = {
                dismissWithSuppression()
            }
            onDispose {
                controller.onEvaluateExternalPointer = null
                controller.onCommitExternalTarget = null
                controller.onExternalReleaseOutside = null
            }
        }

        // Layer 1: Liquid Glass panel surface (fixed resting size + GPU layerBlock transform, zero flicker).
        val sweep = remember(effectiveAnchor, target, dens) {
            val pad = AnchoredMenuRubberMaxDp * dens + 0.1f * max(target.width, target.height)
            effectiveAnchor.unionWith(target).inflate(pad)
        }
        if (glassFill != null) {
            LiquidPanelGlass(
                glass = glassFill,
                frame = frame,
                corner = panelCornerRadius,
                group = null,
                smooth = { frame().fuse },
                sweep = { sweep },
                recipeSide = { min(target.width, target.height) },
                shadowScale = { morphState.value.settled },
                freezeBackdrop = AlwaysFreezeBackdrop,
                target = target,
                dark = { resolvedDark },
            ) {
                val m = morphState.value
                if (reduceMotion) m.settled else smoothstep(0.08f, 0.48f, m.settled) * (1f - m.absorbed)
            }
        } else {
            StaticAnchoredMenuPanelShell(
                target = target,
                frame = frame,
                isDark = resolvedDark,
                reduceMotion = reduceMotion,
                morphAlpha = {
                    val m = morphState.value
                    if (reduceMotion) m.settled else smoothstep(0.08f, 0.48f, m.settled) * (1f - m.absorbed)
                },
            )
        }

        // Layer 2: Clipped panel content with Cover-mode anti-misclick guard + unified Mochi highlight pill + drawGlow.
        val labelColor = MochiGlassContent.label(resolvedDark)
        val secondaryColor = MochiGlassContent.secondary(resolvedDark)
        val dividerColor = MochiGlassContent.separator(resolvedDark)
        val destructiveColor = MochiTheme.colorScheme.error
        val highlightColor = labelColor.copy(alpha = if (resolvedDark) 0.14f else 0.08f)
        val glowColor = Color.White.copy(alpha = if (resolvedDark) 0.16f else 0.30f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val f = frame()
                    clip = true
                    shape = clipShapeCache.get(
                        rect = f.panel,
                        radiusPx = f.panelRadius,
                        smoothing = 1f,
                    )
                },
        ) {
            with(density) {
                Box(
                    modifier = Modifier
                        .offset { target.topLeft.round() }
                        .size(target.width.coerceAtLeast(1f).toDp(), target.height.coerceAtLeast(1f).toDp())
                        .then(if (panelTestTag != null) Modifier.testTag(panelTestTag) else Modifier)
                        .graphicsLayer {
                            val m = morphState.value
                            val p = frame().panel
                            val s = m.contentScale.coerceAtLeast(0.01f)
                            alpha = m.reveal
                            compositingStrategy = if (abs(s - 1f) > 0.002f) {
                                CompositingStrategy.Offscreen
                            } else {
                                CompositingStrategy.ModulateAlpha
                            }
                            scaleX = s
                            scaleY = s
                            transformOrigin = TransformOrigin.Center
                            translationX = p.center.x - target.center.x
                            translationY = p.center.y - target.center.y
                        }
                        .semantics {
                            paneTitle = "菜单"
                            isTraversalGroup = true
                        }
                        .pointerInput(visible, targetRegistry, scrollState, controller) {
                            if (!visible) return@pointerInput
                            awaitEachGesture {
                                // Inspect pointer down in Initial pass first so a compact Cover-mode
                                // reserved anchor intercepts taps before any child clickable runs.
                                val initialDown = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial,
                                )
                                val origin2 = currentTarget.topLeft + currentOriginScreen
                                val reservedAnchor = MochiCoverDismissPolicy.resolveReservedAnchorRect(
                                    cover = currentCover,
                                    anchorRect = currentPhysicalAnchor,
                                    panelWidthPx = currentTarget.width,
                                )
                                val downInOverlay = currentTarget.topLeft + initialDown.position
                                val startedInReserved = MochiCoverDismissPolicy.isPointInsideRect(downInOverlay, reservedAnchor)
                                var escapedReserved = !startedInReserved
                                var lastInOverlay = downInOverlay
                                var lastUpConsumedByChild = false
                                val canScroll = scrollState.maxValue > 0
                                var scrolling = false
                                var contentOwns = false
                                val slop = viewConfiguration.touchSlop
                                val dragHysteresisPx = with(density) {
                                    MochiCoverDismissPolicy.DEFAULT_DRAG_HYSTERESIS_DP.dp.toPx()
                                }

                                fun updateHoverAt(localPos: Offset, isDrag: Boolean) {
                                    internalPointerOnScreen = origin2 + localPos
                                    val ptInContent = Offset(localPos.x, localPos.y + scrollState.value.toFloat())
                                    val hit = if (isDrag) {
                                        targetRegistry.hitTestForDrag(ptInContent)
                                    } else {
                                        targetRegistry.hitTest(ptInContent)
                                    }
                                    controller.hoveredTargetKey = hit?.key
                                }

                                try {
                                    if (startedInReserved) {
                                        initialDown.consume()
                                    } else {
                                        updateHoverAt(initialDown.position, isDrag = false)
                                        if (!currentHasCustomContent) {
                                            initialDown.consume()
                                        }
                                    }
                                    while (true) {
                                        val pass = if (!escapedReserved) PointerEventPass.Initial else PointerEventPass.Main
                                        val c = awaitPointerEvent(pass = pass).changes
                                            .firstOrNull { it.id == initialDown.id } ?: break
                                        val curInOverlay = currentTarget.topLeft + c.position
                                        lastInOverlay = curInOverlay
                                        if (!escapedReserved) {
                                            val moved = (c.position - initialDown.position).getDistance()
                                            if (MochiCoverDismissPolicy.shouldClaimDragFromReservedAnchor(
                                                    movedPx = moved,
                                                    dragHysteresisPx = dragHysteresisPx,
                                                    touchSlopPx = slop,
                                                    currentPos = curInOverlay,
                                                    reservedAnchorRect = reservedAnchor,
                                                )
                                            ) {
                                                escapedReserved = true
                                                if (canScroll && abs(c.position.y - initialDown.position.y) > slop) {
                                                    scrolling = true
                                                } else {
                                                    updateHoverAt(c.position, isDrag = true)
                                                }
                                            }
                                            c.consume()
                                            if (!c.pressed) break
                                            continue
                                        }
                                        if (!scrolling && !contentOwns && currentHasCustomContent && c.isConsumed && c.pressed) {
                                            contentOwns = true
                                            internalPointerOnScreen = null
                                            controller.hoveredTargetKey = null
                                        }
                                        if (contentOwns) {
                                            if (!c.pressed) break
                                            continue
                                        }
                                        if (canScroll && !scrolling && abs(c.position.y - initialDown.position.y) > slop) {
                                            scrolling = true
                                            internalPointerOnScreen = null
                                            controller.hoveredTargetKey = null
                                        }
                                        if (scrolling) {
                                            val dy = c.position.y - c.previousPosition.y
                                            if (dy != 0f) {
                                                scrollState.dispatchRawDelta(-dy)
                                            }
                                        } else {
                                            val moved = (c.position - initialDown.position).getDistance()
                                            updateHoverAt(c.position, isDrag = moved > slop * 0.5f)
                                        }
                                        if (!c.pressed) {
                                            lastUpConsumedByChild = currentHasCustomContent && c.isConsumed
                                            if (!currentHasCustomContent || scrolling) c.consume()
                                            break
                                        }
                                        if (!currentHasCustomContent || scrolling) c.consume()
                                    }
                                } finally {
                                    internalPointerOnScreen = null
                                }

                                if (contentOwns || scrolling) {
                                    controller.hoveredTargetKey = null
                                    return@awaitEachGesture
                                }
                                if (startedInReserved && !escapedReserved) {
                                    controller.hoveredTargetKey = null
                                    if (MochiCoverDismissPolicy.shouldDismissTapAtReservedAnchor(
                                            downPos = downInOverlay,
                                            upPos = lastInOverlay,
                                            reservedAnchorRect = reservedAnchor,
                                            slopPx = slop,
                                        )
                                    ) {
                                        dismissWithSuppression()
                                    }
                                    return@awaitEachGesture
                                }

                                val hitKey = controller.hoveredTargetKey
                                controller.hoveredTargetKey = null
                                if (hitKey != null && !lastUpConsumedByChild) {
                                    val isBuiltIn = hitKey.startsWith("quick:") || hitKey.startsWith("item:")
                                    commitTargetByKey(hitKey, isBuiltIn)
                                }
                            }
                        },
                ) {
                    AnchoredMenuHighlightBackdrop(
                        targetRegistry = targetRegistry,
                        hoveredKey = { controller.hoveredTargetKey },
                        pointerOnScreen = activePointerOnScreen,
                        panelOriginOnScreen = { currentOriginScreen + currentTarget.topLeft },
                        scrollState = scrollState,
                        highlightColor = highlightColor,
                        glowColor = glowColor,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        CompositionLocalProvider(LocalMochiMenuTargetRegistry provides targetRegistry) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(scrollState, enabled = false)
                                    .onPlaced { coords ->
                                        if (coords.isAttached) {
                                            targetRegistry.setContentCoordinates(coords)
                                        }
                                    }
                                    .onSizeChanged { size ->
                                        val h = size.height.toFloat()
                                        if (h > 0f) {
                                            measuredContentHeight = h
                                            onMeasured()
                                        }
                                    },
                            ) {
                                val hasHeader = headerContent != null
                                val hasQuick = quickActions.isNotEmpty()
                                val hasItems = items.isNotEmpty()
                                val hasCustom = customContent != null

                                if (hasHeader) {
                                    headerContent.invoke()
                                    if (hasQuick || hasItems || hasCustom) {
                                        AnchoredMenuInsetDivider(color = dividerColor)
                                    }
                                }

                                if (hasQuick) {
                                    AnchoredMenuQuickActionStrip(
                                        quickActions = quickActions,
                                        labelColor = labelColor,
                                        destructiveColor = destructiveColor,
                                        onSelectAction = { action ->
                                            commitTargetByKey("quick:${action.id}", true)
                                        },
                                    )
                                    if (hasItems || hasCustom) {
                                        AnchoredMenuInsetDivider(color = dividerColor)
                                    }
                                }

                                if (hasItems) {
                                    AnchoredMenuItemsColumn(
                                        items = items,
                                        labelColor = labelColor,
                                        secondaryColor = secondaryColor,
                                        destructiveColor = destructiveColor,
                                        dividerColor = dividerColor,
                                        hasSectionAbove = hasHeader || hasQuick,
                                        onSelectItem = { item ->
                                            commitTargetByKey("item:${item.id}", true)
                                        },
                                    )
                                }

                                if (hasCustom) {
                                    val menuScope = remember(controller, resolvedDark, dismissWithSuppression) {
                                        MochiAnchoredMenuScope(
                                            hoveredTargetKeyProvider = { controller.hoveredTargetKey },
                                            isDarkSurface = resolvedDark,
                                            dismiss = dismissWithSuppression,
                                        )
                                    }
                                    customContent.invoke(menuScope)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnchoredMenuGlassMotion(progress: Animatable<Float, *>) {
    val active by remember(progress) {
        derivedStateOf { progress.value < 0.995f || progress.isRunning }
    }
    GlassMotionWhile(active)
}

@Composable
private fun StaticAnchoredMenuPanelShell(
    target: Rect,
    frame: () -> DropdownFrame,
    isDark: Boolean,
    reduceMotion: Boolean,
    morphAlpha: () -> Float,
) {
    val density = LocalDensity.current
    val fallbackColor = MochiGlassDefaults.Thick.fallbackColor(isDark)
    val rimBrush = remember(isDark) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = if (isDark) 0.20f else 0.42f),
                Color.White.copy(alpha = if (isDark) 0.05f else 0.12f),
                Color.White.copy(alpha = if (isDark) 0.12f else 0.24f),
            ),
        )
    }
    val currentTarget by rememberUpdatedState(target)
    val shapeCache = remember { QuantizedRoundedShapeCache() }
    val borderShape = remember { MochiRoundedRectangle(32.dp) }
    with(density) {
        Box(
            modifier = Modifier
                .offset { currentTarget.topLeft.round() }
                .size(currentTarget.width.coerceAtLeast(1f).toDp(), currentTarget.height.coerceAtLeast(1f).toDp())
                .graphicsLayer {
                    val f = frame()
                    val t = currentTarget
                    val restW = t.width.coerceAtLeast(1f)
                    val restH = t.height.coerceAtLeast(1f)
                    val sx = (f.panel.width / restW).coerceAtLeast(0.05f)
                    val sy = (f.panel.height / restH).coerceAtLeast(0.05f)
                    scaleX = if (reduceMotion) 1f else sx
                    scaleY = if (reduceMotion) 1f else sy
                    translationX = if (reduceMotion) 0f else f.panel.center.x - t.center.x
                    translationY = if (reduceMotion) 0f else f.panel.center.y - t.center.y
                    alpha = morphAlpha().coerceIn(0f, 1f)
                    val localRadiusPx = computeCompensatedCornerRadiusPx(
                        liveWidthPx = f.panel.width,
                        liveHeightPx = f.panel.height,
                        restWidthPx = restW,
                        restHeightPx = restH,
                        targetRadiusPx = f.panelRadius,
                    )
                    shape = shapeCache.get(localRadiusPx / density.density)
                    clip = true
                }
                .background(fallbackColor)
                .border(
                    width = 0.5.dp,
                    brush = rimBrush,
                    shape = borderShape,
                ),
        )
    }
}

/**
 * Draws Mochi's dual-spring trailing highlight pill (`hlLeft`/`hlTop`/`hlRight`/`hlBottom` with
 * fast leading edge + slow trailing edge), press scale (`0.96f`), fingertip follow (`3.dp` tanh),
 * and fingertip `drawGlow` behind all registered targets (quick actions, items, custom rows).
 */
@Composable
private fun AnchoredMenuHighlightBackdrop(
    targetRegistry: MochiMenuTargetRegistry,
    hoveredKey: () -> String?,
    pointerOnScreen: () -> Offset?,
    panelOriginOnScreen: () -> Offset,
    scrollState: ScrollState,
    highlightColor: Color,
    glowColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val pathCache = remember { G2PathCache() }
    val currentHover by rememberUpdatedState(hoveredKey)
    val currentPointer by rememberUpdatedState(pointerOnScreen)

    val hlLeft = remember { Animatable(0f) }
    val hlTop = remember { Animatable(0f) }
    val hlRight = remember { Animatable(0f) }
    val hlBottom = remember { Animatable(0f) }
    val hlRadius = remember { Animatable(with(density) { 22.dp.toPx() }) }
    val hlAlpha = remember { Animatable(0f) }
    val hlPress = remember { Animatable(1f) }

    val itemGlowSpec = remember(glowColor) {
        MochiGlowSpec(glowColor, followResponse = 0.16f, followDamping = 0.8f)
    }
    val itemGlow = rememberMochiGlowState(itemGlowSpec, pointer = { currentPointer() ?: Offset.Zero })

    LaunchedEffect(targetRegistry) {
        snapshotFlow { currentPointer() != null && currentHover() != null }.distinctUntilChanged().collect { active ->
            if (active) {
                val entry = currentHover()?.let { targetRegistry.get(it) }
                val targetSize = entry?.boundsInContent?.size ?: Size(200f, 44f)
                launch { itemGlow.press(radius = MochiGlowDefaults.radius(targetSize, density)) }
                launch { hlPress.animateTo(AnchoredMenuItemPressScale, MochiMotionTokens.PressDown) }
            } else {
                itemGlow.markReleased()
                launch { itemGlow.release() }
                launch { hlPress.animateTo(1f, MochiMotionTokens.PressRelease) }
            }
        }
    }

    LaunchedEffect(targetRegistry) {
        var prevRect: Rect? = null
        snapshotFlow { currentHover() }.collect { key ->
            val entry = key?.let { targetRegistry.get(it) }
            if (entry == null) {
                prevRect = null
                launch { hlAlpha.animateTo(0f, MochiMotions.responseSpring(0.18f, 1f)) }
                return@collect
            }
            val r = entry.boundsInContent
            val prev = prevRect
            prevRect = r
            if (prev == null || hlAlpha.value < 0.05f) {
                hlLeft.snapTo(r.left)
                hlTop.snapTo(r.top)
                hlRight.snapTo(r.right)
                hlBottom.snapTo(r.bottom)
                hlRadius.snapTo(entry.cornerRadiusPx)
            } else {
                val fast = MochiMotions.responseSpring(0.19f, 0.78f)
                val slow = MochiMotions.responseSpring(0.32f, 0.86f)
                launch { hlLeft.animateTo(r.left, if (r.left < prev.left) fast else slow) }
                launch { hlRight.animateTo(r.right, if (r.right > prev.right) fast else slow) }
                launch { hlTop.animateTo(r.top, if (r.top < prev.top) fast else slow) }
                launch { hlBottom.animateTo(r.bottom, if (r.bottom > prev.bottom) fast else slow) }
                launch { hlRadius.animateTo(entry.cornerRadiusPx, fast) }
            }
            launch { hlAlpha.animateTo(1f, MochiMotions.responseSpring(0.12f, 1f)) }
        }
    }

    Box(
        modifier = modifier.drawBehind {
            val a = hlAlpha.value.coerceIn(0f, 1f)
            if (a <= 0.01f) return@drawBehind
            val scrollY = scrollState.value.toFloat()
            val left = min(hlLeft.value, hlRight.value)
            val right = max(hlLeft.value, hlRight.value)
            val top = min(hlTop.value, hlBottom.value) - scrollY
            val bottom = max(hlTop.value, hlBottom.value) - scrollY
            val w = (right - left).coerceAtLeast(1f)
            val h = (bottom - top).coerceAtLeast(1f)
            val base = Rect(left, top, left + w, top + h)

            val k = hlPress.value
            val pressed = ((1f - k) / (1f - AnchoredMenuItemPressScale)).coerceIn(0f, 1f)
            val light = itemGlow.center - panelOriginOnScreen()
            val follow = AnchoredMenuItemFollowDp.dp.toPx() * pressed
            val shift = Offset(
                follow * tanh((light.x - base.center.x) / (base.width * 0.5f).coerceAtLeast(1f)),
                follow * tanh((light.y - base.center.y) / (base.height * 0.5f).coerceAtLeast(1f)),
            )
            val half = Offset(base.width * k * 0.5f, base.height * k * 0.5f)
            val rect = Rect(base.center - half, base.center + half).translate(shift)
            val radius = (hlRadius.value * k).coerceAtMost(rect.minDimension * 0.5f)
            val path = pathCache.get(rect, radius, 1f)
            drawPath(path, highlightColor, alpha = a)
            if (itemGlow.intensity * a > 0.01f) {
                drawGlow(itemGlow, Outline.Generic(path), light, intensityScale = a, base = highlightColor)
            }
        },
    ) {
        content()
    }
}

@Composable
private fun AnchoredMenuInsetDivider(color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(0.5.dp)
            .background(color),
    )
}

@Composable
private fun AnchoredMenuQuickActionStrip(
    quickActions: List<MochiQuickAction>,
    labelColor: Color,
    destructiveColor: Color,
    onSelectAction: (MochiQuickAction) -> Unit,
) {
    val quickTileShape = remember { MochiRoundedRectangle(22.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AnchoredMenuInsetDp.dp, vertical = AnchoredMenuInsetDp.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        quickActions.forEach { action ->
            val baseTint = when {
                action.activeTint != null -> action.activeTint
                action.destructive -> destructiveColor
                else -> labelColor
            }
            val effectiveTint = if (action.enabled) {
                baseTint
            } else {
                baseTint.copy(alpha = baseTint.alpha * MochiDefaults.DisabledAlpha)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp)
                    .clip(quickTileShape)
                    .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier)
                    .mochiMenuTarget(
                        key = "quick:${action.id}",
                        enabled = action.enabled,
                        cornerRadius = 22.dp,
                        onSelect = action.onClick,
                    )
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        if (!action.enabled) disabled()
                        onClick {
                            if (action.enabled) {
                                onSelectAction(action)
                                true
                            } else {
                                false
                            }
                        }
                    }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(action.icon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(effectiveTint),
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.height(5.dp))
                BasicText(
                    text = action.label,
                    style = MochiTheme.textStyles.footnote.copy(
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = effectiveTint,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AnchoredMenuItemsColumn(
    items: List<MochiAnchoredMenuItem>,
    labelColor: Color,
    secondaryColor: Color,
    destructiveColor: Color,
    dividerColor: Color,
    hasSectionAbove: Boolean,
    onSelectItem: (MochiAnchoredMenuItem) -> Unit,
) {
    val hasAnyChecked = remember(items) { items.any { it.checked } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = AnchoredMenuInsetDp.dp,
                end = AnchoredMenuInsetDp.dp,
                top = if (hasSectionAbove) 6.dp else AnchoredMenuInsetDp.dp,
                bottom = AnchoredMenuInsetDp.dp,
            ),
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0 && item.groupIndex != items[index - 1].groupIndex) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                        .height(0.5.dp)
                        .background(dividerColor),
                )
            }
            val baseTint = when {
                item.activeTint != null -> item.activeTint
                item.destructive -> destructiveColor
                else -> labelColor
            }
            val effectiveTint = if (item.enabled) {
                baseTint
            } else {
                baseTint.copy(alpha = baseTint.alpha * MochiDefaults.DisabledAlpha)
            }
            val effectiveSubtitleTint = if (item.enabled) {
                secondaryColor
            } else {
                secondaryColor.copy(alpha = secondaryColor.alpha * MochiDefaults.DisabledAlpha)
            }
            val minRowHeight = if (!item.subtitle.isNullOrBlank()) 54.dp else 44.dp

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minRowHeight)
                    .then(if (item.testTag != null) Modifier.testTag(item.testTag) else Modifier)
                    .mochiMenuTarget(
                        key = "item:${item.id}",
                        enabled = item.enabled,
                        cornerRadius = 22.dp,
                        onSelect = item.onClick,
                    )
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        if (!item.enabled) disabled()
                        onClick {
                            if (item.enabled) {
                                onSelectItem(item)
                                true
                            } else {
                                false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasAnyChecked) {
                    Box(
                        modifier = Modifier.size(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.checked) {
                            MochiGlyphs.Check(effectiveTint)
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }
                if (item.icon != null) {
                    Image(
                        painter = rememberVectorPainter(item.icon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(effectiveTint),
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        text = item.label,
                        style = MochiTheme.textStyles.bodyLarge.copy(
                            color = effectiveTint,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = item.subtitle
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(1.dp))
                        BasicText(
                            text = subtitle,
                            style = MochiTheme.textStyles.footnote.copy(
                                color = effectiveSubtitleTint,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.trailingIcon != null) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Image(
                        painter = rememberVectorPainter(item.trailingIcon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(effectiveTint),
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (item.showChevron) {
                    Spacer(modifier = Modifier.width(8.dp))
                    MochiGlyphs.Chevron(effectiveTint.copy(alpha = 0.6f), size = 13.dp)
                }
            }
        }
    }
}
