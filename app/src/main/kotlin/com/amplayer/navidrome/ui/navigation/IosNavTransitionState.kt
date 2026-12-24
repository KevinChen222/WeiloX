package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class NavTransitionMode {
    ROOT_FADE,
    PUSH,
    POP,
    ANCHOR_EXPAND,
    ANCHOR_COLLAPSE,
    LIBRARY_TITLE_EXPAND,
    LIBRARY_TITLE_COLLAPSE,
}

/**
 * Deterministic 2-layer state machine driving [IosParallaxNavHost].
 *
 * Unlike Compose `AnimatedContent` (whose cached `contentMap` can capture stale direction flags,
 * invert static `targetContentZIndex` values across multi-depth pops, or abruptly yank/leave layers
 * mid-reversal when `Push` is immediately interrupted by `Pop`), this controller enforces:
 * - At most 2 rendered layers (`activeState` + optional `outgoingState`) at any instant.
 * - Strictly monotonic layer z-ordering: top moving sheet is always `1f`, underlying sheet `0f`.
 * - Pixel-exact mid-flight Push <-> Pop reversal (`pendingStartProgress = 1f - currentProgress`)
 *   preserving both composition slots with zero visual jump and zero stuck layers.
 * - Monotonic [transitionVersion] guarding cleanup so a cancelled transition can never clear a
 *   newer transition's outgoing layer.
 */
