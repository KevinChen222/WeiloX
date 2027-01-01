package com.amplayer.navidrome.ui.artwork

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import com.amplayer.navidrome.core.designsystem.components.TallCardMorphDirection
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy

/**
 * Sheet drag/collapse/cancel origin snapshot forwarded from `AppShellNowPlayingOverlayHost` to
 * `NowPlayingFullScreen` via [LocalNowPlayingSheetMotionState] without expanding the composable
 * parameter count baseline.
 */
@Immutable
internal data class NowPlayingSheetMotionState(
    val isDragging: Boolean = false,
    val isCollapsing: Boolean = false,
    val lastExpandOriginWasDragCancel: Boolean = false,
)

internal val LocalNowPlayingSheetMotionState = compositionLocalOf { NowPlayingSheetMotionState() }

/**
 * Dual-slot frame and layout anchor holder bridging [NowPlayingAnimatedArtworkBackdropLayer] and
 * [NowPlayingAnimatedSubViewMorphOverlay] with strict frame-role isolation:
 * - `pausedCurrentFrame`: transient `384px` exact-moment capture taken ONLY on freeze transitions
 *   (audio pause, `Controls -> Lyrics/Queue`, pull-down/collapse) and reused at `0ms` while fresh.
 * - `firstFramePoster`: persistent `t ≈ 0ms` frame-0 poster mirrored from `AnimatedArtworkWarmCache`,
 *   used for fresh MiniPlayer expands and `Lyrics/Queue -> Controls` returns; never overwritten by
 *   mid-playback paused frames.
 *
 * Preserves [heroArtworkRect] across song skips while clearing both frame slots on `requestKey` change.
 */
@Stable
internal class NowPlayingAnimatedFrameHolder {
    private var pausedCurrentFrameState by mutableStateOf<ImageBitmap?>(null)
    private var pausedCurrentFrameKeyState by mutableStateOf<String?>(null)
    @Volatile private var stagedPausedFrame: ImageBitmap? = null
    @Volatile private var stagedPausedFrameKey: String? = null
    @Volatile private var pausedFrameFreshKey: String? = null

    private var firstFramePosterState by mutableStateOf<ImageBitmap?>(null)
    private var firstFramePosterKeyState by mutableStateOf<String?>(null)
    @Volatile private var stagedFirstFramePoster: ImageBitmap? = null
    @Volatile private var stagedFirstFramePosterKey: String? = null

    var needsFrozenFallbackUntilLiveDecode: Boolean by mutableStateOf(false)
    var heroArtworkRect: Rect? by mutableStateOf(null)

    fun frameFor(requestKey: String?): ImageBitmap? =
        pausedCurrentFrameFor(requestKey) ?: firstFramePosterFor(requestKey)

    fun pausedCurrentFrameFor(requestKey: String?): ImageBitmap? {
        if (requestKey == null) return null
        if (stagedPausedFrameKey == requestKey && stagedPausedFrame != null) return stagedPausedFrame
        return if (pausedCurrentFrameKeyState == requestKey) pausedCurrentFrameState else null
    }

    fun hasFreshPausedFrameFor(requestKey: String?): Boolean =
        requestKey != null && pausedFrameFreshKey == requestKey && pausedCurrentFrameFor(requestKey) != null

    /** Synchronously stages a freshly captured `384px` paused frame without snapshot mutation during composition. */
    fun stagePausedCurrentFrame(requestKey: String?, bitmap: ImageBitmap?) {
        stagedPausedFrameKey = if (bitmap != null) requestKey else null
        stagedPausedFrame = bitmap
        pausedFrameFreshKey = if (bitmap != null) requestKey else null
    }

    fun commitPausedCurrentFrame(requestKey: String?, bitmap: ImageBitmap?) {
        stagePausedCurrentFrame(requestKey, bitmap)
        pausedCurrentFrameKeyState = if (bitmap != null) requestKey else null
        pausedCurrentFrameState = bitmap
    }

    /** Promotes a synchronously staged paused frame into Compose state inside `SideEffect`. */
    fun promoteStagedPausedFrame(requestKey: String?) {
        if (requestKey == null) return
        val staged = stagedPausedFrame
        if (stagedPausedFrameKey == requestKey && staged != null &&
            (pausedCurrentFrameKeyState != requestKey || pausedCurrentFrameState !== staged)
        ) {
            pausedCurrentFrameKeyState = requestKey
            pausedCurrentFrameState = staged
        }
    }

    /** Marks that live decoding has advanced past the last freeze point so the next freeze re-captures. */
    fun markLiveDecoderAdvanced() {
        pausedFrameFreshKey = null
    }

