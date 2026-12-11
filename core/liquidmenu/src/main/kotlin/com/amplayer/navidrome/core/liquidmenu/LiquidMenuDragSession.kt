package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs

/**
 * Outcome returned by [LiquidMenuDragSession.finishDrag] when a press-drag gesture ends.
 */
@Immutable
sealed interface LiquidMenuDragOutcome {
    /** Pointer released on a valid enabled menu target while scrubbing; action committed. */
    @Immutable
    data class Committed(val targetId: String) : LiquidMenuDragOutcome

    /** Pointer lifted right on the trigger after hold-open without dragging; menu stays open. */
    data object StayOpenAtTrigger : LiquidMenuDragOutcome

    /** Pointer dragged away from trigger and released outside all menu targets. */
    data object ReleasedOutside : LiquidMenuDragOutcome

    /** Call did not match the currently active drag owner token. */
    data object Ignored : LiquidMenuDragOutcome
}

/**
 * Cross-composable gesture bridge in **root coordinates** (`positionInRoot()` / `boundsInRoot()`),
 * seamlessly connecting a trigger button's press-hold-drag directly into an opened Liquid Menu's
 * sliding highlight pill, container rubberband stretch, and release-to-commit lifecycle.
 */
@Stable
class LiquidMenuDragSession(
    private val uptimeMsProvider: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    var activeToken: Any? by mutableStateOf(null)
        private set

    var isDragging: Boolean by mutableStateOf(false)
        private set

    var dragOriginInRoot: Offset? by mutableStateOf(null)
        private set

    var dragPositionInRoot: Offset? by mutableStateOf(null)
        private set

    var hoveredTargetId: String? by mutableStateOf(null)
        private set

    /**
     * Becomes `true` once the menu morph reaches [SCRUB_READY_PROGRESS] (`0.45f`), preventing
     * accidental commits while the droplet is still launching.
     */
    var isMenuReadyForScrub: Boolean by mutableStateOf(false)
        private set

    /**
     * Whether the current gesture moved meaningfully beyond its initial down point (or entered a
     * menu target). Used to distinguish lifting on the trigger (keep menu open) from scrubbing.
     */
    var hasMovedBeyondDragThreshold: Boolean by mutableStateOf(false)
        private set

    /**
     * Explicit anchor identifier of the trigger currently handed off to a mounted
     * [LiquidMenuOverlayHost] (non-null while the droplet morph is above the handoff threshold).
     */
    var mountedAnchorId: String? by mutableStateOf(null)
        private set

    /**
     * Whether a [LiquidMenuOverlayHost] bound to this session is actively mounted and covering
     * its source trigger (`morphFrame.openProgress > TRIGGER_HANDOFF_THRESHOLD`).
     */
    var isOverlayHidingSource: Boolean by mutableStateOf(false)
        private set

    /**
     * Continuous visibility alpha (`0f..1f`) applied to the active handed-off source trigger/card.
     * `1f` at rest; `0f` while lifted/covered; smoothly ramps `0f -> 1f` across floating-preview
     * close landing so occluded covers behind translucent chrome crossfade back with zero pop.
     */
    var sourceVisibilityAlpha: Float by mutableFloatStateOf(1f)
        private set

    /** Root-space bounds of the active overlay's anchor for automatic trigger matching. */
    var mountedAnchorBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    /** Whether a [LiquidMenuOverlayHost] bound to this session is currently open (`visible == true`). */
    var isOverlayVisible: Boolean by mutableStateOf(false)
        private set

    /** Anchor id of the currently open overlay (tracked even when `hideTriggerSource == false`). */
    var activeAnchorId: String? by mutableStateOf(null)
        private set

    /** Root-space anchor bounds of the currently open overlay (tracked even when `hideTriggerSource == false`). */
    var activeAnchorBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    /**
     * Exact root-space bounds of the physical button that triggered the currently open menu
     * (e.g. only the `...` button itself, never an enclosing wide `[Share | ...]` capsule).
     * Reserved as the small tap-to-dismiss zone when the menu opens flush over its trigger.
     */
    var activeTriggerButtonBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    private var activeTriggerButtonAnchorId: String? = null

    /**
     * Monotonically incremented when an overlay is torn down immediately (e.g. host sheet collapse)
     * so any active [Modifier.liquidMenuTrigger] snaps its bloom state to rest without a lingering
     * fade trail.
     */
    var immediateDismissEpoch: Long by mutableLongStateOf(0L)
        private set

    /** Identity token of the most recently activated [Modifier.liquidMenuTrigger] composable. */
    private var lastOpenedTriggerToken: Any? by mutableStateOf(null)

    /**
     * Monotonically incremented synchronously inside [notifyTriggerOpening] so an enclosing
     * long-press row trigger can detect that a nested child button trigger already opened a menu
     * during the same pointer gesture and avoid double-opening.
     */
    internal var triggerOpenEpoch: Long = 0L
        private set

    private var suppressedAnchorId: String? = null
    private var suppressedAnchorBounds: Rect? = null
    private var suppressedTriggerToken: Any? = null
    private var suppressedUntilUptimeMs: Long = Long.MIN_VALUE

    private var isPanelInitiatedTouch: Boolean = false
    private var previewToken: Any? = null

    /** Attached by [LiquidMenuOverlayHost] to resolve logical targets in root coordinates. */
    var targetRegistry: LiquidMenuTargetRegistry? = null

    /** Invoked when a drag releases over a valid target id. */
    var onCommitHovered: ((String) -> Unit)? = null

    /** Invoked when an active drag moves away from the trigger and releases outside all targets. */
    var onReleaseOutside: (() -> Unit)? = null

    /** Invoked when tapping the active anchor trigger requests closing the open menu. */
    var onRequestDismiss: (() -> Unit)? = null

    /**
     * Returns `true` when [anchorId] matches the currently mounted overlay's hidden source anchor.
     * Callers such as a unified toolbar capsule (`[ Share | ... ]`) can observe this state to hide
     * the live trigger cleanly while the droplet morph owns the slot.
     */
    fun isAnchorHidden(anchorId: String?): Boolean =
        isOverlayHidingSource && anchorId != null && mountedAnchorId == anchorId

    /**
     * Returns the current visibility alpha (`0f..1f`) for [anchorId]: `sourceVisibilityAlpha` while
     * handed off to the active overlay, or `1f` when visible.
     */
    fun triggerVisibilityAlpha(anchorId: String?): Float =
        if (isAnchorHidden(anchorId)) sourceVisibilityAlpha else 1f

    /**
     * Called by [Modifier.liquidMenuTrigger] immediately before invoking `onOpen` so the trigger
     * that initiated the active menu can hand off automatically even when no explicit [anchorId]
     * was supplied by the caller.
     */
    internal fun notifyTriggerOpening(
        triggerToken: Any,
        anchorId: String?,
        anchorBoundsInRoot: Rect?,
        triggerButtonBoundsInRoot: Rect? = anchorBoundsInRoot,
    ) {
        triggerOpenEpoch += 1L
        lastOpenedTriggerToken = triggerToken
        activeTriggerButtonAnchorId = anchorId
        activeTriggerButtonBoundsInRoot = triggerButtonBoundsInRoot?.takeIf { !it.isEmpty }
            ?: anchorBoundsInRoot?.takeIf { !it.isEmpty }
        if (anchorId != null && isOverlayHidingSource) {
            mountedAnchorId = anchorId
        }
        if (anchorBoundsInRoot != null && !anchorBoundsInRoot.isEmpty) {
            mountedAnchorBoundsInRoot = anchorBoundsInRoot
        }
    }

    /**
     * Resolves the narrowest root-space bounds of the original trigger button for tap-to-dismiss
     * reservation when the open menu overlaps its trigger. Verifies anchor identity / overlap so
     * a direct swap to a different menu never inherits a stale dismiss rect from a prior trigger.
     */
    fun resolveDismissZoneBoundsInRoot(
        fallbackAnchorBounds: Rect?,
        anchorId: String? = activeAnchorId,
    ): Rect? {
        val validFallback = fallbackAnchorBounds?.takeIf { !it.isEmpty }
        val buttonBounds = activeTriggerButtonBoundsInRoot?.takeIf { !it.isEmpty }
        if (buttonBounds != null) {
            val anchorIdMatches = activeTriggerButtonAnchorId == null ||
                anchorId == null ||
                activeTriggerButtonAnchorId == anchorId
            val overlapsFallback = validFallback == null || buttonBounds.overlaps(validFallback)
            if (anchorIdMatches && overlapsFallback) {
                return buttonBounds
            }
        }
        return validFallback
    }

    /**
     * Called by [LiquidMenuOverlayHost] to synchronize live source-trigger handoff state.
     * Passing `hidden = false` (or `sourceAlpha >= 0.999f`) clears [mountedAnchorId] and restores
     * live trigger visibility.
     */
    fun updateMountedAnchor(
        anchorId: String?,
        anchorBoundsInRoot: Rect? = null,
        hidden: Boolean,
        sourceAlpha: Float = if (hidden) 0f else 1f,
    ) {
        val clampedAlpha = if (sourceAlpha.isFinite()) {
            sourceAlpha.coerceIn(0f, 1f)
        } else if (hidden) {
            0f
        } else {
            1f
        }
        val effectivelyHiding = hidden && clampedAlpha < 0.999f
        isOverlayHidingSource = effectivelyHiding
        sourceVisibilityAlpha = if (effectivelyHiding) clampedAlpha else 1f
        if (effectivelyHiding) {
            mountedAnchorId = anchorId
            if (anchorBoundsInRoot != null && !anchorBoundsInRoot.isEmpty) {
                mountedAnchorBoundsInRoot = anchorBoundsInRoot
            }
        } else {
            mountedAnchorId = null
            mountedAnchorBoundsInRoot = null
            if (!isOverlayVisible) {
                lastOpenedTriggerToken = null
            }
        }
    }

    /**
     * Synchronizes whether the overlay host is currently open (`visible == true`) and which anchor
     * owns it, independent of whether the trigger button is visually hidden (`hideTriggerSource`).
     */
    fun updateOverlayVisibility(
        visible: Boolean,
        anchorId: String? = null,
        anchorBoundsInRoot: Rect? = null,
    ) {
        isOverlayVisible = visible
        if (visible) {
            val validBounds = anchorBoundsInRoot?.takeIf { !it.isEmpty }
            val priorButtonBounds = activeTriggerButtonBoundsInRoot?.takeIf { !it.isEmpty }
            val anchorIdConflict = anchorId != null &&
                activeTriggerButtonAnchorId != null &&
                anchorId != activeTriggerButtonAnchorId
            val boundsConflict = validBounds != null &&
                priorButtonBounds != null &&
                !validBounds.overlaps(priorButtonBounds)
            if (anchorIdConflict || boundsConflict) {
                lastOpenedTriggerToken = null
                activeTriggerButtonBoundsInRoot = null
                activeTriggerButtonAnchorId = null
            }
            activeAnchorId = anchorId
            activeAnchorBoundsInRoot = validBounds
        } else {
            activeAnchorId = null
            activeAnchorBoundsInRoot = null
            activeTriggerButtonBoundsInRoot = null
            activeTriggerButtonAnchorId = null
            if (!isOverlayHidingSource) {
                lastOpenedTriggerToken = null
            }
        }
    }

    /**
     * Records a brief reopen-suppression window for the dismissed anchor so tapping the original
     * trigger position (or committing an action overlapping the trigger) can never dismiss and
     * immediately re-open on the same tap.
     */
    fun recordDismissedAnchor(
        anchorId: String? = activeAnchorId,
        anchorBoundsInRoot: Rect? = activeAnchorBoundsInRoot,
        suppressionMs: Long = REOPEN_SUPPRESSION_MS,
    ) {
        suppressedAnchorId = anchorId ?: activeAnchorId ?: mountedAnchorId
        suppressedAnchorBounds = (anchorBoundsInRoot ?: activeAnchorBoundsInRoot ?: mountedAnchorBoundsInRoot)
            ?.takeIf { !it.isEmpty }
        suppressedTriggerToken = lastOpenedTriggerToken
        suppressedUntilUptimeMs = uptimeMsProvider() + suppressionMs.coerceAtLeast(0L)
    }

    /**
     * Extends an active reopen-suppression window (e.g. on pointer UP after dismissing on pointer
     * DOWN) without overwriting the already-recorded dismissed anchor metadata.
     */
    fun extendReopenSuppression(
        suppressionMs: Long = REOPEN_SUPPRESSION_MS,
    ) {
        if (suppressedAnchorId == null && suppressedAnchorBounds == null && suppressedTriggerToken == null) {
            return
        }
        val candidateUntil = uptimeMsProvider() + suppressionMs.coerceAtLeast(0L)
        if (candidateUntil > suppressedUntilUptimeMs) {
            suppressedUntilUptimeMs = candidateUntil
        }
    }

    /**
     * Dismisses the currently open menu cleanly while recording reopen suppression for its anchor.
     */
    fun dismissActiveMenu(
        anchorId: String? = activeAnchorId,
        anchorBoundsInRoot: Rect? = activeAnchorBoundsInRoot,
        invokeCallback: Boolean = true,
    ) {
        recordDismissedAnchor(
            anchorId = anchorId,
            anchorBoundsInRoot = anchorBoundsInRoot,
        )
        isOverlayVisible = false
        cancelDrag()
        if (invokeCallback) {
            onRequestDismiss?.invoke()
        }
    }

    /**
     * Immediately clears overlay visibility, trigger handoff, and any active drag/scrub state while
     * bumping [immediateDismissEpoch] so triggers snap-reset any press bloom synchronously.
     */
    fun notifyImmediateDismiss() {
        isOverlayVisible = false
        isOverlayHidingSource = false
        sourceVisibilityAlpha = 1f
        activeAnchorId = null
        activeAnchorBoundsInRoot = null
        activeTriggerButtonBoundsInRoot = null
        activeTriggerButtonAnchorId = null
        mountedAnchorId = null
        mountedAnchorBoundsInRoot = null
        lastOpenedTriggerToken = null
        isMenuReadyForScrub = false
        cancelDrag()
        immediateDismissEpoch += 1L
    }

    /**
     * Returns `true` when the trigger identified by [anchorId]/[triggerToken]/[triggerBoundsInRoot]
     * owns the currently open overlay menu.
     */
    fun isAnchorCurrentlyOpen(
        anchorId: String?,
        triggerToken: Any? = null,
        triggerBoundsInRoot: Rect? = null,
    ): Boolean {
        if (!isOverlayVisible) return false
        return matchesLiveAnchor(
            candidateAnchorId = anchorId,
            targetAnchorId = activeAnchorId ?: mountedAnchorId,
            candidateToken = triggerToken,
            targetToken = lastOpenedTriggerToken,
            candidateBounds = triggerBoundsInRoot,
            targetBounds = activeAnchorBoundsInRoot ?: mountedAnchorBoundsInRoot,
        )
    }

    /**
     * Returns `true` if a recent dismiss of this anchor is still within the reopen-suppression
     * window ([REOPEN_SUPPRESSION_MS]), preventing dismiss-then-reopen double firing on one tap.
     */
    fun isReopenSuppressed(
        anchorId: String?,
        triggerToken: Any? = null,
        triggerBoundsInRoot: Rect? = null,
    ): Boolean {
        if (uptimeMsProvider() > suppressedUntilUptimeMs) return false
        return matchesReopenSuppression(
            candidateAnchorId = anchorId,
            targetAnchorId = suppressedAnchorId,
            candidateToken = triggerToken,
            targetToken = suppressedTriggerToken,
            candidateBounds = triggerBoundsInRoot,
            targetBounds = suppressedAnchorBounds,
        )
    }

    /**
     * Resolves whether a specific [Modifier.liquidMenuTrigger] instance should currently hide its
     * live button (`alpha = 0f`) while the droplet morph / open panel owns its visual slot.
     */
    internal fun isTriggerHidden(
        anchorId: String?,
        triggerToken: Any?,
        triggerBoundsInRoot: Rect?,
    ): Boolean {
        if (!isOverlayHidingSource) return false
        return matchesLiveAnchor(
            candidateAnchorId = anchorId,
            targetAnchorId = mountedAnchorId,
            candidateToken = triggerToken,
            targetToken = lastOpenedTriggerToken,
            candidateBounds = triggerBoundsInRoot,
            targetBounds = mountedAnchorBoundsInRoot,
        )
    }

    /**
     * Strict identity matching for live open/hidden source triggers so adjacent cards or list rows
     * (including partially viewport-clipped neighbors in a `LazyRow`) can never match another
     * trigger's active overlay.
     */
    private fun matchesLiveAnchor(
        candidateAnchorId: String?,
        targetAnchorId: String?,
        candidateToken: Any?,
        targetToken: Any?,
        candidateBounds: Rect?,
        targetBounds: Rect?,
    ): Boolean {
        if (candidateAnchorId != null && targetAnchorId != null) {
            return candidateAnchorId == targetAnchorId
        }
        if (candidateToken != null && targetToken != null) {
            return targetToken === candidateToken
        }
        if (candidateAnchorId != null || targetAnchorId != null) {
            return false
        }
        return boundsMatchSameTrigger(candidateBounds, targetBounds)
    }

    /**
     * Geometric fallback used only when neither explicit `anchorId` nor live `triggerToken` is
     * available. Requires genuine overlap (`IoU >= SAME_TRIGGER_MIN_IOU`) so disjoint or merely
     * neighboring cards/rows never cross-match even when clipped by viewport edges.
     */
    private fun boundsMatchSameTrigger(
        candidateBounds: Rect?,
        targetBounds: Rect?,
    ): Boolean {
        if (candidateBounds == null ||
            targetBounds == null ||
            candidateBounds.isEmpty ||
            targetBounds.isEmpty
        ) {
            return false
        }
        val interLeft = maxOf(candidateBounds.left, targetBounds.left)
        val interTop = maxOf(candidateBounds.top, targetBounds.top)
        val interRight = minOf(candidateBounds.right, targetBounds.right)
        val interBottom = minOf(candidateBounds.bottom, targetBounds.bottom)
        val interW = interRight - interLeft
        val interH = interBottom - interTop
        if (interW <= 0f || interH <= 0f) return false
        val interArea = interW * interH
        val unionArea = (candidateBounds.width * candidateBounds.height) +
            (targetBounds.width * targetBounds.height) - interArea
        return unionArea > 0f && (interArea / unionArea) >= SAME_TRIGGER_MIN_IOU
    }

    /**
     * Post-dismiss reopen suppression matcher: preserves the 280ms geometric proximity guard for
     * compact/recomposed buttons while bounding horizontal & vertical tolerances per axis so tall
     * cards or full-width rows never suppress taps on adjacent neighbors.
     */
    private fun matchesReopenSuppression(
        candidateAnchorId: String?,
        targetAnchorId: String?,
        candidateToken: Any?,
        targetToken: Any?,
        candidateBounds: Rect?,
        targetBounds: Rect?,
    ): Boolean {
        if (candidateAnchorId != null && targetAnchorId != null) {
            return candidateAnchorId == targetAnchorId
        }
        if (candidateToken != null && targetToken === candidateToken) {
            return true
        }
        if (targetBounds != null &&
            candidateBounds != null &&
            !targetBounds.isEmpty &&
            !candidateBounds.isEmpty
        ) {
            val dx = abs(targetBounds.center.x - candidateBounds.center.x)
            val dy = abs(targetBounds.center.y - candidateBounds.center.y)
            val maxDx = (maxOf(targetBounds.width, candidateBounds.width) * 0.6f).coerceAtLeast(24f)
            val maxDy = (maxOf(targetBounds.height, candidateBounds.height) * 0.6f).coerceAtLeast(24f)
            if (dx > maxDx || dy > maxDy) return false
            val centerDistance = (targetBounds.center - candidateBounds.center).getDistance()
            val matchRadius = (maxOf(targetBounds.maxDimension, candidateBounds.maxDimension) * 0.6f).coerceAtLeast(24f)
            return centerDistance <= matchRadius
        }
        return false
    }

    /**
     * Starts an active drag session owned by [token] in root space.
     */
    fun beginDrag(
        token: Any,
        originInRoot: Offset,
        initialPositionInRoot: Offset = originInRoot,
        movedBeyondThreshold: Boolean = false,
        panelInitiated: Boolean = false,
    ) {
        previewToken = null
        activeToken = token
        isDragging = true
        isPanelInitiatedTouch = panelInitiated
        dragOriginInRoot = originInRoot
        dragPositionInRoot = initialPositionInRoot
        hasMovedBeyondDragThreshold = movedBeyondThreshold
        refreshHoveredTarget()
    }

    /**
     * Streams a root-space pointer sample into the active drag session.
     */
    fun updateDrag(
        token: Any,
        positionInRoot: Offset,
        dragThresholdPx: Float = 0f,
    ) {
        if (activeToken !== token || !isDragging) return
        if (!positionInRoot.x.isFinite() || !positionInRoot.y.isFinite()) return

        dragPositionInRoot = positionInRoot
        val origin = dragOriginInRoot
        if (!hasMovedBeyondDragThreshold && origin != null) {
            val safeThreshold = dragThresholdPx.coerceAtLeast(0f)
            if ((positionInRoot - origin).getDistance() >= safeThreshold) {
                hasMovedBeyondDragThreshold = true
            }
        }
        refreshHoveredTarget()
    }

    private fun resolveActivePanelDismissZone(): Rect? {
        val candidate = resolveDismissZoneBoundsInRoot(
            fallbackAnchorBounds = activeAnchorBoundsInRoot ?: mountedAnchorBoundsInRoot,
            anchorId = activeAnchorId ?: mountedAnchorId,
        )
        val panelWidth = targetRegistry?.panelWidthPx ?: 0f
        return LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(
            dismissZoneInRoot = candidate,
            panelWidthPx = panelWidth,
        )
    }

    /**
     * Provides zero-latency hover highlight on touch-down inside an already-open menu before the
     * drag hysteresis threshold is crossed (without activating rubberband container drag).
     * Suppresses hover inside the reserved original trigger button rect for anti-misclick safety.
     */
    fun previewHover(token: Any, positionInRoot: Offset) {
        if (isDragging) return
        if (!positionInRoot.x.isFinite() || !positionInRoot.y.isFinite()) return
        previewToken = token
        val dismissZone = resolveActivePanelDismissZone()
        hoveredTargetId = if (
            isMenuReadyForScrub &&
            !LiquidMenuTapPolicy.isPointInsideRect(positionInRoot, dismissZone)
        ) {
            targetRegistry?.hitTestInRoot(positionInRoot)?.id
        } else {
            null
        }
    }

    /**
     * Clears an active pre-drag hover preview owned by [token].
     */
    fun clearPreview(token: Any) {
        if (previewToken === token && !isDragging) {
            previewToken = null
            hoveredTargetId = null
        }
    }

    /**
     * Updates whether the menu morph is far enough along (`contentProgress >= 0.45f`) to accept
     * scrubbing hit-tests. Re-evaluates the current pointer position immediately when unlocked.
     */
    fun updateMenuReadyForScrub(ready: Boolean) {
        if (isMenuReadyForScrub == ready) return
        isMenuReadyForScrub = ready
        if (ready) {
            refreshHoveredTarget()
        } else {
            hoveredTargetId = null
        }
    }

    /**
     * Re-evaluates [hoveredTargetId] against [targetRegistry] using the latest root pointer.
     *
     * For trigger-initiated hold/drag gestures where the menu expands flush over its source button,
     * suppresses item hover/selection while `!hasMovedBeyondDragThreshold` and the pointer remains
     * inside the original trigger button rect so lifting in place keeps the menu open without
     * accidentally committing an overlapped item.
     */
    fun refreshHoveredTarget() {
        if (!isMenuReadyForScrub) {
            hoveredTargetId = null
            return
        }
        val pos = dragPositionInRoot
        if (!isDragging || pos == null) {
            if (previewToken == null) {
                hoveredTargetId = null
            }
            return
        }
        if (!isPanelInitiatedTouch && !hasMovedBeyondDragThreshold) {
            val dismissZone = resolveActivePanelDismissZone()
            if (LiquidMenuTapPolicy.isPointInsideRect(pos, dismissZone)) {
                hoveredTargetId = null
                return
            }
        }
        val hit = targetRegistry?.hitTestForDragInRoot(pos)
        hoveredTargetId = hit?.id
        if (hit != null) {
            hasMovedBeyondDragThreshold = true
        }
    }

    /**
     * Finishes the drag owned by [token], committing any hovered target or keeping the menu open
     * when the pointer lifted right on the trigger without dragging.
     */
    fun finishDrag(
        token: Any,
        finalPositionInRoot: Offset? = null,
    ): LiquidMenuDragOutcome {
        if (activeToken !== token) return LiquidMenuDragOutcome.Ignored

        if (finalPositionInRoot != null &&
            finalPositionInRoot.x.isFinite() &&
            finalPositionInRoot.y.isFinite()
        ) {
            dragPositionInRoot = finalPositionInRoot
            refreshHoveredTarget()
        }

        val targetId = if (isMenuReadyForScrub) hoveredTargetId else null
        val didDrag = hasMovedBeyondDragThreshold || isPanelInitiatedTouch

        clearStateInternal()

        return when {
            targetId != null && didDrag -> {
                onCommitHovered?.invoke(targetId)
                LiquidMenuDragOutcome.Committed(targetId)
            }

            !didDrag -> {
                LiquidMenuDragOutcome.StayOpenAtTrigger
            }

            else -> {
                onReleaseOutside?.invoke()
                LiquidMenuDragOutcome.ReleasedOutside
            }
        }
    }

    /**
     * Cancels any active drag or hover preview without firing commit/outside callbacks.
     */
    fun cancelDrag(token: Any? = null) {
        if (token != null && activeToken !== token && previewToken !== token) return
        clearStateInternal()
    }

    private fun clearStateInternal() {
        activeToken = null
        previewToken = null
        isDragging = false
        isPanelInitiatedTouch = false
        dragOriginInRoot = null
        dragPositionInRoot = null
        hoveredTargetId = null
        hasMovedBeyondDragThreshold = false
    }

    companion object {
        const val SCRUB_READY_PROGRESS: Float = 0.45f
        const val TRIGGER_HANDOFF_PROGRESS: Float = 0.04f
        const val REOPEN_SUPPRESSION_MS: Long = 280L
        private const val SAME_TRIGGER_MIN_IOU: Float = 0.5f
    }
}

val LocalLiquidMenuDragSession: ProvidableCompositionLocal<LiquidMenuDragSession?> =
    compositionLocalOf { null }

@Composable
fun rememberLiquidMenuDragSession(): LiquidMenuDragSession =
    remember { LiquidMenuDragSession() }