@Stable
internal class IosNavTransitionState<T>(
    initialState: T,
    initialKey: Any,
) {
    var activeState: T by mutableStateOf(initialState)
        private set

    var activeKey: Any by mutableStateOf(initialKey)
        private set

    var outgoingState: T? by mutableStateOf(null)
        private set

    var outgoingKey: Any? by mutableStateOf(null)
        private set

    var mode: NavTransitionMode by mutableStateOf(NavTransitionMode.ROOT_FADE)
        private set

    /** Source-card rect captured for the in-flight ANCHOR_EXPAND / ANCHOR_COLLAPSE flight. */
    var activeAnchorRect: AnchorCardHostRect? by mutableStateOf(null)
        private set

    /** Source-row geometry captured for the in-flight LIBRARY_TITLE_EXPAND / COLLAPSE flight. */
    var activeTitleZoomSource: LibraryTitleZoomSourceHostGeometry? by mutableStateOf(null)
        private set

    /** Destination title geometry captured on close for LIBRARY_TITLE_COLLAPSE (or reversal). */
    var activeTitleZoomTarget: LibraryTitleZoomTargetHostGeometry? by mutableStateOf(null)
        private set

    var transitionVersion: Int by mutableIntStateOf(0)
        private set

    var suppressOutgoingVersion: Int by mutableIntStateOf(-1)
        private set

    var pendingStartProgress: Float = 1f
        private set

    var pendingInitialVelocity: Float = 0f
        private set

    val isTransitioning: Boolean
        get() = outgoingState != null

    /**
     * True while an external overlay (such as a live settled `AlbumZoomTransitionHost`) owns
     * rendering the outgoing sheet for the current PUSH transition, so [IosParallaxNavHost]
     * renders only the incoming sheet on top without flashing or remounting the outgoing page.
     */
    val isSuppressingOutgoing: Boolean
        get() = outgoingState != null && suppressOutgoingVersion == transitionVersion

    /**
     * Applies a new target route synchronously. Returns `true` if a new transition started.
     */
    fun onTargetChanged(
        nextState: T,
        nextKey: Any,
        isRootSwitch: Boolean,
        isForward: Boolean,
        currentProgress: Float,
        outgoingOverrideState: T? = null,
        outgoingOverrideKey: Any? = null,
        suppressOutgoing: Boolean = false,
        anchorRect: AnchorCardHostRect? = null,
        titleZoomSource: LibraryTitleZoomSourceHostGeometry? = null,
        titleZoomTarget: LibraryTitleZoomTargetHostGeometry? = null,
        forcedStartProgress: Float? = null,
        forcedInitialVelocity: Float = 0f,
    ): Boolean {
        if (nextKey == activeKey) {
            activeState = nextState
            return false
        }

        val useOverride = outgoingOverrideState != null &&
            outgoingOverrideKey != null &&
            outgoingOverrideKey != nextKey &&
            !isRootSwitch

        val isPotentialReversal = !useOverride && outgoingState != null && outgoingKey == nextKey
        val hasTitleZoom = titleZoomSource != null ||
            (isPotentialReversal && activeTitleZoomSource != null)
        // A mid-flight reversal may resolve no fresh rect (the card left the viewport); in that
        // case the conserved rect from the interrupted leg still selects the anchor mode so the
        // page collapses back into the exact same card instead of snapping to a horizontal Pop.
        val hasAnchor = !hasTitleZoom &&
            (anchorRect != null || (isPotentialReversal && activeAnchorRect != null))
        val nextMode = when {
            isRootSwitch -> NavTransitionMode.ROOT_FADE
            suppressOutgoing -> if (isForward) {
                NavTransitionMode.PUSH
            } else {
                NavTransitionMode.POP
            }
            hasTitleZoom -> if (isForward) {
                NavTransitionMode.LIBRARY_TITLE_EXPAND
            } else {
                NavTransitionMode.LIBRARY_TITLE_COLLAPSE
            }
            hasAnchor -> if (isForward) {
                NavTransitionMode.ANCHOR_EXPAND
            } else {
                NavTransitionMode.ANCHOR_COLLAPSE
            }
            isForward -> NavTransitionMode.PUSH
            else -> NavTransitionMode.POP
        }

        val isExactReversal = !useOverride &&
            outgoingState != null &&
            outgoingKey == nextKey &&
            ((mode == NavTransitionMode.PUSH && nextMode == NavTransitionMode.POP) ||
                (mode == NavTransitionMode.POP && nextMode == NavTransitionMode.PUSH) ||
                (mode == NavTransitionMode.ANCHOR_EXPAND && nextMode == NavTransitionMode.ANCHOR_COLLAPSE) ||
                (mode == NavTransitionMode.ANCHOR_COLLAPSE && nextMode == NavTransitionMode.ANCHOR_EXPAND) ||
                (mode == NavTransitionMode.LIBRARY_TITLE_EXPAND && nextMode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE) ||
                (mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE && nextMode == NavTransitionMode.LIBRARY_TITLE_EXPAND) ||
                (mode == NavTransitionMode.ROOT_FADE && nextMode == NavTransitionMode.ROOT_FADE))

        val prevActiveState = activeState
        val prevActiveKey = activeKey
        val prevAnchorRect = activeAnchorRect
        val prevTitleZoomSource = activeTitleZoomSource
        val prevTitleZoomTarget = activeTitleZoomTarget

        outgoingState = if (useOverride) outgoingOverrideState else prevActiveState
        outgoingKey = if (useOverride) outgoingOverrideKey else prevActiveKey
        activeState = nextState
        activeKey = nextKey
        mode = nextMode
        activeAnchorRect = when {
            isRootSwitch || hasTitleZoom -> null
            // Mid-flight reversal keeps the exact anchor rect captured by the interrupted leg so
            // the card collapses back into the very same source card with zero jump.
            isExactReversal -> anchorRect ?: prevAnchorRect
            else -> anchorRect
        }
        activeTitleZoomSource = when {
            isRootSwitch || !hasTitleZoom -> null
            isExactReversal -> titleZoomSource ?: prevTitleZoomSource
            else -> titleZoomSource
        }
        activeTitleZoomTarget = when {
            isRootSwitch || !hasTitleZoom -> null
            isExactReversal -> titleZoomTarget ?: prevTitleZoomTarget
            else -> titleZoomTarget
        }
        pendingStartProgress = when {
            isExactReversal -> (1f - currentProgress).coerceIn(0f, 1f)
            nextMode == NavTransitionMode.POP && forcedStartProgress != null ->
                forcedStartProgress.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
            else -> 0f
        }
        pendingInitialVelocity = if (
            !isExactReversal &&
            nextMode == NavTransitionMode.POP &&
            forcedStartProgress != null &&
            forcedInitialVelocity.isFinite()
        ) {
            forcedInitialVelocity.coerceAtLeast(0f)
        } else {
            0f
        }
        transitionVersion += 1
        suppressOutgoingVersion = if (useOverride && suppressOutgoing && nextMode == NavTransitionMode.PUSH) {
            transitionVersion
        } else {
            -1
        }
        return true
    }

    /**
     * Completes a transition if [completedVersion] is still the latest transition.
     */
    fun onTransitionFinished(completedVersion: Int) {
        if (transitionVersion == completedVersion) {
            outgoingState = null
            outgoingKey = null
            suppressOutgoingVersion = -1
            activeAnchorRect = null
            activeTitleZoomSource = null
            activeTitleZoomTarget = null
        }
    }

    fun activeLayerZIndex(): Float = when {
        outgoingState == null -> 0f
        mode == NavTransitionMode.ANCHOR_COLLAPSE ||
            mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE ||
            mode == NavTransitionMode.POP -> 0f
        else -> 1f
    }

    fun outgoingLayerZIndex(): Float = when (mode) {
        NavTransitionMode.POP,
        NavTransitionMode.ANCHOR_COLLAPSE,
        NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
        -> 1f
        NavTransitionMode.PUSH,
        NavTransitionMode.ROOT_FADE,
        NavTransitionMode.ANCHOR_EXPAND,
        NavTransitionMode.LIBRARY_TITLE_EXPAND,
        -> 0f
    }
}
