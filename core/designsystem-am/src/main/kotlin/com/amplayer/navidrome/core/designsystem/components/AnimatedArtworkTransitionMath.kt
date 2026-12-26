package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.runtime.Immutable

/**
 * Deterministic visual phase for the static-to-dynamic album artwork handoff state machine.
 */
enum class AnimatedArtworkTransitionPhase(val wireKey: String) {
    IDLE("idle"),
    LOADING("loading"),
    HANDOFF("handoff"),
    PLAYING("playing"),
    PAUSED_FALLBACK("paused_fallback"),
    ERROR("error"),
}

/**
 * Pure immutable state managed by [AnimatedArtworkTransitionMath].
 * Every album/track change increments [requestGeneration] so late callbacks from a skipped
 * album/track can never overwrite the active artwork or palette.
 */
@Immutable
data class AnimatedArtworkTransitionState(
    val requestKey: String? = null,
    val requestGeneration: Long = 0L,
    val phase: AnimatedArtworkTransitionPhase = AnimatedArtworkTransitionPhase.IDLE,
    val hasAsset: Boolean = false,
    val isEligible: Boolean = false,
    val pageTransitionSettled: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val edgeGradientReady: Boolean = false,
    val handoffProgress: Float = 0f,
    val holdLastRenderedFrame: Boolean = false,
) {
    /**
     * Strict Issue #12 handoff entry gate:
     * Even on a hot cache hit, entry stays 100% static until [pageTransitionSettled],
     * [firstFrameRendered] (strictly from `onRenderedFirstFrame`), and [edgeGradientReady] are all true.
     */
    val canStartHandoff: Boolean
        get() = hasAsset &&
            isEligible &&
            pageTransitionSettled &&
            firstFrameRendered &&
            edgeGradientReady

    /** Target normalized progress (`0f` = pure static cover, `1f` = full-bleed animated cover). */
    val targetHandoffProgress: Float
        get() = when (phase) {
            AnimatedArtworkTransitionPhase.HANDOFF,
            AnimatedArtworkTransitionPhase.PLAYING,
            -> 1f
            else -> 0f
        }
}

/**
 * Single-pass synchronized visual channels derived from one continuous progress value `t ∈ [0, 1]`.
 *
 * Guarantees zero two-step pop (viewport, static card corner/border/shadow dissolution, background
 * melt gradient, and ink polarity all move in exact lockstep) and protects the static cover
 * underneath until the animated layer reaches full coverage (`t >= 0.999f`).
 */
@Immutable
data class AnimatedArtworkHandoffSnapshot(
    val progress: Float,
    val viewportExpandProgress: Float,
    val staticCardCornerFactor: Float,
    val staticCardChromeAlpha: Float,
    val staticArtworkAlpha: Float,
    val dynamicArtworkAlpha: Float,
    val backgroundBlendProgress: Float,
    val inkPolarityBlendProgress: Float,
    val shouldRenderDynamicLayer: Boolean,
    val shouldKeepStaticProtectionLayer: Boolean,
)

/**
 * Pure-Kotlin state reducer and continuous handoff math for Apple Music-style animated album
 * artwork (0 Media3 dependencies, 100% deterministic in JVM unit tests).
 */
object AnimatedArtworkTransitionMath {
    const val HANDOFF_FORWARD_DURATION_MS: Int = 380
    const val HANDOFF_ROLLBACK_DURATION_MS: Int = 260
    const val COMPLETE_THRESHOLD: Float = 0.999f
    const val VISIBLE_THRESHOLD: Float = 0.002f

