package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkFeatheredFrozenFrame
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkMeltGradientCanvas
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.NowPlayingBaseMeltCanvas
import com.amplayer.navidrome.core.designsystem.diagnostics.ActiveBackdropOwner
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.ui.player.NowPlayingSubViewCoverShadowMath
import ui.feice.mochi.anim.mochiReduceMotion

@Immutable
internal data class NowPlayingAnimatedArtworkBinding(
    val runtime: AnimatedArtworkRuntime?,
    val pageState: AnimatedArtworkPageState,
    val frameHolder: NowPlayingAnimatedFrameHolder,
    val album: Album? = null,
    val songs: List<Song> = emptyList(),
)

/**
 * Full-screen Now Playing animated artwork state coordinator:
 * - Claims exclusive foreground ownership when expanded, immediately pausing occluded Album Detail.
 * - Enforces zero-decoder static scaling via [AnimatedArtworkPlaybackGate] during MiniPlayer
 *   expand/collapse/drag and portrait sub-view morphs (`activeDecoders == 0`).
 * - Routes fresh expands, `Lyrics/Queue -> Controls` returns, and track changes to
 *   `RESTART_FROM_ZERO` + `FIRST_FRAME`, while drag-cancel rebounds and audio pause/resume use
 *   `RESUME_IN_PLACE` + `PAUSED_CURRENT_FRAME`.
 */
@Composable
internal fun rememberNowPlayingAnimatedArtworkState(
    currentSong: Song?,
    staticBitmap: Bitmap?,
    isExpanded: Boolean,
    isMorphSettled: Boolean,
    isAudioPlaying: Boolean,
    isSubViewBlocking: Boolean,
    isWideLayout: Boolean = false,
    detailProgress: Animatable<Float, AnimationVector1D>? = null,
    isSheetDragging: Boolean = false,
    lastExpandOriginWasDragCancel: Boolean = false,
    isSheetCollapsing: Boolean = false,
): NowPlayingAnimatedArtworkBinding {
    val runtime = rememberAnimatedArtworkRuntime()
    val frameHolder = remember { NowPlayingAnimatedFrameHolder() }
    LaunchedEffect(runtime, isExpanded) {
        runtime?.setNowPlayingExpanded(isExpanded)
    }
    DisposableEffect(runtime) {
        onDispose {
            runtime?.setNowPlayingExpanded(false)
        }
    }

    val isPortraitSubViewMorphing by remember(detailProgress, isWideLayout) {
        derivedStateOf {
            !isWideLayout &&
                detailProgress != null &&
                detailProgress.value >= NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON
        }
    }

    val syntheticAlbum = remember(
        currentSong?.serverId, currentSong?.albumId, currentSong?.albumTitle, currentSong?.coverArtId, currentSong?.id,
    ) {
        currentSong?.let { song ->
            Album(
                id = song.albumId?.takeIf { it.isNotBlank() } ?: song.id,
                serverId = song.serverId,
                title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title,
                displayArtist = song.displayArtist,
                artistId = song.artistId,
                coverArtId = song.coverArtId,
                year = song.year,
                sourcePayloadJson = song.sourcePayloadJson,
            )
        }
    }
    val songsList = remember(currentSong) { listOfNotNull(currentSong) }

    val songTrackKey = syntheticAlbum?.let { "${it.serverId.value}:${it.id}" }
    val prevSubViewRef = remember(songTrackKey) { booleanArrayOf(isSubViewBlocking) }
    val prevAudioRef = remember(songTrackKey) { booleanArrayOf(isAudioPlaying) }
    val dragStartedExpandedRef = remember(songTrackKey) { booleanArrayOf(false) }
    val entryOriginRef = remember(songTrackKey) { arrayOf(AnimatedArtworkEntryOrigin.FRESH_ENTRY) }

    val isDraggingFromExpanded = isSheetDragging && (isSheetCollapsing || dragStartedExpandedRef[0])
    val isExiting = isSheetCollapsing && !isSheetDragging
    val nextEntryOrigin = AnimatedArtworkPlaybackGate.reduceNowPlayingEntryOrigin(
        previous = entryOriginRef[0],
        isExpanded = isExpanded,
        isMorphSettled = isMorphSettled,
        isDraggingFromExpanded = isDraggingFromExpanded,
        isExiting = isExiting,
        lastExpandOriginWasDragCancel = lastExpandOriginWasDragCancel,
        isSubViewBlocking = isSubViewBlocking,
        wasSubViewBlocking = prevSubViewRef[0],
        isSubViewMorphingToControls = !isSubViewBlocking && isPortraitSubViewMorphing,
        isAudioPlaying = isAudioPlaying,
        wasAudioPlaying = prevAudioRef[0],
    )
    SideEffect {
        entryOriginRef[0] = nextEntryOrigin
        prevSubViewRef[0] = isSubViewBlocking
        prevAudioRef[0] = isAudioPlaying
        if (!isSheetDragging) dragStartedExpandedRef[0] = isMorphSettled
    }

    val startMode = when (nextEntryOrigin) {
        AnimatedArtworkEntryOrigin.FRESH_ENTRY,
        AnimatedArtworkEntryOrigin.SUBVIEW_RETURN,
        -> AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO
        else -> AnimatedArtworkPlayStartMode.RESUME_IN_PLACE
    }
    val pageTransitionSettled = isExpanded && isMorphSettled && (isWideLayout || !isPortraitSubViewMorphing)
    val state = rememberAnimatedArtworkPageState(
        runtime = runtime, owner = AnimatedArtworkOwner.PLAYER, album = syntheticAlbum, songs = songsList,
        staticBitmap = staticBitmap, pageTransitionSettled = pageTransitionSettled,
        isVisible = isExpanded, isAudioPlaying = isAudioPlaying, isSubViewBlocking = isSubViewBlocking,
        preserveActivePlaybackDuringTransition = isExpanded, isExiting = isExiting,
        isDragging = isSheetDragging, playStartMode = startMode, entryOrigin = nextEntryOrigin,
    )
    DisposableEffect(state.transition.requestKey) { onDispose { frameHolder.clearFrame() } }
    return NowPlayingAnimatedArtworkBinding(runtime, state, frameHolder, syntheticAlbum, songsList)
}

