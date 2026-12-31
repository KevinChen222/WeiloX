package com.amplayer.navidrome.ui.artwork

import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy

/**
 * Semantic role of the static frame rendered while hardware video decoding is stopped or settling:
 * - [FIRST_FRAME]: Persistent `t ≈ 0ms` poster from `AnimatedArtworkWarmCache`, used for all fresh
 *   entries and returns to fullscreen (`AlbumDetail` open, `MiniPlayer -> NowPlaying` expand,
 *   `Lyrics/Queue -> Controls`, and album/track switches).
 * - [PAUSED_CURRENT_FRAME]: Transient exact-moment frame captured when leaving or interrupting
 *   fullscreen (`Controls -> Lyrics/Queue`, pull-down/drag/close, drag-cancel rebound, audio pause,
 *   or Now Playing occlusion over Album Detail).
 */
enum class AnimatedArtworkDisplayFrameRole {
    FIRST_FRAME,
    PAUSED_CURRENT_FRAME,
}

/**
 * Decoder start behavior once the surface settles and decoding becomes eligible:
 * - [RESTART_FROM_ZERO]: Explicitly `seekTo(0L)` and hold [AnimatedArtworkDisplayFrameRole.FIRST_FRAME]
 *   until frame 0 commits to `SurfaceTexture`, then dissolve smoothly (~100ms).
 * - [RESUME_IN_PLACE]: Resume decoding from the current paused timestamp without seeking to `0L`,
 *   holding [AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME] until the next frame commits (~90ms).
 */
enum class AnimatedArtworkPlayStartMode {
    RESTART_FROM_ZERO,
    RESUME_IN_PLACE,
}

/**
 * Semantic origin of the current visual transition or playback recovery session.
 */
enum class AnimatedArtworkEntryOrigin {
    /** Fresh album open, MiniPlayer expand (`!wasDragCancel`), or album/track change. */
    FRESH_ENTRY,

    /** Returning from portrait Lyrics / Queue sub-view back to full-screen Now Playing Controls. */
    SUBVIEW_RETURN,

    /** Interactive pull-down / 2D drag or predictive-back gesture that canceled back to fullscreen. */
    DRAG_CANCEL,

    /** Audio pause -> resume in place without leaving full-screen Now Playing Controls. */
    AUDIO_PAUSE_RESUME,

    /** Album Detail uncovered after Now Playing collapsed without leaving Album Detail. */
    OCCLUSION_RECOVERY,

    /** Actively leaving or interrupting fullscreen (opening Lyrics/Queue, collapsing, or closing). */
    EXITING_OR_INTERRUPTED,
}

/**
 * Snapshot of all lifecycle, transition, interaction, and playback gates governing animated artwork
 * decoding and static-frame selection for a single foreground surface (`ALBUM` or `PLAYER`).
 */
data class AnimatedArtworkPlaybackGateInput(
    val owner: AnimatedArtworkOwner,
    val featureEnabled: Boolean = true,
    val reduceMotionEnabled: Boolean = false,
    val isAppForeground: Boolean = true,
    val isScreenInteractive: Boolean = true,
    val isVisible: Boolean = true,
    val hasPlayableAsset: Boolean = true,
    val isOccludedByNowPlaying: Boolean = false,
    val isWifiOnlyBlocked: Boolean = false,
    val pageTransitionSettled: Boolean,
    val isDragging: Boolean = false,
    val isExiting: Boolean = false,
    val isSubViewBlocking: Boolean = false,
    val requiresAudioPlaying: Boolean = (owner == AnimatedArtworkOwner.PLAYER),
    val isAudioPlaying: Boolean = true,
    val entryOrigin: AnimatedArtworkEntryOrigin = AnimatedArtworkEntryOrigin.FRESH_ENTRY,
)

/**
 * Deterministic gate result produced by [evaluatePlaybackGate].
 * Guarantees `shouldDecodeNow == true` strictly in settled, non-dragging, non-exiting, unblocked
 * fullscreen state (`activeDecoders == 0` throughout every scaling/dragging/sub-view flight).
 */