    fun firstFramePosterFor(requestKey: String?): ImageBitmap? {
        if (requestKey == null) return null
        if (stagedFirstFramePosterKey == requestKey && stagedFirstFramePoster != null) return stagedFirstFramePoster
        return if (firstFramePosterKeyState == requestKey) firstFramePosterState else null
    }

    fun commitFirstFramePoster(requestKey: String?, bitmap: ImageBitmap?) {
        stagedFirstFramePosterKey = if (bitmap != null) requestKey else null
        stagedFirstFramePoster = bitmap
        firstFramePosterKeyState = if (bitmap != null) requestKey else null
        firstFramePosterState = bitmap
    }

    /**
     * Resolves the displayed frozen frame strictly by [AnimatedArtworkDisplayFrameRole]:
     * - [AnimatedArtworkDisplayFrameRole.FIRST_FRAME]: prefers frame-0 poster (never stale paused frames).
     * - [AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME]: prefers exact paused current frame.
     */
    fun resolveDisplayFrame(
        requestKey: String?,
        role: AnimatedArtworkDisplayFrameRole,
        pageFirstFramePoster: ImageBitmap?,
        coldFallbackFrame: ImageBitmap? = null,
    ): ImageBitmap? {
        val firstFrame = pageFirstFramePoster ?: firstFramePosterFor(requestKey)
        val pausedFrame = pausedCurrentFrameFor(requestKey)
        return when (role) {
            AnimatedArtworkDisplayFrameRole.FIRST_FRAME -> firstFrame ?: coldFallbackFrame ?: pausedFrame
            AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME -> pausedFrame ?: firstFrame ?: coldFallbackFrame
        }
    }

    fun clearFrame() {
        stagedPausedFrameKey = null
        stagedPausedFrame = null
        pausedFrameFreshKey = null
        pausedCurrentFrameKeyState = null
        pausedCurrentFrameState = null
        stagedFirstFramePosterKey = null
        stagedFirstFramePoster = null
        firstFramePosterKeyState = null
        firstFramePosterState = null
        needsFrozenFallbackUntilLiveDecode = false
    }
}

internal const val FROZEN_TO_LIVE_DISSOLVE_DURATION_MS: Int =
    AnimatedArtworkPlaybackGate.RESUME_FROZEN_DISSOLVE_DURATION_MS
internal const val FROZEN_DISSOLVE_VISIBLE_EPSILON: Float =
    AnimatedArtworkPlaybackGate.FROZEN_DISSOLVE_VISIBLE_EPSILON

/**
 * `256px` capture cap for Now Playing collapse/pull-down readbacks: reduces pixel volume by 2.25x
 * vs `384px` (matching `cb49df94`'s 256px close-capture budget) while staying crisp across Frame 0
 * full-width morph handoff and same-album `AlbumDetail` adoption.
 */
internal const val NOW_PLAYING_COLLAPSE_MORPH_FRAME_MAX_DIM_PX: Int = 256

/** Selects `256px` for collapse/pull-down freezes and keeps `384px` for stationary pause/sub-view holds. */
internal fun resolveNowPlayingFreezeCaptureMaxDimPx(
    enteringCollapseOrDrag: Boolean,
    isSheetCollapsing: Boolean,
): Int = if (enteringCollapseOrDrag || isSheetCollapsing) {
    NOW_PLAYING_COLLAPSE_MORPH_FRAME_MAX_DIM_PX
} else {
    MORPH_FROZEN_FRAME_MAX_DIM_PX
}

/** Defers `AndroidView(FeatheredAnimatedArtworkView)` inflation until `isMorphSettled`, then keeps it mounted. */
internal fun shouldMountNowPlayingLiveTextureStage(
    hasMountedLiveTexture: Boolean,
    isMorphSettled: Boolean,
): Boolean = hasMountedLiveTexture || isMorphSettled

internal fun shouldRunDeferredNowPlayingWarmCapture(
    isMorphSettled: Boolean,
    isDecoderFirstFrameLive: Boolean,
): Boolean = isMorphSettled && isDecoderFirstFrameLive

/** Returns true when Now Playing should persist warm artwork (including legacy frame-0 & aspectRatio backfill). */
internal fun shouldRecordNowPlayingWarmArtwork(
    warmRecordedForKey: Boolean, isCachedHit: Boolean, hasCachedPoster: Boolean,
    hasEdgeSample: Boolean, warmVideoAspectRatio: Float?, liveVideoAspectRatio: Float?,
    posterCapturedAtFrameZero: Boolean = true,
    isTrueFirstFrameEligible: Boolean = false,
): Boolean = !warmRecordedForKey && (
    !isCachedHit || !hasCachedPoster || !hasEdgeSample ||
        (!posterCapturedAtFrameZero && isTrueFirstFrameEligible) ||
        (warmVideoAspectRatio == null && AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(liveVideoAspectRatio) != null)
    )