    /** Starts a fresh artwork request (album switch / track skip), bumping [requestGeneration]. */
    fun beginRequest(
        previous: AnimatedArtworkTransitionState,
        requestKey: String?,
        isEligible: Boolean,
        pageTransitionSettled: Boolean,
    ): AnimatedArtworkTransitionState {
        val nextGen = previous.requestGeneration + 1L
        if (requestKey.isNullOrBlank()) {
            return AnimatedArtworkTransitionState(
                requestKey = null,
                requestGeneration = nextGen,
                phase = AnimatedArtworkTransitionPhase.IDLE,
                isEligible = isEligible,
                pageTransitionSettled = pageTransitionSettled,
            )
        }
        return AnimatedArtworkTransitionState(
            requestKey = requestKey,
            requestGeneration = nextGen,
            phase = if (isEligible) AnimatedArtworkTransitionPhase.LOADING else AnimatedArtworkTransitionPhase.IDLE,
            hasAsset = false,
            isEligible = isEligible,
            pageTransitionSettled = pageTransitionSettled,
            firstFrameRendered = false,
            edgeGradientReady = false,
            handoffProgress = 0f,
            holdLastRenderedFrame = false,
        )
    }

    /** Records whether an animated asset exists for [generation]; stale generations are ignored. */
    fun onAssetResolved(
        state: AnimatedArtworkTransitionState,
        generation: Long,
        hasAsset: Boolean,
    ): AnimatedArtworkTransitionState {
        if (generation != state.requestGeneration) return state
        if (!hasAsset) {
            return state.copy(
                hasAsset = false,
                firstFrameRendered = false,
                phase = AnimatedArtworkTransitionPhase.IDLE,
                handoffProgress = 0f,
                holdLastRenderedFrame = false,
            )
        }
        val updated = state.copy(hasAsset = true)
        return reconcilePhase(updated)
    }

    /** Updates page entry transition completion (`AlbumZoom` / `MiniPlayerMorph` settled). */
    fun onPageTransitionSettled(
        state: AnimatedArtworkTransitionState,
        settled: Boolean,
    ): AnimatedArtworkTransitionState {
        val updated = state.copy(pageTransitionSettled = settled)
        if (!settled && (updated.phase == AnimatedArtworkTransitionPhase.HANDOFF || updated.phase == AnimatedArtworkTransitionPhase.PLAYING)) {
            return updated.copy(
                phase = AnimatedArtworkTransitionPhase.PAUSED_FALLBACK,
                holdLastRenderedFrame = updated.handoffProgress > VISIBLE_THRESHOLD,
            )
        }
        return reconcilePhase(updated)
    }

    /** Marks first video frame rendered from `Player.Listener.onRenderedFirstFrame()`. */
    fun onFirstFrameRendered(
        state: AnimatedArtworkTransitionState,
        generation: Long,
        rendered: Boolean,
    ): AnimatedArtworkTransitionState {
        if (generation != state.requestGeneration) return state
        val updated = state.copy(firstFrameRendered = rendered)
        return reconcilePhase(updated)
    }

    /** Marks seam-aware edge gradient calculation ready for [generation]. */
    fun onEdgeGradientReady(
        state: AnimatedArtworkTransitionState,
        generation: Long,
        ready: Boolean,
    ): AnimatedArtworkTransitionState {
        if (generation != state.requestGeneration) return state
        val updated = state.copy(edgeGradientReady = ready)
        return reconcilePhase(updated)
    }

    /** Updates runtime power/accessibility/playback eligibility (pause, lyrics/queue, background, reduce motion). */
    fun onEligibilityChanged(
        state: AnimatedArtworkTransitionState,
        isEligible: Boolean,
    ): AnimatedArtworkTransitionState {
        if (state.isEligible == isEligible) return state
        if (!isEligible) {
            val wasActive = state.handoffProgress > VISIBLE_THRESHOLD ||
                state.phase == AnimatedArtworkTransitionPhase.HANDOFF ||
                state.phase == AnimatedArtworkTransitionPhase.PLAYING
            return state.copy(
                isEligible = false,
                firstFrameRendered = false,
                phase = if (wasActive) {
                    AnimatedArtworkTransitionPhase.PAUSED_FALLBACK
                } else {
                    AnimatedArtworkTransitionPhase.IDLE
                },
                holdLastRenderedFrame = state.handoffProgress > VISIBLE_THRESHOLD,
            )
        }
        val updated = state.copy(
            isEligible = true,
            phase = if (state.hasAsset) AnimatedArtworkTransitionPhase.LOADING else AnimatedArtworkTransitionPhase.IDLE,
        )
        return reconcilePhase(updated)
    }