data class AnimatedArtworkPlaybackGateDecision(
    val shouldDecodeNow: Boolean,
    val pauseReason: String?,
    val playStartMode: AnimatedArtworkPlayStartMode,
    val displayFrameRole: AnimatedArtworkDisplayFrameRole,
) {
    /** True when the decoder must `seekTo(0L)` before revealing live video on settle. */
    val restartFromBeginning: Boolean
        get() = playStartMode == AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO
}

/**
 * Pure-Kotlin (0 Android/Compose dependencies) playback gate, frame-role policy, and frozen-to-live
 * dissolve math shared across Album Detail and Now Playing animated artwork layers.
 */
object AnimatedArtworkPlaybackGate {
    /** Standard pause reason emitted during any scaling / morphing / rebound / exit flight. */
    const val REASON_TRANSITION_SCALING: String = "transition_scaling"

    /** Standard pause reason emitted during interactive pull-down / 2D drag / predictive-back gestures. */
    const val REASON_TRANSITION_DRAGGING: String = "transition_dragging"

    /** Smooth frozen -> live dissolve duration (ms) after a `seekTo(0L)` restart from frame 0. */
    const val RESTART_FROZEN_DISSOLVE_DURATION_MS: Int = 100

    /** Smooth frozen -> live dissolve duration (ms) after an in-place resume from pause/drag-cancel. */
    const val RESUME_FROZEN_DISSOLVE_DURATION_MS: Int = 90

    /** Visibility threshold below which the dissolving frozen-frame overlay can unmount cleanly. */
    const val FROZEN_DISSOLVE_VISIBLE_EPSILON: Float = 0.002f

    /** Maximum playback timestamp (ms) eligible to be persisted as a verified frame-0 poster. */
    const val TRUE_FIRST_FRAME_POSITION_TOLERANCE_MS: Long = 500L

    /**
     * Evaluates whether hardware decoding is permitted right now, which pause reason applies when
     * blocked, and which static frame role + start mode govern the transition.
     */
    fun evaluatePlaybackGate(input: AnimatedArtworkPlaybackGateInput): AnimatedArtworkPlaybackGateDecision {
        val pauseReason: String? = when {
            !input.featureEnabled -> AnimatedArtworkVideoPoolPolicy.REASON_SETTING_DISABLED
            input.reduceMotionEnabled -> AnimatedArtworkVideoPoolPolicy.REASON_REDUCE_MOTION
            !input.isAppForeground || !input.isScreenInteractive -> {
                AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF
            }
            input.owner == AnimatedArtworkOwner.NONE -> AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER
            input.owner == AnimatedArtworkOwner.ALBUM && input.isOccludedByNowPlaying -> {
                AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING
            }
            !input.isVisible -> AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER
            input.isSubViewBlocking -> AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE
            !input.hasPlayableAsset -> AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET
            input.isDragging -> REASON_TRANSITION_DRAGGING
            input.isExiting || !input.pageTransitionSettled -> REASON_TRANSITION_SCALING
            input.requiresAudioPlaying && !input.isAudioPlaying -> AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED
            input.isWifiOnlyBlocked -> AnimatedArtworkVideoPoolPolicy.REASON_WIFI_ONLY_BLOCKED
            else -> null
        }

        val forcePausedCurrentFrame = input.isExiting ||
            input.isSubViewBlocking ||
            (input.owner == AnimatedArtworkOwner.ALBUM && input.isOccludedByNowPlaying)

        val (playStartMode, displayFrameRole) = if (forcePausedCurrentFrame) {
            AnimatedArtworkPlayStartMode.RESUME_IN_PLACE to AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME
        } else {
            when (input.entryOrigin) {
                AnimatedArtworkEntryOrigin.FRESH_ENTRY,
                AnimatedArtworkEntryOrigin.SUBVIEW_RETURN,
                -> AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO to AnimatedArtworkDisplayFrameRole.FIRST_FRAME

                AnimatedArtworkEntryOrigin.DRAG_CANCEL,
                AnimatedArtworkEntryOrigin.AUDIO_PAUSE_RESUME,
                AnimatedArtworkEntryOrigin.OCCLUSION_RECOVERY,
                AnimatedArtworkEntryOrigin.EXITING_OR_INTERRUPTED,
                -> AnimatedArtworkPlayStartMode.RESUME_IN_PLACE to AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME
            }
        }

        return AnimatedArtworkPlaybackGateDecision(
            shouldDecodeNow = pauseReason == null,
            pauseReason = pauseReason,
            playStartMode = playStartMode,
            displayFrameRole = displayFrameRole,
        )
    }