/** Routes sub-view morph bitmap strictly by direction (`COLLAPSE` -> paused current, `EXPAND` -> frame 0). */
internal fun resolveSubViewMorphFrameBitmap(
    direction: TallCardMorphDirection,
    pausedCurrentFrame: ImageBitmap?,
    firstFramePoster: ImageBitmap?,
): ImageBitmap? = when (direction) {
    TallCardMorphDirection.COLLAPSE_TO_SQUARE -> pausedCurrentFrame ?: firstFramePoster
    TallCardMorphDirection.EXPAND_TO_FULL_BLEED -> firstFramePoster ?: pausedCurrentFrame
}

/** Resolves the synchronous `videoPool.pauseOwner(PLAYER, reason)` reason for an immediate freeze transition. */
internal fun resolveNowPlayingFreezePauseReason(
    enteringSubView: Boolean,
    isSheetDragging: Boolean,
    enteringDragOrExit: Boolean,
): String = when {
    enteringSubView -> AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE
    isSheetDragging -> AnimatedArtworkPlaybackGate.REASON_TRANSITION_DRAGGING
    enteringDragOrExit -> AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING
    else -> AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED
}

/** Delegates frozen-to-live cross-dissolve alpha to [AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha]. */
internal fun computeFrozenToLiveOverlayAlpha(
    shouldShowFrozenFrame: Boolean,
    dissolveProgress: Float,
    dynamicArtworkAlpha: Float,
    isHiddenForSubView: Boolean,
): Float = AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(
    shouldShowFrozenFrame = shouldShowFrozenFrame,
    dissolveProgress = dissolveProgress,
    dynamicArtworkAlpha = dynamicArtworkAlpha,
    isHidden = isHiddenForSubView,
)

/** Binds Now Playing's synchronous freeze/capture provider & live metadata into `runtime.playerHandoff`. */
@Composable
internal fun BindNowPlayingPlayerHandoff(
    runtime: AnimatedArtworkRuntime, albumKey: String?, requestKey: String?,
    binding: NowPlayingAnimatedArtworkBinding, activeFrozenFrame: ImageBitmap?,
    videoAspectRatio: Float?, isActive: Boolean,
    freezeAndCaptureFrame: (() -> ImageBitmap?)? = null,
) {
    val token = remember { Any() }
    DisposableEffect(runtime, albumKey) {
        onDispose { runtime.playerHandoff.unregister(token) }
    }
    SideEffect {
        val pageState = binding.pageState
        val frameHolder = binding.frameHolder
        if (isActive && albumKey != null && requestKey != null) {
            val freshPaused = frameHolder.hasFreshPausedFrameFor(requestKey)
            val resolvedFrame = frameHolder.pausedCurrentFrameFor(requestKey) ?: activeFrozenFrame
            runtime.playerHandoff.register(
                token = token, albumKey = albumKey, frameBitmap = resolvedFrame,
                edgeSample = pageState.edgeSample, edgeMargins = pageState.edgeMargins,
                videoAspectRatio = videoAspectRatio, mediaUrl = pageState.spec?.preferredVideoUrl(preferTall = true),
                frameProvider = freezeAndCaptureFrame ?: { frameHolder.pausedCurrentFrameFor(requestKey) ?: activeFrozenFrame },
                hasFreshPausedFrame = freshPaused,
                onCapturedFrame = { frameHolder.stagePausedCurrentFrame(requestKey, it) },
            )
        } else {
            runtime.playerHandoff.unregister(token)
        }
    }
}

/**
 * Legacy helper retained for pre-Wave-3 test compatibility; production freeze capture is governed
 * exclusively by [AnimatedArtworkPlaybackGate.shouldCaptureCurrentFrameOnFreeze].
 */
internal fun shouldCaptureLiveTextureSynchronously(
    isMorphSettled: Boolean, shouldRenderDynamicLayer: Boolean, enteringPause: Boolean,
    enteringSubView: Boolean, isSubViewBlocking: Boolean, justLostLiveDecoder: Boolean,
    isDecoderFirstFrameLive: Boolean, wasDecoderLive: Boolean, hasRetainedFrame: Boolean,
): Boolean {
    if (!isMorphSettled || !shouldRenderDynamicLayer) return false
    if (enteringSubView || isSubViewBlocking) return false
    if (enteringPause && (isDecoderFirstFrameLive || wasDecoderLive)) return true
    return justLostLiveDecoder && !hasRetainedFrame
}