    /** Records a decode or resolution error for [generation], triggering smooth rollback from current `t`. */
    fun onError(
        state: AnimatedArtworkTransitionState,
        generation: Long,
    ): AnimatedArtworkTransitionState {
        if (generation != state.requestGeneration) return state
        return state.copy(
            firstFrameRendered = false,
            phase = AnimatedArtworkTransitionPhase.ERROR,
            holdLastRenderedFrame = state.handoffProgress > VISIBLE_THRESHOLD,
        )
    }

    /** Advances animated progress [progress] in `[0f, 1f]` and promotes `HANDOFF -> PLAYING` at `1f`. */
    fun onProgressUpdated(
        state: AnimatedArtworkTransitionState,
        progress: Float,
    ): AnimatedArtworkTransitionState {
        val clamped = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val nextPhase = when {
            state.phase == AnimatedArtworkTransitionPhase.HANDOFF && clamped >= COMPLETE_THRESHOLD ->
                AnimatedArtworkTransitionPhase.PLAYING
            state.phase == AnimatedArtworkTransitionPhase.PAUSED_FALLBACK && clamped <= VISIBLE_THRESHOLD ->
                AnimatedArtworkTransitionPhase.PAUSED_FALLBACK
            else -> state.phase
        }
        val holdLast = state.holdLastRenderedFrame && clamped > VISIBLE_THRESHOLD &&
            (nextPhase == AnimatedArtworkTransitionPhase.PAUSED_FALLBACK || nextPhase == AnimatedArtworkTransitionPhase.ERROR)
        return state.copy(
            phase = nextPhase,
            handoffProgress = clamped,
            holdLastRenderedFrame = holdLast,
        )
    }

    /** Evaluates all synchronized render channels for a single continuous handoff progress [rawProgress]. */
    fun evaluateHandoff(rawProgress: Float): AnimatedArtworkHandoffSnapshot {
        val t = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
        val eased = smoothstep(t)
        val chromeAlpha = (1f - smoothstep((t * 1.15f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        val staticArtAlpha = if (t >= COMPLETE_THRESHOLD) {
            0f
        } else {
            (1f - smoothstep(((t - 0.15f) / 0.85f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        }
        val dynamicArtAlpha = smoothstep((t / 0.72f).coerceIn(0f, 1f))
        return AnimatedArtworkHandoffSnapshot(
            progress = t,
            viewportExpandProgress = eased,
            staticCardCornerFactor = (1f - eased).coerceIn(0f, 1f),
            staticCardChromeAlpha = chromeAlpha,
            staticArtworkAlpha = staticArtAlpha,
            dynamicArtworkAlpha = dynamicArtAlpha,
            backgroundBlendProgress = eased,
            inkPolarityBlendProgress = eased,
            shouldRenderDynamicLayer = t > VISIBLE_THRESHOLD,
            shouldKeepStaticProtectionLayer = t < COMPLETE_THRESHOLD,
        )
    }

    fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun reconcilePhase(state: AnimatedArtworkTransitionState): AnimatedArtworkTransitionState {
        if (state.phase == AnimatedArtworkTransitionPhase.ERROR) return state
        if (!state.isEligible || !state.hasAsset) {
            return state.copy(
                phase = if (state.handoffProgress > VISIBLE_THRESHOLD) {
                    AnimatedArtworkTransitionPhase.PAUSED_FALLBACK
                } else {
                    AnimatedArtworkTransitionPhase.IDLE
                },
            )
        }
        return if (state.canStartHandoff) {
            val next = if (state.handoffProgress >= COMPLETE_THRESHOLD) {
                AnimatedArtworkTransitionPhase.PLAYING
            } else {
                AnimatedArtworkTransitionPhase.HANDOFF
            }
            state.copy(phase = next, holdLastRenderedFrame = false)
        } else {
            state.copy(phase = AnimatedArtworkTransitionPhase.LOADING)
        }
    }
}