    /**
     * Computes the frozen-frame overlay alpha during frozen -> live `TextureView` cross-dissolve.
     * Keeps combined opacity at 100% over the opaque live `TextureView` underneath with zero dip.
     */
    fun computeFrozenToLiveOverlayAlpha(
        shouldShowFrozenFrame: Boolean,
        dissolveProgress: Float,
        dynamicArtworkAlpha: Float,
        isHidden: Boolean = false,
    ): Float {
        if (isHidden) return 0f
        val baseAlpha = if (dynamicArtworkAlpha.isFinite()) dynamicArtworkAlpha.coerceIn(0f, 1f) else 0f
        val dissolve = when {
            shouldShowFrozenFrame -> 1f
            dissolveProgress.isFinite() -> dissolveProgress.coerceIn(0f, 1f)
            else -> 0f
        }
        return (baseAlpha * dissolve).coerceIn(0f, 1f)
    }

    /**
     * Decides whether a single bounded `TextureView` readback (`384px`) should capture the exact
     * current paused frame on freeze (entering Lyrics/Queue, pull-down/drag/close, audio pause,
     * Now Playing occlusion, or unexpected decoder loss).
     *
     * Never captures when the dynamic layer is not rendered, hidden/off-screen, when no live
     * decoder frame was active (e.g. mid-entry scaling with `activeDecoders == 0`), or when a
     * fresh paused frame for the current stopped position is already retained.
     */
    fun shouldCaptureCurrentFrameOnFreeze(
        shouldRenderDynamicLayer: Boolean,
        isLayerHiddenOrOffScreen: Boolean = false,
        isDecoderLiveOrJustPaused: Boolean,
        enteringFreezeTransition: Boolean,
        justLostLiveDecoder: Boolean = false,
        hasFreshPausedFrame: Boolean = false,
    ): Boolean {
        if (!shouldRenderDynamicLayer || isLayerHiddenOrOffScreen) return false
        if (!isDecoderLiveOrJustPaused) return false
        if (enteringFreezeTransition) return !hasFreshPausedFrame
        return justLostLiveDecoder && !hasFreshPausedFrame
    }

    /** Returns the recommended frozen -> live dissolve duration for [playStartMode]. */
    fun dissolveDurationMs(playStartMode: AnimatedArtworkPlayStartMode): Int = when (playStartMode) {
        AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO -> RESTART_FROZEN_DISSOLVE_DURATION_MS
        AnimatedArtworkPlayStartMode.RESUME_IN_PLACE -> RESUME_FROZEN_DISSOLVE_DURATION_MS
    }

    /**
     * Returns true strictly when a live frame capture occurred at the beginning of a fresh/restarted
     * playback session (`t ∈ [0, 500ms]`), authorizing persistence as a verified frame-0 poster.
     */
    fun isTrueFirstFrameCaptureEligible(
        playStartMode: AnimatedArtworkPlayStartMode,
        currentPositionMs: Long,
        isDecoderFirstFrameLive: Boolean,
    ): Boolean = isDecoderFirstFrameLive &&
        playStartMode == AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO &&
        currentPositionMs in 0L..TRUE_FIRST_FRAME_POSITION_TOLERANCE_MS

