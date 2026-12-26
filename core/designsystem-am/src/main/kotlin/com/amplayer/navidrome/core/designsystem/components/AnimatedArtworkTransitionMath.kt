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
     * Cold handoff entry gate: entry stays static until [pageTransitionSettled],
     * [firstFrameRendered] (`onRenderedFirstFrame`), and [edgeGradientReady] are all true.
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
    const val HANDOFF_FORWARD_DURATION_MS: Int = 520
    const val HANDOFF_ROLLBACK_DURATION_MS: Int = 360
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
            requestKey = requestKey, requestGeneration = nextGen,
            phase = if (isEligible) AnimatedArtworkTransitionPhase.LOADING else AnimatedArtworkTransitionPhase.IDLE,
            isEligible = isEligible, pageTransitionSettled = pageTransitionSettled,
        )
    }

    /** Starts a Frame-0 cached artwork request directly at full-bleed (`handoffProgress = 1f`). */
    fun beginCachedRequest(
        previous: AnimatedArtworkTransitionState,
        requestKey: String,
        isEligible: Boolean,
        pageTransitionSettled: Boolean,
    ): AnimatedArtworkTransitionState = AnimatedArtworkTransitionState(
        requestKey = requestKey, requestGeneration = previous.requestGeneration + 1L,
        phase = AnimatedArtworkTransitionPhase.PLAYING, hasAsset = true, isEligible = isEligible,
        pageTransitionSettled = pageTransitionSettled, firstFrameRendered = true, edgeGradientReady = true,
        handoffProgress = 1f, holdLastRenderedFrame = !isEligible,
    )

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

    /**
     * Updates page entry transition completion (`AlbumZoom` / `MiniPlayerMorph` settled).
     * When [preserveActivePlayback] is true (e.g. interactive drag-to-dismiss or closing on an
     * already-playing Album Detail), transitioning back to unsettled holds active playback/handoff
     * state instead of snapping or rolling back to the static cover.
     */
    fun onPageTransitionSettled(
        state: AnimatedArtworkTransitionState,
        settled: Boolean,
        preserveActivePlayback: Boolean = false,
    ): AnimatedArtworkTransitionState {
        val updated = state.copy(pageTransitionSettled = settled)
        val isActivePlayback = updated.phase == AnimatedArtworkTransitionPhase.HANDOFF ||
            updated.phase == AnimatedArtworkTransitionPhase.PLAYING ||
            updated.handoffProgress > VISIBLE_THRESHOLD
        if (!settled && isActivePlayback) {
            return if (preserveActivePlayback) {
                updated
            } else {
                updated.copy(
                    phase = AnimatedArtworkTransitionPhase.PAUSED_FALLBACK,
                    holdLastRenderedFrame = updated.handoffProgress > VISIBLE_THRESHOLD,
                )
            }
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

    /**
     * Updates runtime power/accessibility/playback eligibility (pause, lyrics/queue, background,
     * reduce motion, or temporary overlay occlusion).
     * When [preserveVisualState] is true (e.g. Album Detail occluded by Now Playing / modal sheet
     * or exiting), the decoder pauses cleanly while preserving [firstFrameRendered], [phase], and
     * `targetHandoffProgress` so returning does not flash back to the static card.
     */
    fun onEligibilityChanged(
        state: AnimatedArtworkTransitionState,
        isEligible: Boolean,
        preserveVisualState: Boolean = false,
    ): AnimatedArtworkTransitionState {
        if (!isEligible) {
            val wasActive = state.handoffProgress > VISIBLE_THRESHOLD ||
                state.phase == AnimatedArtworkTransitionPhase.HANDOFF ||
                state.phase == AnimatedArtworkTransitionPhase.PLAYING
            if (preserveVisualState && wasActive) {
                return if (!state.isEligible && state.holdLastRenderedFrame) {
                    state
                } else {
                    state.copy(
                        isEligible = false,
                        holdLastRenderedFrame = true,
                    )
                }
            }
            if (!state.isEligible && !wasActive) return state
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
        if (state.isEligible) return state
        val wasPreservedActive = state.hasAsset &&
            (state.phase == AnimatedArtworkTransitionPhase.PLAYING ||
                state.phase == AnimatedArtworkTransitionPhase.HANDOFF)
        if (wasPreservedActive && !state.pageTransitionSettled && preserveVisualState) {
            return state.copy(
                isEligible = true,
                holdLastRenderedFrame = false,
            )
        }
        val updated = state.copy(
            isEligible = true,
            phase = if (wasPreservedActive) {
                state.phase
            } else if (state.hasAsset) {
                AnimatedArtworkTransitionPhase.LOADING
            } else {
                AnimatedArtworkTransitionPhase.IDLE
            },
        )
        return reconcilePhase(updated)
    }

    /** Restores a paused cached/resolved asset to full-bleed held visual state (`1f`) without decoding. */
    fun restoreHeldVisualState(state: AnimatedArtworkTransitionState, isEligible: Boolean = false): AnimatedArtworkTransitionState {
        if (!state.hasAsset || state.phase == AnimatedArtworkTransitionPhase.ERROR) return state
        return state.copy(
            isEligible = isEligible, phase = AnimatedArtworkTransitionPhase.PLAYING,
            firstFrameRendered = true, edgeGradientReady = true, handoffProgress = 1f, holdLastRenderedFrame = !isEligible,
        )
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
            (nextPhase == AnimatedArtworkTransitionPhase.PAUSED_FALLBACK ||
                nextPhase == AnimatedArtworkTransitionPhase.ERROR ||
                !state.isEligible)
        return state.copy(
            phase = nextPhase,
            handoffProgress = clamped,
            holdLastRenderedFrame = holdLast,
        )
    }

    /**
     * Evaluates all synchronized render channels for a single linear handoff progress [rawProgress].
     * Callers drive [rawProgress] with `LinearEasing` so this function is the single easing source.
     */
    fun evaluateHandoff(rawProgress: Float): AnimatedArtworkHandoffSnapshot {
        val t = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
        val eased = smoothstep(t)
        val chromeAlpha = (1f - smoothstep((t / 0.42f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        val staticArtAlpha = if (t >= COMPLETE_THRESHOLD) {
            0f
        } else {
            (1f - smoothstep((t / 0.52f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        }
        val dynamicArtAlpha = smoothstep((t / 0.78f).coerceIn(0f, 1f))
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

    /**
     * Multiplier for `AlbumZoomTransitionHost` Layer C's static shared cover + drop shadow when
     * dismissing an album with active dynamic artwork:
     * - During `DRAGGING` / `CANCELING`, suppresses the static square cover (`0f` at full dynamic
     *   blend) so Layer B's live full-bleed dynamic card drags cleanly without static stamping.
     * - During `CLOSING`, fades Layer C in smoothly as `zoomProgress` collapses from `0.84 -> 0.42`.
     */
    fun computeDynamicDismissSharedCoverAlpha(
        zoomProgress: Float,
        dynamicBlend: Float,
        isDraggingOrCanceling: Boolean,
        isClosing: Boolean,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        if (blend <= VISIBLE_THRESHOLD) return 1f
        val p = if (zoomProgress.isFinite()) zoomProgress.coerceIn(0f, 1f) else 0f
        if (isDraggingOrCanceling) {
            return (1f - smoothstep(blend)).coerceIn(0f, 1f)
        }
        if (isClosing) {
            val revealT = smoothstep(((0.84f - p) / 0.42f).coerceIn(0f, 1f))
            return (1f - blend * (1f - revealT)).coerceIn(0f, 1f)
        }
        return 1f
    }

    /**
     * Opacity of the captured dynamic video frame over the static source cover inside Layer C's
     * shrinking tile during `CLOSING` (`1f` near top of collapse, crossfading to `0f` by landing).
     */
    fun computeDynamicFrameToStaticCrossfade(
        zoomProgress: Float,
        dynamicBlend: Float,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        if (blend <= VISIBLE_THRESHOLD) return 0f
        val p = if (zoomProgress.isFinite()) zoomProgress.coerceIn(0f, 1f) else 0f
        return (smoothstep(((p - 0.18f) / 0.50f).coerceIn(0f, 1f)) * blend).coerceIn(0f, 1f)
    }

    /**
     * Final melt backdrop opacity (`[0f, 1f]`) for portrait Now Playing sub-view transitions.
     * Dissolves smoothly to `0f` across `detailProgress in [0.00f, 0.62f]` in lockstep with
     * `FluidArtworkBackground.darkenBoost`, and evaluates to `0f` when [dynamicBlend] is inactive.
     */
    fun computeNowPlayingSubViewMeltAlpha(
        detailProgress: Float,
        dynamicBlend: Float,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        if (blend <= VISIBLE_THRESHOLD) return 0f
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        val fadeT = smoothstep((p / 0.62f).coerceIn(0f, 1f))
        return (smoothstep(blend) * (1f - fadeT)).coerceIn(0f, 1f)
    }

    /**
     * Opacity (`[0f, 1f]`) of the captured dynamic video frame layered over the static cover
     * during portrait Now Playing sub-view morphs (`1f` near Controls, crossfading to `0f` across
     * `detailProgress in [0.12f, 0.72f]` so the compact header thumbnail lands purely static).
     */
    fun computeNowPlayingSubViewFrameAlpha(
        detailProgress: Float,
        dynamicBlend: Float,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        if (blend <= VISIBLE_THRESHOLD) return 0f
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        val crossfadeT = smoothstep(((p - 0.12f) / 0.60f).coerceIn(0f, 1f))
        return (smoothstep(blend) * (1f - crossfadeT)).coerceIn(0f, 1f)
    }

    /**
     * Strength (`[0f, 1f]`) of the bottom edge feather mask on the flying Now Playing dynamic
     * cover (`1f` at full-bleed Controls parity, clearing smoothly across `detailProgress in
     * [0.00f, 0.32f]` so the shrinking card gains a crisp bottom edge well before landing).
     */
    fun computeNowPlayingSubViewFeatherStrength(
        detailProgress: Float,
        dynamicBlend: Float,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        if (blend <= VISIBLE_THRESHOLD) return 0f
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        val clearT = smoothstep((p / 0.32f).coerceIn(0f, 1f))
        return (smoothstep(blend) * (1f - clearT)).coerceIn(0f, 1f)
    }

    /**
     * Dynamic corner radius in dp for the portrait Now Playing sub-view morph cover: interpolates
     * `0dp -> compactCornerDp` when full-bleed dynamic artwork is active, and reduces to linear
     * `staticHeroCornerDp -> compactCornerDp` when [dynamicBlend] is `0f`.
     */
    fun computeNowPlayingSubViewDynamicCornerDp(
        detailProgress: Float,
        dynamicBlend: Float,
        staticHeroCornerDp: Float = 12f,
        compactCornerDp: Float = 8f,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        val startCorner = staticHeroCornerDp * (1f - smoothstep(blend))
        val t = if (blend > VISIBLE_THRESHOLD) smoothstep(p) else p
        return (startCorner + (compactCornerDp - startCorner) * t).coerceAtLeast(0f)
    }

    /**
     * White hairline border alpha (`[0f, 1f]`) for the portrait Now Playing sub-view morph cover:
     * interpolates `0f -> compactBorderAlpha` when full-bleed dynamic artwork is active, and
     * reduces to linear `staticHeroBorderAlpha -> compactBorderAlpha` when [dynamicBlend] is `0f`.
     */
    fun computeNowPlayingSubViewDynamicBorderAlpha(
        detailProgress: Float,
        dynamicBlend: Float,
        staticHeroBorderAlpha: Float = 0.10f,
        compactBorderAlpha: Float = 0.14f,
    ): Float {
        val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
        val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
        val startAlpha = staticHeroBorderAlpha * (1f - smoothstep(blend))
        val t = if (blend > VISIBLE_THRESHOLD) smoothstep(p) else p
        return (startAlpha + (compactBorderAlpha - startAlpha) * t).coerceIn(0f, 1f)
    }

    fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun reconcilePhase(state: AnimatedArtworkTransitionState): AnimatedArtworkTransitionState {
        if (state.phase == AnimatedArtworkTransitionPhase.ERROR) return state
        val isActiveVisualPhase = state.phase == AnimatedArtworkTransitionPhase.PLAYING ||
            state.phase == AnimatedArtworkTransitionPhase.HANDOFF
        if (!state.isEligible) {
            if (state.hasAsset && state.holdLastRenderedFrame && isActiveVisualPhase) {
                return state
            }
            return state.copy(
                phase = if (state.handoffProgress > VISIBLE_THRESHOLD) {
                    AnimatedArtworkTransitionPhase.PAUSED_FALLBACK
                } else {
                    AnimatedArtworkTransitionPhase.IDLE
                },
            )
        }
        if (!state.hasAsset) {
            return state.copy(
                phase = if (state.handoffProgress > VISIBLE_THRESHOLD) {
                    AnimatedArtworkTransitionPhase.PAUSED_FALLBACK
                } else {
                    AnimatedArtworkTransitionPhase.IDLE
                },
            )
        }
        val preservedActiveDuringTransition = !state.pageTransitionSettled &&
            isActiveVisualPhase &&
            state.firstFrameRendered &&
            state.edgeGradientReady
        return if (state.canStartHandoff || preservedActiveDuringTransition) {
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
