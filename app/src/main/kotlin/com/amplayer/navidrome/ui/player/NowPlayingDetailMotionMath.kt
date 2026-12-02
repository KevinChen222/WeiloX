package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.model.PlaybackQueueItem
import kotlin.math.pow

/**
 * Pure continuous C0/C1 transition math for switching between Live Lyrics (`progress = 0f`)
 * and Up Next Queue (`progress = 1f`) inside Now Playing (both portrait and wide layouts).
 *
 * Keeps the top compact header and bottom playback console rock-solid while cross-dissolving
 * with symmetric spring-coupled horizontal parallax (Lyrics left <-> Queue right) and depth scale.
 */
internal object NowPlayingDetailSwitchMath {

    const val SWITCH_SPRING_DAMPING: Float = 0.94f
    const val SWITCH_SPRING_STIFFNESS: Float = 360f
    const val MAX_HORIZONTAL_SHIFT_DP: Float = 22f
    const val MIN_RECEDING_SCALE: Float = 0.97f
    const val QUEUE_MOUNT_THRESHOLD: Float = 0.004f
    const val LYRICS_UNMOUNT_THRESHOLD: Float = 0.996f

    enum class Panel {
        LYRICS,
        QUEUE,
    }

    data class PanelLayerPolicy(
        val isTarget: Boolean,
        val isOutgoing: Boolean,
        val zIndex: Float,
    )

    data class Frame(
        val lyricsAlpha: Float,
        val lyricsOffsetDp: Float,
        val lyricsScale: Float,
        val isLyricsMounted: Boolean,
        val queueAlpha: Float,
        val queueOffsetDp: Float,
        val queueScale: Float,
        val isQueueMounted: Boolean,
    )

    fun targetProgressFor(panel: Panel): Float = when (panel) {
        Panel.LYRICS -> 0f
        Panel.QUEUE -> 1f
    }

    fun isLyricsMounted(progress: Float): Boolean =
        progress.coerceIn(0f, 1f) < LYRICS_UNMOUNT_THRESHOLD

    fun isQueueMounted(progress: Float): Boolean =
        progress.coerceIn(0f, 1f) > QUEUE_MOUNT_THRESHOLD

    fun shouldMountPanel(
        panel: Panel,
        progress: Float,
        target: Panel,
    ): Boolean = when (panel) {
        Panel.LYRICS -> isLyricsMounted(progress) || target == Panel.LYRICS
        Panel.QUEUE -> isQueueMounted(progress) || target == Panel.QUEUE
    }

    fun panelLayerPolicy(
        panel: Panel,
        target: Panel,
    ): PanelLayerPolicy {
        val isTarget = panel == target
        return PanelLayerPolicy(
            isTarget = isTarget,
            isOutgoing = !isTarget,
            zIndex = if (isTarget) 1f else 0f,
        )
    }

    fun computeFrame(progress: Float): Frame {
        val p = progress.coerceIn(0f, 1f)
        val inv = 1f - p

        // Symmetric overlapping cross-dissolve: bright midpoint (~0.41 each, ~0.65 combined)
        // with zero dead-zone delay and exact mirror symmetry between Lyrics->Queue and Queue->Lyrics.
        val lyricsAlpha = smoothstep(((0.85f - p) / 0.80f).coerceIn(0f, 1f))
        val queueAlpha = smoothstep(((p - 0.15f) / 0.80f).coerceIn(0f, 1f))

        // Linearly coupled to the critically damped spring Animatable so both panels inherit the
        // spring's true C1 physics velocity (fast launch, silky asymptotic settle, zero end-slam).
        val lyricsOffsetDp = -MAX_HORIZONTAL_SHIFT_DP * p
        val queueOffsetDp = MAX_HORIZONTAL_SHIFT_DP * inv

        val lyricsScale = 1f - (1f - MIN_RECEDING_SCALE) * p
        val queueScale = MIN_RECEDING_SCALE + (1f - MIN_RECEDING_SCALE) * p

        return Frame(
            lyricsAlpha = lyricsAlpha,
            lyricsOffsetDp = lyricsOffsetDp,
            lyricsScale = lyricsScale,
            isLyricsMounted = isLyricsMounted(p),
            queueAlpha = queueAlpha,
            queueOffsetDp = queueOffsetDp,
            queueScale = queueScale,
            isQueueMounted = isQueueMounted(p),
        )
    }

    private fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }
}

/**
 * Pure geometry, optimistic reordering, and edge auto-scroll helpers for drag-to-reorder
 * inside [NowPlayingQueueView].
 */
internal object QueueDragReorderMath {

    data class VisibleQueueSlot(
        val queueItemId: String,
        val absoluteIndex: Int,
        val topPx: Int,
        val heightPx: Int,
    ) {
        val centerY: Float get() = topPx + heightPx * 0.5f
    }