    /**
     * Pure state reducer tracking [AnimatedArtworkEntryOrigin] for Album Detail across zoom open,
     * drag/cancel rebound, close, and Now Playing occlusion recovery.
     */
    fun reduceAlbumDetailEntryOrigin(
        previous: AnimatedArtworkEntryOrigin,
        isOpening: Boolean,
        isDraggingOrCanceling: Boolean,
        isClosing: Boolean,
        isOccludedByNowPlaying: Boolean,
        isSettled: Boolean,
    ): AnimatedArtworkEntryOrigin = when {
        isClosing -> AnimatedArtworkEntryOrigin.EXITING_OR_INTERRUPTED
        isOpening -> AnimatedArtworkEntryOrigin.FRESH_ENTRY
        isDraggingOrCanceling -> AnimatedArtworkEntryOrigin.DRAG_CANCEL
        isOccludedByNowPlaying -> AnimatedArtworkEntryOrigin.OCCLUSION_RECOVERY
        isSettled -> previous
        else -> previous
    }

    /**
     * Pure state reducer tracking [AnimatedArtworkEntryOrigin] for full-screen Now Playing across
     * MiniPlayer expand, pull-down drag/cancel/collapse, Lyrics/Queue round-trip, and audio pause.
     */
    fun reduceNowPlayingEntryOrigin(
        previous: AnimatedArtworkEntryOrigin,
        isExpanded: Boolean,
        isMorphSettled: Boolean,
        isDraggingFromExpanded: Boolean,
        isExiting: Boolean,
        lastExpandOriginWasDragCancel: Boolean,
        isSubViewBlocking: Boolean,
        wasSubViewBlocking: Boolean,
        isSubViewMorphingToControls: Boolean,
        isAudioPlaying: Boolean,
        wasAudioPlaying: Boolean,
    ): AnimatedArtworkEntryOrigin = when {
        !isExpanded -> AnimatedArtworkEntryOrigin.FRESH_ENTRY
        isExiting -> AnimatedArtworkEntryOrigin.EXITING_OR_INTERRUPTED
        isSubViewBlocking -> AnimatedArtworkEntryOrigin.EXITING_OR_INTERRUPTED
        wasSubViewBlocking || isSubViewMorphingToControls -> AnimatedArtworkEntryOrigin.SUBVIEW_RETURN
        isDraggingFromExpanded -> AnimatedArtworkEntryOrigin.DRAG_CANCEL
        !isMorphSettled -> {
            if (lastExpandOriginWasDragCancel) AnimatedArtworkEntryOrigin.DRAG_CANCEL
            else AnimatedArtworkEntryOrigin.FRESH_ENTRY
        }
        wasAudioPlaying && !isAudioPlaying -> AnimatedArtworkEntryOrigin.AUDIO_PAUSE_RESUME
        else -> previous
    }
}

/** Top-level entry point delegating to [AnimatedArtworkPlaybackGate.evaluatePlaybackGate]. */
fun evaluatePlaybackGate(input: AnimatedArtworkPlaybackGateInput): AnimatedArtworkPlaybackGateDecision =
    AnimatedArtworkPlaybackGate.evaluatePlaybackGate(input)

/** Top-level entry point delegating to [AnimatedArtworkPlaybackGate.shouldCaptureCurrentFrameOnFreeze]. */
fun shouldCaptureCurrentFrameOnFreeze(
    shouldRenderDynamicLayer: Boolean,
    isLayerHiddenOrOffScreen: Boolean = false,
    isDecoderLiveOrJustPaused: Boolean,
    enteringFreezeTransition: Boolean,
    justLostLiveDecoder: Boolean = false,
    hasFreshPausedFrame: Boolean = false,
): Boolean = AnimatedArtworkPlaybackGate.shouldCaptureCurrentFrameOnFreeze(
    shouldRenderDynamicLayer = shouldRenderDynamicLayer,
    isLayerHiddenOrOffScreen = isLayerHiddenOrOffScreen,
    isDecoderLiveOrJustPaused = isDecoderLiveOrJustPaused,
    enteringFreezeTransition = enteringFreezeTransition,
    justLostLiveDecoder = justLostLiveDecoder,
    hasFreshPausedFrame = hasFreshPausedFrame,
)