@Composable
internal fun NowPlayingAnimatedArtworkBackdropLayer(
    binding: NowPlayingAnimatedArtworkBinding,
    isWideLayout: Boolean,
    isAudioPlaying: Boolean,
    isSubViewBlocking: Boolean,
    detailProgressProvider: () -> Float,
    hasCompactRectProvider: () -> Boolean,
    modifier: Modifier = Modifier,
    isMorphSettled: Boolean = true,
    isSheetDragging: Boolean = false,
    isSheetCollapsing: Boolean = false,
) {
    val runtime = binding.runtime
    val pageState = binding.pageState
    val frameHolder = binding.frameHolder
    if (runtime == null || !pageState.transition.hasAsset) return
    val requestKey = pageState.transition.requestKey
    val stageHandle = remember { FeatheredArtworkStageHandle() }
    val hasCommittedLiveFrame = stageHandle.hasCommittedLiveFrame
    val reduceMotion = mochiReduceMotion()

    // Inherit edge/margin/aspect metadata from an active AlbumDetail slot without stealing its
    // mid-playback frame whenever a WarmCache frame-0 poster is already available.
    val albumKey = binding.album?.let(::buildAnimatedArtworkAlbumKey)
        ?: requestKey?.removeSuffix(":${AnimatedArtworkOwner.PLAYER.wireKey}")
    val currentMediaUrl = pageState.spec?.preferredVideoUrl(preferTall = true)
    val hasFirstFramePoster = pageState.firstFramePoster != null || frameHolder.firstFramePosterFor(requestKey) != null
    val liveHandoffSeed = remember(runtime, requestKey, albumKey, currentMediaUrl) {
        if (requestKey == null) null
        else resolveNowPlayingLiveHandoffSeed(
            liveHandoff = runtime.liveHandoff, albumKey = albumKey, mediaUrl = currentMediaUrl,
            hasHolderFrame = frameHolder.pausedCurrentFrameFor(requestKey) != null,
            hasCachedPoster = hasFirstFramePoster,
        )
    }
    val warmVideoAspectRatio = remember(runtime, requestKey, binding.album, binding.songs) {
        binding.album?.let { runtime.lookupCachedSync(it, binding.songs, includePoster = false)?.videoAspectRatio }
    }
    val effectiveVideoAspectRatio = pageState.videoAspectRatio ?: liveHandoffSeed?.videoAspectRatio ?: warmVideoAspectRatio

    // Subscribe strictly to visibility threshold crossings so 120Hz handoff frames never recompose.
    val shouldRenderDynamicLayer by remember(pageState.handoffProgressProvider) {
        derivedStateOf { pageState.handoffProgressProvider() > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD }
    }

    val prevDecoderLive = remember(requestKey) { booleanArrayOf(false) }
    val prevAudioPlaying = remember(requestKey) { booleanArrayOf(isAudioPlaying) }
    val prevSubViewBlocking = remember(requestKey) { booleanArrayOf(isSubViewBlocking) }
    val prevMorphSettled = remember(requestKey) { booleanArrayOf(isMorphSettled) }
    val prevSheetDragging = remember(requestKey) { booleanArrayOf(isSheetDragging) }
    val prevSheetCollapsing = remember(requestKey) { booleanArrayOf(isSheetCollapsing) }
    var warmRecordedForKey by remember(requestKey) { mutableStateOf(false) }
    var hasMountedLiveTexture by remember(requestKey) { mutableStateOf(false) }
    val shouldMountLiveTexture = shouldMountNowPlayingLiveTextureStage(hasMountedLiveTexture, isMorphSettled)

    fun capturePausedMorphFrameNow(maxDimPx: Int = MORPH_FROZEN_FRAME_MAX_DIM_PX): ImageBitmap? =
        stageHandle.captureLiveFrameBitmap(maxDimPx)

    fun captureWarmFirstFrameNow(): ImageBitmap? =
        stageHandle.captureLiveFrameBitmap(DEFAULT_FROZEN_FRAME_MAX_DIM_PX)

    fun isRestingArtworkHiddenForSubView(): Boolean {
        if (isWideLayout) return false
        val dp = detailProgressProvider().coerceIn(0f, 1f)
        val canMorph = hasCompactRectProvider()
        return (canMorph && NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(dp)) ||
            dp >= 1f - NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON
    }

    // Defer 540px frame-0 warm capture & disk persistence strictly until settled live playback
    // starts; only persists verified t ≈ 0ms frames (never overwrites frame 0 with resume frames).
    LaunchedEffect(
        requestKey, isMorphSettled, pageState.isDecoderFirstFrameLive, pageState.isDecoderActivelyDecoding,
        pageState.playStartMode, pageState.posterCapturedAtFrameZero, pageState.videoAspectRatio != null, hasCommittedLiveFrame,
    ) {
        if (!shouldRunDeferredNowPlayingWarmCapture(isMorphSettled, pageState.isDecoderFirstFrameLive) || !hasCommittedLiveFrame) return@LaunchedEffect
        if (!pageState.gateDecision.shouldDecodeNow || !pageState.isDecoderActivelyDecoding) return@LaunchedEffect
        val isTrueFirstFrame = AnimatedArtworkPlaybackGate.isTrueFirstFrameCaptureEligible(
            playStartMode = pageState.playStartMode,
            currentPositionMs = pageState.decoderCurrentPositionMs,
            isDecoderFirstFrameLive = pageState.isDecoderFirstFrameLive,
        )
        val album = binding.album
        val spec = pageState.spec
        val needsWarmRecord = shouldRecordNowPlayingWarmArtwork(
            warmRecordedForKey = warmRecordedForKey, isCachedHit = pageState.isCachedHit,
            hasCachedPoster = pageState.firstFramePoster != null, hasEdgeSample = pageState.edgeSample != null,
            warmVideoAspectRatio = warmVideoAspectRatio, liveVideoAspectRatio = pageState.videoAspectRatio,
            posterCapturedAtFrameZero = pageState.posterCapturedAtFrameZero, isTrueFirstFrameEligible = isTrueFirstFrame,
        )
        if (!needsWarmRecord || album == null || spec == null) return@LaunchedEffect
        withFrameNanos { }
        if (!pageState.isDecoderFirstFrameLive || !stageHandle.hasCommittedLiveFrame || isRestingArtworkHiddenForSubView()) return@LaunchedEffect
        val captured = if (isTrueFirstFrame || pageState.firstFramePoster == null) {
            captureWarmFirstFrameNow()
        } else {
            pageState.firstFramePoster
        } ?: return@LaunchedEffect
        val analysis = runtime.recordWarmArtwork(
            album = album, songs = binding.songs, spec = spec, capturedImageBitmap = captured,
            videoAspectRatio = effectiveVideoAspectRatio, edgeSample = null, isTrueFirstFrame = isTrueFirstFrame,
        )
        warmRecordedForKey = true
        pageState.onVideoArtworkAnalyzed(analysis)
        pageState.onWarmPosterRecorded(captured, isTrueFirstFrame)
        if (isTrueFirstFrame || frameHolder.firstFramePosterFor(requestKey) == null) {
            frameHolder.commitFirstFramePoster(requestKey, captured)
        }
    }

    // Real-time exact frame freeze ("播放到哪就在哪静止"): synchronously pause PLAYER and take a
    // single 384px snapshot on audio pause, Controls -> Lyrics/Queue, or collapse/pull-down start
    // (0ms reuse if a fresh paused frame is already held). Zero steady-state polling readbacks.
    val enteringPause = prevAudioPlaying[0] && !isAudioPlaying
    val enteringSubView = !prevSubViewBlocking[0] && isSubViewBlocking
    val enteringCollapseOrDrag = (prevMorphSettled[0] && !isMorphSettled) ||
        (!prevSheetDragging[0] && isSheetDragging && isSheetCollapsing) ||
        (!prevSheetCollapsing[0] && isSheetCollapsing)
    val enteringFreezeTransition = enteringPause || enteringSubView || enteringCollapseOrDrag
    val justLostLiveDecoder = prevDecoderLive[0] && !pageState.isDecoderFirstFrameLive

    if (enteringFreezeTransition &&
        runtime.videoPool.state.value.owner == AnimatedArtworkOwner.PLAYER &&
        runtime.videoPool.state.value.isDecoding
    ) {
        runtime.videoPool.pauseOwner(
            AnimatedArtworkOwner.PLAYER,
            resolveNowPlayingFreezePauseReason(enteringSubView, isSheetDragging, enteringCollapseOrDrag),
        )
    }

    val needsImmediateCapture = AnimatedArtworkPlaybackGate.shouldCaptureCurrentFrameOnFreeze(
        shouldRenderDynamicLayer = shouldRenderDynamicLayer,
        isLayerHiddenOrOffScreen = !enteringSubView && isRestingArtworkHiddenForSubView(),
        isDecoderLiveOrJustPaused = (pageState.isDecoderFirstFrameLive || prevDecoderLive[0]) && hasCommittedLiveFrame,
        enteringFreezeTransition = enteringFreezeTransition,
        justLostLiveDecoder = justLostLiveDecoder,
        hasFreshPausedFrame = frameHolder.hasFreshPausedFrameFor(requestKey),
    )
    val immediateCaptured = if (needsImmediateCapture) {
        capturePausedMorphFrameNow(resolveNowPlayingFreezeCaptureMaxDimPx(enteringCollapseOrDrag, isSheetCollapsing))
    } else null
    if (immediateCaptured != null) {
        frameHolder.stagePausedCurrentFrame(requestKey, immediateCaptured)
    }
    val activeFrozenFrame = frameHolder.resolveDisplayFrame(
        requestKey = requestKey,
        role = pageState.displayFrameRole,
        pageFirstFramePoster = pageState.firstFramePoster,
        coldFallbackFrame = liveHandoffSeed?.frameBitmap,
    )
    val isLiveVideoReadyForReveal = pageState.gateDecision.shouldDecodeNow &&
        pageState.isDecoderFirstFrameLive &&
        pageState.isDecoderActivelyDecoding &&
        hasCommittedLiveFrame

    SideEffect {
        if (shouldMountLiveTexture && !hasMountedLiveTexture) hasMountedLiveTexture = true
        val freezeReason = if (enteringCollapseOrDrag || isSheetCollapsing) "collapse_handoff" else "freeze_transition"
        if (immediateCaptured != null) {
            frameHolder.commitPausedCurrentFrame(requestKey, immediateCaptured)
            publishNowPlayingFreezeHandoff(runtime.playerHandoff, albumKey, currentMediaUrl, immediateCaptured, freezeReason)
        } else {
            frameHolder.promoteStagedPausedFrame(requestKey)
            if (enteringFreezeTransition || isSheetCollapsing) {
                publishNowPlayingFreezeHandoff(
                    runtime.playerHandoff, albumKey, currentMediaUrl, frameHolder.pausedCurrentFrameFor(requestKey), freezeReason,
                )
            }
        }
        if (pageState.firstFramePoster != null && frameHolder.firstFramePosterFor(requestKey) !== pageState.firstFramePoster) {
            frameHolder.commitFirstFramePoster(requestKey, pageState.firstFramePoster)
        }
        if (requestKey != null && liveHandoffSeed != null) {
            val missingEdge = pageState.edgeSample == null && liveHandoffSeed.edgeSample != null
            val missingMargins = !pageState.edgeMargins.hasTrim && liveHandoffSeed.edgeMargins.hasTrim
            if (missingEdge || missingMargins) {
                pageState.onVideoArtworkAnalyzed(
                    WarmArtworkAnalysisResult(
                        edgeMargins = if (missingMargins) liveHandoffSeed.edgeMargins else pageState.edgeMargins,
                        videoEdgeSample = if (missingEdge) liveHandoffSeed.edgeSample else null,
                    ),
                )
            }
        }
        if (!isLiveVideoReadyForReveal) {
            frameHolder.needsFrozenFallbackUntilLiveDecode = true
        } else {
            frameHolder.needsFrozenFallbackUntilLiveDecode = false
            frameHolder.markLiveDecoderAdvanced()
            runtime.playerHandoff.clearPublishedFrozenFrame()
        }
        prevDecoderLive[0] = pageState.isDecoderFirstFrameLive
        prevAudioPlaying[0] = isAudioPlaying
        prevSubViewBlocking[0] = isSubViewBlocking
        prevMorphSettled[0] = isMorphSettled
        prevSheetDragging[0] = isSheetDragging
        prevSheetCollapsing[0] = isSheetCollapsing
    }

    val captureForCollapseHandoff: () -> ImageBitmap? = {
        when {
            frameHolder.hasFreshPausedFrameFor(requestKey) -> frameHolder.pausedCurrentFrameFor(requestKey)
            shouldRenderDynamicLayer && !isRestingArtworkHiddenForSubView() && stageHandle.hasCommittedLiveFrame &&
                (pageState.isDecoderFirstFrameLive || prevDecoderLive[0]) -> {
                if (runtime.videoPool.state.value.owner == AnimatedArtworkOwner.PLAYER && runtime.videoPool.state.value.isDecoding) {
                    runtime.videoPool.pauseOwner(AnimatedArtworkOwner.PLAYER, AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING)
                }
                capturePausedMorphFrameNow(NOW_PLAYING_COLLAPSE_MORPH_FRAME_MAX_DIM_PX)?.also {
                    frameHolder.stagePausedCurrentFrame(requestKey, it)
                } ?: frameHolder.pausedCurrentFrameFor(requestKey)
            }
            else -> frameHolder.pausedCurrentFrameFor(requestKey)
        }
    }
    BindNowPlayingPlayerHandoff(
        runtime = runtime, albumKey = albumKey, requestKey = requestKey, binding = binding,
        activeFrozenFrame = frameHolder.pausedCurrentFrameFor(requestKey) ?: activeFrozenFrame,
        videoAspectRatio = effectiveVideoAspectRatio,
        isActive = shouldRenderDynamicLayer && (activeFrozenFrame != null || pageState.isDecoderFirstFrameLive),
        freezeAndCaptureFrame = captureForCollapseHandoff,
    )

    val shouldShowFrozenFrame = activeFrozenFrame != null &&
        shouldRenderDynamicLayer &&
        (!isLiveVideoReadyForReveal || frameHolder.needsFrozenFallbackUntilLiveDecode)

    // Smooth ~100ms (RESTART_FROM_ZERO) or ~90ms (RESUME_IN_PLACE) frozen -> live cross-dissolve
    // strictly after the target frame commits to TextureView (snaps immediately when reduceMotion).
    val frozenDissolveAnim = remember(requestKey) { Animatable(if (shouldShowFrozenFrame) 1f else 0f) }
    val isFrozenDissolveVisible by remember(frozenDissolveAnim) {
        derivedStateOf { frozenDissolveAnim.value > FROZEN_DISSOLVE_VISIBLE_EPSILON }
    }
    LaunchedEffect(requestKey, shouldShowFrozenFrame, reduceMotion, pageState.playStartMode) {
        if (shouldShowFrozenFrame) {
            frozenDissolveAnim.snapTo(1f)
        } else if (reduceMotion) {
            frozenDissolveAnim.snapTo(0f)
        } else if (frozenDissolveAnim.value > FROZEN_DISSOLVE_VISIBLE_EPSILON) {
            frozenDissolveAnim.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = AnimatedArtworkPlaybackGate.dissolveDurationMs(pageState.playStartMode),
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }

    // Hide base melt, top melt, and frozen frame atomically once sub-view tall-card morph owns
    // the frame so pure FluidArtworkBackground reveals immediately on Frame 1 with zero top slab.
    val meltAlphaProvider: () -> Float = {
        if (isRestingArtworkHiddenForSubView()) {
            0f
        } else {
            val dp = if (isWideLayout) 0f else detailProgressProvider().coerceIn(0f, 1f)
            AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(
                detailProgress = dp,
                dynamicBlend = pageState.handoffProgressProvider(),
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        val viewportAspect = if (maxHeight.value > 1f) maxWidth.value / maxHeight.value else 0.45f
        val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(effectiveVideoAspectRatio, viewportAspect, isNowPlaying = true)
        val meltSpec = remember(pageState.edgeSample, stageFraction, pageState.nowPlayingMeltSpec) {
            pageState.edgeSample?.let { AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(it, stageFraction = stageFraction) }
                ?: pageState.nowPlayingMeltSpec
        }
        val videoStageHeight = maxHeight * stageFraction
        SyncAnimatedArtworkFluidTelemetry(
            ActiveBackdropOwner.PLAYER, binding.album?.coverArtId ?: albumKey,
            resolveAnimatedBackdropSeedArgb(pageState.edgeSample, meltSpec?.bottomAnchorColor),
            pageState.edgeSample?.isAchromatic ?: false, shouldRenderDynamicLayer && !isSubViewBlocking,
        )

        if (meltSpec != null && shouldRenderDynamicLayer) {
            NowPlayingBaseMeltCanvas(meltSpec, stageFraction, meltAlphaProvider, Modifier.fillMaxSize())
        }

        val stageTransformModifier = Modifier
            .fillMaxWidth()
            .height(videoStageHeight)
            .align(Alignment.TopCenter)
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 0f)
                val scale = if (pageState.isCachedHit) 1f else 1f + 0.03f * (1f - pageState.snapshot.viewportExpandProgress)
                scaleX = scale
                scaleY = scale
            }

        val frozenFrameToRender = activeFrozenFrame?.takeIf {
            shouldRenderDynamicLayer && (shouldShowFrozenFrame || isFrozenDissolveVisible)
        }

        // Single feathered stage: defer AndroidView(FeatheredAnimatedArtworkView) + AGSL RenderEffect
        // inflation until isMorphSettled; render lightweight Compose feathered poster during expand.
        if (shouldMountLiveTexture) {
            AnimatedArtworkTextureLayer(
                runtime = runtime, owner = AnimatedArtworkOwner.PLAYER, videoAspectRatio = effectiveVideoAspectRatio,
                featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
                edgeMargins = pageState.edgeMargins,
                alphaProvider = { if (isRestingArtworkHiddenForSubView()) 0f else pageState.snapshot.dynamicArtworkAlpha },
                frozenBitmap = frozenFrameToRender, liveVisibleProvider = { !shouldShowFrozenFrame },
                frozenOverlayAlphaProvider = {
                    AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(
                        shouldShowFrozenFrame, frozenDissolveAnim.value, 1f, isHidden = isRestingArtworkHiddenForSubView(),
                    )
                },
                stageHandle = stageHandle, mediaKey = requestKey, modifier = stageTransformModifier,
            )
        } else if (frozenFrameToRender != null) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frozenFrameToRender, featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
                alphaProvider = { if (isRestingArtworkHiddenForSubView()) 0f else pageState.snapshot.dynamicArtworkAlpha },
                edgeMargins = pageState.edgeMargins, videoAspectRatio = effectiveVideoAspectRatio, modifier = stageTransformModifier,
            )
        }

        if (meltSpec != null && shouldRenderDynamicLayer) {
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltSpec.centerStops, leftStops = meltSpec.leftSideStops,
                rightStops = meltSpec.rightSideStops, hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit,
                topScrimStops = meltSpec.topScrimStops, alphaProvider = meltAlphaProvider,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