    data class SwapDecision(
        val fromAbsoluteIndex: Int,
        val toAbsoluteIndex: Int,
        val layoutShiftPx: Int,
    )

    /**
     * Evaluates whether the dragged row (currently rendered at [draggedVisualTopPx] in LazyColumn
     * viewport coordinates) has crossed the midpoint of any other visible reorderable queue row.
     */
    fun findSwapTargetByVisualTop(
        draggedItemId: String,
        draggedVisualTopPx: Float,
        visibleSlots: List<VisibleQueueSlot>,
        minMoveIndex: Int,
        maxMoveIndex: Int,
    ): SwapDecision? {
        if (visibleSlots.size < 2) return null
        val dragged = visibleSlots.firstOrNull { it.queueItemId == draggedItemId } ?: return null
        if (dragged.absoluteIndex < minMoveIndex || dragged.absoluteIndex > maxMoveIndex) return null

        val draggedVisualCenterY = draggedVisualTopPx + dragged.heightPx * 0.5f
        val deltaFromLayout = draggedVisualTopPx - dragged.topPx.toFloat()

        if (deltaFromLayout > 0f) {
            val candidate = visibleSlots
                .filter { it.absoluteIndex in (dragged.absoluteIndex + 1)..maxMoveIndex }
                .filter { draggedVisualCenterY > it.centerY }
                .maxByOrNull { it.absoluteIndex }
                ?: return null
            return SwapDecision(
                fromAbsoluteIndex = dragged.absoluteIndex,
                toAbsoluteIndex = candidate.absoluteIndex,
                layoutShiftPx = candidate.topPx - dragged.topPx,
            )
        } else if (deltaFromLayout < 0f) {
            val candidate = visibleSlots
                .filter { it.absoluteIndex in minMoveIndex until dragged.absoluteIndex }
                .filter { draggedVisualCenterY < it.centerY }
                .minByOrNull { it.absoluteIndex }
                ?: return null
            return SwapDecision(
                fromAbsoluteIndex = dragged.absoluteIndex,
                toAbsoluteIndex = candidate.absoluteIndex,
                layoutShiftPx = candidate.topPx - dragged.topPx,
            )
        }
        return null
    }

    fun findSwapTarget(
        draggedItemId: String,
        dragOffsetY: Float,
        visibleSlots: List<VisibleQueueSlot>,
        minMoveIndex: Int,
        maxMoveIndex: Int,
    ): SwapDecision? {
        val dragged = visibleSlots.firstOrNull { it.queueItemId == draggedItemId } ?: return null
        return findSwapTargetByVisualTop(
            draggedItemId = draggedItemId,
            draggedVisualTopPx = dragged.topPx + dragOffsetY,
            visibleSlots = visibleSlots,
            minMoveIndex = minMoveIndex,
            maxMoveIndex = maxMoveIndex,
        )
    }

    /**
     * Synchronously applies an optimistic reorder on the upcoming slice of the queue, adopting the
     * destination neighbor's [com.amplayer.navidrome.core.model.QueueSection] identically to
     * `DualTierQueueManager.moveItem`.
     */
    fun applyOptimisticMove(
        upcomingItems: List<PlaybackQueueItem>,
        fromLocalIndex: Int,
        toLocalIndex: Int,
    ): List<PlaybackQueueItem> {
        if (fromLocalIndex == toLocalIndex) return upcomingItems
        if (fromLocalIndex !in upcomingItems.indices || toLocalIndex !in upcomingItems.indices) {
            return upcomingItems
        }
        val mutable = upcomingItems.toMutableList()
        val targetSection = mutable[toLocalIndex].section
        val moved = mutable.removeAt(fromLocalIndex).copy(section = targetSection)
        mutable.add(toLocalIndex, moved)
        return mutable
    }

    /**
     * Computes smooth quadratic edge auto-scroll speed (px/sec) when the dragged row enters the
     * top or bottom [edgeZonePx] of the queue viewport.
     */
    fun computeAutoScrollVelocityPxPerSec(
        draggedVisualTopPx: Float,
        draggedVisualBottomPx: Float,
        viewportStartPx: Float,
        viewportEndPx: Float,
        edgeZonePx: Float,
        maxSpeedPxPerSec: Float,
    ): Float {
        if (edgeZonePx <= 0f || maxSpeedPxPerSec <= 0f) return 0f
        val topPenetration = (viewportStartPx + edgeZonePx - draggedVisualTopPx) / edgeZonePx
        if (topPenetration > 0f) {
            val t = topPenetration.coerceIn(0f, 1f)
            return -maxSpeedPxPerSec * t.pow(1.6f)
        }
        val bottomPenetration = (draggedVisualBottomPx - (viewportEndPx - edgeZonePx)) / edgeZonePx
        if (bottomPenetration > 0f) {
            val t = bottomPenetration.coerceIn(0f, 1f)
            return maxSpeedPxPerSec * t.pow(1.6f)
        }
        return 0f
    }
}
